package su.spyme.madieasy.ui.curriculum

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import su.spyme.madieasy.data.model.Curriculum
import su.spyme.madieasy.data.model.CurriculumDiscipline
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.strings.Strings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CurriculumScreen(
    viewModel: CurriculumViewModel,
    onBack: () -> Unit,
    onEdit: () -> Unit
) {
    val s = LocalStrings.current
    TrackScreenView("Curriculum")
    val cached by viewModel.cachedCurriculum.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(s.curriculumTitle) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                actions = {
                    IconButton(onClick = viewModel::refreshCachedCurriculum) {
                        Icon(Icons.Default.Refresh, contentDescription = s.refresh)
                    }
                    IconButton(onClick = onEdit) {
                        Icon(Icons.Default.Edit, contentDescription = s.calendarSetupConfigure)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { padding ->
        val curriculum = cached?.curriculum
        if (curriculum == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = s.curriculumNotConfigured,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = onEdit) { Text(s.calendarSetupConfigure) }
                }
            }
            return@Scaffold
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item { MetaCard(curriculum, s) }
            items(curriculum.disciplines.size) { i ->
                DisciplineCard(curriculum.disciplines[i], s)
            }
        }
    }
}

@Composable
private fun MetaCard(curriculum: Curriculum, s: Strings) {
    val meta = curriculum.meta
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = meta.courseSemester.ifEmpty { s.curriculumTitle },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(8.dp))
            MetaRow(s.educationLevel, meta.level)
            MetaRow(s.academicYear, meta.year)
            MetaRow(s.studyForm, meta.form)
            if (meta.weeksInSemester > 0) {
                MetaRow(s.weeksInSemester, meta.weeksInSemester.toString())
            }
        }
    }
}

@Composable
private fun MetaRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun DisciplineCard(d: CurriculumDiscipline, s: Strings) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            // Название предмета
            Text(
                text = d.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )

            // Бейджи с формами контроля (экзамен, зачёт, курсовая…).
            val badges = mutableListOf<Pair<String, Color>>()
            if (d.hasExam) badges += s.controlExam to MaterialTheme.colorScheme.error
            if (d.hasZachet) badges += s.controlZachet to MaterialTheme.colorScheme.secondary
            if (d.hasCourseWork) badges += s.controlCourseWork to MaterialTheme.colorScheme.tertiary
            if (d.hasCourseProject) badges += s.controlCourseProject to MaterialTheme.colorScheme.tertiary
            if (badges.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    badges.forEach { (label, color) ->
                        ControlBadge(label, color)
                    }
                }
            }

            // Часы в неделю по дисциплине.
            val parts = mutableListOf<String>()
            // «Часов в неделю: Лекции 1, Практика 2» — без второго двоеточия.
            if (d.lectureHours > 0) parts += "${s.hoursLectures} ${d.lectureHours}"
            if (d.practiceHours > 0) parts += "${s.hoursPractice} ${d.practiceHours}"
            if (d.labHours > 0) parts += "${s.hoursLab} ${d.labHours}"
            if (parts.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "${s.hoursPerWeek}: ${parts.joinToString(", ")}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Дополнительные работы
            val extras = mutableListOf<String>()
            if (d.rgrCount > 0) extras += "${s.workRgr}: ${d.rgrCount}"
            if (d.referatCount > 0) extras += "${s.workReferat}: ${d.referatCount}"
            if (d.practiceWeeks > 0) extras += "${s.practiceWeeks}: ${d.practiceWeeks}"
            if (extras.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = extras.joinToString(", "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun FlowRow(
    horizontalArrangement: Arrangement.Horizontal,
    verticalArrangement: Arrangement.Vertical,
    content: @Composable () -> Unit
) {
    androidx.compose.foundation.layout.FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = horizontalArrangement,
        verticalArrangement = verticalArrangement,
        content = { content() }
    )
}

@Composable
private fun ControlBadge(label: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = color.copy(alpha = 0.15f)
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontWeight = FontWeight.SemiBold
        )
    }
}
