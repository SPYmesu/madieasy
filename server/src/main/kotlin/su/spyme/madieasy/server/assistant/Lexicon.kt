package su.spyme.madieasy.server.assistant

import kotlin.math.abs

/** Что значит слово вопроса о расписании. */
internal enum class Word {
    TODAY, TOMORROW, AFTER_TOMORROW, YESTERDAY, BEFORE_YESTERDAY, EVE,
    MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY, SATURDAY, SUNDAY,
    NOW, NEXT, NEAREST, LATER, THROUGH, DAY, WEEK, WITHOUT, UNTIL, SINCE, IN,
    PAIR, SCHEDULE, WHERE, ROOM, WHO, WHEN, HOW_MANY, WHAT, WHICH, TIME, LEFT, START, END,
    WINDOW, EXAM, VACATION, BELL, FREE, SUBJECTS, WEEK_TYPE, WEATHER, LECTURE, PRACTICE, LAB, HELP,
    FIRST, SECOND, THIRD, FOURTH, FIFTH, SIXTH, SEVENTH, EIGHTH, LAST,
    /** «а», «же», «у нас», «скажи» – на смысл не влияет. */
    FILLER,
}

internal val WEEKDAY_WORDS = listOf(Word.MONDAY, Word.TUESDAY, Word.WEDNESDAY, Word.THURSDAY, Word.FRIDAY, Word.SATURDAY, Word.SUNDAY)
internal val ORDINAL_WORDS = listOf(Word.FIRST, Word.SECOND, Word.THIRD, Word.FOURTH, Word.FIFTH, Word.SIXTH, Word.SEVENTH, Word.EIGHTH)

/** Слова расписания со сленгом и сокращениями. «*» – любое окончание. */
internal object Lexicon {

    private val source = mapOf(
        Word.TODAY to "сегодня сегодняшн* сег сегодн сегод сёдня севодня",
        Word.TOMORROW to "завтра завтрашн* зав завт завтр зафтра завтро",
        Word.AFTER_TOMORROW to "послезавтра послезавтрашн* послезав послезафтра пз",
        Word.YESTERDAY to "вчера вчерашн*",
        Word.BEFORE_YESTERDAY to "позавчера",
        Word.EVE to "накануне",
        Word.MONDAY to "понедельник* пн пон понед",
        Word.TUESDAY to "вторник* вт втор",
        Word.WEDNESDAY to "среда среду среды среде средам ср сред",
        Word.THURSDAY to "четверг* чт четв",
        Word.FRIDAY to "пятниц* пт пятн",
        Word.SATURDAY to "суббот* сб субб",
        Word.SUNDAY to "воскресень* вс воскр",
        Word.NOW to "сейчас щас ща счас сичас идёт идут текущ* данный",
        Word.NEXT to "следующ* след некст next некс",
        Word.NEAREST to "ближайш*",
        Word.LATER to "потом после дальше далее затем позже",
        Word.THROUGH to "через",
        Word.DAY to "день дня дни дней дню",
        Word.WEEK to "недел*",
        Word.WITHOUT to "без",
        Word.UNTIL to "до",
        Word.SINCE to "с со",
        Word.IN to "в во к ко на по",
        Word.PAIR to "пара пары пару паре пар парой парам парах урок урока уроки уроков занятие занятия занятий",
        Word.SCHEDULE to "расписание расписания расписанию расписанье расп распис расписон расписос",
        Word.WHERE to "где куда",
        Word.ROOM to "каб кабинет* ауд аудитор* кабик",
        Word.WHO to "кто кого ведёт ведут читает препод* преподавател* учител*",
        Word.WHEN to "когда кагда",
        Word.HOW_MANY to "сколько скольки скольких скока скок скоко",
        Word.WHAT to "что чо че чё шо чего што чо-то",
        Word.WHICH to "какой какая какое какие каком какую",
        Word.TIME to "время времени",
        Word.LEFT to "осталось остался осталас",
        Word.START to "начало начал* начина* начнётся начнутся начн*",
        Word.END to "конец конца кончится кончатся кончается кончаются законч* заканчив* окончани*",
        Word.WINDOW to "окно окна окон окном окошк* перерыв*",
        Word.EXAM to "экз экзы экза экзамен* сессия сессии сессию сесия сессией",
        Word.VACATION to "каникул* каникул каны",
        Word.BELL to "звонок звонка звонков звонк*",
        Word.FREE to "свободн* выходн*",
        Word.SUBJECTS to "предметы предметов дисциплины дисциплин",
        Word.WEEK_TYPE to "числител* знаменател* числ знам чётн* нечётн*",
        Word.WEATHER to "погод* прогноз* дожд* градус* температур* снег",
        Word.LECTURE to "лекци* лек лекц лекций",
        Word.PRACTICE to "семинар* сем практическ*",
        Word.LAB to "лаб лаба лабы лабу лабе лабораторн* лабор лабораторка лабораторки",
        Word.HELP to "помощь помоги умеешь хелп help команды",
        Word.FIRST to "первая первой первую первое первые 1-я 1я 1-й 1-ю",
        Word.SECOND to "вторая второй вторую вторые 2-я 2я 2-й 2-ю",
        Word.THIRD to "третья третьей третью третьи 3-я 3я 3-й 3-ю",
        Word.FOURTH to "четвёртая четвёртой четвёртую 4-я 4я 4-й 4-ю",
        Word.FIFTH to "пятая пятой пятую 5-я 5я 5-й 5-ю",
        Word.SIXTH to "шестая шестой шестую 6-я 6я 6-й 6-ю",
        Word.SEVENTH to "седьмая седьмой седьмую 7-я 7я 7-й 7-ю",
        Word.EIGHTH to "восьмая восьмой восьмую 8-я 8я 8-й 8-ю",
        Word.LAST to "последняя последней последнюю",
        Word.FILLER to "а и же ну у нас меня мне мой моя мои моё наш наша наше наши нашей нам там тут это этой эту этот эта эти то " +
            "будет будут есть ли бы скажи скажите подскажи подскажите покажи покажите дай дайте пж плиз пожалуйста плз " +
            "привет бот вообще какое-то или я мы или группа группы группе ещё еще уже стоит проходит проходят весь вся всю целиком",
    )

    private val exact = HashMap<String, Word>()
    private val stems = ArrayList<Pair<String, Word>>()

    init {
        for ((word, forms) in source) for (raw in forms.split(' ')) {
            val form = raw.replace('ё', 'е')
            if (form.endsWith('*')) stems += form.dropLast(1) to word else exact.putIfAbsent(form, word)
        }
    }

    /** Настоящие слова в одной букве от слов расписания: опечаткой их считать нельзя. */
    private val notTypos = setOf(
        "завтрак", "завтрака", "среди", "пятно", "пятна", "поток", "потока", "пятый", "зачет", "зачета", "зачеты",
        "оценка", "оценки", "дождаться", "начальник", "начальника", "начать",
    )

    fun find(token: String): Word? = exact[token] ?: stem(token)?.second

    /** Основа, по которой узнали слово, если это не точная форма: у «Неделькина» – «недел». */
    fun stemOf(token: String): String? = if (token in exact) null else stem(token)?.first

    private fun stem(token: String) = stems.firstOrNull { token.startsWith(it.first) && token !in notTypos }

    /** Слово с опечаткой: одна правка, в длинном – две. Короткие не трогаем: там правка – уже другое слово. */
    fun guess(token: String): Word? {
        if (token.length < 5 || token in notTypos || token.any { it.isDigit() }) return null
        val allowed = if (token.length >= 8) 2 else 1
        val whole = exact.entries.filter { it.key.length >= 5 }.map { distance(token, it.key) to it.value }
        val byStem = stems.filter { it.first.length >= 5 && token.length >= it.first.length }
            .map { distance(token.take(it.first.length), it.first) to it.second }
        return (whole + byStem).filter { it.first <= allowed }.minByOrNull { it.first }?.second
    }
}

/** Число правок между словами; соседние буквы, набранные не в том порядке, – одна правка. */
internal fun distance(a: String, b: String): Int {
    if (abs(a.length - b.length) > 2) return 3
    val d = Array(a.length + 1) { i -> IntArray(b.length + 1) { j -> if (i == 0) j else if (j == 0) i else 0 } }
    for (i in 1..a.length) for (j in 1..b.length) {
        d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
        if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) d[i][j] = minOf(d[i][j], d[i - 2][j - 2] + 1)
    }
    return d[a.length][b.length]
}

private val SHORT_ENDINGS = setOf("", "а", "у", "е", "ы", "и", "ой", "ою", "я", "ю", "ей")

/** Подходит ли слово под сокращение: у коротких – только падежи («прогу», но не «прогул»), у прочих до трёх букв. */
internal fun fitsAlias(token: String, short: String): Boolean = token.startsWith(short) &&
    if (short.length <= 4) token.removePrefix(short) in SHORT_ENDINGS else token.length <= short.length + 3

/**
 * Предметы, как их называют студенты: начало слова ([fitsAlias]) → как
 * предмет пишется в расписании. Справа – начала слов названия, варианты через «|», берётся первый подошедший.
 */
internal val SUBJECT_ALIASES: List<Pair<String, String>> = listOf(
    "матан" to "математическ анализ|математик", "вышмат" to "математическ анализ|математик", "вышк" to "математическ анализ|математик",
    "мат" to "математик|математическ анализ", "матеш" to "математик|математическ анализ", "матем" to "математик|математическ анализ", "математик" to "математик|математическ анализ",
    "линал" to "линейн алгебр|алгебр", "дискр" to "дискретн", "тервер" to "вероятност", "теорвер" to "вероятност", "матстат" to "статистик",
    "физр" to "физическ культур", "физкульт" to "физическ культур", "физ" to "физик", "физик" to "физик", "хим" to "хими", "хими" to "хими",
    "инглиш" to "иностранн|английск", "англ" to "иностранн|английск", "английск" to "иностранн|английск", "инъяз" to "иностранн",
    "иняз" to "иностранн", "немецк" to "немецк|иностранн", "начерт" to "начертательн", "инжграф" to "инженерн график", "черчен" to "график",
    "термех" to "теоретическ механик", "теормех" to "теоретическ механик", "сопромат" to "сопротивлен материал", "материалк" to "материаловед",
    "прог" to "программирован", "программир" to "программирован", "инф" to "информатик", "информ" to "информатик", "информатик" to "информатик",
    "ист" to "истори", "истори" to "истори", "филос" to "философи", "философи" to "философи", "эконом" to "экономик", "экономик" to "экономик",
    "правовед" to "правоведен", "право" to "прав", "бжд" to "безопасност жизнедеятельност", "электротех" to "электротехник",
    "геодез" to "геодези", "метролог" to "метролог", "маркетинг" to "маркетинг", "логистик" to "логистик", "эколог" to "экологи",
    "культуролог" to "культурологи", "гидравлик" to "гидравлик",
)
