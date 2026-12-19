package su.spyme.madieasy.server.navigation

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import su.spyme.madieasy.server.navigation.model.Department
import su.spyme.madieasy.server.navigation.model.RoomType
import java.io.File

/**
 * Веса рёбер в **секундах** прохождения. Скорости подобраны так,
 * чтобы суммарная стоимость пути напрямую переводилась в ETA
 * пользователю. Внутри здания пешеход идёт 1.3 м/с, по улице —
 * 1.2 м/с. Лестница занимает 15 сек на этаж; лифт — 30 сек ожидания
 * плюс 5 сек на этаж. На такой шкале 1-3 этажа выгоднее по лестнице,
 * 4+ — на лифте.
 *
 * `FLOOR_HEIGHT_METERS` используется только для `lengthMeters`
 * (суммарная длина маршрута в ответе), на выбор пути не влияет.
 */
internal object Weights {
    const val WALK_SPEED_INDOOR = 1.3 // м/с
    const val WALK_SPEED_OUTDOOR = 1.2

    const val CORRIDOR = 1.0 / WALK_SPEED_INDOOR
    const val SKYBRIDGE = CORRIDOR
    const val OUTDOOR = 1.0 / WALK_SPEED_OUTDOOR

    const val STAIRS_PER_FLOOR = 15.0
    const val ELEVATOR_PER_FLOOR = 5.0
    const val ELEVATOR_WAIT = 30.0

    const val FLOOR_HEIGHT_METERS = 3.5
}

/**
 * Загружает данные навигации из директории или из classpath. Возвращает
 * пару (готовый NavGraph, плоский список алиасов из `aliases.json`) —
 * вторая часть нужна `AliasResolver`-у, которому свой граф не нужен,
 * только словарь.
 *
 * Загружает один раз при старте, дальше структура иммутабельна.
 */
class DataLoader private constructor(private val read: (String) -> String?) {

    /**
     * Источник данных. Передаётся в [load] как набор уже прочитанных
     * строк — это позволяет одинаково тестировать на classpath
     * resources и на реальной директории, не таская I/O в Pathfinder.
     */
    fun interface Source {
        /** Содержимое файла по относительному пути (`"graphs/glk.json"`) или `null`, если файла нет. */
        fun read(relativePath: String): String?
    }

    /** Id нерабочих лестниц и лифтов (без номера этажа): рёбра к ним выбрасываются намеренно. */
    private val removedVertical = HashSet<String>()

    companion object {
        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        fun fromDirectory(dir: File): NavData {
            require(dir.isDirectory) { "navigation data: $dir не директория" }
            return DataLoader { rel ->
                val f = File(dir, rel)
                if (f.isFile) f.readText(Charsets.UTF_8) else null
            }.load()
        }

        fun fromSource(source: Source): NavData = DataLoader(source::read).load()

        fun fromClasspath(basePath: String, loader: ClassLoader = DataLoader::class.java.classLoader): NavData {
            val prefix = basePath.trimEnd('/')
            return DataLoader { rel ->
                loader.getResourceAsStream("$prefix/$rel")?.use { it.readBytes().toString(Charsets.UTF_8) }
            }.load()
        }
    }

    private fun load(): NavData {
        val buildingsFile = read("buildings.json")
            ?: error("navigation data: buildings.json не найден")
        val buildings = json.decodeFromString<BuildingsFile>(buildingsFile).buildings

        val aliasesFile = read("aliases.json")
        val aliases = if (aliasesFile != null) {
            json.decodeFromString<AliasesFile>(aliasesFile).rooms
        } else {
            emptyList()
        }

        val campusFile = read("campus.json")
            ?: error("navigation data: campus.json не найден")
        val campus = json.decodeFromString<CampusFile>(campusFile)

        val rawNodes = mutableMapOf<NodeId, Node>()
        val rawEdges = mutableListOf<Edge>()

        for (b in buildings) {
            val raw = read("graphs/${b.id}.json")
                ?: error("navigation data: graphs/${b.id}.json не найден для корпуса '${b.id}'")
            val graph = json.decodeFromString<GraphFile>(raw)
            collectBuildingGraph(graph, b.pxPerMeter, rawNodes, rawEdges)
        }

        collectCampusGraph(campus, rawNodes, rawEdges)
        verifyEntranceConsistency(campus, rawNodes)
        verifyBridgeConsistency(campus, rawNodes)

        // Названия кабинетов и входов нужны и в каталоге, и в ответе маршрута.
        val withRoomNames = applyRoomNames(rawNodes, aliases, buildings.flatMap { it.entrances })

        val dangling = mutableListOf<String>()
        val edgesByNode = buildAdjacency(withRoomNames.keys, rawEdges, dangling)

        val searchIndex = buildSearchIndex(withRoomNames, aliases)

        val graph = NavGraph(
            buildings = buildings,
            nodesById = withRoomNames,
            edgesByNode = edgesByNode,
            roomsBySearchKey = searchIndex,
        )
        // Кафедры по кабинетам — с madi.ru, файла может и не быть.
        val departments = read("rooms-info.json")
            ?.let { json.decodeFromString<RoomsInfoFile>(it).departments }
            .orEmpty()
        val roomTypes = read("room-types.json")
            ?.let { json.decodeFromString<RoomTypesFile>(it).rooms }
            .orEmpty()
        return NavData(graph, aliases, dangling, departments, roomTypes)
    }

    private fun collectBuildingGraph(
        file: GraphFile,
        pxPerMeter: Double,
        outNodes: MutableMap<NodeId, Node>,
        outEdges: MutableList<Edge>,
    ) {
        val buildingId = file.buildingId

        val poEtazhno = mutableMapOf<NodeId, NodeDto>() // splittable: stairs/elevator
        val flat = mutableMapOf<NodeId, NodeDto>()      // обычные узлы

        for (n in file.nodes) {
            when (n.kind) {
                NodeKind.STAIRS, NodeKind.ELEVATOR -> {
                    // Нерабочий вертикальный узел (`working: false`) целиком
                    // вычеркиваем из графа — и поэтажные инстансы, и привязки
                    // к нему в edges. Так помечаются служебные/пожарные лестницы
                    // и сломанные лифты: маршруты по ним не строятся.
                    if (!n.working) {
                        removedVertical += n.id
                        continue
                    }
                    poEtazhno[n.id] = n
                }
                else -> flat[n.id] = n
            }
        }

        for ((id, n) in flat) {
            outNodes[id] = Node(
                id = id,
                kind = n.kind,
                building = buildingId,
                floor = n.floor ?: error("navigation data: у $id нет поля 'floor'"),
                x = n.x,
                y = n.y,
                isMain = n.isMain,
                entryOf = n.entryOf,
                roomType = n.roomType,
                restroomType = n.restroomType,
                closed = n.closed,
                navigation = n.navigation,
                // Туалет-помещение сам «ближайший туалет»: отдельная точка poi-wc-* ему не нужна.
                category = n.category ?: if (n.roomType == "restroom") restroomCategory[n.restroomType] else null,
            )
        }

        // Расщепляем stairs/elevator на поэтажные инстансы вида `<id>:<floor>`.
        for ((id, n) in poEtazhno) {
            val floors = n.floors
                ?: error("navigation data: у узла $id ($buildingId) типа ${n.kind} нет поля 'floors'")
            require(n.positions?.keys?.all { it in floors } != false) {
                "navigation data: координаты $id заданы для этажа, которого нет в floors"
            }
            require(n.positions?.values?.all { it.x.isFinite() && it.y.isFinite() } != false) {
                "navigation data: координаты $id должны быть конечными числами"
            }
            val kind = n.kind
            for (f in floors) {
                val instanceId = "$id:$f"
                val position = n.positions?.get(f)
                outNodes[instanceId] = Node(
                    id = instanceId,
                    kind = kind,
                    building = buildingId,
                    floor = f,
                    x = position?.x ?: n.x,
                    y = position?.y ?: n.y,
                )
            }
            // Между этажами добавляем автогенерённые рёбра. У лестницы —
            // только соседние этажи; у лифта — все пары (чтобы базовая
            // плата за ожидание не множилась при подъёме на N этажей).
            val sorted = floors.sorted()
            if (kind == NodeKind.STAIRS) {
                for (i in 0 until sorted.lastIndex) {
                    val f1 = sorted[i]
                    val f2 = sorted[i + 1]
                    val len = Weights.FLOOR_HEIGHT_METERS * (f2 - f1)
                    val weight = Weights.STAIRS_PER_FLOOR * (f2 - f1)
                    outEdges += Edge("$id:$f1", "$id:$f2", EdgeKind.STAIRS, len, weight)
                }
            } else {
                // `upTo` — лифт возит только вверх и только на этот этаж
                // (ГК: очередь такая, что ездят им лишь на 5-й). `waitSec`
                // — своё ожидание у шахты вместо общего.
                val wait = n.waitSec ?: Weights.ELEVATOR_WAIT
                for (i in sorted.indices) {
                    for (j in i + 1 until sorted.size) {
                        val f1 = sorted[i]
                        val f2 = sorted[j]
                        if (n.upTo != null && f2 != n.upTo) continue
                        val len = Weights.FLOOR_HEIGHT_METERS * (f2 - f1)
                        val weight = wait + Weights.ELEVATOR_PER_FLOOR * (f2 - f1)
                        outEdges += Edge("$id:$f1", "$id:$f2", EdgeKind.ELEVATOR, len, weight, oneWay = n.upTo != null)
                    }
                }
            }
        }

        // Рёбра из JSON. Ребро к нерабочему лифту выкинет buildAdjacency,
        // к несуществующему узлу — доложит как висячее.
        for (e in file.edges) {
            val kind = e.kind
            val weight = baseWeight(kind, e.lengthM)
            outEdges += Edge(e.a, e.b, kind, e.lengthM, weight, oneWay = e.oneWay)
        }
    }

    private fun collectCampusGraph(
        file: CampusFile,
        outNodes: MutableMap<NodeId, Node>,
        outEdges: MutableList<Edge>,
    ) {
        for (n in file.nodes) {
            when (n.kind) {
                NodeKind.ENTRANCE -> {
                    // У входа координаты на плане этажа корпуса и на схеме
                    // двора — разные. Если узел уже зарегистрирован из
                    // graphs/<corpus>.json, дополняем его кампусными
                    // координатами; иначе создаём с кампусными как
                    // основными (граф корпуса без этого entrance).
                    val existing = outNodes[n.id]
                    if (existing == null) {
                        outNodes[n.id] = Node(
                            id = n.id,
                            kind = NodeKind.ENTRANCE,
                            building = n.building,
                            floor = n.floor,
                            x = n.x,
                            y = n.y,
                        )
                    } else {
                        outNodes[n.id] = existing.copy(campusX = n.x, campusY = n.y)
                    }
                }
                NodeKind.BRIDGE -> {
                    // bridge-узел уже должен быть объявлен в графе своего
                    // корпуса. Здесь только дополняем кампусные координаты
                    // и сверяем, что building/floor совпадают.
                    val existing = outNodes[n.id]
                        ?: error(
                            "navigation data: bridge '${n.id}' встречается в campus.json, " +
                                "но не объявлен в graphs/${n.building}.json"
                        )
                    require(existing.building == n.building) {
                        "navigation data: bridge '${n.id}' в campus.json привязан к " +
                            "корпусу '${n.building}', а в графе — к '${existing.building}'"
                    }
                    require(existing.floor == n.floor) {
                        "navigation data: bridge '${n.id}' в campus.json на этаже ${n.floor}, " +
                            "а в графе — на ${existing.floor}"
                    }
                    outNodes[n.id] = existing.copy(campusX = n.x, campusY = n.y)
                }
                NodeKind.JUNCTION -> {
                    // Точки во дворе (yard-junction-*). Складываем под
                    // тем же id; building=null означает «не привязан к
                    // корпусу».
                    outNodes[n.id] = Node(
                        id = n.id,
                        kind = NodeKind.YARD_JUNCTION,
                        building = null,
                        floor = null,
                        x = n.x,
                        y = n.y,
                    )
                }
                else -> error("navigation data: в campus.json недопустимый kind=${n.kind} (узел ${n.id})")
            }
        }
        for (e in file.edges) {
            val kind = e.kind
            val weight = baseWeight(kind, e.lengthM)
            outEdges += Edge(e.a, e.b, kind, e.lengthM, weight, oneWay = e.oneWay)
        }
    }

    private fun verifyEntranceConsistency(campus: CampusFile, nodes: Map<NodeId, Node>) {
        // Все entrance-узлы из campus должны существовать в графе одного
        // из корпусов. Обратное направление не проверяем — у корпуса
        // может быть служебный entrance, который не выведен в campus.
        val campusEntrances = campus.nodes.filter { it.kind == NodeKind.ENTRANCE }
        for (e in campusEntrances) {
            val node = nodes[e.id] ?: continue
            require(node.kind == NodeKind.ENTRANCE) {
                "navigation data: $e.id в campus помечен как entrance, в графе — ${node.kind}"
            }
        }
    }

    private fun verifyBridgeConsistency(campus: CampusFile, nodes: Map<NodeId, Node>) {
        val campusBridges = campus.nodes.filter { it.kind == NodeKind.BRIDGE }
        for (b in campusBridges) {
            val node = nodes[b.id]
                ?: error("navigation data: bridge ${b.id} в campus нет в графе корпуса")
            require(node.kind == NodeKind.BRIDGE) {
                "navigation data: ${b.id} в campus — bridge, в графе — ${node.kind}"
            }
        }
    }

    private fun applyRoomNames(
        nodes: Map<NodeId, Node>,
        aliases: List<AliasEntry>,
        entrances: List<EntranceMeta>,
    ): Map<NodeId, Node> {
        val byId = aliases.associateBy { it.id }
        val entrancesById = entrances.associateBy { it.id }
        return nodes.mapValues { (_, node) ->
            val entry = byId[node.id]
            // Имя из aliases.json ставим любому узлу: вход — не кабинет,
            // но в поле маршрута он должен называться «Главный вход»,
            // а не своим id.
            if (entry != null) {
                return@mapValues node.copy(canonicalName = entry.canonicalName, displayName = entry.displayName)
            }
            val entrance = entrancesById[node.id]
            if (entrance != null) {
                return@mapValues node.copy(canonicalName = entrance.displayName, displayName = entrance.displayName)
            }
            if (node.kind == NodeKind.POI) {
                val title = PoiCategory.byId(node.category)?.title ?: return@mapValues node
                return@mapValues node.copy(canonicalName = title, displayName = title)
            }
            if (node.kind != NodeKind.ROOM) return@mapValues node
            // Нет в aliases — выводим имя из id по каноничной схеме МАДИ:
            //   room-302-glk → "302",   room-302a-glk → "302а"
            //   room-302-nk  → "302н",  room-501a-nk → "501ан"
            //   room-403-lab → "403л"
            val base = node.id.removePrefix("room-").substringBeforeLast('-')
            // Подкабинеты в id хранятся латиницей — на выводе возвращаем
            // кириллицу, как привычно студенту.
            val letter = ROOM_LETTERS.entries.find { it.value == base.takeLast(1) }
                ?.takeIf { base.length > 1 && base[base.length - 2].isDigit() }
            val suffix = when (node.building) {
                "nk" -> "н"
                "lab" -> "л"
                else -> ""
            }
            val short = (letter?.let { base.dropLast(1) + it.key } ?: base) + suffix
            node.copy(canonicalName = short, displayName = short)
        }
    }

    private fun buildAdjacency(
        validNodes: Set<NodeId>,
        edges: List<Edge>,
        dangling: MutableList<String>,
    ): Map<NodeId, List<Edge>> {
        val result = HashMap<NodeId, MutableList<Edge>>()
        for (e in edges) {
            if (e.a !in validNodes || e.b !in validNodes) {
                val toRemovedVertical = e.a.substringBefore(':') in removedVertical ||
                    e.b.substringBefore(':') in removedVertical
                if (!toRemovedVertical) dangling += "${e.a} ↔ ${e.b}"
                continue
            }
            result.getOrPut(e.a) { mutableListOf() } += e
            result.getOrPut(e.b) { mutableListOf() } += e
        }
        return result
    }

    private fun buildSearchIndex(
        nodes: Map<NodeId, Node>,
        aliases: List<AliasEntry>,
    ): Map<String, Node> {
        val out = HashMap<String, Node>()
        for (n in nodes.values) {
            if (n.kind != NodeKind.ROOM) continue
            n.canonicalName?.let { name ->
                out[normalize(name)] = n
                // Старые названия подкабинетов НК сохраняются для поиска и ссылок.
                if (n.building == "nk" && name.takeLast(1) in ROOM_LETTERS &&
                    name.dropLast(1).all(Char::isDigit)) {
                    out[normalize(name + "н")] = n
                    out[normalize(name.dropLast(1) + "н/" + name.last())] = n
                }
            }
        }
        // aliases добавляются после кабинетов: если есть конфликт, имя
        // из aliases.json побеждает (это нужно для именных и переопределений).
        for (a in aliases) {
            val n = nodes[a.id] ?: continue
            out[normalize(a.canonicalName)] = n
            for (alt in a.aliases) out[normalize(alt)] = n
        }
        return out
    }

    private fun baseWeight(kind: EdgeKind, lengthM: Double): Double = when (kind) {
        EdgeKind.CORRIDOR -> Weights.CORRIDOR * lengthM
        EdgeKind.SKYBRIDGE -> Weights.SKYBRIDGE * lengthM
        EdgeKind.OUTDOOR -> Weights.OUTDOOR * lengthM
        // Лестница и лифт по rebrам из JSON встречаются редко (мы
        // обычно сами генерируем переходы между этажами). Если автор
        // данных вручную проставил такое ребро — считаем по той же
        // шкале, что и автогенерённые.
        EdgeKind.STAIRS -> Weights.STAIRS_PER_FLOOR
        EdgeKind.ELEVATOR -> Weights.ELEVATOR_WAIT + Weights.ELEVATOR_PER_FLOOR
    }

}

/**
 * Готовый граф плюс плоский список алиасов для [AliasResolver].
 * [danglingEdges] — рёбра («a ↔ b»), чей конец не существует в графе; в граф они не попали.
 * Рёбра к нерабочим лестницам и лифтам сюда не входят: их выбрасывают намеренно.
 */
data class NavData(
    val graph: NavGraph,
    val aliases: List<AliasEntry>,
    val danglingEdges: List<String> = emptyList(),
    val departments: List<Department> = emptyList(),
    val roomTypes: Map<NodeId, RoomType> = emptyMap(),
)

/**
 * DTO алиаса. Публичная, потому что разделяется с AliasResolver-ом
 * и его тестами.
 */
@Serializable
data class AliasEntry(
    val id: String,
    val canonicalName: String,
    val displayName: String,
    val building: String,
    val floor: Int,
    val aliases: List<String> = emptyList(),
)

// ---- DTO для парсинга JSON ----

@Serializable
private data class BuildingsFile(val version: Int = 1, val buildings: List<BuildingMeta>)

@Serializable
private data class AliasesFile(val version: Int = 1, val rooms: List<AliasEntry>)

@Serializable
private data class RoomsInfoFile(val version: Int = 1, val departments: List<Department> = emptyList())

@Serializable
private data class RoomTypesFile(val version: Int = 1, val rooms: Map<NodeId, RoomType> = emptyMap())

@Serializable
private data class GraphFile(
    val version: Int = 1,
    val buildingId: String,
    val nodes: List<NodeDto>,
    val edges: List<EdgeDto>,
)

@Serializable
private data class NodeDto(
    val id: String,
    val kind: NodeKind,
    val floor: Int? = null,
    val floors: List<Int>? = null,
    val x: Double = 0.0,
    val y: Double = 0.0,
    val working: Boolean = true,
    val isMain: Boolean = false,
    val entryOf: String? = null,
    val upTo: Int? = null,
    val waitSec: Double? = null,
    val positions: Map<Int, NodePositionDto>? = null,
    val roomType: String? = null,
    val restroomType: String? = null,
    val closed: Boolean = false,
    val navigation: Boolean = true,
    val category: String? = null,
)

@Serializable
private data class NodePositionDto(val x: Double, val y: Double)

@Serializable
private data class EdgeDto(
    val a: String,
    val b: String,
    val kind: EdgeKind,
    val lengthM: Double = 1.0,
    /** Проход только из a в b: турникет на вход, дверь «только выход». */
    val oneWay: Boolean = false,
)

@Serializable
private data class CampusFile(
    val version: Int = 1,
    val nodes: List<CampusNodeDto>,
    val edges: List<EdgeDto>,
    val background: String? = null,
)

@Serializable
private data class CampusNodeDto(
    val id: String,
    val kind: NodeKind,
    val x: Double = 0.0,
    val y: Double = 0.0,
    val building: String? = null,
    val floor: Int? = null,
)

internal fun normalize(s: String): String =
    s.lowercase()
        .replace('ё', 'е')
        // Заочное расписание пишет «510 н»: без склейки хвост «н» срезался и находился «510» ГК.
        .replace(corpusAfterSpace, "$1$2")
        .replace(Regex("\\s+"), " ")
        .trim()

private val corpusAfterSpace = Regex("(\\d)\\s+([нл])(?![а-я])")

/** Буква подкабинета: как её пишет МАДИ → как она хранится в id узла. */
internal val ROOM_LETTERS = mapOf("а" to "a", "б" to "b", "в" to "v", "г" to "g", "к" to "k")

/** restroomType туалета-помещения → категория «ближайшего» ([PoiCategory]). */
private val restroomCategory = mapOf("male" to PoiCategory.WC_M.id, "female" to PoiCategory.WC_F.id)
