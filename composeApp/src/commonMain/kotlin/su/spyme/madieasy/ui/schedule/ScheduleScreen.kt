package su.spyme.madieasy.ui.schedule

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.*
import su.spyme.madieasy.data.model.*
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.ui.icons.LocalIcons
import su.spyme.madieasy.ui.navigation.DEFAULT_NAV_FROM
import su.spyme.madieasy.ui.navigation.RoomBadge
import su.spyme.madieasy.ui.navigation.pickNavFromForLesson
import su.spyme.madieasy.ui.navigation.routableRoom
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.strings.Strings
import su.spyme.madieasy.ui.strings.resolveErrorText
import androidx.compose.ui.graphics.Color

private const val TOTAL_PAGES = 10001 // large enough for "infinite" scroll
private const val CENTER_PAGE = 5000
private const val MILLIS_PER_DAY = 86_400_000L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleScreen(
    viewModel: ScheduleViewModel,
    onOpenSettings: () -> Unit,
    onSetupCalendar: () -> Unit,
    onFindTeacher: (String) -> Unit = {},
    onOpenRoute: (from: String, to: String) -> Unit = { _, _ -> },
    navAvailable: Boolean = false,
) {
    val s = LocalStrings.current
    TrackScreenView("Schedule")
    val schedule by viewModel.schedule.collectAsState()
    val weekType by viewModel.weekType.collectAsState()
    val weekCalendarEntries by viewModel.weekCalendar.collectAsState()
    val selectedGroup by viewModel.selectedGroup.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val error by viewModel.error.collectAsState()
    val calendar by viewModel.academicCalendar.collectAsState()
    val yearPrompt by viewModel.yearTransitionPrompt.collectAsState()
    val examState by viewModel.examState.collectAsState()
    val lessonPins by viewModel.lessonPins.collectAsState()
    val lessonNotes by viewModel.lessonNotes.collectAsState()
    val staleSince by viewModel.staleSince.collectAsState()
    // Субъект: очная группа рендерится из [schedule], заочная группа и
    // преподаватель — из сессионных пар по датам (collectAsState нужны,
    // чтобы пейджер перерисовался, когда данные догрузятся).
    val selectedSubject by viewModel.selectedSubject.collectAsState()
    val zaochLessons by viewModel.zaochLessons.collectAsState()
    val teacherWeek by viewModel.teacherWeek.collectAsState()
    val teacherExams by viewModel.teacherExams.collectAsState()
    val nonGroupSubject = selectedSubject != null &&
        selectedSubject !is su.spyme.madieasy.data.model.ScheduleSubject.FullTimeGroup
    val subjectDataReady = zaochLessons.isNotEmpty() || teacherWeek != null

    // Состояние диалога заметки.
    var noteDialogLesson by remember { mutableStateOf<Lesson?>(null) }
    var noteDialogDate by remember { mutableStateOf<LocalDate?>(null) }
    val noteOwner = selectedSubject?.noteOwner.orEmpty()

    noteDialogLesson?.let { lesson ->
        val date = noteDialogDate ?: return@let
        val existingNote = lessonNotes.noteFor(noteOwner, lesson.subject, date)
        NoteDialog(
            subject = lesson.subject,
            initialText = existingNote?.text ?: "",
            // Новая заметка — на эту дату: чаще пишут «сдать реферат», чем
            // то, что повторяется каждую неделю.
            initialEveryWeek = existingNote != null && existingNote.date.isEmpty(),
            dateText = "${date.dayOfMonth} ${s.monthsGenitive[date.monthNumber - 1]}",
            strings = s,
            onSave = { text, everyWeek ->
                viewModel.saveNote(lesson.subject, date, text, everyWeek, existingNote)
                noteDialogLesson = null
            },
            onDelete = if (existingNote != null) {
                {
                    viewModel.deleteNote(existingNote)
                    noteDialogLesson = null
                }
            } else null,
            onDismiss = { noteDialogLesson = null }
        )
    }

    // Состояние нижнего шита (детали пары).
    var sheetLesson by remember { mutableStateOf<Lesson?>(null) }
    var sheetConflicts by remember { mutableStateOf<List<Lesson>>(emptyList()) }
    var sheetDate by remember { mutableStateOf<LocalDate?>(null) }


    val pagerState = rememberPagerState(initialPage = CENTER_PAGE) { TOTAL_PAGES }
    val coroutineScope = rememberCoroutineScope()

    // Диалог календаря — прыжок к произвольной дате.
    var showDatePicker by remember { mutableStateOf(false) }

    var currentTime by remember { mutableStateOf(Clock.System.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            currentTime = Clock.System.now()
        }
    }

    // Вычисляем сегодняшнюю дату из currentTime, чтобы значение
    // обновлялось само после полуночи или после возврата приложения
    // из фона.
    val today = remember(currentTime) {
        currentTime.toLocalDateTime(TimeZone.currentSystemDefault()).date
    }

    // Тип недели для страницы пейджера, которая сейчас показывается
    // (числитель и знаменатель чередуются неделя через неделю).
    val currentPageDate = remember(pagerState.currentPage, today) {
        dateForPage(today, pagerState.currentPage)
    }
    val displayedWeekType = remember(weekType, today, currentPageDate, weekCalendarEntries) {
        weekTypeForDate(today, currentPageDate, weekType, weekCalendarEntries)
    }

    if (sheetLesson != null && sheetDate != null) {
        LessonBottomSheet(
            lesson = sheetLesson!!,
            conflicts = sheetConflicts,
            date = sheetDate!!,
            pins = lessonPins,
            canPin = !nonGroupSubject,
            strings = s,
            onPin = { pin -> viewModel.pinLesson(pin); sheetLesson = null },
            onUnpin = { ws, d, t -> viewModel.unpinLesson(ws, d, t); sheetLesson = null },
            onFindTeacher = { name -> sheetLesson = null; onFindTeacher(name) },
            onNote = {
                noteDialogLesson = sheetLesson
                noteDialogDate = sheetDate
                sheetLesson = null
            },
            onDismiss = { sheetLesson = null }
        )
    }

    if (showDatePicker) {
        val language by su.spyme.madieasy.di.AppDependencies.settingsRepository.settings
            .collectAsState(initial = su.spyme.madieasy.data.model.AppSettings())
        // Месяцы и дни — на языке приложения, а не системы; регион RU даёт
        // неделю с понедельника при любом языке, как в расписании МАДИ.
        val pickerState = remember(language.language) {
            DatePickerState(
                locale = su.spyme.madieasy.calendarLocale("${language.language.code}-RU"),
                initialSelectedDateMillis = currentPageDate.toEpochDays() * MILLIS_PER_DAY,
            )
        }
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    pickerState.selectedDateMillis?.let { millis ->
                        val target = LocalDate.fromEpochDays((millis / MILLIS_PER_DAY).toInt())
                        val page = (CENTER_PAGE + (target.toEpochDays() - today.toEpochDays()))
                            .coerceIn(0, TOTAL_PAGES - 1)
                        coroutineScope.launch { pagerState.animateScrollToPage(page) }
                    }
                    showDatePicker = false
                }) { Text(s.apply) }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) { Text(s.colorCancel) }
            }
        ) {
            su.spyme.madieasy.WithCalendarLocale("${language.language.code}-RU") {
                DatePicker(
                    state = pickerState,
                    // Свой заголовок: стандартный «Select date» берётся из системных ресурсов.
                    title = {
                        Text(s.goToDate, modifier = Modifier.padding(start = 24.dp, end = 12.dp, top = 16.dp))
                    },
                )
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = selectedSubject?.displayName ?: s.scheduleTitle,
                            style = MaterialTheme.typography.titleMedium
                        )
                        // Числитель/знаменатель — только у очной группы.
                        if (!nonGroupSubject && displayedWeekType != WeekType.UNKNOWN) {
                            Text(
                                text = when (displayedWeekType) {
                                    WeekType.NUMERATOR -> s.numerator
                                    WeekType.DENOMINATOR -> s.denominator
                                    WeekType.UNKNOWN -> ""
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                actions = {
                    IconButton(onClick = { showDatePicker = true }) {
                        Icon(LocalIcons.CalendarMonth, contentDescription = s.goToDate)
                    }
                    if (pagerState.currentPage != CENTER_PAGE) {
                        IconButton(onClick = {
                            coroutineScope.launch { pagerState.animateScrollToPage(CENTER_PAGE) }
                        }) {
                            Icon(
                                Icons.Default.Home,
                                contentDescription = s.today,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    IconButton(onClick = viewModel::refresh, enabled = !isLoading) {
                        Icon(Icons.Default.Refresh, contentDescription = s.refresh)
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Default.Settings, contentDescription = s.settings)
                    }
                }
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
        Column(
            modifier = Modifier.fillMaxSize()
        ) {
            // Полоска с тремя датами сверху: вчера / сегодня / завтра.
            DateTabsRow(
                today = today,
                pagerState = pagerState,
                // Число пар над днём считается так же, как страница дня:
                // в выходные, праздники, каникулы и практику пар нет, в
                // сессию — экзамены этого дня.
                lessonCount = { date ->
                    val status = DayStatusResolver.resolve(date, calendar)
                    val wt = weekTypeForDate(today, date, weekType, weekCalendarEntries)
                    when {
                        nonGroupSubject ->
                            viewModel.subjectLessonsForDate(date, wt, status is DayStatus.Regular).size
                        status is DayStatus.Regular ->
                            schedule?.let { visibleLessonCount(findDaySchedule(it, dayOfWeekIndex(date)), wt, lessonPins, date) } ?: 0
                        status is DayStatus.ExamSession ->
                            (examState as? ExamScheduleState.Ready)?.exams?.count { it.date == date } ?: 0
                        else -> 0
                    }
                },
                onPageSelected = { page ->
                    coroutineScope.launch { pagerState.animateScrollToPage(page) }
                }
            )

            yearPrompt?.let { prompt ->
                YearTransitionBanner(
                    prompt = prompt,
                    strings = s,
                    onAccept = {
                        if (prompt is YearTransitionPrompt.NextCourse) {
                            viewModel.acceptYearTransition(prompt)
                        } else {
                            viewModel.dismissYearTransition(prompt)
                        }
                    },
                    onDismiss = { viewModel.dismissYearTransition(prompt) }
                )
            }

            // Обновить не вышло — говорим, почему и насколько старое расписание
            // на экране: молчаливый кэш выглядел как свежий.
            staleSince?.let { at ->
                val dt = Instant.fromEpochMilliseconds(at).toLocalDateTime(TimeZone.currentSystemDefault())
                val date = "${dt.dayOfMonth} ${s.monthsGenitive[dt.monthNumber - 1]}, " +
                    "${dt.hour.toString().padStart(2, '0')}:${dt.minute.toString().padStart(2, '0')}"
                val key = if (su.spyme.madieasy.networkType() == "none") "offlineCachedFrom" else "madiDownCachedFrom"
                CalendarSetupBanner(text = s.text(key).replace("{date}", date), action = s.retry, onClick = viewModel::refresh)
            }

            if (calendar == null) {
                CalendarSetupBanner(text = s.calendarSetupBanner, action = s.calendarSetupConfigure, onClick = onSetupCalendar)
            }

            when {
                isLoading && schedule == null && !subjectDataReady -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    }
                }
                error != null && schedule == null && !subjectDataReady -> {
                    Box(
                        modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = s.resolveErrorText(error),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyLarge,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Button(onClick = viewModel::refresh) {
                                Text(s.retry)
                            }
                        }
                    }
                }
                schedule != null || nonGroupSubject -> {
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxSize()
                    ) { page ->
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.TopCenter
                        ) {
                        Box(modifier = Modifier.widthIn(max = 600.dp).fillMaxSize()) {
                        val date = dateForPage(today, page)
                        val dayIndex = dayOfWeekIndex(date) // 0=Mon, 6=Sun
                        val isToday = date == today
                        val status = DayStatusResolver.resolve(date, calendar)

                        if (nonGroupSubject) {
                            // Заочные сессии и экзамены препода кладём на их даты
                            // мимо календарных статусов (сессии бывают по выходным),
                            // а очные занятия препода — только в учебные дни.
                            val pageWeekType = weekTypeForDate(today, date, weekType, weekCalendarEntries)
                            val subjectLessons = viewModel.subjectLessonsForDate(
                                date, pageWeekType, status is DayStatus.Regular
                            )
                            if (subjectLessons.isEmpty()) {
                                // Ищем ближайший будущий день, где у субъекта
                                // реально есть пары — учитывая и недельную
                                // сетку препода (не только заочные даты), и
                                // календарь (каникулы/сессия) с числ/знам.
                                val nextDate = remember(
                                    date, zaochLessons, teacherWeek, teacherExams, calendar, weekType
                                ) {
                                    var d = date.plus(1, DateTimeUnit.DAY)
                                    var result: LocalDate? = null
                                    var i = 0
                                    while (i < 400 && result == null) {
                                        val st = DayStatusResolver.resolve(d, calendar)
                                        val wt = weekTypeForDate(today, d, weekType, weekCalendarEntries)
                                        if (viewModel.subjectLessonsForDate(
                                                d, wt, st is DayStatus.Regular
                                            ).isNotEmpty()
                                        ) result = d else d = d.plus(1, DateTimeUnit.DAY)
                                        i++
                                    }
                                    result
                                }
                                NoLessonsPage(
                                    date = date,
                                    nextDate = nextDate,
                                    strings = s,
                                    onNavigateToDate = { target ->
                                        val offset = target.toEpochDays() - today.toEpochDays()
                                        coroutineScope.launch {
                                            pagerState.animateScrollToPage(CENTER_PAGE + offset.toInt())
                                        }
                                    }
                                )
                            } else DayPage(
                                daySchedule = DaySchedule(s.daysFull[dayIndex], subjectLessons),
                                dayName = s.daysFull[dayIndex],
                                weekType = WeekType.UNKNOWN,
                                isToday = isToday,
                                currentTime = currentTime,
                                strings = s,
                                // Пины привязаны к слоту, а не к субъекту:
                                // закреплённая пара своей группы иначе
                                // схлопывает чужие пары в тот же слот.
                                pins = emptyList(),
                                notes = lessonNotes,
                                noteOwner = noteOwner,
                                date = date,
                                onLessonLongPress = { lesson, conflicts ->
                                    sheetLesson = lesson
                                    sheetConflicts = conflicts
                                    sheetDate = date
                                },
                                onOpenRoute = onOpenRoute,
                                navAvailable = navAvailable,
                            )
                        } else when (status) {
                            is DayStatus.Weekend -> SundayPage(date, s)
                            is DayStatus.Holiday -> StatusPage(
                                title = s.dayStatusHoliday,
                                subtitle = status.rangeText,
                                date = date,
                                color = MaterialTheme.colorScheme.error,
                                strings = s
                            )
                            is DayStatus.Vacation -> StatusPage(
                                title = s.dayStatusVacation,
                                subtitle = status.rawTitle,
                                date = date,
                                color = MaterialTheme.colorScheme.secondary,
                                strings = s
                            )
                            is DayStatus.Internship -> StatusPage(
                                title = s.dayStatusInternship,
                                subtitle = status.rawTitle,
                                date = date,
                                color = MaterialTheme.colorScheme.tertiary,
                                strings = s
                            )
                            DayStatus.ExamSession -> ExamPage(
                                date = date,
                                examState = examState,
                                strings = s,
                                onOpenRoute = if (navAvailable) onOpenRoute else null,
                                onNavigateToDate = { target ->
                                    val offset = target.toEpochDays() - today.toEpochDays()
                                    coroutineScope.launch {
                                        pagerState.animateScrollToPage(CENTER_PAGE + offset.toInt())
                                    }
                                }
                            )
                            DayStatus.NotInSemester -> StatusPage(
                                title = s.dayStatusNotInSemester,
                                subtitle = null,
                                date = date,
                                color = MaterialTheme.colorScheme.outline,
                                strings = s
                            )
                            DayStatus.Regular -> {
                                val daySchedule = findDaySchedule(schedule!!, dayIndex)
                                val pageWeekType = weekTypeForDate(today, date, weekType, weekCalendarEntries)
                                DayPage(
                                    daySchedule = daySchedule,
                                    dayName = s.daysFull[dayIndex],
                                    weekType = pageWeekType,
                                    isToday = isToday,
                                    currentTime = currentTime,
                                    strings = s,
                                    pins = lessonPins,
                                    notes = lessonNotes,
                                    noteOwner = noteOwner,
                                    date = date,
                                    onLessonLongPress = { lesson, conflicts ->
                                        sheetLesson = lesson
                                        sheetConflicts = conflicts
                                        sheetDate = date
                                    },
                                    onOpenRoute = onOpenRoute,
                                    navAvailable = navAvailable,
                                )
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

/** Сколько дней полосы ждут за каждым краем экрана — их видно, пока полосу тянут. */
private const val STRIP_SPARE = 3
private const val STRIP_ANIM_MS = 280
private val STRIP_GAP = 6.dp
private val COUNT_SIZE = 22.dp

/**
 * Полоса дней: видны вчера / выбранный / завтра с весами 1 / 1.6 / 1.
 * Её тянут пальцем — отпустили, и в центр встаёт ближайший день, быстрый
 * флик докидывает ещё пару дней. Пока листают сам пейджер, полоса едет
 * вместе с ним. Над днём — квадрат с числом пар, на 30% заходит на вкладку.
 */
@Composable
private fun DateTabsRow(
    today: LocalDate,
    pagerState: PagerState,
    lessonCount: (LocalDate) -> Int,
    onPageSelected: (Int) -> Unit
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var dragPx by remember { mutableFloatStateOf(0f) }
    // Полоса нарисована вокруг страницы, на которой пейджер стоит;
    // пока он едет, сдвиг берётся из его позиции.
    val anchor = pagerState.settledPage

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .clipToBounds()
            // Сверху место под квадрат с числом пар.
            .padding(start = 8.dp, end = 8.dp, top = 18.dp, bottom = 8.dp)
    ) {
        val gapPx = with(density) { STRIP_GAP.toPx() }
        val unitPx = (constraints.maxWidth - gapPx * 2) / 3.6f
        val stepPx = unitPx + gapPx
        val flickPxPerSec = with(density) { 800.dp.toPx() }

        fun shiftPx(): Float {
            val pagerPos = pagerState.currentPage + pagerState.currentPageOffsetFraction
            return dragPx - (pagerPos - pagerState.settledPage) * stepPx
        }

        val dragState = rememberDraggableState { delta -> dragPx += delta }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .draggable(
                    state = dragState,
                    orientation = Orientation.Horizontal,
                    onDragStopped = { velocity ->
                        var steps = (-dragPx / stepPx).roundToInt()
                        if (abs(velocity) > flickPxPerSec) steps -= velocity.sign.toInt() * 2
                        steps = steps.coerceIn(-STRIP_SPARE, STRIP_SPARE)
                        val target = (anchor + steps).coerceIn(0, TOTAL_PAGES - 1)
                        // Полоса доезжает за счёт пейджера, а остаток
                        // перетаскивания гасится за то же время.
                        scope.launch {
                            animate(dragPx, 0f, animationSpec = tween(STRIP_ANIM_MS)) { v, _ -> dragPx = v }
                        }
                        if (target != anchor) scope.launch {
                            pagerState.animateScrollToPage(target, animationSpec = tween(STRIP_ANIM_MS))
                        }
                    }
                )
        ) {
            for (off in -STRIP_SPARE - 1..STRIP_SPARE + 1) {
                val page = anchor + off
                val isCurrent = off == 0
                val left = when {
                    off <= 0 -> stepPx + off * stepPx
                    else -> stepPx + unitPx * 1.6f + gapPx + (off - 1) * stepPx
                }
                val widthDp = with(density) { (if (isCurrent) unitPx * 1.6f else unitPx).toDp() }
                val date = dateForPage(today, page)
                DateTab(
                    date = date,
                    page = page,
                    isCurrent = isCurrent,
                    lessonCount = lessonCount(date),
                    onClick = onPageSelected,
                    modifier = Modifier
                        .offset { IntOffset((left + shiftPx()).roundToInt(), 0) }
                        .width(widthDp)
                )
            }
        }
    }
}

@Composable
private fun DateTab(
    date: LocalDate,
    page: Int,
    isCurrent: Boolean,
    lessonCount: Int,
    onClick: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val s = LocalStrings.current
    val dayIndex = dayOfWeekIndex(date)
    val isSunday = dayIndex == 6
    val isToday = page == CENTER_PAGE

    val label = if (isCurrent) {
        "${date.dayOfMonth} ${s.monthsGenitive[date.monthNumber - 1]}, ${s.daysFull[dayIndex].lowercase()}"
    } else {
        "${date.dayOfMonth} ${s.monthsShort[date.monthNumber - 1]}, ${s.daysShort[dayIndex]}"
    }

    // При крупном системном шрифте длинная подпись выбранного дня не влезала
    // и обрезалась многоточием — тогда показываем короткую.
    var tooLong by remember(label) { mutableStateOf(false) }
    val shown = if (tooLong) "${date.dayOfMonth} ${s.monthsShort[date.monthNumber - 1]}, ${s.daysShort[dayIndex]}" else label

    Box(modifier = modifier) {
        Surface(
            modifier = Modifier.fillMaxWidth().clickable { onClick(page) },
            shape = RoundedCornerShape(10.dp),
            color = when {
                isCurrent -> MaterialTheme.colorScheme.primary
                isToday -> MaterialTheme.colorScheme.primaryContainer
                else -> MaterialTheme.colorScheme.surfaceVariant
            }
        ) {
            Text(
                text = shown,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
                onTextLayout = { if (isCurrent && !tooLong && it.hasVisualOverflow) tooLong = true },
                fontSize = if (isCurrent) 13.sp else 11.sp,
                fontWeight = if (isCurrent || isToday) FontWeight.Bold else FontWeight.Normal,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = when {
                    isCurrent -> MaterialTheme.colorScheme.onPrimary
                    isSunday -> MaterialTheme.colorScheme.error
                    isToday -> MaterialTheme.colorScheme.onPrimaryContainer
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
        if (lessonCount > 0) LessonCountBadge(
            count = lessonCount,
            filled = isCurrent,
            modifier = Modifier.align(Alignment.TopCenter)
        )
    }
}

/** Квадрат с числом пар: на 30% своей высоты заходит на вкладку дня. */
@Composable
private fun LessonCountBadge(count: Int, filled: Boolean, modifier: Modifier = Modifier) {
    val primary = MaterialTheme.colorScheme.primary
    val surface = MaterialTheme.colorScheme.surface
    val shape = RoundedCornerShape(6.dp)
    // У выбранного дня квадрат того же цвета, что вкладка, — отделяем
    // его кольцом цвета фона.
    val ring = if (filled) 2.dp else 0.dp
    Box(
        modifier = modifier
            .offset(y = -(COUNT_SIZE * 0.7f) - ring)
            .background(surface, RoundedCornerShape(6.dp + ring))
            .padding(ring)
            .size(COUNT_SIZE)
            .then(
                if (filled) Modifier.background(primary, shape)
                else Modifier.background(surface, shape).border(1.5.dp, primary, shape)
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = count.toString(),
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = if (filled) MaterialTheme.colorScheme.onPrimary else primary
        )
    }
}

/** Сколько пар покажет страница обычного учебного дня — с числ/знам и пинами. */
private fun visibleLessonCount(
    daySchedule: DaySchedule?,
    weekType: WeekType,
    pins: List<LessonPin>,
    date: LocalDate
): Int {
    val freqFiltered = daySchedule?.lessons?.filter { it.frequency.occursIn(weekType) }.orEmpty()
    val weekStart = date.minus(date.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY).toEpochDays()
    return applyPins(freqFiltered, pins, weekStart, date.dayOfWeek.isoDayNumber).size
}

@Composable
private fun YearTransitionBanner(
    prompt: YearTransitionPrompt,
    strings: Strings,
    onAccept: () -> Unit,
    onDismiss: () -> Unit
) {
    val title: String
    val message: String
    val acceptLabel: String
    val showDismiss: Boolean
    when (prompt) {
        is YearTransitionPrompt.NextCourse -> {
            title = strings.yearTransitionTitle
            message = strings.yearTransitionMessage
                .replace("{old}", prompt.currentGroup.name)
                .replace("{new}", prompt.nextGroup.name)
            acceptLabel = strings.yearTransitionAccept
            showDismiss = true
        }
        is YearTransitionPrompt.Graduation -> {
            title = strings.graduationTitle
            message = strings.graduationMessage
                .replace("{old}", prompt.currentGroup.name)
            acceptLabel = strings.graduationClose
            showDismiss = false
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = RoundedCornerShape(10.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                if (showDismiss) {
                    TextButton(onClick = onDismiss) {
                        Text(
                            strings.yearTransitionDismiss,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                }
                TextButton(onClick = onAccept) {
                    Text(
                        acceptLabel,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        }
    }
}

@Composable
private fun CalendarSetupBanner(text: String, action: String, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clickable(onClick = onClick),
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = RoundedCornerShape(10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = text,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = action,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
        }
    }
}

@Composable
private fun StatusPage(
    title: String,
    subtitle: String?,
    date: LocalDate,
    color: Color,
    strings: Strings
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(32.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = color
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "${date.dayOfMonth} ${strings.monthsGenitive[date.monthNumber - 1]}",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (subtitle != null) {
                Spacer(Modifier.height(16.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun ExamPage(
    date: LocalDate,
    examState: ExamScheduleState?,
    strings: Strings,
    onNavigateToDate: (LocalDate) -> Unit,
    onOpenRoute: ((from: String, to: String) -> Unit)? = null,
) {
    when (examState) {
        is ExamScheduleState.Ready -> {
            val examsToday = examState.exams.filter { it.date == date }
            if (examsToday.isNotEmpty()) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        Text(
                            text = strings.dayStatusExamSession,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    items(examsToday.size) { i ->
                        ExamCard(examsToday[i], strings, onOpenRoute)
                    }
                }
            } else {
                val nextExam = examState.exams.firstOrNull { it.date > date }
                NoExamPage(
                    date = date,
                    nextExam = nextExam,
                    strings = strings,
                    onNavigateToDate = onNavigateToDate
                )
            }
        }
        is ExamScheduleState.NotYet -> StatusPage(
            title = strings.dayStatusExamSession,
            subtitle = strings.examsAvailableFrom.replace("{date}", formatDate(examState.availableFrom)),
            date = date,
            color = MaterialTheme.colorScheme.error,
            strings = strings
        )
        ExamScheduleState.NoData, null -> StatusPage(
            title = strings.dayStatusExamSession,
            subtitle = strings.dayStatusExamSessionStub,
            date = date,
            color = MaterialTheme.colorScheme.error,
            strings = strings
        )
    }
}

@Composable
private fun ExamCard(exam: Exam, strings: Strings, onOpenRoute: ((from: String, to: String) -> Unit)?) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = formatTime(exam.dateTime.hour, exam.dateTime.minute),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error
                )
                if (exam.room.isNotEmpty()) {
                    RoomBadge(exam.room, onOpenRoute?.let { open -> { to: String -> open(DEFAULT_NAV_FROM, to) } })
                }
            }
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

@Composable
private fun NoExamPage(
    date: LocalDate,
    nextExam: Exam?,
    strings: Strings,
    onNavigateToDate: (LocalDate) -> Unit
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(32.dp)
        ) {
            Text(
                text = strings.dayStatusExamSession,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.error
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "${date.dayOfMonth} ${strings.monthsGenitive[date.monthNumber - 1]}",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(16.dp))
            Text(
                text = strings.noExamsToday,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (nextExam != null) {
                Spacer(Modifier.height(20.dp))
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onNavigateToDate(nextExam.date) },
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp)
                    ) {
                        Text(
                            text = strings.nextExamLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = nextExam.subject,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "${nextExam.date.dayOfMonth} ${strings.monthsGenitive[nextExam.date.monthNumber - 1]}, ${formatTime(nextExam.dateTime.hour, nextExam.dateTime.minute)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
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

// Пустой день заочки/препода — с быстрым переходом к следующему дню с
// занятиями (как переход к следующему экзамену в сессии).
@Composable
private fun NoLessonsPage(
    date: LocalDate,
    nextDate: LocalDate?,
    strings: Strings,
    onNavigateToDate: (LocalDate) -> Unit
) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(32.dp)
        ) {
            Text(
                text = "${date.dayOfMonth} ${strings.monthsGenitive[date.monthNumber - 1]}",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(16.dp))
            Text(
                text = strings.noLessons,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (nextDate != null) {
                Spacer(Modifier.height(20.dp))
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onNavigateToDate(nextDate) },
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = strings.nextLessonDayLabel,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "${nextDate.dayOfMonth} ${strings.monthsGenitive[nextDate.monthNumber - 1]}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SundayPage(date: LocalDate, s: Strings) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = s.daySunday,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "${date.dayOfMonth} ${s.monthsGenitive[date.monthNumber - 1]}",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = s.dayOff,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun DayPage(
    daySchedule: DaySchedule?,
    dayName: String,
    weekType: WeekType,
    isToday: Boolean,
    currentTime: Instant,
    strings: Strings,
    pins: List<LessonPin> = emptyList(),
    notes: List<LessonNote> = emptyList(),
    noteOwner: String = "",
    date: LocalDate? = null,
    onLessonLongPress: ((Lesson, List<Lesson>) -> Unit)? = null,
    onOpenRoute: (from: String, to: String) -> Unit = { _, _ -> },
    navAvailable: Boolean = false,
) {
    val freqFiltered = daySchedule?.lessons?.filter { it.frequency.occursIn(weekType) }
    val filteredLessons = if (freqFiltered != null && date != null) {
        val weekStart = date.minus(date.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY).toEpochDays()
        val dayIso = date.dayOfWeek.isoDayNumber
        applyPins(freqFiltered, pins, weekStart, dayIso)
    } else freqFiltered

    if (filteredLessons.isNullOrEmpty()) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = dayName,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                if (date != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "${date.dayOfMonth} ${strings.monthsGenitive[date.monthNumber - 1]}",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = strings.noLessons,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        return
    }

    val dayIsActive = isToday && isDayInProgress(filteredLessons, currentTime)

    // Индекс первой ещё не начавшейся пары — для подсказки «начнётся через N мин».
    val firstUpcomingIdx = if (isToday) {
        filteredLessons.indexOfFirst { getLessonState(it.time, currentTime) == LessonState.UPCOMING }
    } else -1

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        filteredLessons.forEachIndexed { index, lesson ->
            // Между парами рисуем «окно» (если перерыв >= 30 минут).
            if (index > 0) {
                val prevEnd = parseTimeRange(filteredLessons[index - 1].time)?.second
                val curStart = parseTimeRange(lesson.time)?.first
                if (prevEnd != null && curStart != null) {
                    val gap = curStart - prevEnd
                    if (gap >= 30) {
                        item(key = "gap_$index") {
                            LessonGap(minutes = gap, strings = strings)
                        }
                    }
                }
            }

            item(key = "lesson_$index") {
                val timeHint = if (isToday) computeTimeHint(
                    lesson = lesson,
                    isFirstUpcoming = index == firstUpcomingIdx,
                    currentTime = currentTime,
                    strings = strings
                ) else null

                val allAtTime = freqFiltered?.filter { it.time == lesson.time }.orEmpty()
                val isPinned = if (date != null) {
                    val ws = date.minus(date.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY).toEpochDays()
                    isLessonPinned(lesson, allAtTime, pins, ws, date.dayOfWeek.isoDayNumber)
                } else false

                val note = date?.let { notes.noteFor(noteOwner, lesson.subject, it) }?.text

                // Стрелку «как пройти» показываем только когда навигация
                // доступна (рантайм-гейт) и кабинет есть на схемах.
                val navTo = if (navAvailable) routableRoom(lesson.room) else null
                LessonCard(
                    lesson = lesson,
                    showProgress = dayIsActive,
                    currentTime = currentTime,
                    strings = strings,
                    timeHint = timeHint,
                    isPinned = isPinned,
                    note = note,
                    onOpenDetails = if (onLessonLongPress != null) {
                        { onLessonLongPress(lesson, allAtTime) }
                    } else null,
                    onOpenRoute = if (navTo != null) {
                        { onOpenRoute(pickNavFromForLesson(lesson, filteredLessons, index), navTo) }
                    } else null,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LessonCard(
    lesson: Lesson,
    showProgress: Boolean,
    currentTime: Instant,
    strings: Strings,
    timeHint: String? = null,
    isPinned: Boolean = false,
    note: String? = null,
    onOpenDetails: (() -> Unit)? = null,
    onOpenRoute: (() -> Unit)? = null,
) {
    val progress = if (showProgress) calculateLessonProgress(lesson.time, currentTime) else null
    val lessonState = if (showProgress) getLessonState(lesson.time, currentTime) else LessonState.UPCOMING

    val cardColor = when (lessonState) {
        LessonState.PAST -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
        LessonState.CURRENT -> MaterialTheme.colorScheme.primaryContainer
        LessonState.UPCOMING -> MaterialTheme.colorScheme.surfaceVariant
    }

    val contentAlpha = if (lessonState == LessonState.PAST) 0.5f else 1f

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                // Шторка с деталями открывается и обычным тапом: долгое нажатие
                // никто не находил, а тап по карточке ничего не делал.
                if (onOpenDetails != null) Modifier.combinedClickable(
                    onClick = onOpenDetails,
                    onLongClick = onOpenDetails
                ) else Modifier
            ),
        colors = CardDefaults.cardColors(containerColor = cardColor),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            // Верхняя строка: время + подсказка + аудитория.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val timeColor = if (lessonState == LessonState.CURRENT) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.primary.copy(alpha = contentAlpha)
                }
                Text(
                    text = lesson.time,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = timeColor
                )
                if (timeHint != null) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = timeHint,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (lessonState == LessonState.CURRENT) {
                            MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        textAlign = TextAlign.Center
                    )
                }
                if (lesson.room.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = if (onOpenRoute != null) {
                            Modifier.clickable(onClick = onOpenRoute)
                        } else {
                            Modifier
                        }
                    ) {
                        Text(
                            text = lesson.room + (if (onOpenRoute != null) "  →" else ""),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }

            // Полоска прогресса пары — показываем только если день
            // прямо сейчас идёт.
            if (showProgress) {
                Spacer(modifier = Modifier.height(6.dp))
                val barProgress = when (lessonState) {
                    LessonState.PAST -> 1f
                    LessonState.CURRENT -> progress ?: 0f
                    LessonState.UPCOMING -> 0f
                }
                LessonProgressBar(
                    progress = barProgress,
                    isCurrent = lessonState == LessonState.CURRENT
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = lesson.subject,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha)
            )

            Spacer(modifier = Modifier.height(4.dp))

            // Внизу — тип пары (лек/практ/лаб) и периодичность (числ/знам).
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                LessonTypeChip(type = lesson.type, alpha = contentAlpha, strings = strings)

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isPinned) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                        ) {
                            Text(
                                text = strings.pinnedBadge,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                    }
                    val freqLabel = frequencyLabel(lesson.frequency, strings)
                    if (freqLabel.isNotEmpty()) {
                        Text(
                            text = freqLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha)
                        )
                    }
                }
            }

            // Имя преподавателя.
            if (lesson.teacher.isNotEmpty()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = lesson.teacher,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha)
                )
            }

            // Сама заметка, а не точка-намёк: чтобы прочесть «сдать отчёт»,
            // не нужно открывать шторку.
            if (note != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "✎ $note",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary.copy(alpha = contentAlpha),
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun NoteDialog(
    subject: String,
    initialText: String,
    initialEveryWeek: Boolean,
    dateText: String,
    strings: Strings,
    onSave: (text: String, everyWeek: Boolean) -> Unit,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    var text by remember { mutableStateOf(initialText) }
    var everyWeek by remember { mutableStateOf(initialEveryWeek) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(subject, maxLines = 2) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(strings.noteHint) },
                    minLines = 3,
                    maxLines = 6
                )
                val options = listOf(
                    false to strings.text("noteOnce").replace("{date}", dateText),
                    true to strings.text("noteEveryWeek"),
                )
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    options.forEach { (weekly, label) ->
                        FilterChip(
                            selected = everyWeek == weekly,
                            onClick = { everyWeek = weekly },
                            label = { Text(label) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(text, everyWeek) }, enabled = text.isNotBlank()) {
                Text(strings.noteSave)
            }
        },
        dismissButton = {
            if (onDelete != null) {
                TextButton(onClick = onDelete) {
                    Text(strings.noteDelete, color = MaterialTheme.colorScheme.error)
                }
            } else {
                TextButton(onClick = onDismiss) {
                    Text(strings.colorCancel)
                }
            }
        }
    )
}

@Composable
private fun LessonGap(minutes: Int, strings: Strings) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.outlineVariant
        )
        Text(
            text = "${strings.lessonGap} ${strings.formatDuration(minutes)}",
            modifier = Modifier.padding(horizontal = 12.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.outlineVariant
        )
    }
}

@Composable
private fun LessonProgressBar(progress: Float, isCurrent: Boolean) {
    val animatedProgress by animateFloatAsState(
        targetValue = progress,
        animationSpec = tween(durationMillis = 500, easing = LinearEasing)
    )

    val barColor = when {
        isCurrent -> MaterialTheme.colorScheme.onPrimaryContainer
        progress >= 1f -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
        else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
    }

    val trackColor = if (isCurrent) {
        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.2f)
    } else {
        MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(trackColor)
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(fraction = animatedProgress.coerceIn(0f, 1f))
                .clip(RoundedCornerShape(2.dp))
                .background(barColor)
        )
    }
}

@Composable
private fun LessonTypeChip(type: LessonType, alpha: Float, strings: Strings) {
    val (label, color) = when (type) {
        LessonType.LECTURE -> strings.lecture to MaterialTheme.colorScheme.secondary
        LessonType.PRACTICE -> strings.practice to MaterialTheme.colorScheme.primary
        LessonType.LAB -> strings.lab to MaterialTheme.colorScheme.tertiary
        LessonType.OTHER -> strings.lesson to MaterialTheme.colorScheme.onSurfaceVariant
        LessonType.EXAM -> strings.examLabel to MaterialTheme.colorScheme.error
    }

    Surface(
        shape = RoundedCornerShape(4.dp),
        color = color.copy(alpha = 0.15f * alpha)
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = color.copy(alpha = alpha),
            fontWeight = FontWeight.SemiBold
        )
    }
}

// --- Утилиты ---

private enum class LessonState { PAST, CURRENT, UPCOMING }

private fun dateForPage(today: LocalDate, page: Int): LocalDate {
    val offset = page - CENTER_PAGE
    return today.plus(offset, DateTimeUnit.DAY)
}

/**
 * Если на один и тот же временной слот в МАДИ висит несколько пар
 * (так бывает с парами «1 раз в месяц»), пользователь может закрепить
 * одну из них «пином» — и тогда мы показываем ровно её.
 *
 * Логика ротации: пользователь закрепил пару A на неделе W, тогда:
 *  - неделя W (та же)              → показываем A;
 *  - неделя W+2 (следующая того же типа: числитель/знаменатель) → B;
 *  - неделя W+4                    → снова A.
 *
 * Работает так потому, что «1 раз в месяц» означает чередование между
 * двумя предметами через одну неделю того же типа.
 */
private fun applyPins(
    lessons: List<Lesson>,
    pins: List<LessonPin>,
    weekStartEpochDays: Int,
    dayOfWeekIso: Int
): List<Lesson> {
    val byTime = lessons.groupBy { it.time }
    return byTime.flatMap { (timeSlot, group) ->
        if (group.size <= 1) return@flatMap group
        // Берём любой пин для этого дня + слота, неважно с какой недели.
        val pin = pins.find {
            it.dayOfWeekIso == dayOfWeekIso && it.timeSlot == timeSlot
        } ?: return@flatMap group

        val weeksDiff = (weekStartEpochDays - pin.weekStartEpochDays) / 7
        // Применяем только в неделях того же типа, что и неделя пина
        // (чётный weeksDiff — числитель/знаменатель совпадают).
        if (weeksDiff % 2 != 0) return@flatMap group

        val pinnedIndex = group.indexOfFirst { it.subject == pin.pinnedSubject }
        if (pinnedIndex < 0) return@flatMap group

        // Прокручиваем по N парам каждую неделю того же типа.
        val sameTypeOffset = weeksDiff / 2
        val n = group.size
        val targetIndex = ((pinnedIndex + sameTypeOffset) % n + n) % n
        listOf(group[targetIndex])
    }
}

/** Проверяет, является ли конкретная пара той, которую сейчас показывает ротация пинов. */
private fun isLessonPinned(
    lesson: Lesson,
    allAtTime: List<Lesson>,
    pins: List<LessonPin>,
    weekStartEpochDays: Int,
    dayOfWeekIso: Int
): Boolean {
    if (allAtTime.size <= 1) return false
    val pin = pins.find {
        it.dayOfWeekIso == dayOfWeekIso && it.timeSlot == lesson.time
    } ?: return false

    val weeksDiff = (weekStartEpochDays - pin.weekStartEpochDays) / 7
    if (weeksDiff % 2 != 0) return false

    val pinnedIndex = allAtTime.indexOfFirst { it.subject == pin.pinnedSubject }
    if (pinnedIndex < 0) return false

    val sameTypeOffset = weeksDiff / 2
    val n = allAtTime.size
    val targetIndex = ((pinnedIndex + sameTypeOffset) % n + n) % n
    return allAtTime[targetIndex].subject == lesson.subject
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LessonBottomSheet(
    lesson: Lesson,
    conflicts: List<Lesson>,
    date: LocalDate,
    pins: List<LessonPin>,
    canPin: Boolean,
    strings: Strings,
    onPin: (LessonPin) -> Unit,
    onUnpin: (Int, Int, String) -> Unit,
    onFindTeacher: (String) -> Unit,
    onNote: () -> Unit,
    onDismiss: () -> Unit
) {
    val weekStart = date.minus(date.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY).toEpochDays()
    val dayIso = date.dayOfWeek.isoDayNumber
    val existingPin = pins.find {
        it.dayOfWeekIso == dayIso && it.timeSlot == lesson.time
    }
    // Проверяем: именно эта пара показывается на этой неделе по ротации?
    val isPinnedHere = if (existingPin != null) {
        isLessonPinned(lesson, conflicts, pins, weekStart, dayIso)
    } else false
    val hasConflicts = canPin && conflicts.size > 1

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp)
        ) {
            Text(
                text = lesson.subject,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = buildString {
                    append(lesson.time)
                    if (lesson.room.isNotEmpty()) append(" · ${lesson.room}")
                    if (lesson.teacher.isNotEmpty()) append(" · ${lesson.teacher}")
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Кнопка «Найти преподавателя» — открывает его расписание.
            if (lesson.teacher.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                TextButton(
                    onClick = { onFindTeacher(lesson.teacher) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = strings.findTeacher,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            // Кнопка «Заметка» — открывает диалог редактирования заметки.
            TextButton(
                onClick = onNote,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = strings.noteButton,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            if (hasConflicts) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(8.dp))

                if (existingPin != null && isPinnedHere) {
                    TextButton(
                        onClick = { onUnpin(existingPin.weekStartEpochDays, dayIso, lesson.time) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = strings.unpinLesson,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                } else {
                    TextButton(
                        onClick = {
                            onPin(LessonPin(weekStart, dayIso, lesson.time, lesson.subject))
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = strings.pinLessonForWeek,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}

private fun computeTimeHint(
    lesson: Lesson,
    isFirstUpcoming: Boolean,
    currentTime: Instant,
    strings: Strings
): String? {
    val (start, end) = parseTimeRange(lesson.time) ?: return null
    val now = getCurrentMinutes(currentTime)
    val state = when {
        now > end -> LessonState.PAST
        now in start..end -> LessonState.CURRENT
        else -> LessonState.UPCOMING
    }
    return when {
        state == LessonState.CURRENT -> {
            val remaining = end - now
            if (remaining > 0) "${strings.timeRemaining} ${strings.formatDuration(remaining)}"
            else null
        }
        state == LessonState.UPCOMING && isFirstUpcoming -> {
            val until = start - now
            if (until in 1..720) "${strings.timeIn} ${strings.formatDuration(until)}" // не больше 12 часов
            else null
        }
        else -> null
    }
}

private fun dayOfWeekIndex(date: LocalDate): Int = date.dayOfWeek.isoDayNumber - 1

private fun findDaySchedule(schedule: WeekSchedule, dayIndex: Int): DaySchedule? {
    val dayNames = listOf(
        "понедельник", "вторник", "среда", "четверг", "пятница", "суббота"
    )
    if (dayIndex >= dayNames.size) return null
    val target = dayNames[dayIndex]
    return schedule.days.find { it.dayOfWeek.lowercase().contains(target) }
}

// Разбор времени пары один на весь модуль — в NavigationHelpers.kt, там
// же проверка диапазона часов и минут.
private fun parseTimeRange(timeStr: String): Pair<Int, Int>? =
    su.spyme.madieasy.ui.navigation.parseTimeRange(timeStr)

private fun getCurrentMinutes(time: Instant): Int {
    val local = time.toLocalDateTime(TimeZone.currentSystemDefault())
    return local.hour * 60 + local.minute
}

private fun calculateLessonProgress(timeStr: String, currentTime: Instant): Float? {
    val (start, end) = parseTimeRange(timeStr) ?: return null
    val now = getCurrentMinutes(currentTime)
    if (now < start || now > end) return null
    val total = end - start
    if (total <= 0) return null
    return (now - start).toFloat() / total
}

private fun isDayInProgress(lessons: List<Lesson>, currentTime: Instant): Boolean {
    val ranges = lessons.mapNotNull { parseTimeRange(it.time) }
    if (ranges.isEmpty()) return false
    val firstStart = ranges.minOf { it.first }
    val lastEnd = ranges.maxOf { it.second }
    val now = getCurrentMinutes(currentTime)
    return now in firstStart..lastEnd
}

private fun getLessonState(timeStr: String, currentTime: Instant): LessonState {
    val (start, end) = parseTimeRange(timeStr) ?: return LessonState.UPCOMING
    val now = getCurrentMinutes(currentTime)
    return when {
        now > end -> LessonState.PAST
        now in start..end -> LessonState.CURRENT
        else -> LessonState.UPCOMING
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
