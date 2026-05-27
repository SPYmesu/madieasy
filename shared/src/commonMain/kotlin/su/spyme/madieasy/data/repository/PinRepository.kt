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
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import su.spyme.madieasy.data.model.LessonPin

class PinRepository(
    private val dataStore: DataStore<Preferences>
) {
    companion object {
        private val LESSON_PINS = stringPreferencesKey("lesson_pins")
    }

    private val json = Json { ignoreUnknownKeys = true }

    val pinsFlow: Flow<List<LessonPin>> = dataStore.data.map { prefs ->
        val raw = prefs[LESSON_PINS] ?: return@map emptyList()
        val all = runCatching { json.decodeFromString<List<LessonPin>>(raw) }.getOrDefault(emptyList())
        val cutoff = currentWeekStartEpochDays() - 7 // храним пины только за текущую и прошлую недели
        all.filter { it.weekStartEpochDays >= cutoff }
    }

    suspend fun pinLesson(pin: LessonPin) {
        dataStore.edit { prefs ->
            val current = readPins(prefs).toMutableList()
            current.removeAll {
                it.weekStartEpochDays == pin.weekStartEpochDays &&
                    it.dayOfWeekIso == pin.dayOfWeekIso &&
                    it.timeSlot == pin.timeSlot
            }
            current.add(pin)
            writePins(prefs, cleanup(current))
        }
    }

    suspend fun unpinLesson(weekStartEpochDays: Int, dayOfWeekIso: Int, timeSlot: String) {
        dataStore.edit { prefs ->
            val current = readPins(prefs).toMutableList()
            current.removeAll {
                it.weekStartEpochDays == weekStartEpochDays &&
                    it.dayOfWeekIso == dayOfWeekIso &&
                    it.timeSlot == timeSlot
            }
            writePins(prefs, cleanup(current))
        }
    }

    private fun readPins(prefs: Preferences): List<LessonPin> {
        val raw = prefs[LESSON_PINS] ?: return emptyList()
        return runCatching { json.decodeFromString<List<LessonPin>>(raw) }.getOrDefault(emptyList())
    }

    private fun writePins(prefs: androidx.datastore.preferences.core.MutablePreferences, pins: List<LessonPin>) {
        prefs[LESSON_PINS] = json.encodeToString(pins)
    }

    private fun cleanup(pins: List<LessonPin>): List<LessonPin> {
        val cutoff = currentWeekStartEpochDays() - 7
        return pins.filter { it.weekStartEpochDays >= cutoff }
    }

    private fun currentWeekStartEpochDays(): Int {
        val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        val monday = today.minus(today.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY)
        return monday.toEpochDays()
    }
}
