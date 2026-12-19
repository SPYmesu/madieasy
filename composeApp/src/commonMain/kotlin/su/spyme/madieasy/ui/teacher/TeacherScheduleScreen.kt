package su.spyme.madieasy.ui.teacher

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import su.spyme.madieasy.data.link.ShareLink
import su.spyme.madieasy.data.link.url
import su.spyme.madieasy.ui.components.LoadingIndicator
import su.spyme.madieasy.ui.components.PillSegments
import su.spyme.madieasy.ui.components.Segment
import su.spyme.madieasy.ui.components.weekSegments
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.todayIn
import su.spyme.madieasy.data.model.WEEKDAY_NAMES
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.data.model.occursIn
import su.spyme.madieasy.data.model.TeacherLesson
import su.spyme.madieasy.data.model.ZaochLesson
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.analytics.extraOf
import su.spyme.madieasy.analytics.track
import su.spyme.madieasy.ui.navigation.RoomBadge
import su.spyme.madieasy.shareLink
import su.spyme.madieasy.ui.schedule.ExamCard
import su.spyme.madieasy.ui.exams.RetakesBlock
import su.spyme.madieasy.ui.schedule.LessonTypeChip
import su.spyme.madieasy.ui.schedule.frequencyLabel
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.strings.Strings
import su.spyme.madieasy.ui.strings.resolveErrorText
import su.spyme.madieasy.ui.strings.dayMonth
import su.spyme.madieasy.ui.formatDate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TeacherScheduleScreen(
    viewModel: TeacherScheduleViewModel,
    onBack: () -> Unit,
    // Маршрут до кабинета без точки «откуда»: смотрящий — не этот
    // преподаватель, откуда идти, он укажет сам. null — навигация недоступна.
    onOpenRoute: ((to: String) -> Unit)? = null,
) {
    val s = LocalStrings.current
    TrackScreenView("TeacherSchedule")
    LaunchedEffect(viewModel.displayName) {
        track(
            name = "teacher_schedule_viewed",
            screen = "TeacherSchedule",
            extra = extraOf("teacher" to viewModel.displayName),
        )
    }
    val schedule by viewModel.schedule.collectAsState()
    val zaochLessons by viewModel.zaochLessons.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val error by viewModel.error.collectAsState()
    val notPublished by viewModel.notPublished.collectAsState()
    val isFavorite by viewModel.isFavorite.collectAsState()
    val showExams by viewModel.showExams.collectAsState()
    val examState by viewModel.examState.collectAsState()
    val retakes by viewModel.retakes.collectAsState()
    val weekType by viewModel.weekType.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = viewModel.displayName,
                        style = MaterialTheme.typography.titleMedium
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                actions = {
                    // Ссылка держится на id или заочном ключе; без обоих её некуда открыть.
                    if (viewModel.fullTimeId >= 0 || viewModel.extramuralKey.isNotEmpty()) IconButton(onClick = {
                        track(name = "teacher_shared", screen = "TeacherSchedule", extra = extraOf("teacher" to viewModel.displayName))
                        shareLink(
                            text = viewModel.displayName,
                            url = ShareLink.Teacher.of(viewModel.fullTimeId, viewModel.extramuralKey).url(),
                        )
                    }) {
                        Icon(Icons.Filled.Share, contentDescription = s.navShare)
                    }
                    // Звезда — у любого преподавателя, включая заочного-only:
                    // у него есть свой ключ избранного.
                    if (viewModel.canFavorite) {
                        IconButton(onClick = viewModel::toggleFavorite) {
                            Icon(
                                Icons.Filled.Star,
                                contentDescription = null,
                                tint = if (isFavorite) MaterialTheme.colorScheme.tertiary
                                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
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
        Column(Modifier.fillMaxSize().padding(padding)) {
        // Экзамены есть только у очного: без очного источника
        // переключатель вёл бы в вечную заглушку.
        if (viewModel.hasFullTime) {
            PillSegments(
                items = listOf(Segment(s.text("tabLessons")), Segment(s.text("tabExams"))),
                selected = if (showExams) 1 else 0,
                onSelect = { if ((it == 1) != showExams) viewModel.toggleExams() },
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp),
            )
        }
        PullToRefreshBox(
            isRefreshing = isLoading,
            onRefresh = viewModel::load,
            modifier = Modifier.fillMaxSize()
        ) {
            when {
                isLoading && schedule == null -> LoadingIndicator()
                notPublished -> {
                    Box(
                        Modifier.fillMaxSize().padding(horizontal = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = s.text("zaochNotPublishedTeacher"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
                error != null && schedule == null -> {
                    Box(
                        Modifier.fillMaxSize().padding(horizontal = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = s.resolveErrorText(error),
                                color = MaterialTheme.colorScheme.error,
                                textAlign = TextAlign.Center
                            )
                            Spacer(Modifier.height(16.dp))
                            Button(onClick = viewModel::load) { Text(s.retry) }
                        }
                    }
                }
                schedule != null || zaochLessons.isNotEmpty() -> {
                    if (showExams) Column(Modifier.fillMaxSize()) {
                        // Пересдачи — над сессией, пока их нет — ничего не занимают.
                        RetakesBlock(retakes, showTeacher = false, modifier = Modifier.padding(horizontal = 16.dp))
                        Box(Modifier.weight(1f)) {
                            when (val es = examState) {
                                is su.spyme.madieasy.data.model.ExamScheduleState.Ready -> {
                                    LazyColumn(
                                        modifier = Modifier.fillMaxSize(),
                                        contentPadding = PaddingValues(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        items(es.exams.size) { i ->
                                            ExamCard(
                                                exam = es.exams[i],
                                                strings = s,
                                                showDate = true,
                                                showTeacher = false,
                                                onRoute = onOpenRoute
                                            )
                                        }
                                    }
                                }
                                is su.spyme.madieasy.data.model.ExamScheduleState.NotYet -> {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Text(
                                            s.examsAvailableFrom.replace("{date}", formatDate(es.availableFrom)),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                else -> {
                                    // NoData / null: расписания сессии нет. Спиннер
                                    // тут крутился бы вечно — ошибка загрузки уже
                                    // проглочена во ViewModel.
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Text(
                                            s.dayStatusExamSessionStub,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        // Даты — той недели, что выбрана: текущей или следующей.
                        val today = su.spyme.madieasy.data.model.madiToday()
                        val thisMonday = today.minus(today.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY)
                        val monday = if (weekType == viewModel.currentWeekType) thisMonday
                            else thisMonday.plus(7, DateTimeUnit.DAY)
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (schedule != null) item(key = "week") {
                                // Неделя словами — эта или следующая, под ними числитель
                                // и знаменатель. Тип текущей неизвестен — только названия.
                                val current = viewModel.currentWeekType
                                val known = current != WeekType.UNKNOWN
                                val order = if (known) listOf(current, if (current == WeekType.NUMERATOR) WeekType.DENOMINATOR else WeekType.NUMERATOR)
                                    else listOf(WeekType.NUMERATOR, WeekType.DENOMINATOR)
                                PillSegments(
                                    items = if (known) weekSegments(current, s) else listOf(Segment(s.numerator), Segment(s.denominator)),
                                    selected = order.indexOf(weekType),
                                    onSelect = { viewModel.setWeekType(order[it]) },
                                )
                            }
                            schedule?.days?.forEach { day ->
                                val lessons = day.lessons.filter { it.frequency.occursIn(weekType) }
                                val index = WEEKDAY_NAMES.indexOfFirst { day.dayOfWeek.lowercase().contains(it) }
                                val dayName = if (index < 0) day.dayOfWeek else s.daysFull[index]
                                val date = if (index < 0) null else s.dayMonth(monday.plus(index, DateTimeUnit.DAY))
                                if (lessons.isNotEmpty()) item(key = "day-${day.dayOfWeek}") {
                                    TeacherDay(dayName, date, lessons, s, onOpenRoute)
                                }
                            }
                            // Заочные пары преподавателя — по конкретным датам.
                            val byDate = zaochLessons.groupBy { it.date }.toList().sortedBy { it.first }
                            if (byDate.isNotEmpty()) {
                                item(key = "zaoch-header") {
                                    Text(
                                        text = s.educationExtramural,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(top = 8.dp)
                                    )
                                }
                                byDate.forEach { (date, lessons) ->
                                    item(key = "zaoch-$date") {
                                        ZaochDateCard(date, lessons, s, onOpenRoute)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
        }
}

/** День: заголовок «Вторник, 13 октября», под ним — пары карточками. */
@Composable
private fun TeacherDay(dayName: String, date: String?, lessons: List<TeacherLesson>, s: Strings, onOpenRoute: ((String) -> Unit)?) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.padding(start = 4.dp, top = 8.dp)) {
            Text(dayName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            if (date != null) Text(", $date", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        lessons.forEach { TeacherLessonCard(it, s, onOpenRoute) }
    }
}

@Composable
private fun TeacherLessonCard(lesson: TeacherLesson, s: Strings, onOpenRoute: ((String) -> Unit)?) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = lesson.time,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            if (lesson.room.isNotEmpty()) RoomBadge(lesson.room, onOpenRoute)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = lesson.subject,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(Modifier.height(8.dp))
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            LessonTypeChip(lesson.type, s)
            val freq = frequencyLabel(lesson.frequency, s)
            if (freq.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                ) {
                    Text(
                        text = freq,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            lesson.groups.forEach { group ->
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer
                ) {
                    Text(
                        text = group,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
            }
        }
    }
}

@Composable
private fun ZaochDateCard(date: LocalDate, lessons: List<ZaochLesson>, s: Strings, onOpenRoute: ((String) -> Unit)?) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = s.dayMonth(date),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(8.dp))
            lessons.sortedBy { it.time }.forEachIndexed { index, l ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    Text(
                        text = l.time,
                        modifier = Modifier.width(96.dp),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Column(Modifier.weight(1f)) {
                        Text(l.subject, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface)
                        if (l.who.isNotEmpty()) Text(l.who, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (l.room.isNotEmpty()) Box(Modifier.padding(top = 4.dp)) { RoomBadge(l.room, onOpenRoute) }
                        if (l.isExam) Text(s.examLabel, style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                    }
                }
                if (index < lessons.lastIndex) HorizontalDivider(
                    modifier = Modifier.padding(vertical = 8.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
            }
        }
    }
}

