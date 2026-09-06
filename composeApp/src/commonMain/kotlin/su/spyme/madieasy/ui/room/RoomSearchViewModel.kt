package su.spyme.madieasy.ui.room

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import su.spyme.madieasy.data.model.WeekSchedule

class RoomSearchViewModel : ViewModel() {

    private val _schedule = MutableStateFlow<WeekSchedule?>(null)

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query

    private val _allRooms = MutableStateFlow<Map<String, List<RoomSlot>>>(emptyMap())
    val allRooms: StateFlow<Map<String, List<RoomSlot>>> = _allRooms

    private val _filteredRoomKeys = MutableStateFlow<List<String>>(emptyList())
    val filteredRoomKeys: StateFlow<List<String>> = _filteredRoomKeys

    fun setSchedule(schedule: WeekSchedule?) {
        if (schedule == _schedule.value) return
        _schedule.value = schedule
        val rooms = buildRoomMap(schedule)
        _allRooms.value = rooms
        applyFilter(rooms, _query.value)
    }

    fun onQueryChanged(newQuery: String) {
        _query.value = newQuery
        applyFilter(_allRooms.value, newQuery)
    }

    private fun applyFilter(rooms: Map<String, List<RoomSlot>>, query: String) {
        val keys = rooms.keys.toList()
        val trimmed = query.trim()
        _filteredRoomKeys.value = if (trimmed.isBlank()) keys
        else keys.filter { it.contains(trimmed, ignoreCase = true) }
    }

    private fun buildRoomMap(schedule: WeekSchedule?): Map<String, List<RoomSlot>> {
        val result = mutableMapOf<String, MutableList<RoomSlot>>()
        schedule?.days?.forEach { day ->
            day.lessons.filter { it.room.isNotEmpty() }.forEach { lesson ->
                val slot = RoomSlot(day.dayOfWeek, lesson.time, lesson.subject, lesson.teacher)
                // «403л, 405л» — это две аудитории, а не одна с составным
                // именем: иначе поиск по «405л» её не находит, а в навигацию
                // уходит несуществующая точка.
                lesson.room.split(',', ';')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .forEach { room -> result.getOrPut(room) { mutableListOf() }.add(slot) }
            }
        }
        return result.toList().sortedBy { it.first }.toMap()
    }
}
