package su.spyme.madieasy.ui.setup

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.data.model.AcademicYearOption
import su.spyme.madieasy.data.model.EducationLevel
import su.spyme.madieasy.data.model.SpecialtyOption
import su.spyme.madieasy.data.model.StudyForm
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.strings.Strings
import su.spyme.madieasy.ui.strings.resolveErrorText

/**
 * Выбор «уровень → год → форма → курс → специальность» для учебного
 * календаря и учебного плана. Шаги одни и те же, у МАДИ различается только
 * список курсов: у календаря это номер курса, у плана — «курс-семестр».
 */
data class StudySelectors<C>(
    val years: List<AcademicYearOption>,
    val forms: List<StudyForm>,
    val specialties: List<SpecialtyOption>,
    val courses: List<C>
)

data class StudySetupState<C>(
    val levels: List<EducationLevel> = emptyList(),
    val selectedLevel: EducationLevel? = null,
    val selectors: StudySelectors<C>? = null,
    val selectedYearId: Int? = null,
    val selectedFormId: Int? = null,
    val selectedSpecialtyId: Int? = null,
    val selectedCourse: C? = null,
    val isLoading: Boolean = false,
    val error: String? = null,
    val finished: Boolean = false
) {
    val canApply: Boolean
        get() = selectedLevel != null && selectedYearId != null && selectedFormId != null &&
            selectedSpecialtyId != null && selectedCourse != null
}

/**
 * [load] получает состояние с [StudySetupState.canApply] и отвечает,
 * нашлись ли у МАДИ данные под эту выборку.
 */
open class StudySetupViewModel<C>(
    private val fetchLevels: suspend () -> List<EducationLevel>,
    private val fetchSelectors: suspend (levelId: Int) -> StudySelectors<C>,
    private val load: suspend (StudySetupState<C>) -> Boolean
) : ViewModel() {

    private val _setupState = MutableStateFlow(StudySetupState<C>())
    val setupState: StateFlow<StudySetupState<C>> = _setupState.asStateFlow()

    init {
        viewModelScope.launch {
            _setupState.value = _setupState.value.copy(isLoading = true, error = null)
            try {
                val levels = fetchLevels()
                _setupState.value = _setupState.value.copy(levels = levels, isLoading = false)
            } catch (e: Exception) {
                _setupState.value = _setupState.value.copy(
                    isLoading = false,
                    error = e.message
                )
            }
        }
    }

    fun selectLevel(level: EducationLevel) {
        _setupState.value = _setupState.value.copy(
            selectedLevel = level,
            selectors = null,
            selectedYearId = null,
            selectedFormId = null,
            selectedSpecialtyId = null,
            selectedCourse = null
        )
        viewModelScope.launch {
            _setupState.value = _setupState.value.copy(isLoading = true, error = null)
            try {
                val selectors = fetchSelectors(level.id)
                _setupState.value = _setupState.value.copy(
                    selectors = selectors,
                    selectedYearId = selectors.years.firstOrNull()?.id,
                    selectedFormId = selectors.forms.firstOrNull()?.id,
                    selectedCourse = selectors.courses.firstOrNull(),
                    isLoading = false
                )
            } catch (e: Exception) {
                _setupState.value = _setupState.value.copy(
                    isLoading = false,
                    error = e.message
                )
            }
        }
    }

    fun selectYear(id: Int) {
        _setupState.value = _setupState.value.copy(selectedYearId = id)
    }

    fun selectForm(id: Int) {
        _setupState.value = _setupState.value.copy(selectedFormId = id)
    }

    fun selectSpecialty(id: Int) {
        _setupState.value = _setupState.value.copy(selectedSpecialtyId = id)
    }

    fun selectCourse(course: C) {
        _setupState.value = _setupState.value.copy(selectedCourse = course)
    }

    fun apply() {
        val state = _setupState.value
        if (!state.canApply) return
        viewModelScope.launch {
            _setupState.value = state.copy(isLoading = true, error = null)
            try {
                _setupState.value = if (load(state)) {
                    _setupState.value.copy(isLoading = false, finished = true)
                } else {
                    _setupState.value.copy(isLoading = false, error = "no_data")
                }
            } catch (e: Exception) {
                _setupState.value = _setupState.value.copy(
                    isLoading = false,
                    error = e.message
                )
            }
        }
    }

    fun resetFinished() {
        _setupState.value = _setupState.value.copy(finished = false)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <C> StudySetupScreen(
    viewModel: StudySetupViewModel<C>,
    screenName: String,
    title: String,
    courseTitle: String,
    courseId: (C) -> Any,
    courseLabel: (C) -> String,
    onBack: () -> Unit,
    onFinished: () -> Unit
) {
    val s = LocalStrings.current
    TrackScreenView(screenName)
    val state by viewModel.setupState.collectAsState()

    LaunchedEffect(state.finished) {
        if (state.finished) {
            viewModel.resetFinished()
            onFinished()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                actions = {
                    if (state.canApply) {
                        IconButton(onClick = viewModel::apply, enabled = !state.isLoading) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = s.apply,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (state.isLoading) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item { SectionTitle(s.stepEducationLevel) }
                items(state.levels, key = { it.id }) { level ->
                    OptionRow(
                        label = levelLabel(level, s),
                        selected = state.selectedLevel == level,
                        onClick = { viewModel.selectLevel(level) }
                    )
                }

                // Остальные шаги — когда уровень выбран и его селекторы загружены.
                val selectors = state.selectors
                if (state.selectedLevel != null && selectors != null) {
                    item { SectionTitle(s.stepYear) }
                    items(selectors.years, key = { "y${it.id}" }) { year ->
                        OptionRow(
                            label = year.displayName,
                            selected = state.selectedYearId == year.id,
                            onClick = { viewModel.selectYear(year.id) }
                        )
                    }

                    item { SectionTitle(s.stepForm) }
                    items(selectors.forms, key = { "f${it.id}" }) { form ->
                        OptionRow(
                            label = formLabel(form, s),
                            selected = state.selectedFormId == form.id,
                            onClick = { viewModel.selectForm(form.id) }
                        )
                    }

                    item { SectionTitle(courseTitle) }
                    items(selectors.courses, key = { "c${courseId(it)}" }) { course ->
                        OptionRow(
                            label = courseLabel(course),
                            selected = state.selectedCourse?.let(courseId) == courseId(course),
                            onClick = { viewModel.selectCourse(course) }
                        )
                    }

                    item { SectionTitle(s.stepSpecialty) }
                    items(selectors.specialties, key = { "s${it.id}" }) { specialty ->
                        OptionRow(
                            label = specialty.displayName,
                            selected = state.selectedSpecialtyId == specialty.id,
                            onClick = { viewModel.selectSpecialty(specialty.id) }
                        )
                    }
                }

                if (state.error != null) {
                    item {
                        Text(
                            text = if (state.error == "no_data") s.noDataForSelection else s.resolveErrorText(state.error),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
    )
}

@Composable
private fun OptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            }
        ),
        shape = RoundedCornerShape(10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                }
            )
            if (selected) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }
    }
}

private fun levelLabel(level: EducationLevel, s: Strings): String = when (level) {
    EducationLevel.BACHELOR -> s.educationLevelBachelor
    EducationLevel.SPECIALIST -> s.educationLevelSpecialist
    EducationLevel.MASTER -> s.educationLevelMaster
    EducationLevel.SECONDARY -> s.educationLevelSecondary
}

private fun formLabel(form: StudyForm, s: Strings): String = when (form) {
    StudyForm.DAY -> s.studyFormDay
    StudyForm.EVENING -> s.studyFormEvening
}
