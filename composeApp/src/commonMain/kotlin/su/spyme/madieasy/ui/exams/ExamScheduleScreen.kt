package su.spyme.madieasy.ui.exams

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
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
import su.spyme.madieasy.data.model.Exam
import su.spyme.madieasy.data.model.ExamScheduleState
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.ui.navigation.DEFAULT_NAV_FROM
import su.spyme.madieasy.ui.navigation.firstRoomToken
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.strings.Strings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExamScheduleScreen(
    viewModel: ExamScheduleViewModel,
    onBack: () -> Unit,
    onOpenRoute: (from: String, to: String) -> Unit = { _, _ -> },
    navAvailable: Boolean = false,
) {
    val s = LocalStrings.current
    TrackScreenView("ExamSchedule")
    val state by viewModel.state.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val loadFailed by viewModel.loadFailed.collectAsState()
    val selectedGroup by viewModel.selectedGroup.collectAsState()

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
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                actions = {
                    IconButton(onClick = viewModel::refresh, enabled = !isLoading) {
                        Icon(Icons.Default.Refresh, contentDescription = s.refresh)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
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
                            items(current.exams.size) { i ->
                                // Стрелка «как пройти» — только при доступной навигации.
                                ExamListCard(current.exams[i], s,
                                    onOpenRoute = if (navAvailable) onOpenRoute else null)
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
                        )
                    )
                }
                ExamScheduleState.NoData -> {
                    EmptyState(title = s.dayStatusExamSession, text = s.dayStatusExamSessionStub)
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

@Composable
private fun EmptyState(text: String, title: String? = null, action: Pair<String, () -> Unit>? = null) {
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
        }
    }
}

@Composable
private fun ExamListCard(
    exam: Exam,
    strings: Strings,
    onOpenRoute: ((from: String, to: String) -> Unit)? = null,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            // Дата + аудитория
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = formatDateWithMonth(exam.date, strings),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error
                )
                if (exam.room.isNotEmpty()) {
                    val navTarget = firstRoomToken(exam.room)
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = if (onOpenRoute != null && navTarget != null) {
                            Modifier.clickable { onOpenRoute(DEFAULT_NAV_FROM, navTarget) }
                        } else {
                            Modifier
                        }
                    ) {
                        Text(
                            text = exam.room + (if (onOpenRoute != null && navTarget != null) "  →" else ""),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = formatTime(exam.dateTime.hour, exam.dateTime.minute),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = exam.subject,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (exam.teacher.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = exam.teacher,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun formatTime(hour: Int, minute: Int): String {
    val h = hour.toString().padStart(2, '0')
    val m = minute.toString().padStart(2, '0')
    return "$h:$m"
}

private fun formatDate(date: LocalDate): String {
    val d = date.dayOfMonth.toString().padStart(2, '0')
    val m = date.monthNumber.toString().padStart(2, '0')
    return "$d.$m.${date.year}"
}

private fun formatDateWithMonth(date: LocalDate, strings: Strings): String {
    val month = strings.monthsGenitive[date.monthNumber - 1]
    return "${date.dayOfMonth} $month ${date.year}"
}
