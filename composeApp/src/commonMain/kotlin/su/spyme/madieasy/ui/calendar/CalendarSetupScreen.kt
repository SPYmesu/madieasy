package su.spyme.madieasy.ui.calendar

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
import su.spyme.madieasy.data.model.EducationLevel
import su.spyme.madieasy.data.model.StudyForm
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.strings.Strings
import su.spyme.madieasy.ui.strings.resolveErrorText

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CalendarSetupScreen(
    viewModel: CalendarViewModel,
    onBack: () -> Unit,
    onFinished: () -> Unit
) {
    val s = LocalStrings.current
    TrackScreenView("CalendarSetup")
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
                title = { Text(s.calendarSetupTitle) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                actions = {
                    if (state.canApply) {
                        IconButton(
                            onClick = viewModel::apply,
                            enabled = !state.isLoading
                        ) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = s.apply,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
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
                // Шаг 1: уровень образования
                item {
                    SectionTitle(s.stepEducationLevel)
                }
                items(state.levels, key = { it.id }) { level ->
                    OptionRow(
                        label = levelLabel(level, s),
                        selected = state.selectedLevel == level,
                        onClick = { viewModel.selectLevel(level) }
                    )
                }

                // Шаг 2: селекторы (только когда выбран уровень и селекторы загружены)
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

                    item { SectionTitle(s.stepCourse) }
                    items(selectors.courses, key = { "c$it" }) { course ->
                        OptionRow(
                            label = "$course",
                            selected = state.selectedCourseNo == course,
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

                if (state.error == "no_data") {
                    item {
                        Text(
                            text = s.noDataForSelection,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    }
                } else if (state.error != null) {
                    item {
                        Text(
                            text = s.resolveErrorText(state.error),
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
