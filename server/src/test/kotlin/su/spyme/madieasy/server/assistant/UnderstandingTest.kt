package su.spyme.madieasy.server.assistant

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.server.rollcall.GroupRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

private const val PHYSICS = "Физика"
private const val MATAN = "Математический анализ"

class UnderstandingTest {

    // Понедельник.
    private val today = LocalDate(2026, 10, 12)
    private fun day(shift: Int) = today.plus(shift, DateTimeUnit.DAY)
    private val as1 = GroupRef("2бАС1", 1)
    private val known = Known(
        listOf(as1, GroupRef("2бАС2", 2), GroupRef("1бЗСн", 3), GroupRef("3бИТСн1", 4)),
        listOf("Кашин А.В.", "Кашина О.И.", "Строганов В.Ю.", "Зая П.П.", "Московский Р.Р.", "Неделькин А.А.", "Субботин П.А.", "Мехов С.С."),
        listOf(PHYSICS, MATAN, "Элективные дисциплины по физической культуре и спорту", "Иностранный язык", "Теоретическая механика", "Пропедевтический курс физики"),
    )

    /** Фраза → смысл; поля, о которых фраза молчит, остаются пустыми. */
    private val table: List<Pair<String, Meaning>> = listOf(
        "что завтра?" to Meaning(Intent.DAY, day(1)),
        "следующая пара" to Meaning(Intent.NEXT),
        "когда физика?" to Meaning(Intent.WHEN, subject = PHYSICS),
        "где Кашин в среду?" to Meaning(Intent.TEACHER, day(2), teacher = "Кашин"),
        "расписание 2бАС1 на пятницу" to Meaning(Intent.DAY, day(4), group = as1),
        "числитель или знаменатель?" to Meaning(Intent.WEEK_TYPE),
        // Сленг и сокращения.
        "чо зафтра" to Meaning(Intent.DAY, day(1)),
        "некст пара" to Meaning(Intent.NEXT),
        "матан когда" to Meaning(Intent.WHEN, subject = MATAN),
        "экзы" to Meaning(Intent.EXAMS),
        // Совсем коротко.
        "зав" to Meaning(Intent.DAY, day(1)),
        "некст" to Meaning(Intent.NEXT),
        "каб" to Meaning(Intent.ROOM),
        "кашин пт" to Meaning(Intent.TEACHER, day(4), teacher = "Кашин"),
        "физ где" to Meaning(Intent.ROOM, subject = PHYSICS),
        "?" to Meaning(Intent.HELP),
        // Опечатки.
        "расписнаие на зватра" to Meaning(Intent.DAY, day(1)),
        "следущая пара" to Meaning(Intent.NEXT),
        "когда физека" to Meaning(Intent.WHEN, subject = PHYSICS),
        "где строганав" to Meaning(Intent.TEACHER, teacher = "Строганов"),
        // Английская раскладка.
        "pfdnhf" to Meaning(Intent.DAY, day(1)),
        "xnj pfdnhf?" to Meaning(Intent.DAY, day(1)),
        "hfcgbcfybt 2,fc1 yf gznybwe" to Meaning(Intent.DAY, day(4), group = as1),
        "c," to Meaning(Intent.DAY, day(5)),
        "next" to Meaning(Intent.NEXT),
        // Дни и время.
        "расписание на неделю" to Meaning(Intent.WEEK),
        "пары на следующей неделе" to Meaning(Intent.WEEK, day(7)),
        "во сколько завтра пары" to Meaning(Intent.START, day(1)),
        "к скольки завтра" to Meaning(Intent.START, day(1)),
        "до скольки сегодня" to Meaning(Intent.END, day(0)),
        "окна в среду" to Meaning(Intent.WINDOWS, day(2)),
        "сколько пар завтра" to Meaning(Intent.COUNT, day(1)),
        "в какой аудитории физика?" to Meaning(Intent.ROOM, subject = PHYSICS),
        "кто ведёт матан?" to Meaning(Intent.TEACHER_OF, subject = MATAN),
        "когда лаба?" to Meaning(Intent.WHEN, type = LessonType.LAB),
        "сколько до конца пары?" to Meaning(Intent.LEFT),
        "третья пара завтра" to Meaning(Intent.PAIR, day(1), pair = 3),
        "3 пара завтра" to Meaning(Intent.PAIR, day(1), pair = 3),
        "последняя пара в пт" to Meaning(Intent.PAIR, day(4), pair = LAST_PAIR),
        "звонки" to Meaning(Intent.BELLS),
        "когда каникулы?" to Meaning(Intent.VACATION),
        "дни без пар" to Meaning(Intent.FREE_DAYS),
        "дни без пар на следующей неделе" to Meaning(Intent.FREE_DAYS, day(7), week = true),
        "какие предметы?" to Meaning(Intent.SUBJECTS),
        "погода" to Meaning(Intent.WEATHER),
        "какая сейчас неделя" to Meaning(Intent.WEEK_TYPE),
        "какая сейчас пара" to Meaning(Intent.NOW),
        // Даты.
        "24.10" to Meaning(Intent.DAY, day(12)),
        "пары 24 октября" to Meaning(Intent.DAY, day(12)),
        "что 15 числа" to Meaning(Intent.DAY, day(3)),
        "15.01 пары" to Meaning(Intent.DAY, LocalDate(2027, 1, 15)),
        "расписание через неделю" to Meaning(Intent.DAY, day(7)),
        "погода через месяц" to Meaning(Intent.WEATHER, LocalDate(2026, 11, 12)),
        "что через два дня" to Meaning(Intent.DAY, day(2)),
        "в следующую пятницу" to Meaning(Intent.DAY, day(11)),
        "в понедельник" to Meaning(Intent.DAY, day(0)),
        "послезавтра" to Meaning(Intent.DAY, day(2)),
        // Группы, фамилии и предметы.
        "2 бас 1 завтра" to Meaning(Intent.DAY, day(1), group = as1),
        "9бас7" to Meaning(Intent.DAY, unknownGroup = "9бас7"),
        "расписание Московского" to Meaning(Intent.TEACHER, teacher = "Московский"),
        "где Кашина" to Meaning(Intent.TEACHER, teacher = "Кашина"),
        "когда у Кашиной пары" to Meaning(Intent.TEACHER, teacher = "Кашина"),
        "когда физра" to Meaning(Intent.WHEN, subject = "Элективные дисциплины по физической культуре и спорту"),
        "где инглиш завтра" to Meaning(Intent.ROOM, day(1), subject = "Иностранный язык"),
        "когда химия" to Meaning(Intent.WHEN, unknownSubject = "химия"),
        "экзамен по физике" to Meaning(Intent.EXAMS, subject = PHYSICS),
        "следующая лаба" to Meaning(Intent.WHEN, type = LessonType.LAB),
        "потом" to Meaning(Intent.NEXT),
        // Номер пары важнее «где», «кто» и «во сколько».
        "где третья пара" to Meaning(Intent.PAIR, pair = 3),
        "во сколько третья пара завтра" to Meaning(Intent.PAIR, day(1), pair = 3),
        "кто ведёт последнюю пару" to Meaning(Intent.PAIR, pair = LAST_PAIR),
        "во сколько первая пара завтра" to Meaning(Intent.START, day(1), pair = 1),
        // «Какой» и «неделя» рядом – ещё не вопрос о числителе.
        "какие пары на этой неделе" to Meaning(Intent.WEEK),
        "какое расписание на следующей неделе" to Meaning(Intent.WEEK, day(7)),
        "какая неделя" to Meaning(Intent.WEEK_TYPE),
        "через сколько пара" to Meaning(Intent.NEXT),
        "через сколько следующая пара" to Meaning(Intent.NEXT),
        "через сколько конец пары" to Meaning(Intent.LEFT),
        "какие предметы завтра" to Meaning(Intent.DAY, day(1)),
        "расписание Кашина" to Meaning(Intent.TEACHER, teacher = "Кашина", teacherAlso = listOf("Кашин")),
        "пары у Кашина" to Meaning(Intent.TEACHER, teacher = "Кашин"),
        "расписание Кашина О.И." to Meaning(Intent.TEACHER, teacher = "Кашина о.и", teacherAlso = listOf("Кашин о.и")),
        // «Теоретическая механика» есть, но спросили про человека.
        "где Мехов" to Meaning(Intent.TEACHER, teacher = "Мехов"),
        "когда механика" to Meaning(Intent.WHEN, subject = "Теоретическая механика"),
        "3пара завтра" to Meaning(Intent.PAIR, day(1), pair = 3),
        "где 1ая пара" to Meaning(Intent.PAIR, pair = 1),
        // О следующей паре – сразу всё.
        "где следующая пара" to Meaning(Intent.NEXT),
        "во сколько следующая пара" to Meaning(Intent.NEXT),
        "кто ведёт следующую пару" to Meaning(Intent.NEXT),
        "где следующая лаба" to Meaning(Intent.WHEN, type = LessonType.LAB),
        "окна у Кашина в среду" to Meaning(Intent.TEACHER, day(2), teacher = "Кашин"),
        "экзамен у Кашина" to Meaning(Intent.EXAMS, teacher = "Кашин"),
        "где Кашин А. С." to Meaning(Intent.TEACHER, teacher = "Кашин а.с"),
        "сколько до физики" to Meaning(Intent.WHEN, subject = PHYSICS),
        "что в среду через неделю" to Meaning(Intent.DAY, day(9)),
        "сколько пар физики на этой неделе" to Meaning(Intent.COUNT, subject = PHYSICS, week = true),
        "сколько лекций завтра" to Meaning(Intent.COUNT, day(1), type = LessonType.LECTURE),
        "сколько пар физики" to Meaning(Intent.WHEN, subject = PHYSICS),
        "когда закончится физика" to Meaning(Intent.WHEN, subject = PHYSICS),
        // Целая неделя – не один её день.
        "сколько пар на этой неделе" to Meaning(Intent.COUNT, week = true),
        "экзамены на следующей неделе" to Meaning(Intent.EXAMS, day(7), week = true),
        "окна на неделе" to Meaning(Intent.WINDOWS, week = true),
        "физика на следующей неделе" to Meaning(Intent.WHEN, day(7), subject = PHYSICS, week = true),
        "где Кашин на этой неделе" to Meaning(Intent.TEACHER, teacher = "Кашин", week = true),
        "погода на неделю" to Meaning(Intent.WEATHER, week = true),
        "в пятницу на следующей неделе" to Meaning(Intent.DAY, day(11)),
        // «Осталось» – не всегда до конца пары.
        "сколько осталось до каникул" to Meaning(Intent.VACATION),
        "сколько осталось до сессии" to Meaning(Intent.EXAMS),
        "сколько осталось до следующей пары" to Meaning(Intent.NEXT),
        "сколько осталось до конца пары" to Meaning(Intent.LEFT),
        "сколько осталось" to Meaning(Intent.LEFT),
        "что после завтра" to Meaning(Intent.DAY, day(2)),
        "расписание на ближайшую пятницу" to Meaning(Intent.DAY, day(4)),
        "ближайшая пара" to Meaning(Intent.NEXT),
        "прогноз на завтра" to Meaning(Intent.WEATHER, day(1)),
        // Фамилии, начинающиеся со слов расписания.
        "где Неделькин" to Meaning(Intent.TEACHER, teacher = "Неделькин"),
        "где Субботин в субботу" to Meaning(Intent.TEACHER, day(5), teacher = "Субботин"),
        "пары у Субботина" to Meaning(Intent.TEACHER, teacher = "Субботин"),
        "пары на неделе" to Meaning(Intent.WEEK),
    )

    @Test
    fun `фраза – смысл`() {
        val wrong = table.mapNotNull { (text, expected) ->
            val got = understand(text, known, today)
            if (got == expected.copy(complete = true)) null else "«$text»\n  ждали ${expected.copy(complete = true)}\n  вышло $got"
        }
        if (wrong.isNotEmpty()) fail(wrong.joinToString("\n", "Не так поняты ${wrong.size}:\n"))
    }

    @Test
    fun `вопросы не о расписании правила не присваивают`() {
        val foreign = listOf(
            "как получить справку?", "когда дадут стипендию", "где взять студенческий билет", "сколько стоит общежитие",
            "кто выдаёт пропуск в общагу", "как откосить от практики", "что будет, если завалить экзамен", "где завтрак",
            "долго ещё сидеть?", "что надеть?", "как пересдать физику", "wifi", "во сколько закрывается столовая", "что будет за прогулы", "когда матч", "какой курс",
        )
        assertEquals(emptyList(), foreign.filter { understand(it, known, today).complete })
    }

    private fun after(intent: Intent, date: LocalDate? = null, shown: Shown? = null, subject: String? = null, teacher: String? = null) =
        Dialog(Instant.DISTANT_PAST, intent, date, subject, teacher = teacher, shown = shown)

    private fun next(text: String, dialog: Dialog) = understand(text, known, today, dialog).also { assertTrue(it.complete, text) }

    @Test
    fun `продолжения листают то, что показано`() {
        val tomorrow = after(Intent.DAY, day(1))
        for (text in listOf("а после?", "а потом?", "а дальше?", "что потом")) assertEquals(day(2), next(text, tomorrow).date, text)
        assertEquals(day(0), next("а накануне", tomorrow).date)
        assertEquals(day(8), next("а через неделю", tomorrow).date)
        assertEquals(day(4), next("а в пятницу?", tomorrow).date)

        val shown = Shown(today, "11:35 - 13:05")
        val lesson = after(Intent.NEXT, today, shown)
        assertEquals(Intent.NEXT to shown, next("а потом?", lesson).let { it.intent to it.after })
        assertEquals(Intent.ROOM to shown, next("а где?", lesson).let { it.intent to it.about })
        assertEquals(Intent.TEACHER_OF to shown, next("а кто ведёт?", lesson).let { it.intent to it.about })
        assertEquals(Intent.WEEK to day(7), next("а потом?", after(Intent.WEEK, today)).let { it.intent to it.date })
    }

    @Test
    fun `новый день не меняет вопроса`() {
        assertEquals(Intent.WINDOWS to day(4), next("а в пятницу?", after(Intent.WINDOWS, day(2))).let { it.intent to it.date })
        assertEquals("Кашин" to day(3), next("а в четверг", after(Intent.TEACHER, day(2), teacher = "Кашин")).let { it.teacher to it.date })
        assertEquals(Intent.END to day(4), next("до скольки?", after(Intent.DAY, day(4))).let { it.intent to it.date })
        assertEquals(Intent.TEACHER_OF to PHYSICS, next("а физика?", after(Intent.TEACHER_OF, subject = MATAN)).let { it.intent to it.subject })
        assertEquals(Intent.DAY to day(4), next("а в пятницу?", after(Intent.WEEK, today)).let { it.intent to it.date })
        assertEquals(Intent.WEEK to day(7), next("а через неделю", after(Intent.WEEK, today)).let { it.intent to it.date })
        // Экзамены и тип недели тоже переспрашивают про другой день, а «что завтра» меняет тему.
        for (intent in listOf(Intent.EXAMS, Intent.WEEK_TYPE)) {
            assertEquals(intent to day(1), next("а завтра?", after(intent, today)).let { it.intent to it.date })
            assertEquals(Intent.DAY, next("что завтра", after(intent, today)).intent)
        }
        // Вопрос о названной другой группе пару и день прошлого ответа не берёт.
        val own = after(Intent.DAY, day(1), Shown(day(1), "08:15 - 09:45"))
        assertEquals(null to null, next("где пара 2бас2", own).let { it.date to it.about })
        assertEquals(null, next("до скольки у 2бас2", own).date)
        // Та же группа вопросов о другой группе и другом преподавателе.
        assertEquals(Triple(Intent.DAY, day(1), "2бАС2"), next("а у 2бас2?", after(Intent.DAY, day(1))).let { Triple(it.intent, it.date, it.group?.name) })
        assertEquals(Triple(Intent.DAY, null, "2бАС2"), next("расписание 2бас2", after(Intent.WINDOWS, day(1))).let { Triple(it.intent, it.date, it.group?.name) })
        val teacher = after(Intent.TEACHER, day(2), teacher = "Кашин")
        assertEquals("Субботин" to day(2), next("а Субботин?", teacher).let { it.teacher to it.date })
        for (text in listOf("а до скольки?", "а где?", "сколько пар?")) assertEquals(Triple(Intent.TEACHER, "Кашин", day(2)), next(text, teacher).let { Triple(it.intent, it.teacher, it.date) }, text)
        assertEquals(Intent.END to null, next("до скольки сегодня", teacher).let { it.intent to it.teacher })
        // Неделя – не её понедельник.
        val week = after(Intent.WEEK, today)
        assertEquals(Triple(Intent.END, today, true), next("до скольки?", week).let { Triple(it.intent, it.date, it.week) })
        assertEquals(Intent.ROOM to null, next("а где?", week).let { it.intent to it.date })
        assertEquals(Intent.PAIR to null, next("вторая пара", week).let { it.intent to it.date })
        assertEquals(Intent.DAY to day(9), next("а в среду через неделю", week).let { it.intent to it.date })
        // «Сейчас» – про сейчас, о чём бы ни говорили.
        for (text in listOf("где сейчас пара", "кто сейчас ведёт пару")) assertEquals(null to null, next(text, after(Intent.DAY, day(1), Shown(day(1), "08:15 - 09:45"))).let { it.date to it.about }, text)
        // Сдвиг в полном вопросе – от сегодня, а не от того, о чём говорили.
        assertEquals(day(2), next("погода через два дня", after(Intent.DAY, day(5))).date)
        assertEquals(day(2), next("а через два дня", after(Intent.WEEK, today)).date)
        assertEquals(Triple(Intent.COUNT, day(7), true), next("а на следующей неделе?", after(Intent.COUNT).copy(week = true)).let { Triple(it.intent, it.date, it.week) })
        // Полный вопрос прошлого не наследует.
        assertEquals(Intent.DAY to null, next("что завтра", after(Intent.WHEN, subject = PHYSICS)).let { it.intent to it.subject })
    }
}
