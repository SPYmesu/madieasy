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
import su.spyme.madieasy.data.network.NetworkResult
import su.spyme.madieasy.data.network.safeApiCall
import su.spyme.madieasy.data.parser.ExamScheduleParser
import su.spyme.madieasy.data.parser.ScheduleParser
import su.spyme.madieasy.data.parser.WeekCalendarParser

class ScheduleRepository(
    private val api: MadiApi,
    private val dataStore: DataStore<Preferences>
) {
    companion object {
        private val SELECTED_GROUP_ID = intPreferencesKey("selected_group_id")
        private val SELECTED_GROUP_NAME = stringPreferencesKey("selected_group_name")
        private val CACHED_SCHEDULE = stringPreferencesKey("cached_schedule")
        private val CACHED_GROUPS = stringPreferencesKey("cached_groups")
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
        dataStore.edit { it[CACHED_GROUPS] = json.encodeToString(groups) }
        return groups
    }

    /** Берём из кэша, если есть; иначе грузим с МАДИ и кладём в кэш. */
    suspend fun getGroups(): List<Group> {
        val cached = getCachedGroups()
        if (!cached.isNullOrEmpty()) return cached
        return refreshGroups()
    }

    // ----- Расписание -----

    suspend fun getCachedSchedule(): CachedSchedule? {
        val prefs = dataStore.data.first()
        val cached = prefs[CACHED_SCHEDULE] ?: return null
        return runCatching { json.decodeFromString<CachedSchedule>(cached) }.getOrNull()
    }

    suspend fun refreshSchedule(groupId: Int): WeekSchedule {
        val html = api.getScheduleHtml(groupId)
        val schedule = ScheduleParser.parseSchedule(html)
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

    // ----- Выбранная пользователем группа -----

    suspend fun saveSelectedGroup(group: Group) {
        dataStore.edit { prefs ->
            prefs[SELECTED_GROUP_ID] = group.id
            prefs[SELECTED_GROUP_NAME] = group.name
        }
    }

    fun selectedGroupFlow(): Flow<Group?> = dataStore.data
        .map { prefs ->
            val id = prefs[SELECTED_GROUP_ID]
            val name = prefs[SELECTED_GROUP_NAME]
            if (id != null && name != null) Group(id, name) else null
        }
        // ВАЖНО: `dataStore.data` присылает emit на КАЖДУЮ запись в
        // DataStore, а не только на изменения ключей, которые нас
        // интересуют. Без distinctUntilChanged любой collector, который
        // внутри своего handler'а сам пишет в DataStore (например,
        // loadFromCacheOrFetch при кэшировании расписания экзаменов),
        // уйдёт в бесконечный цикл. Поймали это на одном устройстве,
        // которое генерило 2850 событий auto_setup в минуту: один
        // лишний emit запускал ensureAutoSetup → запрос к МАДИ →
        // запись в кэш → ещё один emit → и так до бесконечности.
        .distinctUntilChanged()

    suspend fun getSelectedGroup(): Group? = selectedGroupFlow().first()

    private fun nowMillis(): Long =
        kotlinx.datetime.Clock.System.now().toEpochMilliseconds()
}
