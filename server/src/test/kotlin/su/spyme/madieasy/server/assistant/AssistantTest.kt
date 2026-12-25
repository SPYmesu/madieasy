package su.spyme.madieasy.server.assistant

import kotlinx.serialization.json.jsonPrimitive
import su.spyme.madieasy.server.captureLog
import su.spyme.madieasy.data.model.DaySchedule
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.server.service.ScheduleSnapshot
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import su.spyme.madieasy.data.model.Group
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import su.spyme.madieasy.data.model.Exam
import su.spyme.madieasy.data.model.ExamScheduleState
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.server.rollcall.GroupRef
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AssistantTest : AssistantFixture() {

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
            "сколько пар сегодня" to "Сегодня 2 пары", "третья пара сегодня" to "Физика", "вторая пара сегодня" to "2-й пары (09:55) сегодня нет",
            "первая пара завтра" to "лабораторная", "где первая пара" to "не с 08:15, а позже: 11:35–13:05", "где четвёртая пара" to "4-й пары", "где физика" to "ауд. 214 – Физика", "кто ведёт матан" to "Строганов В.Ю.",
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
    fun `во сколько пары без дня – ближайший день с парами, а не завтра`() {
        now = at(18, 0, 16)
        assertContains(assistant().ask("во сколько пары").plain, "19 октября пары с 11:35")
        assertContains(assistant().ask("во сколько пары завтра").plain, "Завтра пар нет")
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
    fun `день не назван – листает занятия, а не дни`() {
        val a = assistant()
        // Завтра и до конца недели у Кашина пар нет.
        val teacher = a.ask("где Кашин")
        assertContains(a.ask("а потом?", teacher.dialog).plain, "в понедельник, 19 октября")
        val room = a.ask("в какой аудитории пара")
        assertContains(room.plain, "214")
        assertContains(a.ask("а потом?", room.dialog).plain, "Потом, сегодня: 15:35–17:05")
        val subject = a.ask("где физика")
        assertContains(a.ask("а потом?", subject.dialog).plain, "115л")
    }

    @Test
    fun `отвечает за целую неделю`() {
        val a = assistant()
        val expected = listOf(
            "сколько пар на этой неделе" to "Пн, 12 октября: 2 пары Вт, 13 октября: 1 пара Пт, 16 октября: 1 пара",
            "сколько пар на следующей неделе" to "Ср, 21 октября: 1 пара", "окна на неделе" to "Пн, 12 октября: 13:05–15:35",
            "физика на следующей неделе" to "Ср, 21 октября: 09:55–11:25", "до скольки на этой неделе" to "Пт, 16 октября: до 15:25",
            "где Кашин на следующей неделе" to "Ср, 21 октября 09:55–11:25 Физика", "дни без пар на этой неделе" to "Дни без пар за неделю: Ср, 14 октября",
        )
        assertEquals(emptyList(), expected.mapNotNull { (q, part) -> a.ask(q).plain.takeIf { part !in it }?.let { "«$q» – нет «$part»: $it" } })
    }

    private fun december(day: Int, hour: Int = 12) = LocalDateTime(2026, 12, day, hour, 0).toInstant(TimeZone.of("Europe/Moscow"))

    @Test
    fun `сессия, а экзамены не загрузились – не говорит, что их нет`() {
        now = december(29)
        val a = assistant()
        for (q in listOf("до скольки сегодня", "во сколько завтра пары", "некст", "экзы")) {
            val answer = a.ask(q).plain
            assertContains(answer, "не загружается", message = q)
            assertFalse("экзамена в этот день нет" in answer, answer)
        }
        for (q in listOf("какая сейчас пара", "сколько до конца пары", "во сколько пары")) {
            val answer = a.ask(q).plain
            assertContains(answer, "Сегодня сессия, расписание экзаменов сейчас не загружается", message = q)
            assertFalse("Сейчас пары нет" in answer, answer)
        }
        // Пара после сессии найдена, но экзамен может быть раньше неё.
        for (q in listOf("некст", "когда физика", "где физика")) {
            val answer = a.ask(q).plain
            assertContains(answer, "февраля", message = q)
            assertContains(answer, "Экзамен может быть раньше", message = q)
        }
        a.ask("дни без пар").plain.let {
            assertContains(it, "Не проверить (сессия, расписание экзаменов сейчас не загружается): Вт, 29 декабря")
            assertFalse("декабря – " in it, it)
        }
        now = december(27)
        for (q in listOf("сколько пар на следующей неделе", "где пара завтра", "кто ведёт завтра", "когда физика завтра", "когда физика", "некст")) {
            assertContains(a.ask(q).plain, "сессия, расписание экзаменов сейчас не загружается", message = q)
        }
        now = december(29)
        assertContains(a.ask("где Кашин сегодня").plain, "Расписание его экзаменов сейчас не загружается")
    }

    @Test
    fun `экзамен находится и по предмету, которого нет в недельном расписании`() {
        now = december(29)
        val exams = ExamScheduleState.Ready(listOf(
            Exam("Химия", LocalDateTime(2026, 12, 30, 9, 0), "101", "Тестов Т.Т."), Exam("Физика", LocalDateTime(2027, 1, 11, 9, 0), "214", "Кашин А.В."),
        ))
        val a = assistant(exams = exams)
        assertContains(a.ask("когда экзамен по химии").plain, "30 декабря")
        assertFalse("Химия" in a.ask("экзамен по физике").plain)
        assertContains(a.ask("экзамен по философии").plain, "Экзамена «философии» в расписании 2бАС1 нет. Есть: Химия, Физика.")
        assertContains(a.ask("некст").plain, "завтра")
    }

    @Test
    fun `считает только то, о чём спросили`() {
        val a = assistant()
        assertContains(a.ask("сколько пар физики на этой неделе").plain, "Физика, пары за неделю , 12 октября – 18 октября Пн, 12 октября: 1 пара Вт, 13 октября: 1 пара")
        assertFalse("Пт" in a.ask("сколько пар физики на этой неделе").plain)
        assertContains(a.ask("последняя лекция сегодня").plain, "Физика")
        assertContains(a.ask("сколько лекций завтра").plain, "Завтра таких пар нет: лекция.")
    }

    @Test
    fun `после чужой группы полный вопрос – снова о своей, а продолжение – о той же`() {
        val a = assistant()
        val other = a.ask("расписание 2бас2").dialog
        assertContains(a.ask("что завтра", other).plain, "115л")
        assertFalse("115л" in a.ask("а завтра?", other).plain)
        assertFalse("115л" in a.ask("что завтра", other, group = null).plain)
        // Пара из разговора о своей группе на чужую не переносится.
        assertContains(a.ask("где пара 2бас2", a.ask("что завтра").dialog).plain, "214")
    }

    @Test
    fun `длинная фамилия помещается в кнопку, и кнопка помнит неделю`() {
        val long = Lesson("08:15 - 09:45", "Физика", LessonType.LAB, Frequency.WEEKLY, "1", "Константинов А.В.; Константинова О.И.")
        val a = assistant(night = ScheduleSnapshot(mapOf(group to WeekSchedule(listOf(DaySchedule("Вторник", listOf(long))))), at(3, 30)))
        val options = a.ask("расписание Константинова на следующей неделе").options
        assertEquals(2, options.size)
        for (o in options) {
            assertTrue(o.ask.toByteArray().size <= 60, o.ask)
            val answer = a.ask(o.ask)
            assertContains(answer.plain, "${o.text} , 19 октября", message = o.ask)
            assertContains(a.ask("а во вторник?", answer.dialog).plain, o.text)
        }
    }

    @Test
    fun `в воскресенье неделя – следующая`() {
        now = at(12, 0, 18)
        val a = assistant()
        for (q in listOf("расписание на неделю", "сколько пар на неделе", "дни без пар на неделе")) assertFalse("12 октября" in a.ask(q).plain, q)
        assertContains(a.ask("сколько пар на неделе").plain, "Ср, 21 октября: 1 пара")
        val teacher = a.ask("где Кашин на неделе")
        assertContains(teacher.plain, "Ср, 21 октября")
        assertContains(a.ask("а потом?", a.ask("сколько пар на неделе").dialog).plain, "26 октября")
        assertContains(a.ask("а потом?", teacher.dialog).plain, "26 октября")
    }

    @Test
    fun `о следующей паре – а не о той, что идёт`() {
        val a = assistant()
        for (q in listOf("где следующая пара", "во сколько следующая пара", "кто ведёт следующую пару")) assertContains(a.ask(q).plain, "15:35–17:05", message = q)
        assertContains(a.ask("где сейчас пара", a.ask("что завтра").dialog).plain, "ауд. 214")
    }

    @Test
    fun `неделя преподавателя из снимка – тоже с пометкой`() {
        assertContains(assistant(madiKnows = false).ask("где Кашин на этой неделе").plain, "сохранено 12 октября в 03:30")
    }

    @Test
    fun `выбор группы не теряет ни дня, ни вопроса`() {
        val a = assistant()
        assertEquals("до скольки 2бАС1 в пятницу", a.ask("до скольки 2бас в пятницу").options.first().ask)
        assertContains(a.ask(a.ask("до скольки 2бас в пятницу").options.first().ask).plain, "до 15:25")
        val third = a.ask("третья пара сегодня").dialog
        a.ask("а кто ведёт?", third).plain.let { assertContains(it, "Кашин"); assertFalse("Строганов" in it, it) }
        // Длинный вопрос в кнопку не влезает – остаётся день.
        assertEquals("расписание 2бАС1 16.10.2026", a.ask("покажи пожалуйста расписание группы 2бас на пятницу").options.first().ask)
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
        // Запись кэша протухла, а МАДИ не отвечает – ждать, пока она станет заметно старой, незачем.
        now = at(13, 0)
        for (q in listOf("что завтра", "некст")) assertContains(assistant(madiKnows = false).ask(q).plain, "сохранено 12 октября в 12:00", message = q)
        now = at(12, 0, 13)
        assertContains(assistant(madiKnows = false).ask("что завтра").plain, "сохранено 12 октября в 12:00")
    }

    @Test
    fun `в кэше пусто – отвечает ночным снимком`() {
        val a = assistant(madiKnows = false)
        for (q in listOf("что завтра", "где Кашин")) assertContains(a.ask(q).plain, "сохранено 12 октября в 03:30", message = q)
    }

    @Test
    fun `график не загрузился – предупреждает, что пар может не быть`() {
        val warning = "Графика учебного процесса нет"
        val a = assistant(calendar = false)
        for (q in listOf("что завтра", "некст", "до скольки сегодня")) assertContains(a.ask(q).plain, warning, message = q)
        assertContains(a.ask("где Кашин").plain, warning)
        assertFalse(warning in a.ask("какие предметы").plain)
        assertFalse(warning in assistant().ask("что завтра").plain)
    }

    @Test
    fun `графика группы не нашлось – предупреждает, а не считает день обычным молча`() {
        // Запрос прошёл, а графика нет: так выглядят и техработы МАДИ.
        val a = assistant(graph = false)
        for (q in listOf("что завтра", "где Кашин")) assertContains(a.ask(q).plain, "Графика учебного процесса нет", message = q)
    }

    @Test
    fun `страница техработ вместо расписания – отвечает снимком, а не «пар нет»`() {
        val a = assistant(live = WeekSchedule(emptyList()))
        assertContains(a.ask("что завтра").plain, "115л")
        assertContains(a.ask("некст").plain, "сохранено 12 октября в 03:30")
    }

    @Test
    fun `расписания нет нигде – так и говорит, а каникулы знает по графику`() {
        val a = assistant(night = null, live = WeekSchedule(emptyList()))
        for (q in listOf("что завтра", "некст", "какие предметы", "когда физика", "до скольки сегодня", "окна завтра", "кто ведёт матан", "неделя")) {
            assertContains(a.ask(q).plain, "сейчас не загружается", message = q)
        }
        assertContains(a.ask("когда каникулы").plain, "с 25 января")
    }

    @Test
    fun `предметы чужой группы – из её расписания`() {
        val a = assistant()
        assertContains(a.ask("когда матан у 2бас1", group = null).plain, "15:35–17:05")
        assertContains(a.ask("когда матан у 2бас1", group = GroupRef("2бАС2", 2)).plain, "15:35–17:05")
    }

    @Test
    fun `пока вектора базы не готовы, случайное совпадение слов – не ответ`() {
        // Модель есть, но база ещё не посчитана: оценки BM25 в другой шкале.
        val a = assistant(embedder = Silent, indexed = false)
        val r = a.ask("обучении слонов танцам")
        assertFalse("личном кабинете" in r.plain, r.plain)
        assertEquals("kb:7", r.options.last().ask)
    }

    @Test
    fun `сбой модели не роняет ответ`() {
        assertContains(assistant(embedder = Silent).ask("сбой: справку об обучении").options.map { it.ask }, "kb:7")
    }

    private object Silent : Embedder {
        override fun query(text: String): FloatArray = if (text.startsWith("сбой")) error("ONNX") else FloatArray(2)
        override fun document(text: String) = FloatArray(2)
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
    fun `в лог идёт вопрос и чем кончилось, но не кто спросил`() {
        val a = assistant()
        fun line(q: String, group: GroupRef? = own, source: String = "private", choiceOf: String? = null) = captureLog("AssistantQuestions") {
            runBlocking { a.reply(Ask(q, group, source = source, choiceOf = choiceOf)) }
        }.map { l -> l.mapValues { it.value.jsonPrimitive.content } }

        val known = line("что завтра").single()
        assertEquals(listOf("что завтра", "DAY", "rules", "answered", "private"), listOf("question", "intent", "foundBy", "outcome", "source").map(known::get))
        assertFalse(known.values.any { "2бАС1" in it }, "$known")
        assertEquals("no_group", line("что завтра", group = null).single()["outcome"])
        assertEquals("not_found", line("расписание 9бас7").single()["outcome"])
        assertEquals("choice", line("расписание 2бас").single()["outcome"])
        assertEquals("unknown", line("секретная просьба").single()["outcome"])
        line("kb:7", choiceOf = "нужна бумага, что я учусь").single().let { assertEquals("7" to "нужна бумага, что я учусь", it["entry"] to it["choiceOf"]) }
        assertEquals("inline", line("что завтра", source = "inline").single()["source"])
        // Пока человек набирает вопрос в строке ввода, в лог ничего не идёт.
        assertEquals(emptyList(), captureLog("AssistantQuestions") { runBlocking { a.reply(Ask("что завтра", own, source = "inline", preview = true)) } })
        assertEquals(emptyList(), line("спасибо"))
        assertEquals(
            "напиши [имя] на [почта] или [номер], [ссылка] зачётка [номер], 2бАС1 16.10.2026",
            scrub("напиши @ivan_1 на ivan.p@mail.ru или +7 (916) 123-45-67, https://vk.com/id1 зачётка 123456, 2бАС1 16.10.2026"),
        )
        // Обрезка посреди адреса не должна оставить его начало.
        assertFalse("ivan" in scrub("а".repeat(290) + " ivan.petrov@mail.ru"))
        assertEquals("[почта] [номер] [номер] 2бАС12 16.10.2026", scrub("иван@почта.рф +7.916.123.45.67 916.123.45.67 2бАС12 16.10.2026"))
        assertEquals("тир [номер] [номер]", scrub("тир +44.20.7946.0958 +44 (20) 7946-0958"))
        assertEquals("[номер] 16.10.2026", scrub("+44.20.7946.0958 16.10.2026"))
        assertEquals("[номер] 16.10.2026.", scrub("44 20 7946 0958 16.10.2026."))
        assertEquals("[номер]", scrub("+44 20 12.10.2026"))
        assertEquals("[почта]", scrub("a@b" + ".a".repeat(2046)))
        assertEquals("помоги [ссылка]", scrub("помоги https://user@example.com:8443/reset?token=secret"))
        assertEquals("помоги ([ссылка]),когда пары?", scrub("помоги (https://user@example.com/a(b)c?token=secret),когда пары?"))
        assertEquals("помоги [ссылка]", scrub("помоги https://example.org/a(b)секрет?token=secret"))
        assertEquals("([ссылка]),и [ссылка]", scrub("(https://a.ru),и https://b.ru/?token=secret"))
        assertEquals("помоги [ссылка]:когда пары? [ссылка]", scrub("помоги madi.ru:когда пары? vk.com:8080/x"))
        assertEquals("это [ссылка] и [ссылка], [ссылка]. [почта]", scrub("это vk.com/ivanov?w=1 и madi.ru, сайт.рф. ivan.petrov@mail.ru"))
        assertEquals("[имя] [ссылка] [ссылка] [ссылка]", scrub("@иванов пример.онлайн/reset?token=secret пример.рф/a?token=b сайт.онлайн"))
        assertEquals("помоги [ссылка] [ссылка] [ссылка]", scrub("помоги example.edu#/reset?token=secret example.edu?%74oken=secret example.edu#!/a"))
        assertEquals("[ссылка] [ссылка] [ссылка]", scrub("ivan.petrov+example.edu?token=secret@example.com example.edu#?token=secret url=vk.com/ivanov"))
        assertEquals("[почта]", scrub("ivan.petrov+spam@example.edu"))
        for (q in listOf("где Иванов И.А. завтра", "что 16.10 в 2бАС1", "пары с 9.55 до 11.25", "ауд.349", "где John.Smith", "где Иванов.Когда пара?", "где Иванов.Когда??")) assertEquals(q, scrub(q))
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
