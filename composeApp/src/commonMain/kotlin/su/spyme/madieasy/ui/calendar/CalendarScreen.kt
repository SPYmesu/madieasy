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
import su.spyme.madieasy.data.model.examSession
import su.spyme.madieasy.data.model.AcademicPeriod
import su.spyme.madieasy.ui.strings.dayMonth
import kotlinx.datetime.daysUntil
import su.spyme.madieasy.ui.strings.periodText
import kotlinx.datetime.todayIn
import su.spyme.madieasy.data.model.AcademicActivity
import su.spyme.madieasy.data.model.AcademicCalendar
import su.spyme.madieasy.data.model.ActivityType
import su.spyme.madieasy.data.model.DateRange
import su.spyme.madieasy.data.model.SemesterSchedule
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.strings.Strings
import su.spyme.madieasy.ui.formatDate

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
                    containerColor = MaterialTheme.colorScheme.background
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
            val today = kotlinx.datetime.Clock.System.todayIn(kotlinx.datetime.TimeZone.currentSystemDefault())
            calendar.currentPeriod(today)?.let { period ->
                item { NowCard(period, calendar.examSession(today), today, s) }
            }

            calendar.semesters.forEach { semester ->
                item {
                    SectionTitle(if (semester.number == 1) s.semester1 else s.semester2)
                    SemesterCard(semester, today, s)
                }
            }

            if (calendar.holidays.isNotEmpty()) {
                item {
                    SectionTitle(s.holidaysSection)
                    HolidaysCard(calendar.holidays, s)
                }
            }

            item {
                SectionTitle(s.text("calendarParams"))
                MetaCard(calendar, s)
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 8.dp),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Что идёт сейчас: подпись периода, сколько прошло и сколько до сессии. */
@Composable
private fun NowCard(period: AcademicPeriod, session: DateRange?, today: LocalDate, s: Strings) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(colors.primaryContainer)
            .padding(16.dp)
    ) {
        Text(s.periodText(period), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = colors.onPrimaryContainer)
        val end = period.activity.end
        if (period.isNow && end != null && end > period.activity.start) {
            val total = period.activity.start.daysUntil(end).toFloat()
            val passed = period.activity.start.daysUntil(today).coerceIn(0, total.toInt())
            Spacer(Modifier.height(12.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(colors.onPrimaryContainer.copy(alpha = 0.2f))
            ) {
                Box(Modifier.fillMaxWidth(passed / total).fillMaxHeight().background(colors.onPrimaryContainer))
            }
        }
        val days = session?.let { today.daysUntil(it.start) }
        if (days != null && days > 0) {
            Spacer(Modifier.height(12.dp))
            Text(
                s.text("sessionInDays").replace("{n}", days.toString()),
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.onPrimaryContainer.copy(alpha = 0.12f))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = colors.onPrimaryContainer,
            )
        }
    }
}

@Composable
private fun MetaCard(calendar: AcademicCalendar, s: Strings) {
    val meta = calendar.meta
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        MetaRow(s.educationLevel, meta.level)
        MetaRow(s.academicYear, meta.year)
        MetaRow(s.studyForm, meta.form)
        MetaRow(s.course, meta.course.toString())
        MetaRow(s.standard, meta.standard)
        meta.semester1Start?.let { MetaRow(s.semester1Start, formatDate(it)) }
        meta.semester2Start?.let { MetaRow(s.semester2Start, formatDate(it)) }
    }
}

@Composable
private fun MetaRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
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

/** Праздничные дни — плашками. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HolidaysCard(holidays: List<DateRange>, s: Strings) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        holidays.forEach { range ->
            Text(
                text = if (range.start == range.end) s.dayMonth(range.start) else "${s.dayMonth(range.start)} – ${s.dayMonth(range.end)}",
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.error.copy(alpha = 0.12f))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/**
 * Семестр: его сроки, полоса периодов в масштабе времени с отметкой
 * «сегодня» и периоды строками — идущий выделен.
 */
@Composable
private fun SemesterCard(semester: SemesterSchedule, today: LocalDate, s: Strings) {
    val colors = MaterialTheme.colorScheme
    val spans = semester.activities.filter { it.end != null && it.type != ActivityType.SEMESTER_START }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(colors.surface)
            .padding(16.dp)
    ) {
        if (spans.isNotEmpty()) {
            val start = spans.minOf { it.start }
            val end = spans.maxOf { it.end!! }
            Text("${s.dayMonth(start)} – ${s.dayMonth(end)}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = colors.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val total = (start.daysUntil(end) + 1).toFloat()
                Row(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    spans.forEach { a ->
                        Box(Modifier.weight((a.start.daysUntil(a.end!!) + 1).toFloat()).fillMaxHeight().background(activityColor(a.type)))
                    }
                }
                if (today in start..end) {
                    val x = maxWidth * (start.daysUntil(today) / total)
                    Box(Modifier.offset(x = x - 1.dp, y = (-3).dp).width(2.dp).height(16.dp).background(colors.onSurface))
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        semester.activities.forEach { activity -> ActivityRow(activity, today, s) }
    }
}

@Composable
private fun ActivityRow(activity: AcademicActivity, today: LocalDate, s: Strings) {
    val current = activity.end != null && today in activity.start..activity.end!!
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(activityColor(activity.type)))
        Spacer(Modifier.width(10.dp))
        Text(
            text = activityLabel(activity.type, s).ifEmpty { activity.rawTitle },
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = shortDates(activity),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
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

/** «1.09 – 29.12»: год и так понятен из семестра. */
private fun shortDates(activity: AcademicActivity): String {
    fun short(d: LocalDate) = "${d.dayOfMonth}.${d.monthNumber.toString().padStart(2, '0')}"
    val end = activity.end
    return if (end == null || end == activity.start) short(activity.start) else "${short(activity.start)} – ${short(end)}"
}
