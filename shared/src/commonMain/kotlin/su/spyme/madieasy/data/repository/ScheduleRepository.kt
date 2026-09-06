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
import kotlinx.serialization.json.Json
import kotlinx.datetime.LocalDate
import su.spyme.madieasy.data.model.*
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.data.parser.ExamScheduleParser
import su.spyme.madieasy.data.parser.ScheduleParser
import su.spyme.madieasy.data.parser.WeekCalendarParser

class ScheduleRepository(
    private val api: MadiApi,
    private val dataStore: DataStore<Preferences>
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
        private val CACHED_WEEK_TYPE_AT = longPreferencesKey("cached_week_type_at")
        private val CACHED_EXAMS = stringPreferencesKey("cached_exams")
        private val CACHED_WEEK_CALENDAR = stringPreferencesKey("cached_week_calendar")
    }

    private val json = Json { ignoreUnknownKeys = true }

    // ----- Числитель/знаменатель -----

    suspend fun getCachedWeekType(): WeekType {
        val prefs = dataStore.data.first()
        val raw = prefs[CACHED_WEEK_TYPE] ?: return WeekType.UNKNOWN
        return runCatching { WeekType.valueOf(raw) }.getOrDefault(WeekType.UNKNOWN)
    }

    suspend fun refreshWeekType(): WeekType {
        val response = api.getWeekType()
        val type = ScheduleParser.parseWeekType(response)
        dataStore.edit { prefs ->
            prefs[CACHED_WEEK_TYPE] = type.name
            prefs[CACHED_WEEK_TYPE_AT] = nowMillis()
        }
        return type
    }

    // ----- Группы -----

    suspend fun getCachedGroups(): List<Group>? {
        val prefs = dataStore.data.first()
        val cached = prefs[CACHED_GROUPS] ?: return null
        return runCatching { json.decodeFromString<List<Group>>(cached) }.getOrNull()
    }

    suspend fun refreshGroups(): List<Group> {
        val html = api.getGroupsHtml()
        val groups = ScheduleParser.parseGroups(html)
        dataStore.edit {
            it[CACHED_GROUPS] = json.encodeToString(groups)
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
        val prefs = dataStore.data.first()
        val cached = prefs[CACHED_SCHEDULE] ?: return null
        return runCatching { json.decodeFromString<CachedSchedule>(cached) }.getOrNull()
    }

    suspend fun refreshSchedule(groupId: Int): WeekSchedule {
        var schedule = ScheduleParser.parseSchedule(api.getScheduleHtml(groupId))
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
                schedule = ScheduleParser.parseSchedule(api.getScheduleHtml(fresh.id))
            }
        }
        val group = getSelectedGroup()
        if (group != null) {
            val cached = CachedSchedule(
                group = group,
                schedule = schedule,
                cachedAt = nowMillis()
            )
            dataStore.edit { it[CACHED_SCHEDULE] = json.encodeToString(cached) }
        }
        return schedule
    }

    // ----- Расписание экзаменов -----

    suspend fun getCachedExamSchedule(): CachedExamSchedule? {
        val prefs = dataStore.data.first()
        val raw = prefs[CACHED_EXAMS] ?: return null
        return runCatching { json.decodeFromString<CachedExamSchedule>(raw) }.getOrNull()
    }

    /**
     * Реактивный поток с кэшированным расписанием экзаменов. На него
     * подписана ExamScheduleViewModel — благодаря этому, если кто-то
     * перезаписал CACHED_EXAMS (например, ScheduleViewModel из кнопки
     * «Обновить всё» вызвал [refreshExamSchedule]), экран экзаменов
     * сразу подхватит новые данные, и пользователю не придётся выходить
     * и заходить снова.
     */
    fun cachedExamScheduleFlow(): Flow<CachedExamSchedule?> = dataStore.data.map { prefs ->
        val raw = prefs[CACHED_EXAMS] ?: return@map null
        runCatching { json.decodeFromString<CachedExamSchedule>(raw) }.getOrNull()
    }

    suspend fun refreshExamSchedule(groupId: Int): ExamScheduleState {
        val html = api.getExamScheduleHtml(groupId)
        val state = ExamScheduleParser.parse(html)
        val cached = CachedExamSchedule(
            groupId = groupId,
            state = state,
            cachedAt = nowMillis()
        )
        dataStore.edit { it[CACHED_EXAMS] = json.encodeToString(cached) }
        return state
    }

    // ----- Календарь числителя/знаменателя (task=14) -----

    suspend fun getCachedWeekCalendar(): List<WeekCalendarEntry>? {
        val prefs = dataStore.data.first()
        val raw = prefs[CACHED_WEEK_CALENDAR] ?: return null
        return runCatching { json.decodeFromString<List<WeekCalendarEntry>>(raw) }.getOrNull()
    }

    suspend fun refreshWeekCalendar(): List<WeekCalendarEntry> {
        val html = api.getWeekCalendarHtml()
        val entries = WeekCalendarParser.parse(html)
        if (entries.isNotEmpty()) {
            dataStore.edit { it[CACHED_WEEK_CALENDAR] = json.encodeToString(entries) }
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
     */
    fun getWeekTypeFromCalendar(date: LocalDate, calendar: List<WeekCalendarEntry>): WeekType {
        val day = date.dayOfMonth
        val month = date.monthNumber
        for (entry in calendar) {
            if (dateInEntry(day, month, entry)) return entry.type
        }
        return WeekType.UNKNOWN
    }

    private fun dateInEntry(day: Int, month: Int, e: WeekCalendarEntry): Boolean {
        // Интервал внутри одного месяца.
        if (e.startMonth == e.endMonth) {
            return month == e.startMonth && day in e.startDay..e.endDay
        }
        // Интервал на стыке двух месяцев (например, 29.09 — 04.10).
        return (month == e.startMonth && day >= e.startDay) ||
            (month == e.endMonth && day <= e.endDay)
    }

    // ----- Выбранный субъект расписания (группа очная/заочная / препод) -----

    suspend fun saveSelectedSubject(subject: ScheduleSubject) {
        dataStore.edit { prefs ->
            prefs[SELECTED_SUBJECT] = json.encodeToString(subject)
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
            prefs[SELECTED_SUBJECT]?.let { raw ->
                runCatching { json.decodeFromString<ScheduleSubject>(raw) }.getOrNull()
            } ?: migrateLegacySubject(prefs)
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
