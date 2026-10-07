package su.spyme.madieasy.ui.teacher

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.data.model.occursIn
import su.spyme.madieasy.data.model.TeacherLesson
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.ZaochLesson
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.analytics.extraOf
import su.spyme.madieasy.analytics.track
import su.spyme.madieasy.ui.navigation.RoomBadge
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.strings.Strings
import su.spyme.madieasy.ui.strings.resolveErrorText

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
    val isFavorite by viewModel.isFavorite.collectAsState()
    val showExams by viewModel.showExams.collectAsState()
    val examState by viewModel.examState.collectAsState()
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
                    // А экзамены есть только у очного: без очного источника
                    // кнопка вела бы в вечную заглушку.
                    if (viewModel.hasFullTime) {
                        TextButton(onClick = viewModel::toggleExams) {
                            Text(
                                text = if (showExams) s.scheduleTitle else s.examScheduleTitle,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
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
        PullToRefreshBox(
            isRefreshing = isLoading,
            onRefresh = viewModel::load,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when {
                isLoading && schedule == null -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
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
                    if (showExams) {
                        when (val es = examState) {
                            is su.spyme.madieasy.data.model.ExamScheduleState.Ready -> {
                                LazyColumn(
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    items(es.exams.size) { i ->
                                        TeacherExamCard(es.exams[i], s, onOpenRoute)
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
                    } else {
                        // Даты — той недели, что выбрана: текущей или следующей.
                        val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
                        val thisMonday = today.minus(today.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY)
                        val monday = if (weekType == viewModel.currentWeekType) thisMonday
                            else thisMonday.plus(7, DateTimeUnit.DAY)
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (schedule != null) item(key = "week") {
                                val weeks = listOf(WeekType.NUMERATOR to s.numerator, WeekType.DENOMINATOR to s.denominator)
                                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                                    weeks.forEachIndexed { i, (type, label) ->
                                        SegmentedButton(
                                            selected = weekType == type,
                                            onClick = { viewModel.setWeekType(type) },
                                            shape = SegmentedButtonDefaults.itemShape(i, weeks.size)
                                        ) { Text(label) }
                                    }
                                }
                            }
                            schedule?.days?.forEach { day ->
                                val lessons = day.lessons.filter { it.frequency.occursIn(weekType) }
                                val index = dayNames.indexOfFirst { day.dayOfWeek.lowercase().contains(it) }
                                val title = if (index < 0) day.dayOfWeek else {
                                    val date = monday.plus(index, DateTimeUnit.DAY)
                                    "${s.daysFull[index]}, ${date.dayOfMonth} ${s.monthsGenitive[date.monthNumber - 1]}"
                                }
                                if (lessons.isNotEmpty()) item(key = "day-${day.dayOfWeek}") {
                                    TeacherDayCard(title, lessons, s, onOpenRoute)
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

// Ищем день по русскому названию — так их отдаёт парсер.
private val dayNames = listOf("понедельник", "вторник", "среда", "четверг", "пятница", "суббота")

@Composable
private fun TeacherDayCard(title: String, lessons: List<TeacherLesson>, s: Strings, onOpenRoute: ((String) -> Unit)?) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(8.dp))
            lessons.forEachIndexed { index, lesson ->
                TeacherLessonRow(lesson, s, onOpenRoute)
                if (index < lessons.lastIndex) {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 8.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun TeacherLessonRow(lesson: TeacherLesson, s: Strings, onOpenRoute: ((String) -> Unit)?) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = lesson.time,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            if (lesson.room.isNotEmpty()) RoomBadge(lesson.room, onOpenRoute)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = lesson.subject,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(Modifier.height(2.dp))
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
                text = "${date.dayOfMonth} ${s.monthsGenitive[date.monthNumber - 1]}",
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

@Composable
private fun LessonTypeChip(type: LessonType, s: Strings) {
    val (label, color) = when (type) {
        LessonType.LECTURE -> s.lecture to MaterialTheme.colorScheme.secondary
        LessonType.PRACTICE -> s.practice to MaterialTheme.colorScheme.primary
        LessonType.LAB -> s.lab to MaterialTheme.colorScheme.tertiary
        LessonType.OTHER -> s.lesson to MaterialTheme.colorScheme.onSurfaceVariant
        LessonType.EXAM -> s.examLabel to MaterialTheme.colorScheme.error
    }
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

private fun frequencyLabel(frequency: Frequency, s: Strings): String = when (frequency) {
    Frequency.WEEKLY -> ""
    Frequency.NUMERATOR -> s.numerator
    Frequency.DENOMINATOR -> s.denominator
    Frequency.NUMERATOR_MONTHLY -> s.numeratorMonthly
    Frequency.DENOMINATOR_MONTHLY -> s.denominatorMonthly
    Frequency.OTHER -> ""
}

@Composable
private fun TeacherExamCard(exam: su.spyme.madieasy.data.model.Exam, s: Strings, onOpenRoute: ((String) -> Unit)?) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = formatDateWithMonth(exam.date, s),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error
                )
                if (exam.room.isNotEmpty()) RoomBadge(exam.room, onOpenRoute)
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
        }
    }
}

private fun formatTime(hour: Int, minute: Int): String =
    "${hour.toString().padStart(2, '0')}:${minute.toString().padStart(2, '0')}"

private fun formatDate(date: kotlinx.datetime.LocalDate): String {
    val d = date.dayOfMonth.toString().padStart(2, '0')
    val m = date.monthNumber.toString().padStart(2, '0')
    return "$d.$m.${date.year}"
}

private fun formatDateWithMonth(date: kotlinx.datetime.LocalDate, s: Strings): String =
    "${date.dayOfMonth} ${s.monthsGenitive[date.monthNumber - 1]} ${date.year}"
