package su.spyme.madieasy.server.tools

import su.spyme.madieasy.server.navigation.AliasResolver
import su.spyme.madieasy.server.navigation.DataLoader
import su.spyme.madieasy.server.navigation.NavData
import su.spyme.madieasy.server.navigation.NavGraph
import su.spyme.madieasy.server.navigation.NodeId
import su.spyme.madieasy.server.navigation.NodeKind
import su.spyme.madieasy.server.navigation.PoiCategory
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
 *   - все room с подтверждённым входом достижимы от главного входа (`isMain: true`);
 *   - закрытые помещения и помещения с `navigation: false` не имеют доступных рёбер;
 *   - для каждого узла графа, кроме точек двора (yard-N, они в SVG не рисуются), в плане
 *     его этажа есть элемент с тем же id; расхождение и отсутствие плана — ошибки;
 *   - нет рёбер, ведущих к несуществующему узлу (рёбра к нерабочим лифтам не в счёт).
 *
 * Exit code 0 — данные валидны, 1 — найдены ошибки.
 */
fun main(args: Array<String>) = checkNavigationData(args)

internal fun checkNavigationData(args: Array<String>) {
    val dataDir = args.getOrNull(0)?.let(::File) ?: run {
        System.err.println("Использование: NavCheckData <каталог nav-data> [каталог SVG-планов]")
        exitProcess(2)
    }
    val svgDir = args.getOrNull(1)?.let(::File)

    require(dataDir.isDirectory) { "Директории навигационных данных $dataDir нет" }
    require(svgDir == null || svgDir.isDirectory) { "SVG-директории $svgDir нет" }

    val errors = mutableListOf<String>()
    val warnings = mutableListOf<String>()

    val navData = try {
        DataLoader.fromDirectory(dataDir)
    } catch (e: Throwable) {
        System.err.println("Не смог загрузить $dataDir: ${e.message}")
        exitProcess(1)
    }

    navData.danglingEdges.forEach { errors += "Ребро $it ссылается на несуществующий узел" }
    checkPositiveLengths(navData.graph, errors)
    checkAliasDuplicates(navData.aliases, errors)
    checkConnectivity(navData.graph, errors, warnings)
    checkPoisAndDepartments(navData, warnings)
    if (svgDir != null) {
        checkSvgIdsMatch(navData.graph, svgDir, errors)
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
        .filter { it.kind == NodeKind.ENTRANCE && it.isMain && !it.closed && it.navigation }
        .map { it.id }
    if (mainEntrances.isEmpty()) {
        if (graph.rooms().isNotEmpty()) {
            errors += "В графе с кабинетами нет entrance с isMain=true — достижимость не подтверждена"
        } else {
            warnings += "В графе нет кабинетов и главного входа — связность не проверяется"
        }
        return
    }
    val reachable = bfs(mainEntrances, graph)
    for (room in graph.rooms() + graph.pois) {
        if (room.closed) {
            if (graph.edgesFrom(room.id).isNotEmpty()) errors += "Закрытое помещение ${room.id} имеет доступные рёбра"
            continue
        }
        if (!room.navigation) {
            if (graph.entrancesOf(room.id).any { graph.edgesFrom(it).isNotEmpty() }) {
                errors += "Помещение ${room.id} без подтверждённого входа имеет доступные рёбра"
            }
            continue
        }
        if (room.id !in reachable) {
            errors += "Кабинет ${room.id} (${room.displayName ?: ""}) не достижим ни от одного главного входа"
        }
    }
}

/** Опечатка в категории точки или номер кабинета кафедры мимо схем — иначе пропадут молча. */
private fun checkPoisAndDepartments(navData: NavData, warnings: MutableList<String>) {
    navData.graph.allNodes()
        .filter { it.kind == NodeKind.POI && PoiCategory.byId(it.category) == null }
        .forEach { warnings += "Точка ${it.id}: неизвестная категория «${it.category}»" }
    val resolver = AliasResolver(navData.graph)
    for (d in navData.departments) {
        for (room in d.rooms) {
            if (resolver.resolve(room) !is AliasResolver.Outcome.Found) warnings += "${d.title}: кабинета $room нет на схемах"
        }
    }
}

private fun checkSvgIdsMatch(graph: NavGraph, svgDir: File, errors: MutableList<String>) {
    // Узлы группируются по плану этажа «<building>/<floor>.svg». Точки двора (yard-N)
    // — чисто графовые: `_campus.svg` это контур по OSM, их там никто не рисует.
    // Лестницы и лифты рисуются поэтажными экземплярами (`stairs-glk-a:1`) на плане
    // своего этажа, так что проверяются тем же правилом, что и кабинеты.
    val idRe = Regex("""id="([^"]+)"""")
    val byPlan = graph.allNodes()
        .filter { it.kind != NodeKind.YARD_JUNCTION }
        .groupBy { node -> "${node.building}/${node.floor}.svg" }
    for ((plan, nodes) in byPlan) {
        val svgFile = File(svgDir, plan)
        if (!svgFile.isFile) {
            errors += "Нет SVG-плана $svgFile"
            continue
        }
        val svgIds = idRe.findAll(svgFile.readText()).map { it.groupValues[1] }.toSet()
        for (node in nodes) {
            if (node.id !in svgIds) {
                errors += "В $svgFile нет элемента с id=\"${node.id}\""
            }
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
            if (!edge.passableFrom(current)) continue
            val next = edge.other(current)
            // Как в Pathfinder: через закрытое маршрут не идёт.
            val node = graph.node(next) ?: continue
            if (node.closed || !node.navigation) continue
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
