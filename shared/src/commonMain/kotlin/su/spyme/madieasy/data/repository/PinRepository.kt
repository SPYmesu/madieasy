package su.spyme.madieasy.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import su.spyme.madieasy.data.model.LessonPin
import su.spyme.madieasy.data.model.ScheduleSubject
import su.spyme.madieasy.data.model.claimedBy
import su.spyme.madieasy.data.repository.ScheduleRepository.Companion.ownerNow

class PinRepository(
    private val dataStore: DataStore<Preferences>,
    private val today: () -> LocalDate = {
        Clock.System.now().toLocalDateTime(su.spyme.madieasy.data.model.MadiTimeZone).date
    },
) {
    companion object {
        private val LESSON_PINS = stringPreferencesKey("lesson_pins")

        /** Группа получила новый id: её пины переходят к нему – в той же записи, что и выбор. */
        internal fun moveOwner(prefs: MutablePreferences, from: String, to: String) {
            val stored = prefs.decodeList<LessonPin>(LESSON_PINS)
            if (!stored.intact || stored.items.none { it.owner == from }) return
            prefs[LESSON_PINS] = stored.encode(stored.items.map { if (it.owner == from) it.copy(owner = to) else it })
        }

        /**
         * Первая неделя, пины с которой ещё нужны. От пина весь семестр идёт чередование пар
         * «1 раз в месяц», а в новом семестре слот занимают другие пары. Прошлая неделя
         * остаётся всегда, даже на стыке семестров.
         */
        internal fun pinCutoff(today: LocalDate): Int {
            val start = when (today.monthNumber) {
                1 -> LocalDate(today.year - 1, 9, 1)
                in 2..8 -> LocalDate(today.year, 2, 1)
                else -> LocalDate(today.year, 9, 1)
            }
            return minOf(monday(start), monday(today) - 7)
        }

        private fun monday(date: LocalDate): Int =
            date.minus(date.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY).toEpochDays()
    }

    val pinsFlow: Flow<List<LessonPin>> = dataStore.data.map { cleanup(readPins(it)) }

    /** [screen] – субъект экрана, см. [ScheduleRepository.ownerNow]. */
    suspend fun pinLesson(pin: LessonPin, screen: ScheduleSubject? = null) = update { pins ->
        val owned = pin.copy(owner = ownerNow(this, screen, pin.owner))
        pins.filterNot { it.sameSlot(owned.weekStartEpochDays, owned.dayOfWeekIso, owned.timeSlot, owned.owner) } + owned
    }

    suspend fun unpinLesson(
        weekStartEpochDays: Int, dayOfWeekIso: Int, timeSlot: String, owner: String, screen: ScheduleSubject? = null,
    ) = update { pins ->
        val current = ownerNow(this, screen, owner)
        // Вместе с прежними пинами слота на недели того же типа: иначе следующий из них сразу его займёт.
        pins.filterNot {
            it.dayOfWeekIso == dayOfWeekIso && it.timeSlot == timeSlot && it.owner == current &&
                (it.weekStartEpochDays - weekStartEpochDays) / 7 % 2 == 0
        }
    }

    /** Пины без владельца — из версий до привязки к группе — отдаёт [owner], как claimLegacyNotes. */
    suspend fun claimLegacyPins(owner: String) {
        if (owner.isEmpty()) return
        dataStore.edit { prefs ->
            val stored = prefs.decodeList<LessonPin>(LESSON_PINS)
            if (!stored.intact) return@edit
            if (stored.items.any { it.owner.isEmpty() }) prefs[LESSON_PINS] = stored.encode(stored.items.claimedBy(owner))
        }
    }

    private fun LessonPin.sameSlot(weekStart: Int, day: Int, slot: String, owner: String) =
        weekStartEpochDays == weekStart && dayOfWeekIso == day && timeSlot == slot && this.owner == owner

    private suspend fun update(block: Preferences.(List<LessonPin>) -> List<LessonPin>) {
        dataStore.edit { prefs ->
            val stored = prefs.decodeList<LessonPin>(LESSON_PINS)
            if (!stored.intact) return@edit
            prefs[LESSON_PINS] = stored.encode(cleanup(prefs.block(stored.items)))
        }
    }

    private fun readPins(prefs: Preferences): List<LessonPin> =
        prefs.decodeList<LessonPin>(LESSON_PINS).items

    private fun cleanup(pins: List<LessonPin>): List<LessonPin> {
        val cutoff = pinCutoff(today())
        return pins.filter { it.weekStartEpochDays >= cutoff }
    }
}
