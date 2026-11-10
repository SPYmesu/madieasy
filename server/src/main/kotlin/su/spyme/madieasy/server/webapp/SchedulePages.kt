package su.spyme.madieasy.server.webapp

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLPathPart
import io.ktor.server.response.header
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.get
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import su.spyme.madieasy.data.model.DaySchedule
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.ZaochIndex
import su.spyme.madieasy.data.model.ZaochLesson
import su.spyme.madieasy.data.model.ZaochTable
import su.spyme.madieasy.data.model.parseZaochLessons
import su.spyme.madieasy.data.repository.ZaochRepository
import su.spyme.madieasy.ui.strings.dayMonth
import java.io.File
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.model.Teacher
import su.spyme.madieasy.data.model.TeacherDaySchedule
import su.spyme.madieasy.data.model.TeacherLesson
import su.spyme.madieasy.data.model.TeacherSchedule
import su.spyme.madieasy.data.model.WEEKDAY_NAMES
import su.spyme.madieasy.server.service.ScheduleSnapshot
import su.spyme.madieasy.ui.strings.stringsRu

/*
 * Публичные страницы расписаний для поисковиков: у МАДИ расписание открывается
 * только POST-формой, и страниц групп в выдаче нет. Строятся из ночного снимка
 * RoomIndex — заход робота до МАДИ не доходит.
 */

private const val GROUPS = "/raspisanie"
private const val TEACHERS = "/prepodavateli"
private const val BOT_URL = "https://t.me/madieasy_bot"
private val S = stringsRu()
private val MOSCOW = TimeZone.of("Europe/Moscow")

/** Заочные группы → пары текущего учебного года и когда скрапер снял данные. */
class ZaochPages(val groups: Map<String, List<ZaochLesson>>, val updatedAt: Instant)

private val zaochJson = Json { ignoreUnknownKeys = true }

/**
 * Заочка из статики скрапера (`assets/generated/zaoch`), разобранная так же,
 * как в приложении: секции прошлого учебного года пропускаются.
 */
fun zaochPages(dir: File, today: LocalDate): ZaochPages {
    val indexFile = File(dir, "index.json")
    if (!indexFile.isFile) return ZaochPages(emptyMap(), Instant.DISTANT_PAST)
    // Файлы — сотни КБ, а робот обходит страницы подряд: разбираем заново,
    // только когда деплой подложил новую статику или сменился день.
    val key = "${indexFile.lastModified()}:$today"
    zaochCache.get()?.takeIf { it.first == key }?.let { return it.second }
    return readZaoch(dir, indexFile, today).also { zaochCache.set(key to it) }
}

private val zaochCache = AtomicReference<Pair<String, ZaochPages>?>(null)

private fun readZaoch(dir: File, indexFile: File, today: LocalDate): ZaochPages {
    val index = zaochJson.decodeFromString<ZaochIndex>(indexFile.readText())
    val groups = HashMap<String, MutableList<ZaochLesson>>()
    for (section in ZaochRepository.ZAOCH_GROUP_SECTIONS) for (period in listOf("1", "2")) {
        if (index.isStale(section, today)) continue
        val file = File(dir, "${section}_$period.json").takeIf { it.isFile } ?: continue
        val tables = zaochJson.decodeFromString<Map<String, ZaochTable>>(file.readText())
        for ((name, table) in tables) {
            groups.getOrPut(name) { mutableListOf() } += parseZaochLessons(table, section in ZaochRepository.EXAM_SECTIONS)
        }
    }
    return ZaochPages(groups.filterValues { it.isNotEmpty() }, Instant.fromEpochMilliseconds(indexFile.lastModified()))
}

fun Route.schedulePages(
    snapshot: () -> ScheduleSnapshot?,
    teachers: suspend () -> List<Teacher>,
    zaoch: () -> ZaochPages = { ZaochPages(emptyMap(), Instant.DISTANT_PAST) },
) {
    for (hub in listOf(GROUPS, TEACHERS)) get("$hub/") { call.respondRedirect(hub, permanent = true) }
    get(GROUPS) {
        val s = call.snapshotOrUnavailable(snapshot) ?: return@get
        call.respondHtml(groupsHub(s, zaoch().groups.keys))
    }
    get("$GROUPS/{name}") {
        val name = call.parameters["name"].orEmpty()
        // Заочная группа: её данные — статика скрапера, снимок очных не нужен.
        zaoch().let { z -> z.groups[name]?.let { return@get call.respondHtml(zaochGroupPage(name, it, z.updatedAt)) } }
        val s = call.snapshotOrUnavailable(snapshot) ?: return@get
        val group = s.groups.keys.firstOrNull { it.name == name }
            ?: s.groups.keys.firstOrNull { it.name.equals(name, ignoreCase = true) }
                ?.let { return@get call.respondRedirect(groupPath(it), permanent = true) }
            ?: return@get call.respondText("Нет такой группы", status = HttpStatusCode.NotFound)
        call.respondHtml(groupPage(group, s, teacherIds(teachers())))
    }
    get(TEACHERS) {
        val s = call.snapshotOrUnavailable(snapshot) ?: return@get
        call.respondHtml(teachersHub(teacherIndex(s, teachers()), s))
    }
    get("$TEACHERS/{id}") {
        val s = call.snapshotOrUnavailable(snapshot) ?: return@get
        val id = call.parameters["id"]?.toIntOrNull()
        val entry = id?.let { teacherIndex(s, teachers())[it] }
            ?: return@get call.respondText("Нет такого преподавателя", status = HttpStatusCode.NotFound)
        call.respondHtml(teacherPage(entry, s))
    }
}

/**
 * Адреса всех страниц для sitemap.xml; пусто, пока снимка нет. Группы, у
 * которых МАДИ не выложил пар, и заочные, у которых все даты прошли, в карту
 * не попадают: их страницы с noindex.
 */
suspend fun schedulePagePaths(
    snapshot: () -> ScheduleSnapshot?,
    teachers: suspend () -> List<Teacher>,
    zaoch: () -> ZaochPages = { ZaochPages(emptyMap(), Instant.DISTANT_PAST) },
): List<String> {
    val s = snapshot() ?: return emptyList()
    val fullTime = s.groups.filterValues { it.days.any(::hasContent) }.keys.map(::groupPath)
    val today = moscowToday()
    val extramural = zaoch().groups.filterValues { it.hasUpcoming(today) }.keys.map(::zaochPath)
    return listOf(GROUPS) + (fullTime + extramural).sorted() +
        TEACHERS + teacherIndex(s, teachers()).keys.sorted().map { "$TEACHERS/$it" }
}

private fun hasContent(day: DaySchedule) = day.lessons.isNotEmpty() || day.allDay.isNotEmpty()

private fun moscowToday() = Clock.System.now().toLocalDateTime(MOSCOW).date

private fun List<ZaochLesson>.hasUpcoming(today: LocalDate) = any { it.date >= today }

private suspend fun RoutingCall.snapshotOrUnavailable(snapshot: () -> ScheduleSnapshot?): ScheduleSnapshot? {
    snapshot()?.let { return it }
    // Снимок собирается ~10 минут после старта; 503 робот считает временным.
    response.header("Retry-After", "600")
    respondText("Расписание ещё собирается, загляните через несколько минут", status = HttpStatusCode.ServiceUnavailable)
    return null
}

private suspend fun RoutingCall.respondHtml(html: String) = respondText(html, ContentType.Text.Html)

private fun groupPath(g: Group) = "$GROUPS/${g.name.encodeURLPathPart()}"

private fun zaochPath(name: String) = "$GROUPS/${name.encodeURLPathPart()}"

/**
 * Параметр запуска приложения для заочной группы. Telegram пропускает в
 * startapp только латиницу, цифры, `_` и `-`, а имена кириллические —
 * поэтому имя в base64url. Разбирает `main.js`.
 */
internal fun zaochStartParam(name: String) =
    "zgroup-" + Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray())

// ---------- Преподаватели ----------

internal class TeacherSlot(val day: Int, val lesson: Lesson, val groups: List<Group>)
internal class TeacherEntry(val teacher: Teacher, val slots: List<TeacherSlot>)

/**
 * id по имени из справочника. Однофамильцев с одинаковыми инициалами
 * пропускаем: по строке из расписания их не различить.
 */
private fun teacherIds(directory: List<Teacher>): Map<String, Teacher> =
    directory.groupBy { it.name }.filterValues { it.size == 1 }.mapValues { it.value.single() }

/** Пары каждого преподавателя из расписаний групп; поток на несколько групп — одной строкой. */
// считается на каждый запрос (~10 тыс. пар, миллисекунды); кешировать по builtAt, если станет заметно
internal fun teacherIndex(s: ScheduleSnapshot, directory: List<Teacher>): Map<Int, TeacherEntry> {
    val byName = teacherIds(directory)
    data class Key(val day: Int, val lesson: Lesson)
    val slots = HashMap<Teacher, LinkedHashMap<Key, MutableList<Group>>>()
    for ((group, schedule) in s.groups) for (day in schedule.days) {
        val d = dayIndex(day.dayOfWeek)
        for (lesson in day.lessons) for (name in teacherNames(lesson)) {
            val t = byName[name] ?: continue
            slots.getOrPut(t) { LinkedHashMap() }.getOrPut(Key(d, lesson.copy(teacher = name))) { mutableListOf() } += group
        }
    }
    return slots.entries.associate { (t, m) ->
        t.id to TeacherEntry(t, m.map { (k, g) -> TeacherSlot(k.day, k.lesson, g.sortedBy { it.name }) }
            .sortedWith(compareBy({ it.day }, { it.lesson.time })))
    }
}

/** Сборка из расписаний групп в модели API — запасной ответ, пока МАДИ лежит. Сверено с МАДИ: совпадает. */
internal fun TeacherEntry.toSchedule() = TeacherSchedule(
    slots.groupBy { it.day }.mapNotNull { (day, slots) ->
        val name = WEEKDAY_NAMES.getOrNull(day) ?: return@mapNotNull null
        TeacherDaySchedule(name.replaceFirstChar { it.uppercase() }, slots.map { s ->
            with(s.lesson) { TeacherLesson(time, s.groups.map { it.name }, subject, type, frequency, room) }
        })
    },
)

private fun teacherNames(l: Lesson) = l.teacher.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }

// ---------- Разметка ----------

private fun groupsHub(s: ScheduleSnapshot, extramural: Set<String>): String {
    val byCourse = s.groups.keys.sortedBy { it.name }.groupBy { Regex("""^\d+""").find(it.name)?.value }
    val body = buildString {
        append("<h1>Расписание групп МАДИ</h1>")
        append("<p>Очные группы, ${s.groups.size} шт. Выберите свою — откроется расписание на неделю.</p>")
        for ((course, groups) in byCourse.toSortedMap(nullsLast<String>())) {
            append("<h2>").append(if (course != null) "$course курс" else "Другие").append("</h2><ul class=\"grid\">")
            for (g in groups) append("<li><a href=\"").append(groupPath(g)).append("\">").append(esc(g.name)).append("</a></li>")
            append("</ul>")
        }
        if (extramural.isNotEmpty()) {
            append("<h2>Заочное отделение</h2><ul class=\"grid\">")
            for (name in extramural.sorted()) append("<li><a href=\"").append(zaochPath(name)).append("\">").append(esc(name)).append("</a></li>")
            append("</ul>")
        }
        append("<p><a href=\"$TEACHERS\">Расписание преподавателей →</a></p>")
    }
    return page(
        "Расписание групп МАДИ — MadiEasy",
        "Расписание занятий всех групп МАДИ — очных на неделю, заочных по датам: пары, аудитории, преподаватели.",
        GROUPS, body, s.builtAt,
    )
}

private fun groupPage(g: Group, s: ScheduleSnapshot, teachers: Map<String, Teacher>): String {
    val name = esc(g.name)
    val days = s.groups.getValue(g).days.filter(::hasContent)
    val body = buildString {
        crumbs(GROUPS to "Группы")
        append("<h1>Расписание группы $name</h1>")
        openButtons("group-${g.id}")
        if (days.isEmpty()) append("<p>У МАДИ пока нет пар для этой группы.</p>")
        for (day in days) {
            append("<h2>").append(esc(day.dayOfWeek)).append("</h2><ul class=\"lessons\">")
            // «День самостоятельной работы» и т. п. из блока МАДИ «Полнодневные занятия».
            for (a in day.allDay) {
                append("<li><span class=\"time\">Весь день</span><div><b>").append(esc(a.title)).append("</b>")
                frequencyLabel(a.frequency).takeIf { it.isNotEmpty() }?.let { append("<span class=\"meta\">").append(esc(it)).append("</span>") }
                append("</div></li>")
            }
            for (l in day.lessons.sortedBy { it.time }) lesson(l, teacherLinks(l, teachers))
            append("</ul>")
        }
    }
    return page(
        "Расписание ${g.name} МАДИ — MadiEasy",
        "Расписание группы ${g.name} МАДИ на неделю: пары по дням, аудитории и преподаватели, числитель и знаменатель.",
        groupPath(g), body, s.builtAt,
        // Пустая страница без пар — поисковику показывать нечего.
        noindex = days.isEmpty(),
    )
}

private fun zaochGroupPage(name: String, lessons: List<ZaochLesson>, updatedAt: Instant): String {
    val today = moscowToday()
    val body = buildString {
        crumbs(GROUPS to "Группы")
        append("<h1>Расписание группы ").append(esc(name)).append(" (заочное отделение)</h1>")
        openButtons(zaochStartParam(name))
        for ((isExam, part) in lessons.groupBy { it.isExam }.toSortedMap()) {
            val upcoming = part.filter { it.date >= today }.sortedWith(compareBy({ it.date }, { it.time }))
            append("<h2>").append(if (isExam) "Сессия" else "Занятия").append("</h2>")
            if (upcoming.isEmpty()) append("<p>Все даты этого семестра уже прошли.</p>")
            for ((date, day) in upcoming.groupBy { it.date }) {
                append("<h3>").append(S.daysFull[date.dayOfWeek.isoDayNumber - 1]).append(", ").append(S.dayMonth(date)).append("</h3>")
                append("<ul class=\"lessons\">")
                for (l in day) {
                    val meta = listOfNotNull(l.room.takeIf { it.isNotBlank() }?.let { "ауд. $it" }, l.who.takeIf { it.isNotBlank() })
                        .joinToString(" · ") { esc(it) }
                    append("<li><span class=\"time\">").append(esc(l.time)).append("</span><div><b>").append(esc(l.subject)).append("</b>")
                    append("<span class=\"meta\">").append(meta).append("</span></div></li>")
                }
                append("</ul>")
            }
        }
    }
    return page(
        "Расписание $name МАДИ (заочное) — MadiEasy",
        "Расписание заочной группы $name МАДИ: занятия и сессия по датам, аудитории и преподаватели.",
        zaochPath(name), body, updatedAt,
        // Семестр прошёл, а новый МАДИ ещё не выложил: пар на странице нет.
        noindex = !lessons.hasUpcoming(today),
    )
}

private fun teachersHub(index: Map<Int, TeacherEntry>, s: ScheduleSnapshot): String {
    val byLetter = index.values.map { it.teacher }.sortedBy { it.name }.groupBy { it.name.first().uppercaseChar() }
    val body = buildString {
        crumbs(GROUPS to "Группы")
        append("<h1>Расписание преподавателей МАДИ</h1>")
        for ((letter, list) in byLetter) {
            append("<h2>").append(esc(letter.toString())).append("</h2><ul class=\"grid wide\">")
            for (t in list) append("<li><a href=\"$TEACHERS/${t.id}\">").append(esc(t.name)).append("</a></li>")
            append("</ul>")
        }
    }
    return page(
        "Расписание преподавателей МАДИ — MadiEasy",
        "Расписание занятий преподавателей МАДИ на неделю: где и у каких групп идут пары.",
        TEACHERS, body, s.builtAt,
    )
}

private fun teacherPage(e: TeacherEntry, s: ScheduleSnapshot): String {
    val name = esc(e.teacher.name)
    val body = buildString {
        crumbs(TEACHERS to "Преподаватели")
        append("<h1>$name — расписание преподавателя</h1>")
        openButtons("teacher-${e.teacher.id}")
        for ((day, slots) in e.slots.groupBy { it.day }) {
            append("<h2>").append(WEEKDAY_NAMES.getOrNull(day)?.replaceFirstChar { it.uppercase() } ?: "Другие дни").append("</h2>")
            append("<ul class=\"lessons\">")
            for (slot in slots) lesson(slot.lesson, slot.groups.joinToString(", ") { "<a href=\"${groupPath(it)}\">${esc(it.name)}</a>" })
            append("</ul>")
        }
    }
    return page(
        "${e.teacher.name} — расписание преподавателя МАДИ — MadiEasy",
        "Расписание преподавателя ${e.teacher.name} (МАДИ) на неделю: пары по дням, аудитории и группы.",
        "$TEACHERS/${e.teacher.id}", body, s.builtAt,
    )
}

private fun teacherLinks(l: Lesson, teachers: Map<String, Teacher>) = teacherNames(l).joinToString(", ") { n ->
    teachers[n]?.let { "<a href=\"$TEACHERS/${it.id}\">${esc(n)}</a>" } ?: esc(n)
}

/** Одна пара; [who] — уже готовая разметка (преподаватели или группы). */
private fun StringBuilder.lesson(l: Lesson, who: String) {
    val meta = listOf(typeLabel(l.type), frequencyLabel(l.frequency), l.room.takeIf { it.isNotBlank() }?.let { "ауд. $it" })
        .filterNotNull().filter { it.isNotEmpty() }.joinToString(" · ") { esc(it) }
    append("<li><span class=\"time\">").append(esc(l.time)).append("</span><div><b>").append(esc(l.subject)).append("</b>")
    append("<span class=\"meta\">").append(meta)
    if (who.isNotEmpty()) append(if (meta.isNotEmpty()) " · " else "").append(who)
    append("</span></div></li>")
}

private fun StringBuilder.crumbs(vararg links: Pair<String, String>) {
    append("<nav class=\"crumbs\"><a href=\"/\">MadiEasy</a>")
    for ((href, text) in links) append(" / <a href=\"$href\">").append(text).append("</a>")
    append("</nav>")
}

private fun StringBuilder.openButtons(startParam: String) {
    // nofollow: /?startapp=… ведёт на ту же главную, робот тратил бы на неё обход сотни раз.
    append("<p class=\"open\"><a class=\"btn\" rel=\"nofollow\" href=\"/?startapp=$startParam\">Открыть в MadiEasy</a>")
    append("<a class=\"btn alt\" rel=\"nofollow\" href=\"$BOT_URL?startapp=$startParam\">Открыть в Telegram</a></p>")
}

private fun page(
    title: String, description: String, path: String, body: String, updatedAt: Instant, noindex: Boolean = false,
): String {
    val updated = updatedAt.toLocalDateTime(MOSCOW).let {
        "%02d.%02d.%d".format(it.dayOfMonth, it.monthNumber, it.year)
    }
    val robots = if (noindex) "\n<meta name=\"robots\" content=\"noindex\">" else ""
    return """<!DOCTYPE html>
<html lang="ru">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<title>${esc(title)}</title>$robots
<meta name="description" content="${esc(description)}">
<link rel="canonical" href="$SITE_URL$path">
<meta property="og:type" content="website">
<meta property="og:site_name" content="MadiEasy">
<meta property="og:title" content="${esc(title)}">
<meta property="og:description" content="${esc(description)}">
<meta property="og:url" content="$SITE_URL$path">
<meta property="og:image" content="$SITE_URL/assets/og.png">
<link rel="icon" href="/assets/icons/icon-512.png">
<style>$CSS</style>
</head>
<body>
<main>
$body
</main>
<footer>Данные — <a href="https://raspisanie.madi.ru/tplan/">raspisanie.madi.ru</a>, обновлены $updated.
Числитель и знаменатель текущей недели, заметки и маршрут до аудитории — <a href="/">в приложении MadiEasy</a>.</footer>
</body>
</html>
"""
}

private const val CSS = """
:root{color-scheme:light dark;--bg:#fff;--fg:#1b1b1f;--muted:#5f6368;--line:#e3e3e8;--accent:#2d6ba8}
@media (prefers-color-scheme:dark){:root{--bg:#121214;--fg:#e8e8ec;--muted:#a0a0aa;--line:#2a2a30;--accent:#7fb0e6}}
*{box-sizing:border-box}
body{margin:0;background:var(--bg);color:var(--fg);font:16px/1.5 system-ui,-apple-system,"Segoe UI",Roboto,sans-serif}
main,footer{max-width:760px;margin:0 auto;padding:16px}
footer{color:var(--muted);font-size:14px;border-top:1px solid var(--line)}
a{color:var(--accent)}
h1{font-size:26px;line-height:1.25;margin:8px 0 12px}
h2{font-size:18px;margin:24px 0 8px}
h3{font-size:16px;margin:16px 0 4px}
.crumbs{font-size:14px;color:var(--muted)}
.open{display:flex;flex-wrap:wrap;gap:8px}
.btn{display:inline-block;padding:10px 16px;border-radius:12px;background:var(--accent);color:var(--bg);text-decoration:none;font-weight:600}
.btn.alt{background:transparent;color:var(--accent);border:1px solid var(--accent)}
ul{list-style:none;padding:0;margin:0}
.grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(120px,1fr));gap:4px 12px}
.grid.wide{grid-template-columns:repeat(auto-fill,minmax(180px,1fr))}
.lessons li{display:flex;gap:12px;padding:10px 0;border-bottom:1px solid var(--line)}
.time{flex:0 0 112px;color:var(--muted);font-variant-numeric:tabular-nums}
.meta{display:block;color:var(--muted);font-size:14px}
"""

private fun typeLabel(t: LessonType) = when (t) {
    LessonType.LECTURE -> S.lecture
    LessonType.PRACTICE -> S.practice
    LessonType.LAB -> S.lab
    LessonType.OTHER -> S.lesson
    LessonType.EXAM -> S.examLabel
}

private fun frequencyLabel(f: Frequency) = when (f) {
    Frequency.WEEKLY, Frequency.OTHER -> ""
    Frequency.NUMERATOR -> S.numerator
    Frequency.DENOMINATOR -> S.denominator
    Frequency.NUMERATOR_MONTHLY -> S.numeratorMonthly
    Frequency.DENOMINATOR_MONTHLY -> S.denominatorMonthly
}

private fun dayIndex(dayOfWeek: String) = WEEKDAY_NAMES.indexOfFirst { dayOfWeek.lowercase().contains(it) }
    .let { if (it < 0) WEEKDAY_NAMES.size else it }

internal fun esc(s: String): String = buildString(s.length) {
    for (c in s) when (c) {
        '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;")
        '"' -> append("&quot;"); '\'' -> append("&#39;"); else -> append(c)
    }
}
