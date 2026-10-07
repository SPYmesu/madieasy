package su.spyme.madieasy.ui.calendar

import androidx.compose.foundation.background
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDate
import su.spyme.madieasy.data.model.currentPeriod
import su.spyme.madieasy.ui.strings.periodText
import kotlinx.datetime.toLocalDateTime
import su.spyme.madieasy.data.model.AcademicActivity
import su.spyme.madieasy.data.model.AcademicCalendar
import su.spyme.madieasy.data.model.ActivityType
import su.spyme.madieasy.data.model.DateRange
import su.spyme.madieasy.data.model.SemesterSchedule
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.strings.Strings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CalendarScreen(
    viewModel: CalendarViewModel,
    onBack: () -> Unit,
    onEdit: () -> Unit
) {
    val s = LocalStrings.current
    TrackScreenView("Calendar")
    val cached by viewModel.cachedCalendar.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(s.calendarTitle) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                actions = {
                    IconButton(onClick = viewModel::refreshCachedCalendar) {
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
        val calendar = cached?.calendar
        if (calendar == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = s.academicCalendarNotConfigured,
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
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Главное — что идёт сейчас и семестры; стандарт и форма обучения
            // нужны редко, поэтому они в конце.
            val today = kotlinx.datetime.Clock.System.now()
                .toLocalDateTime(kotlinx.datetime.TimeZone.currentSystemDefault()).date
            calendar.currentPeriod(today)?.let { period ->
                item {
                    Text(
                        text = s.periodText(period),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            calendar.semesters.forEach { semester ->
                item { SemesterCard(semester, s) }
            }

            if (calendar.holidays.isNotEmpty()) {
                item { HolidaysCard(calendar.holidays, s) }
            }

            item { MetaCard(calendar, s) }
        }
    }
}

@Composable
private fun MetaCard(calendar: AcademicCalendar, s: Strings) {
    val meta = calendar.meta
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = s.academicMeta,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(8.dp))
            MetaRow(s.standard, meta.standard)
            MetaRow(s.educationLevel, meta.level)
            MetaRow(s.academicYear, meta.year)
            MetaRow(s.studyForm, meta.form)
            MetaRow(s.course, meta.course.toString())
            meta.semester1Start?.let { MetaRow(s.semester1Start, formatDate(it)) }
            meta.semester2Start?.let { MetaRow(s.semester2Start, formatDate(it)) }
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
private fun HolidaysCard(holidays: List<DateRange>, s: Strings) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = s.holidaysSection,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.error
            )
            Spacer(Modifier.height(8.dp))
            holidays.forEach { range ->
                Text(
                    text = formatRange(range),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(vertical = 1.dp)
                )
            }
        }
    }
}

@Composable
private fun SemesterCard(semester: SemesterSchedule, s: Strings) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = if (semester.number == 1) s.semester1 else s.semester2,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(8.dp))
            semester.activities.forEach { activity ->
                ActivityRow(activity, s)
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}

@Composable
private fun ActivityRow(activity: AcademicActivity, s: Strings) {
    val color = activityColor(activity.type)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .width(4.dp)
                .height(40.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(color)
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = activityLabel(activity.type, s).ifEmpty { activity.rawTitle },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = formatActivityDates(activity),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun activityColor(type: ActivityType): Color = when (type) {
    ActivityType.THEORY -> MaterialTheme.colorScheme.primary
    ActivityType.EXAM_SESSION -> MaterialTheme.colorScheme.error
    ActivityType.INTERNSHIP_PRODUCTION,
    ActivityType.INTERNSHIP_ACADEMIC -> MaterialTheme.colorScheme.tertiary
    ActivityType.VACATION -> MaterialTheme.colorScheme.secondary
    ActivityType.SEMESTER_START -> MaterialTheme.colorScheme.outline
    ActivityType.OTHER -> MaterialTheme.colorScheme.outline
}

private fun activityLabel(type: ActivityType, s: Strings): String = when (type) {
    ActivityType.THEORY -> s.activityTheory
    ActivityType.EXAM_SESSION -> s.activityExamSession
    ActivityType.INTERNSHIP_PRODUCTION -> s.activityInternshipProduction
    ActivityType.INTERNSHIP_ACADEMIC -> s.activityInternshipAcademic
    ActivityType.VACATION -> s.activityVacation
    ActivityType.SEMESTER_START -> s.activitySemesterStart
    ActivityType.OTHER -> ""
}

private fun formatDate(date: LocalDate): String {
    val d = date.dayOfMonth.toString().padStart(2, '0')
    val m = date.monthNumber.toString().padStart(2, '0')
    return "$d.$m.${date.year}"
}

private fun formatRange(range: DateRange): String {
    return if (range.start == range.end) formatDate(range.start)
    else "${formatDate(range.start)} – ${formatDate(range.end)}"
}

private fun formatActivityDates(activity: AcademicActivity): String {
    val end = activity.end ?: return formatDate(activity.start)
    if (activity.start == end) return formatDate(activity.start)
    return "${formatDate(activity.start)} – ${formatDate(end)}"
}
