package su.spyme.madieasy.server.navigation

import net.logstash.logback.marker.Markers
import org.slf4j.LoggerFactory
import su.spyme.madieasy.data.model.normalizeTeacherKey
import su.spyme.madieasy.server.api.typedText
import su.spyme.madieasy.server.navigation.model.BuildingInfo
import su.spyme.madieasy.server.navigation.model.Department
import su.spyme.madieasy.server.navigation.model.FloorGraph
import su.spyme.madieasy.server.navigation.model.GraphEdge
import su.spyme.madieasy.server.navigation.model.GraphNode
import su.spyme.madieasy.server.navigation.model.NavRoom
import su.spyme.madieasy.server.navigation.model.Occupant
import su.spyme.madieasy.server.navigation.model.RoomType
import su.spyme.madieasy.server.navigation.model.PoiPoint
import su.spyme.madieasy.server.navigation.model.RoomInfo
import su.spyme.madieasy.server.navigation.model.RouteResponse
import su.spyme.madieasy.server.navigation.model.Step
import java.io.File
import kotlin.math.roundToInt

// Имя логгера специально совпадает с тем, что использует EventsRoute,
// чтобы дашборды Grafana ловили и клиентские, и серверные события
// одним и тем же селектором `{logger="AppEvents"}`.
private val telemetryLog = LoggerFactory.getLogger("AppEvents")

/** Слой двора: так он называется в polylineByFloor и в /graph?building=. */
const val CAMPUS_LAYER = "campus"

/** Единиц карты двора в метре: по привязке _campus.svg к контурам корпусов в OSM. */
private const val CAMPUS_PX_PER_METER = 1.874

/**
 * Точка входа для HTTP-роутов. Объединяет загруженный граф, резолвер
 * имён и поиск пути в одну операцию: «по строкам from/to отдай
 * `RouteResponse` или внятную ошибку».
 */
class NavigationService(
    val graph: NavGraph,
    private val departments: List<Department> = emptyList(),
    /** Тип и подразделение по id кабинета из `room-types.json`. */
    private val roomTypes: Map<NodeId, RoomType> = emptyMap(),
) {

    private val resolver = AliasResolver(graph)
    private val pathfinder = Pathfinder(graph)

    /** Сотрудники с личным кабинетом по id кабинета – для подсказки над кабинетом на плане. */
    private val occupantsByRoom: Map<NodeId, List<Occupant>> = departments
        .flatMap { d -> d.people.filter { it.room.isNotBlank() }.map { it to d } }
        .mapNotNull { (p, d) ->
            val node = (resolver.resolve(p.room) as? AliasResolver.Outcome.Found)?.node
            node?.let { it.id to Occupant(p.name.trim(), shortRole(p.role), d.title) }
        }
        .groupBy({ it.first }, { it.second })
        // Один человек на сайте бывает в двух кафедрах – в кабинете он один.
        .mapValues { (_, list) -> list.distinctBy { it.name.lowercase().replace('ё', 'е') } }

    /** Кафедры по id кабинета. Номер с madi.ru, которого нет на схемах, — в лог при старте. */
    private val departmentsByRoom: Map<NodeId, List<Department>> = run {
        val unresolved = mutableListOf<String>()
        val pairs = departments.flatMap { d ->
            d.rooms.mapNotNull { room ->
                val node = (resolver.resolve(room) as? AliasResolver.Outcome.Found)?.node
                if (node == null) unresolved += "$room (${d.title})"
                node?.let { it.id to d }
            }
        }
        if (unresolved.isNotEmpty()) {
            LoggerFactory.getLogger(NavigationService::class.java)
                .warn("Кабинеты кафедр не нашлись на схемах: ${unresolved.joinToString()}")
        }
        pairs.groupBy({ it.first }, { it.second })
    }

    /**
     * По чему кабинет находится в поиске через свои кафедры: название без
     * кавычек и «кафедра» с сокращением по первым буквам («кафедра апп»).
     */
    private val departmentKeys: Map<NodeId, List<String>> = departmentsByRoom.mapValues { (_, list) ->
        list.flatMap { d ->
            val name = d.title.substringAfter('«').substringBefore('»')
            val short = name.split(Regex("[\\s,-]+")).filter { it.length > 1 }.joinToString("") { it.take(1) }
            listOf(normalize(d.title.replace("«", "").replace("»", "")), normalize("кафедра $short"))
        }
    }

    /**
     * Полные ФИО сотрудников кафедр по ключу «фамилия|инициалы» — клиенты
     * подставляют их вместо коротких имён из расписания. Ключ, под которым
     * разные люди («Неретин А.А.» — двое), не отдаём: подставили бы чужое
     * имя. Одного человека в двух написаниях («Пётр» и «Петр») считаем одним.
     */
    val teacherFullNames: Map<String, String> = departments
        .flatMap { it.people }
        .map { it.name.trim() }
        // «Горохова Н.А.» на madi.ru — тоже короткое, полного имени в нём нет.
        .filter { '.' !in it && it.split(' ').size >= 3 }
        .groupBy(::normalizeTeacherKey)
        .filterValues { names -> names.distinctBy { it.lowercase().replace('ё', 'е') }.size == 1 }
        .mapValues { (_, names) -> names.first() }

    companion object {
        fun fromDirectory(dir: File): NavigationService =
            DataLoader.fromDirectory(dir).let { NavigationService(it.graph, it.departments, it.roomTypes) }
        fun fromClasspath(basePath: String): NavigationService =
            DataLoader.fromClasspath(basePath).let { NavigationService(it.graph, it.departments, it.roomTypes) }
        fun fromData(data: NavData): NavigationService = NavigationService(data.graph, data.departments, data.roomTypes)
    }

    /** Карточка кабинета (или полезной точки) по id или имени; null — такого нет. */
    fun roomInfo(id: String): RoomInfo? {
        val node = (resolver.resolve(id) as? AliasResolver.Outcome.Found)?.node ?: return null
        val names = listOfNotNull(node.canonicalName) + graph.searchKeys().filterValues { it.id == node.id }.keys
        return RoomInfo(node.toNavRoom(), names.distinct(), departmentsByRoom[node.id].orEmpty())
    }

    /** Все полезные точки — для значков на планах. */
    fun pois(): List<PoiPoint> = graph.pois.map {
        PoiPoint(it.id, it.category!!, it.displayName ?: it.id, it.building.orEmpty(), it.floor ?: 0, it.x, it.y)
    }

    /** Каталог корпусов для UI выбора этажа / входа. */
    fun buildings(): List<BuildingInfo> = graph.buildings.map { b ->
        BuildingInfo(id = b.id, name = b.name, shortName = b.shortName, floors = b.floors, entrances = b.entrances)
    }

    /**
     * Сеть коридоров одного этажа — для режима разбора маршрута.
     * Отдаёт всё, что на этаже есть: и то, по чему маршрут прошёл, и
     * то, мимо чего он прошёл, — иначе не видно, был ли у него выбор.
     */
    fun floorGraph(building: String, floor: Int): FloorGraph? {
        if (building == CAMPUS_LAYER) return campusGraph()
        val meta = graph.buildings.find { it.id == building } ?: return null
        val nodes = graph.allNodes().filter { it.building == building && it.floor == floor }
        val ids = nodes.mapTo(mutableSetOf()) { it.id }
        val edges = nodes
            .flatMap { graph.edgesFrom(it.id) }
            .filter { it.a in ids && it.b in ids }
            .distinctBy { if (it.a < it.b) it.a + '\u0000' + it.b else it.b + '\u0000' + it.a }
        return FloorGraph(
            building = building,
            floor = floor,
            pxPerMeter = meta.pxPerMeter,
            nodes = nodes.map {
                GraphNode(
                    id = it.id,
                    kind = it.kind.name.lowercase(),
                    x = it.x,
                    y = it.y,
                    displayName = it.displayName,
                    isMain = it.isMain,
                )
            },
            edges = edges.map { GraphEdge(it.a, it.b, it.kind.name.lowercase(), it.lengthMeters) },
        )
    }

    /**
     * Граф двора для инспектора: точки двора и входы корпусов в координатах
     * карты двора (у входов это campusX/Y, свои x/y у них – план этажа).
     */
    private fun campusGraph(): FloorGraph {
        val coords = graph.allNodes().mapNotNull { n ->
            val at = if (layerOf(n) == CAMPUS_LAYER) n.x to n.y else projectOnto(n, CAMPUS_LAYER)
            at?.let { n to it }
        }.distinctBy { it.first.id }
        val ids = coords.mapTo(mutableSetOf()) { it.first.id }
        val edges = ids.flatMap { graph.edgesFrom(it) }
            .filter { it.a in ids && it.b in ids }
            .distinctBy { setOf(it.a, it.b) }
        return FloorGraph(
            building = CAMPUS_LAYER,
            floor = 0,
            pxPerMeter = CAMPUS_PX_PER_METER,
            nodes = coords.map { (n, at) -> GraphNode(n.id, n.kind.name.lowercase(), at.first, at.second, n.displayName, n.isMain) },
            edges = edges.map { GraphEdge(it.a, it.b, it.kind.name.lowercase(), it.lengthMeters) },
        )
    }

    /**
     * Поиск по подстроке для автоподсказки. Ранжирование: точное
     * совпадение → префиксное → подстрока. На большом графе можно
     * заменить на trie, но при ~10k кабинетов хватает линейного
     * прохода.
     */
    fun search(
        q: String,
        limit: Int = 10,
        from: String? = null,
        schedule: List<SchedulePerson> = emptyList(),
    ): List<NavRoom> {
        val needle = normalize(q)
        if (needle.isEmpty()) return emptyList()
        // Точный id (main-entrance-glk из ссылки) — по нему webapp узнаёт
        // имя точки, когда маршрут не построился.
        graph.node(q.trim())?.let { return listOf(it.toNavRoom(matched = needle)) }
        if (q.trim().startsWith(NEAREST_PREFIX)) {
            return listOfNotNull(PoiCategory.byId(q.trim().removePrefix(NEAREST_PREFIX))?.toNavRoom())
        }

        // Кабинеты плюс всё, что названо в aliases.json (входы, актовый
        // зал): у них ищем и по синонимам — «вход» находит главный вход,
        // а у кабинетов кафедр — по названию кафедры.
        val synonyms = graph.searchKeys().entries.groupBy({ it.value.id }, { it.key })
        val candidates = (graph.rooms() + graph.pois + graph.searchKeys().values).distinctBy { it.id }
        val exact = mutableListOf<NavRoom>()
        val prefix = mutableListOf<NavRoom>()
        val contains = mutableListOf<NavRoom>()

        for (room in candidates) {
            val haystacks = listOfNotNull(
                room.canonicalName?.let(::normalize),
                room.displayName?.let(::normalize),
            ) + synonyms[room.id].orEmpty() +
                // Названия кафедр – только с начала слова: иначе «тир» находит «проектирование».
                departmentKeys[room.id].orEmpty().filter { it.startsWith(needle) || it.contains(" $needle") || it.contains("-$needle") }
            val match = haystacks.firstOrNull { it.contains(needle) } ?: continue
            val nav = room.toNavRoom(matched = needle)
            when {
                haystacks.any { it == needle } -> exact += nav
                haystacks.any { it.startsWith(needle) } -> prefix += nav
                else -> contains += nav
            }
        }

        // «туалет», «еда» — сверху ближайшая точка категории (маршрут выберет её сам),
        // под ней — все точки поштучно. Только категории, до точек которых от
        // «откуда» маршрут найдёт ближайшую (туалеты — в своём корпусе).
        val fromBuilding = from?.let { (resolver.resolve(it) as? AliasResolver.Outcome.Found)?.node?.building }
        val nearest = PoiCategory.entries
            .filter { c -> c.matches(needle) && graph.pois.any { it.category == c.id && c.serves(it, fromBuilding) } }
            .map { it.toNavRoom() }
        // Люди – перед совпадениями по подстроке: иначе десяток «содержит» вытесняет их за limit.
        return (nearest + exact + prefix + searchPeople(needle, schedule) + contains).take(limit)
    }

    private fun nodeFor(room: String) = (resolver.resolve(room) as? AliasResolver.Outcome.Found)?.node

    /**
     * Люди по фамилии или ФИО (префикс): до двух кабинетов на человека – где у него
     * сейчас пара (`now`) и где его найти (`office`: личный, иначе кафедры).
     * Пара «сейчас» привязывается по ключу фамилии и инициалов; ключ, под которым
     * разные люди, пропускаем – как в [teacherFullNames].
     */
    private fun searchPeople(needle: String, schedule: List<SchedulePerson>): List<NavRoom> {
        if (needle.count { it.isLetter() } < 3) return emptyList()
        // Однофамильцы с одинаковыми инициалами в расписании неразличимы – чья пара, неизвестно.
        val scheduleKeys = schedule.groupingBy { normalizeTeacherKey(it.name) }.eachCount()
        val nowByKey = schedule.filter { it.nowRoom != null && scheduleKeys[normalizeTeacherKey(it.name)] == 1 }
            .groupBy({ normalizeTeacherKey(it.name) }, { it.nowRoom!! })
            .mapValues { it.value.first() }
        val staff = departments.flatMap { d -> d.people.map { it to d } }
        val byName = staff.groupBy { normalize(it.first.name) }
        val ambiguous = byName.keys.groupBy { normalizeTeacherKey(it) }.filterValues { it.size > 1 }.keys
        val out = mutableListOf<NavRoom>()

        for ((norm, entries) in byName) {
            // «Фомин» – префикс ФИО; «Фомин А.С.» – как пишет расписание, по ключу фамилии и инициалов.
            if (!norm.startsWith(needle) && normalizeTeacherKey(norm) != normalizeTeacherKey(needle)) continue
            val person = entries.first().first
            val key = normalizeTeacherKey(person.name)
            val now = nowByKey[key]?.takeIf { key !in ambiguous }?.let(::nodeFor)
            // Личный кабинет, иначе кабинеты кафедр: пометка – кафедра (по ней студент узнаёт человека), без неё – должность.
            val places = entries.map { (p, d) -> p.room to d.title.ifBlank { p.role } } +
                entries.flatMap { (p, d) -> d.rooms.map { it to d.title.ifBlank { p.role } } }
            val office = places.firstNotNullOfOrNull { (r, note) ->
                r.takeIf { it.isNotBlank() }?.let(::nodeFor)?.let { it to note }
            }
            now?.let { out += it.toNavRoom(needle).copy(person = person.name, personReason = "now") }
            if (office != null && office.first.id != now?.id) {
                out += office.first.toNavRoom(needle)
                    .copy(person = person.name, personNote = office.second, personReason = "office")
            }
        }

        // Остальные преподаватели расписания – только «сейчас пара».
        val known = byName.keys.mapTo(mutableSetOf()) { normalizeTeacherKey(it) }
        for (p in schedule) {
            val key = normalizeTeacherKey(p.name)
            if (normalize(p.name).startsWith(needle) && key !in known && scheduleKeys[key] == 1) {
                p.nowRoom?.let(::nodeFor)?.let { out += it.toNavRoom(needle).copy(person = p.name, personReason = "now") }
            }
        }
        return out
    }

    /**
     * Какие из строк кабинетов (как в `Lesson.room`) есть на схемах. По этому
     * клиенты решают, рисовать ли стрелку «как пройти»: без проверки стрелка
     * стояла и у кабинетов, до которых маршрут не строится.
     */
    fun knownRooms(rooms: Collection<String>): List<String> =
        rooms.filter { resolver.resolve(it) is AliasResolver.Outcome.Found }

    /**
     * Главный метод. Резолвит обе точки, ищет путь, превращает узлы
     * в шаги и polyline. Возвращает [RouteOutcome] вместо исключений
     * — у эндпоинта своя проекция в HTTP-коды.
     *
     * @param log писать ли неразобранный ввод в статистику: у отказавшихся от неё – нет.
     */
    fun route(from: String, to: String, accessible: Boolean = false, log: Boolean = false): RouteOutcome {
        fun resolveOrFail(slot: String, input: String): Node? = when (val out = resolver.resolve(input)) {
            is AliasResolver.Outcome.Found -> out.node
            is AliasResolver.Outcome.Unresolved -> {
                if (log) logResolveFailure("nav_unresolved", slot, input, expectedId = null)
                null
            }
            is AliasResolver.Outcome.PatternMatchedButMissing -> {
                if (log) logResolveFailure("nav_pattern_match_no_graph", slot, input, expectedId = out.expectedId)
                null
            }
        }

        val fromNode = resolveOrFail("from", from) ?: return RouteOutcome.InvalidRoom("from", from)
        if (fromNode.closed) return RouteOutcome.RoomClosed
        // Доступный маршрут без лестниц: этаж меняется только лифтом.
        val avoid = if (accessible) setOf(EdgeKind.STAIRS) else emptySet()
        val toNode = if (to.startsWith(NEAREST_PREFIX)) {
            val category = PoiCategory.byId(to.removePrefix(NEAREST_PREFIX))
                ?: return RouteOutcome.InvalidRoom("to", to)
            // Закрытый туалет – тоже точка своей категории; до него маршрут не строится.
            val targets = graph.pois
                .filter { it.category == category.id && category.serves(it, fromNode.building) && !it.closed && it.navigation }
                .map { it.id }
            val nearest = pathfinder.findNearest(fromNode.id, targets, avoid) ?: return RouteOutcome.NoPath
            graph.node(nearest) ?: return RouteOutcome.NoPath
        } else {
            resolveOrFail("to", to) ?: return RouteOutcome.InvalidRoom("to", to)
        }
        if (toNode.closed) return RouteOutcome.RoomClosed
        val path = pathfinder.findPath(fromNode.id, toNode.id, avoid)
            ?: return RouteOutcome.NoPath

        // Второй вариант — тем способом, которым самый быстрый маршрут не
        // пошёл: без лифта, если он ехал на лифте, иначе без лестниц.
        // Обход, который вовсе не меняет этаж (через переход и двор), —
        // не выбор «лифт или лестница», его не предлагаем.
        val vertical = verticalOf(path)
        val other = when (vertical) {
            EdgeKind.ELEVATOR -> EdgeKind.STAIRS
            EdgeKind.STAIRS -> EdgeKind.ELEVATOR
            else -> null
        }
        // Доступному маршруту вариант с лестницей не предлагаем.
        val alternative = other
            ?.takeUnless { accessible }
            ?.let { pathfinder.findPath(fromNode.id, toNode.id, avoid = setOfNotNull(vertical)) }
            ?.takeIf { verticalOf(it) == other }

        return RouteOutcome.Success(
            buildResponse(fromNode, toNode, path)
                .copy(alternative = alternative?.let { buildResponse(fromNode, toNode, it) }),
        )
    }

    private fun verticalOf(path: PathResult): EdgeKind? = when {
        path.edges.any { it.kind == EdgeKind.ELEVATOR } -> EdgeKind.ELEVATOR
        path.edges.any { it.kind == EdgeKind.STAIRS } -> EdgeKind.STAIRS
        else -> null
    }

    private fun buildResponse(fromNode: Node, toNode: Node, path: PathResult): RouteResponse {
        val totalMeters = path.edges.sumOf { it.lengthMeters }
        val etaSeconds = path.totalCost
        val etaMinutes = if (path.edges.isEmpty()) 0 else (etaSeconds / 60.0).roundToInt().coerceAtLeast(1)

        val steps = buildSteps(path)
        val polyline = buildPolyline(path)

        return RouteResponse(
            from = fromNode.toNavRoom().copy(floor = graph.node(path.nodes.first())?.floor ?: fromNode.floor ?: 0),
            to = toNode.toNavRoom().copy(floor = graph.node(path.nodes.last())?.floor ?: toNode.floor ?: 0),
            totalMeters = totalMeters.roundToInt(),
            etaMinutes = etaMinutes,
            steps = steps,
            polylineByFloor = polyline.mapValues { (_, parts) -> parts.first() },
            polylineSegmentsByFloor = polyline.filterValues { it.size > 1 },
            etaSeconds = etaSeconds.roundToInt(),
            vertical = verticalOf(path)?.name?.lowercase(),
        )
    }

    private fun buildSteps(path: PathResult): List<Step> {
        if (path.nodes.isEmpty()) return emptyList()
        val result = mutableListOf<Step>()
        val first = graph.node(path.nodes.first()) ?: return emptyList()
        result += Step(
            kind = "start",
            // Путь мог начаться у дополнительной двери — шаг называет сам кабинет.
            node = first.entryOf ?: first.id,
            building = first.building,
            floor = first.floor,
        )

        // Группируем подряд идущие walk-рёбра одного слоя в один шаг,
        // чтобы клиент не получал «5 микро-шагов по коридору».
        var pendingWalkTarget: NodeId? = null
        var pendingWalkLength = 0.0
        var pendingWalkBuilding: String? = null
        var pendingWalkFloor: Int? = null
        var pendingWalkOutdoor: Boolean? = null

        fun flushWalk() {
            if (pendingWalkTarget == null) return
            result += Step(
                kind = "walk",
                to = pendingWalkTarget,
                building = pendingWalkBuilding,
                floor = pendingWalkFloor,
                lengthM = (pendingWalkLength * 10).roundToInt() / 10.0,
                outdoor = pendingWalkOutdoor,
            )
            pendingWalkTarget = null
            pendingWalkLength = 0.0
            pendingWalkBuilding = null
            pendingWalkFloor = null
            pendingWalkOutdoor = null
        }

        for ((i, edge) in path.edges.withIndex()) {
            val toNode = graph.node(path.nodes[i + 1]) ?: continue
            when (edge.kind) {
                EdgeKind.CORRIDOR, EdgeKind.SKYBRIDGE, EdgeKind.OUTDOOR -> {
                    val outdoor = edge.kind == EdgeKind.OUTDOOR
                    // Если меняется этаж/корпус/тип (улица/в помещении) —
                    // фиксируем накопленный walk и начинаем новый.
                    if (pendingWalkTarget != null && (
                            pendingWalkBuilding != toNode.building ||
                                pendingWalkFloor != toNode.floor ||
                                // В шаге indoor хранится как null, поэтому сравниваем с true.
                                (pendingWalkOutdoor == true) != outdoor
                            )
                    ) {
                        flushWalk()
                    }
                    pendingWalkTarget = toNode.id
                    pendingWalkLength += edge.lengthMeters
                    pendingWalkBuilding = toNode.building
                    pendingWalkFloor = toNode.floor
                    pendingWalkOutdoor = if (outdoor) true else null
                }
                EdgeKind.STAIRS, EdgeKind.ELEVATOR -> {
                    flushWalk()
                    val fromNode = graph.node(path.nodes[i]) ?: continue
                    val fFrom = fromNode.floor ?: continue
                    val fTo = toNode.floor ?: continue
                    val direction = if (fTo > fFrom) "up" else "down"
                    val nodeBase = fromNode.id.substringBefore(':')
                    result += Step(
                        kind = if (edge.kind == EdgeKind.STAIRS) "stairs" else "elevator",
                        node = nodeBase,
                        building = fromNode.building,
                        fromFloor = fFrom,
                        toFloor = fTo,
                        direction = direction,
                    )
                }
            }
        }
        flushWalk()

        val last = graph.node(path.nodes.last()) ?: return result
        result += Step(kind = "arrive", node = last.entryOf ?: last.id)
        return result
    }

    private fun buildPolyline(path: PathResult): Map<String, List<List<List<Double>>>> {
        if (path.nodes.isEmpty()) return emptyMap()
        val result = HashMap<String, MutableList<MutableList<List<Double>>>>()
        var activeLayer: String? = null

        fun add(key: String, x: Double, y: Double) {
            val parts = result.getOrPut(key) { mutableListOf() }
            // Возврат через двор не соединяет разные участки этажа сквозь стены.
            val pts = if (activeLayer == key) parts.last() else
                mutableListOf<List<Double>>().also { parts.add(it) }
            activeLayer = key
            // Не дублируем подряд идущие одинаковые точки — это
            // случается на границе двух слоёв, когда один узел
            // пишется и туда, и сюда.
            val last = pts.lastOrNull()
            if (last == null || last[0] != x || last[1] != y) {
                pts += listOf(x, y)
            }
        }

        val nodes = path.nodes.mapNotNull { graph.node(it) }
        for ((idx, node) in nodes.withIndex()) {
            val ownLayer = layerOf(node)
            add(ownLayer, node.x, node.y)

            val next = nodes.getOrNull(idx + 1) ?: continue
            val nextLayer = layerOf(next)
            if (ownLayer != nextLayer) {
                // Граница слоёв — дублируем точки границы. На каждом
                // слое узел имеет «свою» пару координат: внутренняя
                // (x/y) для интерьера, кампусная (campusX/Y) для двора.
                projectOnto(node, nextLayer)?.let { (x, y) -> add(nextLayer, x, y) }
                projectOnto(next, ownLayer)?.let { (x, y) -> add(ownLayer, x, y) }
            }
        }

        return result
    }

    private fun layerOf(node: Node): String =
        if (node.building != null && node.floor != null && node.kind != NodeKind.YARD_JUNCTION) {
            "${node.building}:${node.floor}"
        } else {
            "campus"
        }

    /**
     * Координаты узла на чужом слое или `null`, если на этом слое у него
     * своих координат нет. На campus — кампусные (campusX/Y); на этаже —
     * x/y, но только на собственном этаже: даже площадки одной шахты
     * могут иметь разные координаты на разных поэтажных схемах.
     */
    internal fun projectOnto(node: Node, layer: String): Pair<Double, Double>? = when {
        layer == "campus" -> if (node.campusX != null && node.campusY != null) node.campusX to node.campusY else null
        node.building != null && node.floor != null && layer == "${node.building}:${node.floor}" -> node.x to node.y
        else -> null
    }

    /**
     * Пишет событие неудачного резолва в Loki в том же формате, что и
     * клиентские события: `kind=event`, `app=server`, `name=<...>`,
     * extra-поля (`navFrom` / `navTo` / `navExpectedId`) — маркером,
     * чтобы Loki разложил их как top-level json-поля.
     */
    private fun logResolveFailure(eventName: String, slot: String, input: String, expectedId: NodeId?) {
        val fields = buildMap {
            put("kind", "event")
            put("app", "server")
            put("name", eventName)
            if (slot == "from") put("navFrom", typedText(input)) else put("navTo", typedText(input))
            if (expectedId != null) put("navExpectedId", expectedId)
        }
        telemetryLog.info(Markers.appendEntries(fields), eventName)
    }

    /** Подходит ли точка категории для «ближайшей» от корпуса [building] (null — корпус неизвестен). */
    private fun PoiCategory.serves(poi: Node, building: String?) = !sameBuilding || building == null || poi.building == building

    private fun PoiCategory.toNavRoom() =
        NavRoom(id = NEAREST_PREFIX + id, displayName = nearestTitle, canonicalName = title, building = "", floor = 0, category = id)

    private fun Node.toNavRoom(matched: String? = null): NavRoom = NavRoom(
        id = id,
        displayName = displayName ?: canonicalName ?: id,
        canonicalName = canonicalName ?: id,
        building = building ?: "",
        floor = floor ?: 0,
        matched = matched,
        roomType = roomType,
        restroomType = if (roomType == "restroom") restroomType ?: "unknown" else null,
        closed = closed,
        category = category,
        kind = roomTypes[id]?.kind,
        // Нет записи в room-types.json – подразделение того, кто здесь сидит.
        unit = roomTypes[id]?.unit ?: occupantsByRoom[id]?.firstOrNull()?.unit,
        occupants = occupantsByRoom[id].orEmpty(),
    )
}

/**
 * Результат вызова `route(...)`. HTTP-слой переводит каждый вариант
 * в свой код и тело.
 */
sealed interface RouteOutcome {
    data class Success(val response: RouteResponse) : RouteOutcome
    /** Точка не нашлась: ни в словаре, ни в графе (даже если имя совпало с шаблоном). */
    data class InvalidRoom(val unresolved: String, val input: String) : RouteOutcome
    data object NoPath : RouteOutcome
    data object RoomClosed : RouteOutcome
}

/**
 * Должность для подсказки: первая из перечня («заведующий кафедрой, профессор,
 * доктор техн. наук»), «заведующий» – сокращённо, как пишут на табличках.
 */
internal fun shortRole(role: String): String =
    role.split(',', ';').first().trim()
        .replace(Regex("заведующ(ий|его|ая|ей)", RegexOption.IGNORE_CASE), "зав.")
        .replaceFirstChar { it.uppercase() }
