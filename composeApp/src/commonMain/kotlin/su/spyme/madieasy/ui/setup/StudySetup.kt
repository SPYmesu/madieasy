package su.spyme.madieasy.ui.setup

import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.Color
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

/** Вариант шага мастера: подпись, выбран ли и что делать при выборе. */
private class StepOption(val key: Any, val label: String, val selected: Boolean, val onClick: () -> Unit)

/** Шаг мастера: заголовок, выбранное значение (для плашки сверху) и варианты. */
private class SetupStep(val title: String, val picked: String?, val options: List<StepOption>)

/**
 * Мастер по шагу за раз: полоска шагов, выбранное на прошлых шагах —
 * плашками сверху (нажатие возвращает к шагу), варианты текущего шага и
 * «Назад / Далее». На последнем шаге «Далее» применяет выбор.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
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
    var step by rememberSaveable { mutableStateOf(0) }

    LaunchedEffect(state.finished) {
        if (state.finished) {
            viewModel.resetFinished()
            onFinished()
        }
    }

    val selectors = state.selectors
    val steps = listOf(
        SetupStep(s.stepEducationLevel, state.selectedLevel?.let { levelLabel(it, s) },
            state.levels.map { level -> StepOption(level.id, levelLabel(level, s), state.selectedLevel == level) { viewModel.selectLevel(level) } }),
        SetupStep(s.stepYear, selectors?.years?.firstOrNull { it.id == state.selectedYearId }?.displayName,
            selectors?.years.orEmpty().map { y -> StepOption(y.id, y.displayName, state.selectedYearId == y.id) { viewModel.selectYear(y.id) } }),
        SetupStep(s.stepForm, selectors?.forms?.firstOrNull { it.id == state.selectedFormId }?.let { formLabel(it, s) },
            selectors?.forms.orEmpty().map { f -> StepOption(f.id, formLabel(f, s), state.selectedFormId == f.id) { viewModel.selectForm(f.id) } }),
        SetupStep(courseTitle, state.selectedCourse?.let(courseLabel),
            selectors?.courses.orEmpty().map { c -> StepOption(courseId(c), courseLabel(c), state.selectedCourse?.let(courseId) == courseId(c)) { viewModel.selectCourse(c) } }),
        SetupStep(s.stepSpecialty, selectors?.specialties?.firstOrNull { it.id == state.selectedSpecialtyId }?.displayName,
            selectors?.specialties.orEmpty().map { sp -> StepOption(sp.id, sp.displayName, state.selectedSpecialtyId == sp.id) { viewModel.selectSpecialty(sp.id) } }),
    )
    val current = steps[step]
    val last = step == steps.lastIndex
    // Дальше первого шага — только когда селекторы уровня загрузились.
    val canNext = current.picked != null && !state.isLoading && (step > 0 || selectors != null)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        bottomBar = {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                if (step > 0) TextButton(onClick = { step-- }) { Text(s.text("wizardBack")) }
                Button(
                    onClick = { if (last) viewModel.apply() else step++ },
                    enabled = canNext,
                ) { Text(if (last) s.apply else s.text("wizardNext")) }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                steps.indices.forEach { i ->
                    Box(
                        Modifier
                            .weight(1f)
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(if (i <= step) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
                    )
                }
            }
            if (state.isLoading) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
            }
            if (step > 0) {
                FlowRow(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    steps.take(step).forEachIndexed { i, done ->
                        Text(
                            text = "${done.title}: ${done.picked.orEmpty()}",
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .clickable { step = i }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            SectionTitle(s.text("stepOf").replace("{n}", (step + 1).toString()).replace("{total}", steps.size.toString()) + ". " + current.title)
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 12.dp),
            ) {
                items(current.options, key = { it.key }) { option ->
                    OptionRow(label = option.label, selected = option.selected, onClick = option.onClick)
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
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 20.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
    )
}

@Composable
private fun OptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) MaterialTheme.colorScheme.surface else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(start = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f).padding(start = 4.dp),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface
        )
        RadioButton(selected = selected, onClick = onClick)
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
