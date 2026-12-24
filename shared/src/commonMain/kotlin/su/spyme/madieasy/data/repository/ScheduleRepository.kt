package su.spyme.madieasy.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.datetime.LocalDate
import kotlin.concurrent.Volatile
import su.spyme.madieasy.data.model.*
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.data.network.MadiNetworkException
import su.spyme.madieasy.data.network.MadiApiException
import su.spyme.madieasy.data.network.ReserveApi
import su.spyme.madieasy.data.network.madiOrReserve
import su.spyme.madieasy.data.parser.ExamScheduleParser
import su.spyme.madieasy.data.parser.ScheduleParser
import su.spyme.madieasy.data.parser.WeekCalendarParser

/** МАДИ ответил пустым расписанием, а в кэше у этой группы оно непустое: кэш оставлен как есть. */
class EmptyScheduleException : Exception("МАДИ вернул пустое расписание")

class ScheduleRepository(
    private val api: MadiApi,
    private val dataStore: DataStore<Preferences>,
    private val reserve: ReserveApi? = null,
    private val nowMillis: () -> Long = { kotlinx.datetime.Clock.System.now().toEpochMilliseconds() },
) {
    companion object {
        private val SELECTED_SUBJECT = stringPreferencesKey("selected_subject")
        private val SELECTED_GROUP_ID = intPreferencesKey("selected_group_id")
        private val SELECTED_GROUP_NAME = stringPreferencesKey("selected_group_name")
        // Легаси-ключи старого заочного режима — читаются только при
        // миграции на единый субъект (см. migrateLegacySubject).
        private val EDUCATION_FORM = stringPreferencesKey("education_form")
        private val ZAOCH_GROUP = stringPreferencesKey("zaoch_group")
        private val CACHED_SCHEDULE = stringPreferencesKey("cached_schedule")
        private val CACHED_GROUPS = stringPreferencesKey("cached_groups")
        private val CACHED_GROUPS_AT = longPreferencesKey("cached_groups_at")
        // Столько же, сколько сервер держит список групп в своём кэше.
        private const val GROUPS_TTL_MILLIS = 12L * 60 * 60 * 1000
        private val CACHED_WEEK_TYPE = stringPreferencesKey("cached_week_type")
        // Московский день записи типа недели: тип относится к той неделе, а не к сегодняшней.
        private val CACHED_WEEK_TYPE_DAY = longPreferencesKey("cached_week_type_day")
        private val CACHED_EXAMS = stringPreferencesKey("cached_exams")
        private val CACHED_WEEK_CALENDAR = stringPreferencesKey("cached_week_calendar")

        /**
         * Владелец записи, которую сохраняют с экрана субъекта [screen]: если его группа уже получила
         * новый id, а экран этого ещё не увидел, – новый. Иначе [owner]. Зовут внутри `dataStore.edit`.
         */
        internal fun ownerNow(prefs: Preferences, screen: ScheduleSubject?, owner: String): String {
            val selected = prefs.decode<ScheduleSubject>(SELECTED_SUBJECT) as? ScheduleSubject.FullTimeGroup
            return if (screen is ScheduleSubject.FullTimeGroup && selected?.name == screen.name) selected.noteOwner else owner
        }
    }

    // ----- Числитель/знаменатель -----

    private fun weekTypeOf(prefs: Preferences): WeekType {
        val raw = prefs[CACHED_WEEK_TYPE] ?: return WeekType.UNKNOWN
        return runCatching { WeekType.valueOf(raw) }.getOrDefault(WeekType.UNKNOWN)
    }

    suspend fun refreshWeekType(): WeekType {
        val asked = madiToday()
        val type = reserve.madiOrReserve({ weekType() }) { ScheduleParser.parseWeekType(api.getWeekType()) }
        // Полночь застала запрос: к какой неделе относится ответ, не узнать.
        if (madiToday() != asked) return WeekType.UNKNOWN
        // Нераспознанный ответ (страница техработ с кодом 200) не затирает известный тип.
        if (type != WeekType.UNKNOWN) dataStore.edit {
            it[CACHED_WEEK_TYPE] = type.name
            it[CACHED_WEEK_TYPE_DAY] = asked.toEpochDays().toLong()
        }
        // Запись тоже могла дождаться полуночи: сохранено верно, а сегодня неделя уже другая.
        return if (madiToday() == asked) type else WeekType.UNKNOWN
    }

    /**
     * Тип недели [date] по сохранённому: сначала календарь недель, он точнее. Сам тип относится к
     * неделе записи, а не к сегодняшней; дня записи нет у прежних версий. Не сохраняли ни разу – считаем сами, иначе показались бы пары обеих недель.
     */
    suspend fun getCachedWeekTypeFor(date: LocalDate): WeekType {
        val prefs = dataStore.data.first()
        val byCalendar = getWeekTypeFromCalendar(date, prefs.decode<List<WeekCalendarEntry>>(CACHED_WEEK_CALENDAR).orEmpty())
        if (byCalendar != WeekType.UNKNOWN) return byCalendar
        val type = weekTypeOf(prefs)
        if (type == WeekType.UNKNOWN) return fallbackWeekType(date)
        val savedOn = prefs[CACHED_WEEK_TYPE_DAY]?.let { LocalDate.fromEpochDays(it.toInt()) }
        return weekTypeForDate(savedOn ?: date, date, type)
    }

    // ----- Группы -----

    suspend fun getCachedGroups(): List<Group>? {
        return dataStore.data.first().decode<List<Group>>(CACHED_GROUPS)
    }

    // Список резервного сервера и когда получен. Сохранённый от МАДИ он не заменяет, но без него
    // тот, у кого МАДИ не открывается, качал бы список при каждом обращении.
    @Volatile
    private var reserveGroups: Pair<Long, List<Group>>? = null

    private fun recentReserveGroups(): List<Group>? =
        reserveGroups?.takeIf { nowMillis() - it.first < ReserveApi.MADI_RETRY_MS }?.second

    suspend fun refreshGroups(): List<Group> {
        var fromMadi = false
        val groups = reserve.madiOrReserve({ groups() }) {
            // Пустой список после 200 – заглушка МАДИ: пусть ответит резервный сервер.
            ScheduleParser.parseGroups(api.getGroupsHtml())
                .also { check(it.isNotEmpty()) { "МАДИ вернул пустой список групп" } }
                .also { fromMadi = true }
        }
        dataStore.edit {
            // Список резервного сервера бывает старше нашего: сохранённый от МАДИ он не заменяет.
            if (fromMadi || it[CACHED_GROUPS_AT] == null) it[CACHED_GROUPS] = repoJson.encodeToString(groups)
            if (fromMadi) it[CACHED_GROUPS_AT] = nowMillis()
        }
        reserveGroups = if (fromMadi) null else nowMillis() to groups
        return groups
    }

    /**
     * Берём из кэша, пока он свежий; иначе идём в МАДИ, а на ошибке
     * возвращаемся к кэшу. Вечно кэш держать нельзя: МАДИ каждый
     * учебный год заводит группы заново, и все id разом становятся
     * мёртвыми — по такому id расписание приходит пустым.
     */
    suspend fun getGroups(): List<Group> {
        val cached = getCachedGroups()
        if (!cached.isNullOrEmpty() && groupsCacheAgeMillis() < GROUPS_TTL_MILLIS) return cached
        recentReserveGroups()?.let { return it }
        return try {
            refreshGroups()
        } catch (e: Exception) {
            cached?.takeIf { it.isNotEmpty() } ?: throw e
        }
    }

    private suspend fun groupsCacheAgeMillis(): Long =
        nowMillis() - (dataStore.data.first()[CACHED_GROUPS_AT] ?: 0L)

    // ----- Расписание -----

    suspend fun getCachedSchedule(): CachedSchedule? {
        return dataStore.data.first().decode<CachedSchedule>(CACHED_SCHEDULE)
    }

    suspend fun refreshSchedule(group: Group): WeekSchedule {
        // Группу запроса определяем до сети: пока он идёт, выбор могут сменить, и
        // расписание одной группы легло бы в кэш под именем другой.
        // Своя – по имени: новый id ей мог уже записать другой экран.
        val own = getSelectedGroup()?.takeIf { it.name == group.name }
        val loaded = loadSchedule(own ?: group)
        val current = loaded?.first
        var requested = current ?: group
        // null – группы больше нет: под её id – чужие пары.
        var schedule = loaded?.second ?: WeekSchedule(days = emptyList())
        // На прошлогодний id МАДИ отдаёт пустую таблицу, а не ошибку. Список групп у нас из кэша,
        // поэтому пустое расписание – повод перечитать его. Иначе человек видит «нет занятий»,
        // пока не сотрёт данные приложения. Несверенный id loadChecked уже перепроверил.
        if (schedule.days.isEmpty() && current != null && (reserve == null || isChecked(current))) {
            val fresh = renewed(current, recheck = true)
            if (fresh != null && fresh.id != current.id) {
                requested = fresh
                schedule = requestSchedule(fresh)
            }
        }
        // Пустой ответ при 200 — заглушка техработ или пустая таблица, а не
        // «пар нет»: настоящее расписание у группы не бывает пустым. Кэш с
        // парами им не затираем — вызывающий покажет его как устаревший.
        if (schedule.days.isEmpty()) {
            val old = getCachedSchedule()
            if (old != null && old.isOf(requested) && old.schedule.days.isNotEmpty()) {
                throw EmptyScheduleException()
            }
        }
        val cached = CachedSchedule(
            group = requested,
            schedule = schedule,
            cachedAt = nowMillis()
        )
        dataStore.edit { if (own != null && isSelected(it, group)) it[CACHED_SCHEDULE] = repoJson.encodeToString(cached) }
        return schedule
    }

    // Кэш – только для группы, выбранной и до запроса (иначе её id не сверен), и после:
    // поздний ответ для прежней вытеснил бы данные новой.
    private fun isSelected(prefs: Preferences, group: Group): Boolean =
        (selectedSubject(prefs) as? ScheduleSubject.FullTimeGroup)?.name == group.name

    /**
     * Выбранная группа [own] под нынешним id: МАДИ каждый учебный год заводит группы заново, а
     * прежний id отдаёт другой. Новый id сразу попадает в выбор. null – группы с таким именем
     * больше нет. [recheck] – не верить и свежему сохранённому списку.
     */
    private suspend fun renewed(own: Group, recheck: Boolean = false): Group? {
        val trusted = !recheck && isChecked(own)
        if (!trusted && (recheck || recentReserveGroups() == null)) runCatching { refreshGroups() }
        // Именно сохранённый: ответ резервного сервера мог быть старым, а расписание оттуда придёт по имени.
        val groups = getCachedGroups().orEmpty()
        // Список старый или не от МАДИ – выбранный id бывает новее, а группы в нём могло ещё не быть.
        if (own in groups || groupsCacheAgeMillis() >= GROUPS_TTL_MILLIS) return own
        val current = groups.firstOrNull { it.name == own.name } ?: return null
        dataStore.edit { prefs ->
            // Пока шёл запрос, могли выбрать другую.
            if (selectedSubject(prefs) == own.toSubject()) select(prefs, current.toSubject())
        }
        return current
    }

    /** Id группы [own] сверен: она есть в свежем списке МАДИ. */
    private suspend fun isChecked(own: Group): Boolean =
        groupsCacheAgeMillis() < GROUPS_TTL_MILLIS && own in getCachedGroups().orEmpty()

    /**
     * Загрузка для группы [asked]. МАДИ отвечает по id, а его могли отдать другой группе, поэтому
     * несверенный id туда не уходит: данные берутся с резервного сервера, он находит группу по
     * имени. [isEmpty] – так же он отвечает и на незнакомое имя. null – такой группы больше нет.
     */
    private suspend fun <T> loadChecked(
        asked: Group,
        byName: suspend ReserveApi.(Group) -> T,
        isEmpty: (T) -> Boolean,
        load: suspend (Group) -> T,
    ): Pair<Group, T>? {
        var group = renewed(asked) ?: return null
        val server = reserve
        if (server != null && !isChecked(group)) {
            val answer = runCatching { server.byName(group) }
            currentCoroutineContext().ensureActive()
            answer.getOrNull()?.takeUnless(isEmpty)?.let { return group to it }
            // Пустой ответ – не сбой: «нет экзаменов» приходит весь семестр, список ради него заново не качаем.
            group = renewed(group, recheck = answer.isFailure) ?: return null
            // Ошибка – как у МАДИ: её текст экран показывает по-человечески.
            if (!isChecked(group)) return group to answer.getOrElse { throw it as? MadiApiException ?: MadiNetworkException(it) }
        }
        return group to load(group)
    }

    private suspend fun requestSchedule(group: Group): WeekSchedule =
        reserve.madiOrReserve({ schedule(group.id, group.name) }) { ScheduleParser.parseSchedule(api.getScheduleHtml(group.id)) }

    private suspend fun loadSchedule(group: Group): Pair<Group, WeekSchedule>? =
        loadChecked(group, { schedule(it.id, it.name) }, { it.days.isEmpty() }, ::requestSchedule)

    /** Расписание группы без кэша – для сравнения расписаний. */
    suspend fun fetchSchedule(groupId: Int, name: String): WeekSchedule =
        loadSchedule(Group(groupId, name))?.second ?: WeekSchedule(days = emptyList())

    // ----- Расписание экзаменов -----

    suspend fun getCachedExamSchedule(): CachedExamSchedule? {
        return dataStore.data.first().decode<CachedExamSchedule>(CACHED_EXAMS)
    }

    /**
     * Реактивный поток с кэшированным расписанием экзаменов. На него
     * подписана ExamScheduleViewModel — благодаря этому, если кто-то
     * перезаписал CACHED_EXAMS (например, ScheduleViewModel из кнопки
     * «Обновить всё» вызвал [refreshExamSchedule]), экран экзаменов
     * сразу подхватит новые данные, и пользователю не придётся выходить
     * и заходить снова.
     */
    fun cachedExamScheduleFlow(): Flow<CachedExamSchedule?> =
        dataStore.data.map { it.decode<CachedExamSchedule>(CACHED_EXAMS) }

    suspend fun refreshExamSchedule(group: Group): ExamScheduleState {
        val own = getSelectedGroup()?.takeIf { it.name == group.name }
        val (requested, state) = loadChecked(own ?: group, { exams(it.id, it.name) }, { it is ExamScheduleState.NoData }) { g ->
            reserve.madiOrReserve({ exams(g.id, g.name) }) { ExamScheduleParser.parse(api.getExamScheduleHtml(g.id)) }
        } ?: throw EmptyScheduleException()
        val id = requested.id
        // «Нет данных» приходит и на заглушку техработ, и когда группы нет в списке резервного сервера.
        // Пока впереди известные экзамены или день их публикации, ему не верим. Зеркало keepsKnownExams в webapp.
        if (state is ExamScheduleState.NoData) {
            val upcoming = when (val known = getCachedExamSchedule()?.takeIf { it.isOf(group) }?.state) {
                is ExamScheduleState.Ready -> known.exams.any { it.date >= madiToday() }
                is ExamScheduleState.NotYet -> known.availableFrom >= madiToday()
                else -> false
            }
            if (upcoming) throw EmptyScheduleException()
        }
        val cached = CachedExamSchedule(
            groupId = id,
            state = state,
            cachedAt = nowMillis(),
            groupName = group.name,
        )
        dataStore.edit { if (own != null && isSelected(it, group)) it[CACHED_EXAMS] = repoJson.encodeToString(cached) }
        return state
    }

    // ----- Календарь числителя/знаменателя (task=14) -----

    suspend fun getCachedWeekCalendar(): List<WeekCalendarEntry>? {
        return dataStore.data.first().decode<List<WeekCalendarEntry>>(CACHED_WEEK_CALENDAR)
    }

    suspend fun refreshWeekCalendar(): List<WeekCalendarEntry> {
        val entries = reserve.madiOrReserve({ weekCalendar() }) { WeekCalendarParser.parse(api.getWeekCalendarHtml()) }
        if (entries.isNotEmpty()) {
            dataStore.edit { it[CACHED_WEEK_CALENDAR] = repoJson.encodeToString(entries) }
        }
        return entries
    }

    /**
     * Определяет, числитель сейчас или знаменатель — для конкретной
     * даты [date], исходя из распарсенного календаря.
     *
     * В календаре лежат интервалы день+месяц для учебного года
     * (сентябрь — сентябрь следующего). Год тут нам не нужен, потому
     * что внутри одного академического года интервалы не пересекаются.
     * Даты нет в календаре — [WeekType.UNKNOWN].
     */
    fun getWeekTypeFromCalendar(date: LocalDate, calendar: List<WeekCalendarEntry>): WeekType =
        weekTypeForDate(date, date, WeekType.UNKNOWN, calendar)

    // ----- Выбранный субъект расписания (группа очная/заочная / препод) -----

    suspend fun saveSelectedSubject(subject: ScheduleSubject) {
        dataStore.edit { select(it, subject) }
    }

    private fun select(prefs: MutablePreferences, subject: ScheduleSubject) {
        // Та же группа под новым id (МАДИ заводит их заново каждый год): заметки, события и
        // пины переходят к нему одной записью с выбором – прерваться посередине нечему.
        val previous = selectedSubject(prefs) as? ScheduleSubject.FullTimeGroup
        if (subject is ScheduleSubject.FullTimeGroup && previous?.name == subject.name && previous.id != subject.id) {
            NoteRepository.moveOwner(prefs, previous.noteOwner, subject.noteOwner)
            PinRepository.moveOwner(prefs, previous.noteOwner, subject.noteOwner)
        }
        // В кэше экзаменов прежних версий имени нет, а id мог достаться другой группе. Пока выбрана
        // та же группа, подписываем кэш её именем, иначе убираем.
        prefs.decode<CachedExamSchedule>(CACHED_EXAMS)?.takeIf { it.groupName == null }?.let { exams ->
            if (previous != null && exams.groupId == previous.id && previous.name == (subject as? ScheduleSubject.FullTimeGroup)?.name) {
                prefs[CACHED_EXAMS] = repoJson.encodeToString(exams.copy(groupName = previous.name))
            } else prefs.remove(CACHED_EXAMS)
        }
        prefs[SELECTED_SUBJECT] = repoJson.encodeToString(subject)
        // Легаси-ключи группы держим актуальными – их читают виджет,
        // сравнение расписаний, экзамены и календарь (очные фичи).
        if (subject is ScheduleSubject.FullTimeGroup) {
            prefs[SELECTED_GROUP_ID] = subject.id
            prefs[SELECTED_GROUP_NAME] = subject.name
        } else {
            prefs.remove(SELECTED_GROUP_ID)
            prefs.remove(SELECTED_GROUP_NAME)
        }
        prefs.remove(EDUCATION_FORM)
    }

    fun selectedSubjectFlow(): Flow<ScheduleSubject?> = dataStore.data
        .map(::selectedSubject)
        .distinctUntilChanged()

    private fun selectedSubject(prefs: Preferences): ScheduleSubject? =
        prefs.decode<ScheduleSubject>(SELECTED_SUBJECT) ?: migrateLegacySubject(prefs)

    private fun Group.toSubject() = ScheduleSubject.FullTimeGroup(id, name)

    // Переносит старое состояние (до единого субъекта) на новую модель.
    private fun migrateLegacySubject(prefs: Preferences): ScheduleSubject? {
        if (prefs[EDUCATION_FORM] == "extramural") {
            prefs[ZAOCH_GROUP]?.let { return ScheduleSubject.ExtramuralGroup(it) }
        }
        val id = prefs[SELECTED_GROUP_ID]
        val name = prefs[SELECTED_GROUP_NAME]
        return if (id != null && name != null) ScheduleSubject.FullTimeGroup(id, name) else null
    }

    suspend fun getSelectedSubject(): ScheduleSubject? = selectedSubjectFlow().first()

    // Выбор очной группы — частный случай субъекта (для старых вызовов).
    suspend fun saveSelectedGroup(group: Group) =
        saveSelectedSubject(group.toSubject())

    // Легаси-доступ к очной группе: очные фичи (виджет/сравнение/экзамены/
    // календарь) работают с очной группой, для заочки/препода её нет.
    // distinctUntilChanged критичен: dataStore.data эмитит на КАЖДУЮ запись,
    // а collector'ы, пишущие в DataStore внутри своего handler'а, без него
    // уходят в бесконечный цикл (ловили 2850 auto_setup/мин на одном устройстве).
    fun selectedGroupFlow(): Flow<Group?> = selectedSubjectFlow()
        .map { (it as? ScheduleSubject.FullTimeGroup)?.let { g -> Group(g.id, g.name) } }
        .distinctUntilChanged()

    suspend fun getSelectedGroup(): Group? = selectedGroupFlow().first()
}
