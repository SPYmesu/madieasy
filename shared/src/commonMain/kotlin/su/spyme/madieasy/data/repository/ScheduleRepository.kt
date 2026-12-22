package su.spyme.madieasy.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.datetime.LocalDate
import su.spyme.madieasy.data.model.*
import su.spyme.madieasy.data.network.MadiApi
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
        val type = reserve.madiOrReserve({ weekType() }) { ScheduleParser.parseWeekType(api.getWeekType()) }
        // Нераспознанный ответ (страница техработ с кодом 200) не затирает известный тип.
        if (type != WeekType.UNKNOWN) dataStore.edit {
            it[CACHED_WEEK_TYPE] = type.name
            it[CACHED_WEEK_TYPE_DAY] = madiToday().toEpochDays().toLong()
        }
        return type
    }

    /**
     * Тип недели и день, на который он записан, из одного снимка: между двумя чтениями
     * [refreshWeekType] мог бы сменить пару. День `null` – записан версией без этой метки.
     */
    suspend fun getCachedWeekTypeWithDate(): Pair<WeekType, LocalDate?> {
        val prefs = dataStore.data.first()
        return weekTypeOf(prefs) to prefs[CACHED_WEEK_TYPE_DAY]?.let { LocalDate.fromEpochDays(it.toInt()) }
    }

    /** Тип недели [date] по сохранённому: он относится к неделе записи, а не к сегодняшней. */
    suspend fun getCachedWeekTypeFor(date: LocalDate): WeekType {
        val (type, savedOn) = getCachedWeekTypeWithDate()
        return su.spyme.madieasy.data.model.weekTypeForDate(savedOn ?: date, date, type)
    }

    // ----- Группы -----

    suspend fun getCachedGroups(): List<Group>? {
        return dataStore.data.first().decode<List<Group>>(CACHED_GROUPS)
    }

    suspend fun refreshGroups(): List<Group> {
        val groups = reserve.madiOrReserve({ groups() }) { ScheduleParser.parseGroups(api.getGroupsHtml()) }
        dataStore.edit {
            it[CACHED_GROUPS] = repoJson.encodeToString(groups)
            it[CACHED_GROUPS_AT] = nowMillis()
        }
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

    suspend fun refreshSchedule(groupId: Int): WeekSchedule {
        // Группу запроса определяем до сети: пока он идёт, выбор могут сменить, и
        // расписание одной группы легло бы в кэш под именем другой.
        var requested = getSelectedGroup()?.takeIf { it.id == groupId }
            ?: getCachedGroups()?.firstOrNull { it.id == groupId }
        var schedule = fetchSchedule(groupId)
        val selected = getSelectedGroup()
        // МАДИ каждый учебный год заводит группы заново: id меняются все
        // разом, а на прошлогодний id отдаёт пустую таблицу, а не ошибку.
        // Список групп у нас лежит в кэше, поэтому пустое расписание —
        // повод перечитать его и найти свою группу по имени. Иначе
        // человек видит «нет занятий», пока не сотрёт данные приложения.
        if (schedule.days.isEmpty() && selected != null && selected.id == groupId) {
            val fresh = runCatching { refreshGroups() }.getOrDefault(emptyList())
                .firstOrNull { it.name == selected.name }
            if (fresh != null && fresh.id != groupId) {
                saveSelectedGroup(fresh)
                requested = fresh
                schedule = fetchSchedule(fresh.id)
            }
        }
        // Пустой ответ при 200 — заглушка техработ или пустая таблица, а не
        // «пар нет»: настоящее расписание у группы не бывает пустым. Кэш с
        // парами им не затираем — вызывающий покажет его как устаревший.
        if (schedule.days.isEmpty() && requested != null) {
            val old = getCachedSchedule()
            if (old != null && old.group.id == requested.id && old.schedule.days.isNotEmpty()) {
                throw EmptyScheduleException()
            }
        }
        if (requested != null) {
            val cached = CachedSchedule(
                group = requested,
                schedule = schedule,
                cachedAt = nowMillis()
            )
            dataStore.edit { it[CACHED_SCHEDULE] = repoJson.encodeToString(cached) }
        }
        return schedule
    }

    /** Расписание группы без кэша и проверок — для сравнения расписаний. */
    suspend fun fetchSchedule(groupId: Int): WeekSchedule =
        reserve.madiOrReserve({ schedule(groupId) }) { ScheduleParser.parseSchedule(api.getScheduleHtml(groupId)) }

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

    suspend fun refreshExamSchedule(groupId: Int): ExamScheduleState {
        val state = reserve.madiOrReserve({ exams(groupId) }) { ExamScheduleParser.parse(api.getExamScheduleHtml(groupId)) }
        val cached = CachedExamSchedule(
            groupId = groupId,
            state = state,
            cachedAt = nowMillis()
        )
        dataStore.edit { it[CACHED_EXAMS] = repoJson.encodeToString(cached) }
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
        dataStore.edit { prefs ->
            // Та же группа под новым id (МАДИ заводит их заново каждый год): заметки, события и
            // пины переходят к нему одной записью с выбором – прерваться посередине нечему.
            val previous = (prefs.decode<ScheduleSubject>(SELECTED_SUBJECT) ?: migrateLegacySubject(prefs))
                as? ScheduleSubject.FullTimeGroup
            if (subject is ScheduleSubject.FullTimeGroup && previous?.name == subject.name && previous.id != subject.id) {
                NoteRepository.moveOwner(prefs, previous.noteOwner, subject.noteOwner)
                PinRepository.moveOwner(prefs, previous.noteOwner, subject.noteOwner)
            }
            prefs[SELECTED_SUBJECT] = repoJson.encodeToString(subject)
            // Легаси-ключи группы держим актуальными — их читают виджет,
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
    }

    fun selectedSubjectFlow(): Flow<ScheduleSubject?> = dataStore.data
        .map { prefs ->
            prefs.decode<ScheduleSubject>(SELECTED_SUBJECT) ?: migrateLegacySubject(prefs)
        }
        .distinctUntilChanged()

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
        saveSelectedSubject(ScheduleSubject.FullTimeGroup(group.id, group.name))

    // Легаси-доступ к очной группе: очные фичи (виджет/сравнение/экзамены/
    // календарь) работают с очной группой, для заочки/препода её нет.
    // distinctUntilChanged критичен: dataStore.data эмитит на КАЖДУЮ запись,
    // а collector'ы, пишущие в DataStore внутри своего handler'а, без него
    // уходят в бесконечный цикл (ловили 2850 auto_setup/мин на одном устройстве).
    fun selectedGroupFlow(): Flow<Group?> = selectedSubjectFlow()
        .map { (it as? ScheduleSubject.FullTimeGroup)?.let { g -> Group(g.id, g.name) } }
        .distinctUntilChanged()

    suspend fun getSelectedGroup(): Group? = selectedGroupFlow().first()

    private fun nowMillis(): Long =
        kotlinx.datetime.Clock.System.now().toEpochMilliseconds()
}
