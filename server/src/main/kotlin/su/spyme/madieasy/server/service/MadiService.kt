package su.spyme.madieasy.server.service

import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import java.util.concurrent.ConcurrentHashMap
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.Instant
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.serialization.Serializable
import kotlinx.serialization.serializer
import su.spyme.madieasy.data.model.*
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.data.network.MadiApiException
import su.spyme.madieasy.data.network.MadiNetworkException
import su.spyme.madieasy.data.parser.CalendarParser
import su.spyme.madieasy.data.parser.CurriculumParser
import su.spyme.madieasy.data.parser.ExamScheduleParser
import su.spyme.madieasy.data.parser.ScheduleParser
import su.spyme.madieasy.data.parser.TeacherScheduleParser
import su.spyme.madieasy.data.parser.WeekCalendarParser
import su.spyme.madieasy.data.repository.findGroupCalendar
import su.spyme.madieasy.server.cache.CacheService
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/**
 * Серверная обёртка над [MadiApi] с in-memory кэшем уже распарсенных
 * данных. Все публичные методы возвращают модели из `:shared` — их сразу
 * можно сериализовать в JSON и отдать клиенту.
 *
 * Каждый запрос к raspisanie.madi.ru снимается таймером
 * `madi_upstream_seconds{task,outcome}` — отсюда дашборд «MADI upstream»
 * строит latency и долю ошибок по каждому эндпоинту. Таймер обёрнут
 * вокруг `loader` у `cache.getOrLoad`, поэтому попадания в кэш не
 * портят гистограмму — считаются только реальные сетевые запросы.
 */
class MadiService(
    private val api: MadiApi,
    private val cache: CacheService,
    private val registry: MeterRegistry,
) {
    /**
     * Время последнего успешного запроса к МАДИ по каждой задаче, в
     * миллисекундах. На основе этого работает gauge
     * `madi_last_success_seconds{task}` – видно «возраст»
     * самых свежих данных, а алерт `MadiStale` срабатывает, если МАДИ
     * долго молчит. TTL кэша эту роль не закрывает: он лишь заставит
     * следующий запрос пойти в сеть, и если упадёт — мы и так получим
     * алерт о падении. А gauge даёт оператору один взгляд — и всё ясно.
     */
    private val lastSuccessMillis = ConcurrentHashMap<String, Long>()

    init {
        // Заранее регистрируем gauge на все известные task'и, чтобы
        // метрика существовала с самого старта. Иначе после деплоя
        // метрики не будет до первого реального запроса –
        // и это выглядит как сломанный мониторинг.
        val tasks = listOf(
            "groups", "schedule", "exams", "weekType", "weekCalendar",
            "calendarLevels", "calendarSelectors", "calendar",
            "curriculumLevels", "curriculumSelectors", "curriculum",
            "teachers", "teacherSchedule", "teacherExams",
        )
        // До первого успеха отсчитываем от старта, а не отдаём NaN: `NaN > порог`
        // всегда ложно, и если МАДИ недоступен с самого рестарта, MadiStale молчал бы.
        val startedAt = System.currentTimeMillis()
        tasks.forEach { task ->
            Gauge.builder("madi_last_success_seconds") {
                val ts = lastSuccessMillis[task] ?: startedAt
                (System.currentTimeMillis() - ts) / 1000.0
            }
                .tag("task", task)
                .description("Секунд с момента последнего успешного запроса к МАДИ по этой задаче")
                .register(registry)
        }
    }

    /**
     * Id групп, преподавателей и выбор графика приходят из запроса. Не
     * известное справочнику в МАДИ не отправляем: иначе перебор id превращался
     * в поток запросов к сайту университета и вытеснял из кэша настоящие
     * записи. Отвечаем тем же, что МАДИ отдал бы на такой id, — пустотой.
     * Справочник не загрузился (МАДИ лежит, кэша нет) — пропускаем как раньше.
     */
    // справочник групп живёт 12 ч, новая в МАДИ группа до его обновления видна пустой.
    private suspend fun known(check: suspend () -> Boolean): Boolean =
        try { check() } catch (_: MadiApiException) { true }

    // ---- Группы и расписание ----

    suspend fun getGroups(): List<Group> =
        cache.getOrLoad("groups", 12.hours, serializer()) {
            // Пустой справочник после 200 – сбой МАДИ, а не «групп нет»: иначе он осел бы в кэше
            // на 12 ч и любая группа считалась бы выдуманной. Ошибка включает прежний кэш и снимок.
            timedUpstream("groups") {
                ScheduleParser.parseGroups(api.getGroupsHtml()).ifEmpty { throw MadiApiException("Пустой список групп") }
            }
        }

    /**
     * Группа запроса по справочнику: МАДИ каждый год меняет id и отдаёт прежний другой группе,
     * поэтому решает имя, а [id] – подсказка. Имени нет (`#<id>` – webapp его ещё не узнал) – по id;
     * справочник при этом недоступен – id как есть, с пустым именем. null – такой группы нет.
     * @throws MadiApiException имя есть, а сверить его не с чем: под этим id могла быть уже другая.
     */
    suspend fun currentGroup(id: Int, name: String?): Group? {
        if (name.isNullOrBlank() || name.startsWith("#")) {
            val groups = try { getGroups() } catch (_: MadiApiException) { return Group(id, "") }
            return groups.firstOrNull { it.id == id }
        }
        val same = getGroups().filter { it.name == name }
        return same.firstOrNull { it.id == id } ?: same.firstOrNull()
    }

    // В ключе id вместе с именем: прежний id МАДИ отдаёт другой группе, а протухшая запись при
    // сбое живёт дальше. [group] – из справочника (getGroups, currentGroup), а не из запроса.
    private fun groupKey(kind: String, group: Group) = "$kind:${group.id}:${group.name}"

    suspend fun getSchedule(group: Group): WeekSchedule = getCachedSchedule(group).value

    /** [getSchedule] вместе с тем, когда МАДИ его отдал. [awaitFresh] – как в [CacheService.getCached]. */
    suspend fun getCachedSchedule(group: Group, awaitFresh: Boolean = false): CacheService.Cached<WeekSchedule> {
        // Настоящее расписание у группы пустым не бывает – так же считают приложение и webapp.
        return cache.getCached(groupKey("schedule", group), 30.minutes, serializer(), { it.days.isEmpty() }, awaitFresh) {
            timedUpstream("schedule") { ScheduleParser.parseSchedule(api.getScheduleHtml(group.id)) }
        }
    }

    /** Пустое расписание группы подтвердилось: МАДИ его снял, а не отдаёт страницу техработ. */
    fun isScheduleRemoved(group: Group): Boolean = cache.isEmptyConfirmed(groupKey("schedule", group))

    suspend fun getExamSchedule(group: Group): ExamScheduleState = getCachedExams(group).value

    /** [getExamSchedule] вместе с тем, удалось ли обновить: при сбое значение прежнее. [awaitFresh] – как в [CacheService.getCached]. */
    suspend fun getCachedExams(group: Group, awaitFresh: Boolean = false): CacheService.Cached<ExamScheduleState> =
        cachedExams(groupKey("exams", group), "exams", awaitFresh = awaitFresh) { api.getExamScheduleHtml(group.id) }

    private suspend fun cachedExams(
        key: String,
        task: String,
        teacherLayout: Boolean = false,
        awaitFresh: Boolean = false,
        html: suspend () -> String,
    ): CacheService.Cached<ExamScheduleState> {
        // «Нет данных» выходит и из страницы техработ: она стёрла бы известные экзамены.
        // Прямому ответу «информация не найдена» верим сразу – экзамены сняли.
        var notFound = false
        return cache.getCached(key, 30.minutes, serializer(), { it is ExamScheduleState.NoData && !notFound }, awaitFresh) {
            timedUpstream(task) {
                val page = html()
                notFound = page.contains("информация не найдена", ignoreCase = true)
                ExamScheduleParser.parse(page, teacherLayout)
            }
        }
    }

    suspend fun getWeekType(): WeekType {
        // Понедельник в ключе: тип недели меняется на границе недели, а кэш на 30 минут пережил бы её.
        // Внутри недели при сбое МАДИ остаётся прежнее значение этой же недели.
        return cache.getOrLoad(weekTypeCacheKey(), 30.minutes, serializer(), { it == WeekType.UNKNOWN }) {
            timedUpstream("weekType") { ScheduleParser.parseWeekType(api.getWeekType()) }
        }
    }

    /** Для напоминаний, бота и .ics: МАДИ не ответил – считаем сами, иначе вышли бы пары обеих недель. */
    suspend fun weekTypeOrFallback(): WeekType =
        runCatching { getWeekType() }.getOrNull()?.takeIf { it != WeekType.UNKNOWN } ?: fallbackWeekType(madiToday())

    suspend fun getWeekCalendar(): List<WeekCalendarEntry> =
        cache.getOrLoad("weekCalendar", 12.hours, serializer(), { it.isEmpty() }) {
            timedUpstream("weekCalendar") { WeekCalendarParser.parse(api.getWeekCalendarHtml()) }
        }

    // ---- Календарь учебного процесса ----

    suspend fun getCalendarLevels(): List<EducationLevel> =
        cache.getOrLoad("calendarLevels", 12.hours, serializer(), { it.isEmpty() }) {
            timedUpstream("calendarLevels") {
                CalendarParser.parseEducationLevels(api.getCalendarLevelsHtml())
            }
        }

    suspend fun getCalendarSelectors(levelId: Int): CalendarSelectors {
        // Уровни у МАДИ фиксированные, их же знает и парсер уровней.
        if (EducationLevel.fromId(levelId) == null) return CalendarSelectors(emptyList(), emptyList(), emptyList(), emptyList())
        return cache.getOrLoad("calendarSelectors:$levelId", 12.hours, serializer(), { it.years.isEmpty() }) {
            timedUpstream("calendarSelectors") {
                CalendarParser.parseSelectors(api.getCalendarSelectorsHtml(levelId))
            }
        }
    }

    suspend fun getCalendar(selection: CalendarSelection): AcademicCalendar? {
        // Пустые комбинации не кэшируются (ниже), так что без сверки каждая
        // выдуманная шла бы в МАДИ при каждом запросе.
        val valid = known {
            val s = getCalendarSelectors(selection.levelId)
            s.years.any { it.id == selection.yearId } && s.forms.any { it.id == selection.formId } &&
                s.specialties.any { it.id == selection.specialtyId } && selection.courseNo in s.courses
        }
        if (!valid) return null
        val key = "calendar:${selection.levelId}:${selection.yearId}:${selection.formId}:${selection.specialtyId}:${selection.courseNo}"
        val isEmpty = { c: AcademicCalendar -> c.semesters.isEmpty() && c.meta.standard.isEmpty() }
        val result = cache.getOrLoad(key, 12.hours, serializer(), isEmpty) {
            timedUpstream("calendar") {
                val html = api.getCalendarHtml(
                    levelId = selection.levelId,
                    yearId = selection.yearId,
                    formId = selection.formId,
                    specialtyId = selection.specialtyId,
                    courseNo = selection.courseNo,
                )
                CalendarParser.parseCalendar(html) ?: AcademicCalendar(
                    meta = CalendarMeta("", "", "", "", 0, null, null),
                    holidays = emptyList(),
                    semesters = emptyList(),
                )
            }
        }
        // На несуществующие комбинации (например, годы, которых ещё нет)
        // МАДИ отдаёт пустую страницу. Эту пустоту в кэше не держим,
        // чтобы следующая попытка снова пошла в МАДИ — вдруг данные
        // появились или пользователь выбрал что-то осмысленное.
        if (isEmpty(result)) {
            cache.invalidate(key)
            return null
        }
        return result
    }

    /**
     * График группы, подобранный по её имени — как автонастройка в
     * приложении. Выбор держим в кэше отдельно: пустые годы [getCalendar]
     * не кэширует, и без этого каждый запрос заново ходил бы за ними в МАДИ.
     * Сбой сети до кэша не доходит — исключение летит наверх.
     */
    suspend fun getGroupCalendar(groupName: String): AcademicCalendar? {
        val key = "groupCalendar:$groupName"
        val selection = cache.getOrLoad(key, 12.hours, serializer<List<CalendarSelection>>()) {
            // Во время техработ график не находится: прежний выбор этим не затираем. Срок полный –
            // у групп без графика поиск каждый раз стоил бы нескольких запросов.
            listOfNotNull(findGroupCalendar(groupName, ::getCalendarSelectors, ::getCalendar))
                .ifEmpty { cache.peek(key, serializer<List<CalendarSelection>>()).orEmpty() }
        }.firstOrNull() ?: return null
        return getCalendar(selection)
    }

    // ---- Учебный план (curriculum) ----

    suspend fun getCurriculumLevels(): List<EducationLevel> =
        cache.getOrLoad("curriculumLevels", 12.hours, serializer(), { it.isEmpty() }) {
            timedUpstream("curriculumLevels") {
                // HTML здесь точно такой же, как у уровней календаря, —
                // удобно переиспользовать тот же парсер.
                CalendarParser.parseEducationLevels(api.getCurriculumLevelsHtml())
            }
        }

    suspend fun getCurriculumSelectors(levelId: Int): CurriculumSelectors {
        if (EducationLevel.fromId(levelId) == null) return CurriculumSelectors(emptyList(), emptyList(), emptyList(), emptyList())
        return cache.getOrLoad("curriculumSelectors:$levelId", 12.hours, serializer(), { it.years.isEmpty() }) {
            timedUpstream("curriculumSelectors") {
                CurriculumParser.parseSelectors(api.getCurriculumSelectorsHtml(levelId))
            }
        }
    }

    suspend fun getCurriculum(selection: CurriculumSelection): Curriculum? {
        val valid = known {
            val s = getCurriculumSelectors(selection.levelId)
            s.years.any { it.id == selection.yearId } && s.forms.any { it.id == selection.formId } &&
                s.specialties.any { it.id == selection.specialtyId } &&
                s.courses.any { it.id == selection.crsNo && it.displayName == selection.crsSem }
        }
        if (!valid) return null
        val key = "curriculum:${selection.levelId}:${selection.yearId}:${selection.formId}:${selection.specialtyId}:${selection.crsNo}:${selection.crsSem}"
        val isEmpty = { c: Curriculum -> c.disciplines.isEmpty() && c.meta.standard.isEmpty() }
        val result = cache.getOrLoad(key, 12.hours, serializer(), isEmpty) {
            timedUpstream("curriculum") {
                val html = api.getCurriculumHtml(
                    levelId = selection.levelId,
                    yearId = selection.yearId,
                    formId = selection.formId,
                    specialtyId = selection.specialtyId,
                    crsNo = selection.crsNo,
                    crsSem = selection.crsSem,
                )
                CurriculumParser.parseCurriculum(html) ?: Curriculum(
                    meta = CurriculumMeta("", "", "", "", "", 0),
                    disciplines = emptyList(),
                )
            }
        }
        if (isEmpty(result)) {
            cache.invalidate(key)
            return null
        }
        return result
    }

    // ---- Преподаватели ----

    // Список преподавателей и текущий год/семестр приходят одной формой,
    // поэтому и кэшируются одной записью.
    @Serializable
    internal data class TeacherDirectory(val teachers: List<Teacher>, val term: AcademicTerm)

    private suspend fun teacherDirectory(): TeacherDirectory =
        cache.getOrLoad("teachers", 12.hours, serializer(), { it.teachers.isEmpty() }) {
            timedUpstream("teachers") {
                val html = api.getTeacherListHtml()
                TeacherDirectory(
                    teachers = TeacherScheduleParser.parseTeacherList(html),
                    term = TeacherScheduleParser.parseCurrentTerm(html),
                )
            }
        }

    suspend fun getTeachers(): List<Teacher> = teacherDirectory().teachers

    // Имя для МАДИ — только из справочника: кэш держится по id, и чужое имя из
    // запроса положило бы под этот id ответ на другого человека. Id не из
    // справочника в МАДИ не ходит вовсе (см. [known]).
    suspend fun getTeacherSchedule(prId: Int): TeacherSchedule = getCachedTeacherSchedule(prId).value

    suspend fun getCachedTeacherSchedule(prId: Int): CacheService.Cached<TeacherSchedule> {
        val directory = teacherDirectory()
        val term = directory.term
        val name = directory.teachers.firstOrNull { it.id == prId }?.name
            ?: return CacheService.Cached(TeacherSchedule(days = emptyList()), null, false)
        return cache.getCached("teacherSchedule:$prId:${term.yearId}:${term.semNo}", 30.minutes, serializer(), { it.days.isEmpty() }) {
            timedUpstream("teacherSchedule") {
                TeacherScheduleParser.parseSchedule(
                    api.getTeacherScheduleHtml(prId, name, term.yearId, term.semNo),
                ) ?: TeacherSchedule(days = emptyList())
            }
        }
    }

    suspend fun getTeacherExams(prId: Int): ExamScheduleState {
        val directory = teacherDirectory()
        val term = directory.term
        val name = directory.teachers.firstOrNull { it.id == prId }?.name
            ?: return ExamScheduleState.NoData
        // У преподавательской таблицы своя раскладка колонок: без флага в «дисциплину» попадает группа.
        return cachedExams("teacherExams:$prId:${term.yearId}:${term.semNo}", "teacherExams", teacherLayout = true) {
            api.getTeacherExamScheduleHtml(prId, name, term.yearId, term.semNo)
        }.value
    }

    /**
     * Оборачивает реальный сетевой запрос к МАДИ, чтобы гистограмма
     * `madi_upstream_seconds_bucket{task,outcome}` показывала именно
     * сетевые тайминги, без попаданий в кэш. Значения `outcome`:
     *
     * - `ok` — ответ получен, парсер отработал нормально.
     * - `network_error` — `MadiNetworkException` (отказ соединения,
     *   DNS, TLS, таймаут чтения). Отделено от общего `error`, потому
     *   что МАДИ периодически отваливается и это известное состояние.
     * - `error` — любая другая ошибка, включая баги парсера.
     */
    private suspend inline fun <T> timedUpstream(task: String, block: () -> T): T {
        val sample = Timer.start(registry)
        return try {
            val result = block()
            sample.stop(registry.timer("madi_upstream_seconds", "task", task, "outcome", "ok"))
            lastSuccessMillis[task] = System.currentTimeMillis()
            result
        } catch (e: MadiNetworkException) {
            sample.stop(registry.timer("madi_upstream_seconds", "task", task, "outcome", "network_error"))
            throw e
        } catch (e: Throwable) {
            sample.stop(registry.timer("madi_upstream_seconds", "task", task, "outcome", "error"))
            throw e
        }
    }
}

/**
 * С какого времени расписание показывать как сохранённое; null – свежее. Живёт оно в кэше полчаса:
 * заметно старше – значит, МАДИ не отвечает, даже если сбоя ещё не было.
 */
internal fun CacheService.Cached<*>.savedAt(now: Instant): Instant? =
    loadedAt?.let(Instant::fromEpochMilliseconds)?.takeIf { failed || now - it > 1.hours }

/** Ключ кэша типа недели – понедельник текущей московской недели. */
internal fun weekTypeCacheKey(): String {
    val today = madiToday()
    return "weekType:${today.minus(today.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY)}"
}
