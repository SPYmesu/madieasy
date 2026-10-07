package su.spyme.madieasy.data.model

import kotlinx.serialization.Serializable

/** Пара в кабинете. [day] — 0 = понедельник … 5 = суббота. */
@Serializable
data class RoomSlot(
    val day: Int,
    val time: String,
    val subject: String,
    val type: LessonType,
    val frequency: Frequency,
    val groups: List<String>,
)

@Serializable
data class RoomOccupancy(val room: String, val slots: List<RoomSlot>)

private val DAY_NAMES = listOf("понедельник", "вторник", "среда", "четверг", "пятница", "суббота")

/** Кабинеты из строки расписания: «403л, 405л» → [403л, 405л]. */
fun splitRooms(raw: String): List<String> = raw.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }

/**
 * Занятость кабинетов по расписаниям групп (имя группы → неделя). Одна и та
 * же пара у нескольких групп (поток на лекции) — одна строка со списком
 * групп; практика и лабораторная по одному предмету в одно время — тоже.
 */
fun buildRoomOccupancy(schedules: Map<String, WeekSchedule>): List<RoomOccupancy> {
    data class Key(val room: String, val day: Int, val time: String, val subject: String, val frequency: Frequency)
    val slots = LinkedHashMap<Key, Pair<LessonType, MutableSet<String>>>()
    for ((group, schedule) in schedules) {
        for (day in schedule.days) {
            val index = DAY_NAMES.indexOfFirst { day.dayOfWeek.lowercase().contains(it) }
            if (index < 0) continue
            for (lesson in day.lessons) for (room in splitRooms(lesson.room)) {
                val key = Key(room, index, lesson.time, lesson.subject, lesson.frequency)
                slots.getOrPut(key) { lesson.type to mutableSetOf() }.second += group
            }
        }
    }
    return slots.entries
        .groupBy({ it.key.room }) { (k, v) ->
            RoomSlot(k.day, k.time, k.subject, v.first, k.frequency, v.second.sortedWith(naturalOrder))
        }
        .map { (room, list) -> RoomOccupancy(room, list.sortedWith(compareBy({ it.day }, { startMinutes(it.time) }))) }
        .sortedWith(compareBy(naturalOrder) { it.room })
}

/**
 * Кабинеты, подходящие под [query]: точное совпадение, потом начало, потом
 * подстрока. Регистр, пробелы, точки и «ё» не важны: «акт з» находит «акт.з.».
 * Кабинеты из [preferred] (своей группы) идут первыми.
 */
fun List<RoomOccupancy>.searchRooms(query: String, limit: Int, preferred: Set<String> = emptySet()): List<RoomOccupancy> {
    val needle = normalizeRoom(query)
    if (needle.isEmpty()) return take(limit)
    return mapNotNull { occ ->
        val hay = normalizeRoom(occ.room)
        val rank = when {
            hay == needle -> 0
            hay.startsWith(needle) -> 1
            hay.contains(needle) -> 2
            else -> return@mapNotNull null
        }
        Triple(occ, if (occ.room in preferred) 0 else 1, rank)
    }.sortedWith(compareBy({ it.second }, { it.third })).take(limit).map { it.first }
}

fun normalizeRoom(s: String): String =
    s.lowercase().replace('ё', 'е').filterNot { it.isWhitespace() || it == '.' || it == '-' }

private fun startMinutes(time: String): Int {
    val hm = time.substringBefore('-').substringBefore('–').trim().split(':')
    return (hm.getOrNull(0)?.trim()?.toIntOrNull() ?: 0) * 60 + (hm.getOrNull(1)?.trim()?.toIntOrNull() ?: 0)
}

/** «2бИВТ10» после «2бИВТ9», «1006л» после «617л»: числа внутри строки сравниваются как числа. */
private val naturalOrder: Comparator<String> = Comparator { a, b ->
    val re = Regex("""\d+|\D+""")
    val pa = re.findAll(a).map { it.value }.toList()
    val pb = re.findAll(b).map { it.value }.toList()
    for (i in 0 until minOf(pa.size, pb.size)) {
        val x = pa[i]; val y = pb[i]
        val c = if (x[0].isDigit() && y[0].isDigit()) (x.toLongOrNull() ?: 0).compareTo(y.toLongOrNull() ?: 0)
        else x.compareTo(y, ignoreCase = true)
        if (c != 0) return@Comparator c
    }
    pa.size.compareTo(pb.size)
}
