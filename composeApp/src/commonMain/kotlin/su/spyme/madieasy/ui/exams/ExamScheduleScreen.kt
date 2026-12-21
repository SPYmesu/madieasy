package su.spyme.madieasy.ui.exams

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import kotlinx.datetime.daysUntil
import kotlinx.datetime.todayIn
import org.jetbrains.compose.resources.painterResource
import su.spyme.madieasy.resources.Res
import su.spyme.madieasy.resources.ms_event_note
import su.spyme.madieasy.ui.strings.dayMonth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDate
import su.spyme.madieasy.data.model.ExamScheduleState
import su.spyme.madieasy.data.model.Retake
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.ui.navigation.DEFAULT_NAV_FROM
import su.spyme.madieasy.ui.schedule.ExamCard
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.formatDate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExamScheduleScreen(
    viewModel: ExamScheduleViewModel,
    onBack: (() -> Unit)?,
    onOpenRoute: (from: String, to: String) -> Unit = { _, _ -> },
    navAvailable: Boolean = false,
) {
    val s = LocalStrings.current
    TrackScreenView("ExamSchedule")
    val state by viewModel.state.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val loadFailed by viewModel.loadFailed.collectAsState()
    val selectedGroup by viewModel.selectedGroup.collectAsState()
    val session by viewModel.session.collectAsState()
    val retakes by viewModel.retakes.collectAsState()
    val rangeText = { r: su.spyme.madieasy.data.model.DateRange -> "${s.dayMonth(r.start)} – ${s.dayMonth(r.end)}" }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(s.examScheduleTitle)
                        if (selectedGroup != null) {
                            Text(
                                text = selectedGroup!!.name,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                navigationIcon = {
                    if (onBack != null) IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                actions = {
                    IconButton(onClick = viewModel::refresh, enabled = !isLoading) {
                        Icon(Icons.Default.Refresh, contentDescription = s.refresh)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = isLoading,
            onRefresh = viewModel::refresh,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // Пересдачи — над сессией, пока их нет — ничего не занимают.
            Column(Modifier.fillMaxSize()) {
                RetakesBlock(retakes, showTeacher = true, modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp))
                Box(Modifier.weight(1f)) {
                    when (val current = state) {
                        is ExamScheduleState.Ready -> {
                            if (current.exams.isEmpty()) {
                                EmptyState(text = s.noExamsToday)
                            } else {
                                LazyColumn(
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    item(key = "summary") {
                                        // Сроки сессии — по графику, а без него — от первого экзамена до последнего.
                                        val range = session ?: su.spyme.madieasy.data.model.DateRange(current.exams.first().date, current.exams.last().date)
                                        val today = su.spyme.madieasy.data.model.madiToday()
                                        val next = current.exams.firstOrNull { it.date >= today }
                                        val days = next?.let { today.daysUntil(it.date) }
                                        val whenText = when (days) {
                                            null -> null
                                            0 -> s.text("today")
                                            1 -> s.text("tomorrow")
                                            else -> s.text("inDays").replace("{n}", days.toString())
                                        }
                                        SessionSummary(
                                            title = s.text("sessionDates").replace("{range}", rangeText(range)),
                                            subtitle = whenText?.let { s.text("examsCountFirst").replace("{count}", current.exams.size.toString()).replace("{when}", it) },
                                        )
                                    }
                                    items(current.exams.size) { i ->
                                        // Стрелка «как пройти» — только при доступной навигации.
                                        ExamCard(
                                            exam = current.exams[i],
                                            strings = s,
                                            showDate = true,
                                            showTeacher = true,
                                            onRoute = if (navAvailable) {
                                                { to: String -> onOpenRoute(DEFAULT_NAV_FROM, to) }
                                            } else null
                                        )
                                    }
                                }
                            }
                        }
                        is ExamScheduleState.NotYet -> {
                            EmptyState(
                                title = s.dayStatusExamSession,
                                text = s.examsAvailableFrom.replace(
                                    "{date}",
                                    formatDate(current.availableFrom)
                                ),
                                session = session?.let { s.text("sessionByCalendar").replace("{range}", rangeText(it)) to s.text("fromAcademicCalendar") },
                            )
                        }
                        ExamScheduleState.NoData -> {
                            EmptyState(
                                title = s.dayStatusExamSession,
                                text = s.dayStatusExamSessionStub,
                                session = session?.let { s.text("sessionByCalendar").replace("{range}", rangeText(it)) to s.text("fromAcademicCalendar") },
                            )
                        }
                        // Сохранённого расписания нет, а МАДИ не ответил: честно
                        // говорим, что не загрузилось, а не «опубликуют позже».
                        null -> when {
                            isLoading -> Unit
                            loadFailed -> EmptyState(
                                title = s.loadingError,
                                text = s.text("examsMadiUnavailable"),
                                action = s.retry to viewModel::refresh,
                            )
                            else -> EmptyState(title = s.dayStatusExamSession, text = s.dayStatusExamSessionStub)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Пересдачи из графиков МАДИ (повторная аттестация) — блок под сессией группы
 * или преподавателя. У группы рядом преподаватель, у преподавателя — группы.
 * Зеркало retakesBlock из webapp/js/exam-card.js.
 */
@Composable
fun RetakesBlock(retakes: List<Retake>?, showTeacher: Boolean, modifier: Modifier = Modifier) {
    if (retakes?.isEmpty() == true) return
    val s = LocalStrings.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            s.text("retakesTitle"),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, top = 8.dp),
        )
        // null – график пересдач не загрузился: не путаем с «пересдач нет».
        if (retakes == null) SessionSummary(s.text("retakesUnavailable"), null)
        for (r in retakes.orEmpty()) {
            val details = listOf(
                r.dates.mapNotNull { runCatching { s.dayMonth(LocalDate.parse(it)) }.getOrNull() }.joinToString(", "),
                r.time,
                if (showTeacher) r.teacher else r.groups.joinToString(", "),
                r.room,
            ).filter { it.isNotBlank() }.joinToString(" · ")
            SessionSummary(r.discipline, details)
        }
    }
}

/** Сводка над списком: сроки сессии и сколько экзаменов. */
@Composable
private fun SessionSummary(title: String, subtitle: String?) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(colors.surface)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(colors.error.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(Res.drawable.ms_event_note), contentDescription = null, tint = colors.error, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun EmptyState(
    text: String,
    title: String? = null,
    action: Pair<String, () -> Unit>? = null,
    session: Pair<String, String>? = null,
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (title != null) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (action != null) {
                Button(onClick = action.second, modifier = Modifier.padding(top = 8.dp)) { Text(action.first) }
            }
            if (session != null) {
                Spacer(Modifier.height(16.dp))
                SessionSummary(session.first, session.second)
            }
        }
    }
}

