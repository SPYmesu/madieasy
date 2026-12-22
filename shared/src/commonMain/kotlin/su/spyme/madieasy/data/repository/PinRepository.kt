package su.spyme.madieasy.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import su.spyme.madieasy.data.model.LessonPin
import su.spyme.madieasy.data.model.claimedBy

class PinRepository(
    private val dataStore: DataStore<Preferences>
) {
    companion object {
        private val LESSON_PINS = stringPreferencesKey("lesson_pins")
    }

    val pinsFlow: Flow<List<LessonPin>> = dataStore.data.map { cleanup(readPins(it)) }

    suspend fun pinLesson(pin: LessonPin) = update { pins ->
        pins.filterNot { it.sameSlot(pin.weekStartEpochDays, pin.dayOfWeekIso, pin.timeSlot, pin.owner) } + pin
    }

    suspend fun unpinLesson(weekStartEpochDays: Int, dayOfWeekIso: Int, timeSlot: String, owner: String) = update { pins ->
        // Вместе с прежними пинами слота на недели того же типа: иначе следующий из них сразу его займёт.
        pins.filterNot {
            it.dayOfWeekIso == dayOfWeekIso && it.timeSlot == timeSlot && it.owner == owner &&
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

    /** Группа получила новый id: её пины переходят к нему. */
    suspend fun moveOwner(from: String, to: String) = update { pins ->
        pins.map { if (it.owner == from) it.copy(owner = to) else it }
    }

    private fun LessonPin.sameSlot(weekStart: Int, day: Int, slot: String, owner: String) =
        weekStartEpochDays == weekStart && dayOfWeekIso == day && timeSlot == slot && this.owner == owner

    private suspend fun update(block: (List<LessonPin>) -> List<LessonPin>) {
        dataStore.edit { prefs ->
            val stored = prefs.decodeList<LessonPin>(LESSON_PINS)
            if (!stored.intact) return@edit
            prefs[LESSON_PINS] = stored.encode(cleanup(block(stored.items)))
        }
    }

    private fun readPins(prefs: Preferences): List<LessonPin> =
        prefs.decodeList<LessonPin>(LESSON_PINS).items

    // Полгода: от пина весь семестр идёт чередование пар «1 раз в месяц», раньше его удалять нельзя.
    private fun cleanup(pins: List<LessonPin>): List<LessonPin> {
        val cutoff = currentWeekStartEpochDays() - 26 * 7
        return pins.filter { it.weekStartEpochDays >= cutoff }
    }

    private fun currentWeekStartEpochDays(): Int {
        val today = Clock.System.now().toLocalDateTime(su.spyme.madieasy.data.model.MadiTimeZone).date
        val monday = today.minus(today.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY)
        return monday.toEpochDays()
    }
}
