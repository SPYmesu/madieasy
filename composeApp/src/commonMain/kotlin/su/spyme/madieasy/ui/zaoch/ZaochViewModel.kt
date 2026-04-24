package su.spyme.madieasy.ui.zaoch

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.data.parser.ZaochParser

class ZaochViewModel(private val api: MadiApi) : ViewModel() {

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val _urls = MutableStateFlow<Map<ZaochTab, String?>>(emptyMap())
    val urls: StateFlow<Map<ZaochTab, String?>> = _urls

    private val _selectedTab = MutableStateFlow(ZaochTab.SCHEDULE)
    val selectedTab: StateFlow<ZaochTab> = _selectedTab

    init {
        load()
    }

    fun selectTab(tab: ZaochTab) {
        _selectedTab.value = tab
        if (_urls.value[tab] == null) load()
    }

    fun load() {
        val tab = _selectedTab.value
        viewModelScope.launch {
            _isLoading.value = true
            _error.value = null
            try {
                val html = api.getZaochScheduleHtml(taskId = tab.taskId)
                val url = ZaochParser.parseIframeUrl(html)
                _urls.value = _urls.value + (tab to url)
            } catch (e: Exception) {
                _error.value = e.message ?: "Ошибка загрузки"
            }
            _isLoading.value = false
        }
    }
}

enum class ZaochTab(val taskId: Int) {
    SCHEDULE(17),
    EXAMS(18),
    TEACHERS_SCHEDULE(15),
    TEACHERS_EXAMS(16)
}
