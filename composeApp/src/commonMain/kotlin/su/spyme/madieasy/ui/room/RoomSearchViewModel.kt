package su.spyme.madieasy.ui.room

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import su.spyme.madieasy.data.model.RoomOccupancy
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.model.buildRoomOccupancy
import su.spyme.madieasy.data.model.searchRooms

/**
 * Поиск аудитории. Кабинеты своей группы видны сразу и без сети; по запросу
 * к ним добавляется занятость по всему МАДИ с сервера ([searchAll] → null,
 * если сервер не ответил или ещё собирает данные). Свои кабинеты — первыми.
 */
class RoomSearchViewModel(
    private val searchAll: suspend (query: String) -> List<RoomOccupancy>?,
) : ViewModel() {

    private var own: List<RoomOccupancy> = emptyList()
    private var ownSchedule: WeekSchedule? = null

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query

    private val _rooms = MutableStateFlow<List<RoomOccupancy>>(emptyList())
    val rooms: StateFlow<List<RoomOccupancy>> = _rooms

    /** Есть ли расписание своей группы — без него до запроса показывать нечего. */
    private val _hasOwn = MutableStateFlow(false)
    val hasOwn: StateFlow<Boolean> = _hasOwn

    private var searchJob: Job? = null

    fun setSchedule(schedule: WeekSchedule?, groupName: String) {
        if (schedule == ownSchedule) return
        ownSchedule = schedule
        own = schedule?.let { buildRoomOccupancy(mapOf(groupName to it)) }.orEmpty()
        _hasOwn.value = own.isNotEmpty()
        refresh()
    }

    fun onQueryChanged(newQuery: String) {
        _query.value = newQuery
        refresh()
    }

    private fun refresh() {
        val q = _query.value.trim()
        _rooms.value = own.searchRooms(q, Int.MAX_VALUE)
        searchJob?.cancel()
        if (q.isEmpty()) return
        searchJob = viewModelScope.launch {
            delay(300)
            val all = searchAll(q) ?: return@launch
            val ownRooms = own.map { it.room }.toSet()
            // sortedBy устойчивая: внутри своих и чужих остаётся порядок сервера.
            _rooms.value = all.sortedBy { if (it.room in ownRooms) 0 else 1 }
        }
    }
}
