package su.spyme.madieasy.server.tools

import su.spyme.madieasy.server.navigation.DataLoader
import su.spyme.madieasy.server.navigation.NavGraph
import su.spyme.madieasy.server.navigation.NodeId
import su.spyme.madieasy.server.navigation.NodeKind
import java.io.File
import kotlin.system.exitProcess

/**
 * Запускается gradle-таском `:server:navCheckData`.
 *
 *   args[0] — путь к директории с навигационными данными (`buildings.json` и т.д.);
 *   args[1] — путь к директории с SVG-планами этажей (для cross-check `id` графа ↔ id в SVG).
 *
 * Проверки:
 *   - данные парсятся без ошибок (DataLoader валится с осмысленным сообщением);
 *   - длины рёбер положительные;
 *   - алиасы не дублируются между разными кабинетами;
 *   - все room достижимы хотя бы от одного главного входа (`isMain: true`);
 *   - для каждого узла-кабинета (room/bridge/entrance) в соответствующем SVG-плане
 *     есть элемент с тем же id;
 *   - dangling references в `edges` не остались после загрузки.
 *
 * Exit code 0 — данные валидны, 1 — найдены ошибки.
 */
fun main(args: Array<String>) {
    val dataDir = File(args.getOrNull(0) ?: "server/data/navigation")
    val svgDir = args.getOrNull(1)?.let(::File)

    if (!dataDir.isDirectory) {
        // Без данных проверять нечего — это не ошибка, такое бывает в
        // dev до того, как реальные планы оттрассированы.
        println("Директории $dataDir нет — пропускаю проверку.")
        return
    }

    val errors = mutableListOf<String>()
    val warnings = mutableListOf<String>()

    val navData = try {
        DataLoader.fromDirectory(dataDir)
    } catch (e: Throwable) {
        System.err.println("Не смог загрузить $dataDir: ${e.message}")
        exitProcess(1)
    }

    checkPositiveLengths(navData.graph, errors)
    checkAliasDuplicates(navData.aliases, errors)
    checkConnectivity(navData.graph, errors, warnings)
    if (svgDir != null && svgDir.isDirectory) {
        checkSvgIdsMatch(navData.graph, svgDir, warnings)
    } else if (svgDir != null) {
        warnings += "SVG-директории $svgDir нет — пропускаю проверку соответствия id."
    }

    if (warnings.isNotEmpty()) {
        println("Предупреждений: ${warnings.size}")
        warnings.forEach { println("  · $it") }
    }
    if (errors.isNotEmpty()) {
        println("Ошибок: ${errors.size}")
        errors.forEach { println("  ! $it") }
        exitProcess(1)
    }
    println("Данные валидны: корпусов ${navData.graph.buildings.size}, узлов ${navData.graph.allNodes().size}.")
}

private fun checkPositiveLengths(graph: NavGraph, errors: MutableList<String>) {
    val seenEdges = HashSet<String>()
    for (node in graph.allNodes()) {
        for (edge in graph.edgesFrom(node.id)) {
            // Каждое ребро попадает в edgesFrom двух узлов — не репортим дважды.
            val key = listOf(edge.a, edge.b).sorted().joinToString("|")
            if (!seenEdges.add(key)) continue
            if (edge.lengthMeters <= 0.0) {
                errors += "Ребро ${edge.a} ↔ ${edge.b}: lengthMeters=${edge.lengthMeters} (≤ 0)"
            }
        }
    }
}

private fun checkAliasDuplicates(aliases: List<su.spyme.madieasy.server.navigation.AliasEntry>, errors: MutableList<String>) {
    val byKey = HashMap<String, String>() // normalize(alias) -> id
    for (entry in aliases) {
        for (raw in entry.aliases + entry.canonicalName) {
            val key = normalize(raw)
            val prev = byKey[key]
            if (prev != null && prev != entry.id) {
                errors += "Алиас «$raw» ссылается на $prev и на ${entry.id} одновременно"
            }
            byKey[key] = entry.id
        }
    }
}

private fun checkConnectivity(
    graph: NavGraph,
    errors: MutableList<String>,
    warnings: MutableList<String>,
) {
    val mainEntrances = graph.allNodes()
        .filter { it.kind == NodeKind.ENTRANCE && it.isMain }
        .map { it.id }
    if (mainEntrances.isEmpty()) {
        warnings += "В графе нет ни одного entrance с isMain=true — связность не проверяется"
        return
    }
    val reachable = bfs(mainEntrances, graph)
    for (room in graph.rooms()) {
        if (room.id !in reachable) {
            errors += "Кабинет ${room.id} (${room.displayName ?: ""}) не достижим ни от одного главного входа"
        }
    }
}

private fun checkSvgIdsMatch(graph: NavGraph, svgDir: File, warnings: MutableList<String>) {
    // Группируем узлы по слою «<building>:<floor>». Узлы без building/floor
    // (yard-junction'ы) живут на campus-слое — проверяем их по `_campus.svg`.
    val idRe = Regex("""id="([^"]+)"""")
    val byLayer = graph.allNodes()
        .filter { it.kind != NodeKind.STAIRS && it.kind != NodeKind.ELEVATOR }
        .groupBy { node ->
            val b = node.building
            val f = node.floor
            if (b != null && f != null && node.kind != NodeKind.YARD_JUNCTION) "$b:$f" else "campus"
        }
    for ((layer, nodes) in byLayer) {
        val svgFile = if (layer == "campus") {
            File(svgDir, "_campus.svg")
        } else {
            val (b, f) = layer.split(':')
            File(svgDir, "$b/$f.svg")
        }
        if (!svgFile.isFile) {
            warnings += "Нет SVG-плана $svgFile для слоя $layer"
            continue
        }
        val svgIds = idRe.findAll(svgFile.readText()).map { it.groupValues[1] }.toSet()
        for (node in nodes) {
            // Поэтажные инстансы лестниц/лифтов рисуются на SVG-плане
            // соответствующего этажа: на 1-м этаже это `stairs-glk-a:1`.
            // Из id графа мы их уже отфильтровали выше; здесь проверяем
            // обычные room/junction/entrance/bridge.
            if (node.id !in svgIds) {
                warnings += "В $svgFile нет элемента с id=\"${node.id}\""
            }
        }
    }
    // Отдельно проверяем поэтажные инстансы лестниц и лифтов.
    val poEtazhno = graph.allNodes()
        .filter { it.kind == NodeKind.STAIRS || it.kind == NodeKind.ELEVATOR }
    for (node in poEtazhno) {
        val b = node.building ?: continue
        val f = node.floor ?: continue
        val svgFile = File(svgDir, "$b/$f.svg")
        if (!svgFile.isFile) continue // уже сообщили об отсутствии плана
        val svgIds = idRe.findAll(svgFile.readText()).map { it.groupValues[1] }.toSet()
        if (node.id !in svgIds) {
            warnings += "В $svgFile нет элемента с id=\"${node.id}\" (поэтажный инстанс)"
        }
    }
}

private fun bfs(startIds: List<NodeId>, graph: NavGraph): Set<NodeId> {
    val visited = HashSet<NodeId>()
    val queue = ArrayDeque<NodeId>()
    for (start in startIds) {
        if (visited.add(start)) queue.add(start)
    }
    while (queue.isNotEmpty()) {
        val current = queue.removeFirst()
        for (edge in graph.edgesFrom(current)) {
            val next = edge.other(current)
            if (visited.add(next)) queue.add(next)
        }
    }
    return visited
}

private fun normalize(s: String): String =
    s.lowercase()
        .replace('ё', 'е')
        .replace(Regex("\\s+"), " ")
        .trim()
