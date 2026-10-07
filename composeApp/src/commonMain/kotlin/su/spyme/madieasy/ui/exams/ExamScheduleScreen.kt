package su.spyme.madieasy.ui.exams

import androidx.compose.foundation.layout.*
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
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.ui.navigation.DEFAULT_NAV_FROM
import su.spyme.madieasy.ui.schedule.ExamCard
import su.spyme.madieasy.ui.strings.LocalStrings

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

private fun formatDate(date: LocalDate): String {
    val d = date.dayOfMonth.toString().padStart(2, '0')
    val m = date.monthNumber.toString().padStart(2, '0')
    return "$d.$m.${date.year}"
}
