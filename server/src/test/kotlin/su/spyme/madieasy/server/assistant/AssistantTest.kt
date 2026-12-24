package su.spyme.madieasy.server.assistant

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import org.junit.Assume.assumeTrue
import su.spyme.madieasy.data.model.AcademicActivity
import su.spyme.madieasy.data.model.AcademicCalendar
import su.spyme.madieasy.data.model.ActivityType
import su.spyme.madieasy.data.model.CalendarMeta
import su.spyme.madieasy.data.model.CalendarSelection
import su.spyme.madieasy.data.model.DaySchedule
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.model.SemesterSchedule
import su.spyme.madieasy.data.model.WeekCalendarEntry
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.server.bot.GroupSchedules
import su.spyme.madieasy.server.cache.CacheService
import su.spyme.madieasy.server.kb.KnowledgeService
import su.spyme.madieasy.server.offlineMadi
import su.spyme.madieasy.server.rollcall.GroupRef
import su.spyme.madieasy.server.seed
import su.spyme.madieasy.server.service.ScheduleSnapshot
import su.spyme.madieasy.server.webapp.ZaochPages
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val MOSCOW = TimeZone.of("Europe/Moscow")

class AssistantTest {

    // Понедельник, числитель.
    private var now = at(12, 0)
    private fun at(hour: Int, minute: Int, day: Int = 12) = LocalDateTime(2026, 10, day, hour, minute).toInstant(MOSCOW)

    private val group = Group(1, "2бАС1")
    private val own = GroupRef("2бАС1", 1)
    private fun lesson(time: String, subject: String, type: LessonType, room: String, teacher: String, f: Frequency = Frequency.WEEKLY) =
        Lesson(time, subject, type, f, room, teacher)

    private val physics = lesson("11:35 - 13:05", "Физика", LessonType.LECTURE, "214", "Кашин А.В.")
    private val week = WeekSchedule(
        listOf(
            DaySchedule("Понедельник", listOf(
                physics,
                lesson("15:35 - 17:05", "Математический анализ", LessonType.PRACTICE, "301", "Строганов В.Ю."),
            )),
            DaySchedule("Вторник", listOf(lesson("08:15 - 09:45", "Физика", LessonType.LAB, "115л", "Зая П.П."))),
            DaySchedule("Среда", listOf(lesson("09:55 - 11:25", "Физика", LessonType.LECTURE, "220", "Кашин А.В.", Frequency.DENOMINATOR))),
            DaySchedule("Пятница", listOf(lesson("13:55 - 15:25", "История", LessonType.LECTURE, "", ""))),
        ),
    )
    private val snapshot = ScheduleSnapshot(mapOf(group to week, Group(2, "2бАС2") to WeekSchedule(listOf(DaySchedule("Понедельник", listOf(physics))))), at(3, 30))

    private val registry = SimpleMeterRegistry()
    private val cache = CacheService(registry) { now.toEpochMilliseconds() }
    private val kbDir: File = createTempDirectory("kb").toFile().apply {
        resolve("kb.jsonl").writeText(
            """{"post_id": 7, "date": "2026-09-01", "category": "документы", "question": "Как получить справку об обучении?", "answer": "Закажите её <онлайн> в [личном кабинете](https://lk.madi.ru/a?b=1&c=2) или смотрите [сессию](#/settings/exams)."}""",
        )
    }
    private val weatherCalls = mutableListOf<String>()
    private var weatherBody: String? = null

    private fun assistant(madiKnows: Boolean = true, embedder: Embedder? = null): Assistant {
        if (madiKnows) {
            cache.seed("groups", snapshot.groups.keys.toList())
            cache.seed("schedule:1:2бАС1", week)
        }
        cache.seed("weekCalendar", listOf(
            WeekCalendarEntry(12, 10, 18, 10, WeekType.NUMERATOR), WeekCalendarEntry(19, 10, 25, 10, WeekType.DENOMINATOR),
            WeekCalendarEntry(26, 10, 1, 11, WeekType.NUMERATOR),
        ))
        val selection = CalendarSelection(2, 26, 1, 1, 2)
        for (g in snapshot.groups.keys) cache.seed("groupCalendar:${g.name}", listOf(selection))
        cache.seed("calendar:2:26:1:1:2", AcademicCalendar(
            CalendarMeta("", "", "", "", 2, null, null), emptyList(),
            listOf(SemesterSchedule(3, listOf(
                AcademicActivity(LocalDate(2026, 9, 1), LocalDate(2026, 12, 27), ActivityType.THEORY, ""),
                AcademicActivity(LocalDate(2026, 12, 28), LocalDate(2027, 1, 24), ActivityType.EXAM_SESSION, ""),
                AcademicActivity(LocalDate(2027, 1, 25), LocalDate(2027, 2, 7), ActivityType.VACATION, ""),
            ))),
        ))
        val madi = offlineMadi(cache)
        val schedules = GroupSchedules(madi, { snapshot }, { now }) { ZaochPages(emptyMap(), Instant.DISTANT_PAST) }
        val weather = Weather(HttpClient(MockEngine { r ->
            weatherCalls += r.url.toString()
            weatherBody?.let { respond(it) } ?: respondError(HttpStatusCode.BadGateway)
        })) { now }
        return Assistant(schedules, madi, KnowledgeService(kbDir).apply { embedder?.let(::index) }, weather, registry, embedder, { snapshot }) { now }
    }

    private fun Assistant.ask(text: String, dialog: Dialog? = null, group: GroupRef? = own) =
        runBlocking { reply(Ask(text, group, dialog, "Напишите /setgroup.", "test")) }

    /** Ответ без разметки. */
    private val Reply.plain get() = html.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()

    @Test
    fun `отвечает по расписанию`() {
        val a = assistant()
        val expected = listOf(
            "что завтра" to "115л", "некст" to "Следующая пара сегодня, через 3 ч 35 мин", "какая сейчас пара" to "Сейчас идёт: 11:35–13:05 · Физика",
            "сколько до конца пары" to "До конца пары 1 ч 5 мин , она до 13:05", "до скольки сегодня" to "до 17:05",
            "во сколько завтра пары" to "Завтра пары с 08:15", "окна сегодня" to "13:05–15:35, 2 ч 30 мин", "окна завтра" to "Завтра окон нет",
            "сколько пар сегодня" to "Сегодня 2 пары", "третья пара сегодня" to "Физика", "вторая пара сегодня" to "2 пары (09:55) сегодня нет",
            "первая пара завтра" to "лабораторная", "где физика" to "ауд. 214 – Физика", "кто ведёт матан" to "Строганов В.Ю.",
            "когда лаба" to "Завтра 08:15–09:45", "матан завтра" to "Завтра нет: Математический анализ. Ближайшее занятие", "когда химия" to "Предмета «химия»",
            "числитель или знаменатель" to "Сейчас числитель , с 19 октября – знаменатель", "звонки" to "3 пара: 11:35–13:05",
            "когда каникулы" to "с 25 января по 7 февраля , до них 105 дней", "экзы" to "Сессия по графику: 28 декабря – 24 января",
            "дни без пар" to "Чт, 15 октября", "какие предметы" to "Физика – лекция, лабораторная", "где Кашин" to "Сейчас: 11:35–13:05 · ауд. 214",
            "расписание на неделю" to "Ср, 14 октября по расписанию свободно", "пары на следующей неделе" to "Ср, 21 октября 09:55 Физика",
            "расписание 2бас2 на понедельник" to "2бАС2", "расписание 2бас" to "Какая именно группа?", "пары в воскресенье" to "Выходной",
            "до скольки в четверг" to "В четверг, 15 октября пар нет: по расписанию свободно",
        )
        val wrong = expected.mapNotNull { (q, part) -> a.ask(q).plain.takeIf { part !in it }?.let { "«$q» – нет «$part»: $it" } }
        assertEquals(emptyList(), wrong)
    }

    @Test
    fun `у потока одна пара с двумя группами`() {
        assertContains(assistant().ask("где Кашин").plain, "Физика, лекция · 2бАС1, 2бАС2")
    }

    @Test
    fun `продолжения идут от показанного`() {
        val a = assistant()
        val tomorrow = a.ask("что завтра")
        val after = a.ask("а после?", tomorrow.dialog)
        assertContains(after.plain, "14 октября")
        assertContains(a.ask("а потом?", after.dialog).plain, "15 октября")

        val next = a.ask("некст")
        assertContains(a.ask("а где?", next.dialog).plain, "ауд. 301")
        val who = a.ask("а кто ведёт?", next.dialog)
        assertContains(who.plain, "Строганов")
        // Уточнение не сбивает, от какой пары листаем.
        val then = a.ask("а потом?", who.dialog)
        assertContains(then.plain, "Потом, завтра: 08:15–09:45 · Физика")
        assertContains(a.ask("а потом?", then.dialog).plain, "пятницу")

        // Группа из вопроса остаётся до конца разговора.
        val other = a.ask("расписание 2бас2 на сегодня")
        assertContains(a.ask("а через неделю", other.dialog).plain, "2бАС2")
    }

    @Test
    fun `через четверть часа разговор забыт`() {
        val a = assistant()
        val dialog = a.ask("что завтра").dialog
        now = at(12, 16)
        assertContains(a.ask("а потом?", dialog).plain, "Следующая пара")
    }

    @Test
    fun `МАДИ лежит – отвечает сохранённым и говорит, от какого числа`() {
        assertFalse("сохранено" in assistant().ask("что завтра").plain)
        now = at(12, 0, 13)
        assertContains(assistant(madiKnows = false).ask("что завтра").plain, "сохранено 12 октября в 12:00")
    }

    @Test
    fun `в кэше пусто – отвечает ночным снимком`() {
        val a = assistant(madiKnows = false)
        for (q in listOf("что завтра", "где Кашин")) assertContains(a.ask(q).plain, "сохранено 12 октября в 03:30", message = q)
    }

    @Test
    fun `без группы подсказывает, как её выбрать, но не везде она нужна`() {
        val a = assistant()
        assertContains(a.ask("что завтра", group = null).plain, "/setgroup")
        assertContains(a.ask("где Кашин", group = null).plain, "214")
        assertContains(a.ask("расписание 2бас1", group = null).plain, "2бАС1")
    }

    @Test
    fun `погода – без данных спросившего, раз в полчаса и со ссылкой на источник`() {
        val a = assistant()
        assertContains(a.ask("погода").plain, "не загружается")
        weatherBody = """{"current":{"temperature_2m":3.4,"apparent_temperature":-0.6,"weather_code":61,"wind_speed_10m":4.2},
            "daily":{"time":["2026-10-12","2026-10-13"],"weather_code":[61,3],"temperature_2m_max":[5.1,8.0],"temperature_2m_min":[-1.2,2.0],"precipitation_probability_max":[80,10]}}"""
        now = at(12, 2)
        val today = a.ask("погода завтра").plain + a.ask("погода").plain
        assertContains(today, "от +2° до +8°, пасмурно.")
        assertContains(today, "Сейчас +3°, ощущается как −1°, дождь, ветер 4 м/с.")
        assertContains(today, "Open-Meteo")
        assertEquals(2, weatherCalls.size)
        assertEquals(1, weatherCalls.distinct().size)
        assertFalse(weatherCalls.any { "АС" in it || "%D0" in it })
    }

    @Test
    fun `в метрике тип вопроса, а не его текст`() {
        assistant().run { ask("что завтра"); ask("секретная просьба") }
        val tags = registry.meters.filter { it.id.name == "assistant_requests_total" }.flatMap { m -> m.id.tags.map { it.value } }
        assertEquals(setOf("test", "DAY", "rules", "NONE", "none"), tags.toSet())
    }

    @Test
    fun `вопрос не о расписании без модели – варианты, а не выдумка`() {
        val r = assistant().ask("как получить справку")
        assertEquals("kb:7", r.options.single().ask)
        val entry = assistant().ask("kb:7")
        assertContains(entry.html, "&lt;онлайн&gt;")
        assertContains(entry.html, """<a href="https://lk.madi.ru/a?b=1&amp;c=2">личном кабинете</a>""")
        assertContains(entry.html, """<a href="https://madieasy.ru/#/settings/exams">сессию</a>""")
        assertContains(assistant().ask("как сварить борщ").plain, "Не знаю ответа")
        assertNull(assistant().ask("kb:999").dialog)
    }

    // ---- С настоящей моделью ----

    private fun model(): Embedder {
        val dir = System.getProperty("assistant.model").orEmpty()
        assumeTrue("нет модели: -PassistantModel=<каталог>", dir.isNotEmpty())
        return checkNotNull(OnnxEmbedder.load(File(dir))) { "модель из $dir не загрузилась" }
    }

    private val phrases = javaClass.getResource("/assistant-phrases.txt")!!.readText().lines()
        .filter { '|' in it && !it.startsWith("#") }.map { line -> line.split('|', limit = 2).map { it.trim() } }.map { (i, p) -> Intent.valueOf(i) to p }

    @Test
    fun `проверочных фраз нет среди примеров, а примеры есть у каждого вида вопросов`() {
        val examples = Assistant.loadExamples()
        fun plain(s: String) = s.lowercase().filter { it.isLetter() }
        assertEquals(emptySet(), phrases.map { plain(it.second) }.toSet() intersect examples.values.flatten().map(::plain).toSet())
        // Номер пары модель не извлечёт – его понимают только правила.
        assertEquals(Intent.entries.toSet() - Intent.PAIR, examples.keys)
    }

    @Test
    fun `модель понимает новые фразы и не присваивает чужие вопросы`() {
        val a = assistant(embedder = model())
        assertContains(a.ask("долго ещё сидеть?").plain, "До конца пары")
        assertContains(a.ask("когда домой?").plain, "до 17:05")
        assertContains(a.ask("что надеть?").plain, "Прогноз")
        assertContains(a.ask("где взять справку, что я студент").plain, "Как получить справку об обучении")
        // Похоже, но не наверняка – предлагает, а не утверждает.
        assertTrue(a.ask("где мне взять бумагу, что я тут учусь").options.any { it.ask == "kb:7" })
        assertContains(a.ask("как сварить борщ").plain, "Не знаю ответа")

        val wrong = phrases.filter { (intent, text) -> a.guess(text, Meaning())?.first != intent }
        assertTrue(wrong.size <= phrases.size / 5, "не поняты: $wrong")
    }
}
