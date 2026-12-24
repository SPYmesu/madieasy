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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import su.spyme.madieasy.ui.winter.LocalSnowfall
import su.spyme.madieasy.ui.winter.SnowKind
import su.spyme.madieasy.ui.winter.snowSky
import su.spyme.madieasy.ui.winter.isWinterSeason
import su.spyme.madieasy.ui.winter.snowSurface
import su.spyme.madieasy.ui.winter.garland
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.datetime.*
import su.spyme.madieasy.data.model.*
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.analytics.track
import su.spyme.madieasy.ui.components.LoadingIndicator
import su.spyme.madieasy.ui.icons.LocalIcons
import su.spyme.madieasy.ui.navigation.DEFAULT_NAV_FROM
import su.spyme.madieasy.ui.navigation.pickNavFromForEvent
import su.spyme.madieasy.ui.navigation.pickNavFromForLesson
import su.spyme.madieasy.ui.navigation.routableRoom
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.strings.Strings
import su.spyme.madieasy.ui.strings.resolveErrorText
import androidx.compose.ui.graphics.Color
import su.spyme.madieasy.ui.strings.dayMonth
import su.spyme.madieasy.ui.formatDate
import su.spyme.madieasy.ui.formatTime
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import org.jetbrains.compose.resources.painterResource
import su.spyme.madieasy.resources.Res
import su.spyme.madieasy.resources.ms_sticky_note
import su.spyme.madieasy.ui.navigation.PeBadge
import su.spyme.madieasy.ui.navigation.RoomChip
import su.spyme.madieasy.ui.navigation.isPeLesson

private const val TOTAL_PAGES = 10001 // large enough for "infinite" scroll
private const val CENTER_PAGE = 5000
private const val MILLIS_PER_DAY = 86_400_000L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleScreen(
    viewModel: ScheduleViewModel,
    onSetupCalendar: () -> Unit,
    onFindTeacher: (String) -> Unit = {},
    onOpenMaterials: (kafedra: String) -> Unit = {},
    onOpenRoute: (from: String, to: String) -> Unit = { _, _ -> },
    navAvailable: Boolean = false,
    winterDecor: Boolean = true,
    // Задан – это временный просмотр чужой группы: в шапке стрелка и подпись.
    onBack: (() -> Unit)? = null,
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
    val subjectDataReady = zaochLessons.isNotEmpty() || teacherWeek != null || teacherExams.isNotEmpty()

    // Чьи записи показывать, пока не ясно, – ничьи, и добавлять их некуда.
    val ownerConfirmed by viewModel.ownerConfirmed.collectAsState()
    val noteOwner = if (ownerConfirmed) selectedSubject?.noteOwner.orEmpty() else ""
    // В просмотре открытая правка и карточка пары живут, пока владелец прежний: под новым id уже другие записи.
    // Записи своей группы переезжают на новый id сами, и её правку не закрываем.
    val editedOwner = if (onBack != null) noteOwner else null

    // Состояние диалога заметки.
    var noteDialogLesson by remember(editedOwner) { mutableStateOf<Lesson?>(null) }
    var noteDialogDate by remember(editedOwner) { mutableStateOf<LocalDate?>(null) }

    noteDialogLesson?.let { lesson ->
        val date = noteDialogDate ?: return@let
        val existingNote = lessonNotes.noteFor(noteOwner, lesson.subject, date)
        NoteDialog(
            subject = lesson.subject,
            initialText = existingNote?.text ?: "",
            // Новая заметка — на эту дату: чаще пишут «сдать реферат», чем
            // то, что повторяется каждую неделю.
            initialEveryWeek = existingNote != null && existingNote.date.isEmpty(),
            dateText = s.dayMonth(date),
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

    // Диалог своего события: дата страницы и правимое событие (null — новое).
    val dayEvents by viewModel.dayEvents.collectAsState()
    var eventDialogDate by remember(editedOwner) { mutableStateOf<LocalDate?>(null) }
    var eventDialogEditing by remember(editedOwner) { mutableStateOf<DayEvent?>(null) }

    eventDialogDate?.let { date ->
        val editing = eventDialogEditing
        DayEventDialog(
            initial = editing,
            dateText = s.dayMonth(date),
            strings = s,
            onSave = { time, text, room ->
                viewModel.saveEvent(date, time, text, room, editing)
                eventDialogDate = null
            },
            onDelete = editing?.let { event ->
                {
                    viewModel.deleteEvent(event)
                    eventDialogDate = null
                }
            },
            onDismiss = { eventDialogDate = null }
        )
    }

    // Состояние нижнего шита (детали пары).
    var sheetLesson by remember(editedOwner) { mutableStateOf<Lesson?>(null) }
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
        currentTime.toLocalDateTime(MadiTimeZone).date
    }
    LaunchedEffect(today) { viewModel.onDay(today) }

    // Тип недели для страницы пейджера, которая сейчас показывается
    // (числитель и знаменатель чередуются неделя через неделю).
    val currentPageDate = remember(pagerState.currentPage, today) {
        dateForPage(today, pagerState.currentPage)
    }
    val displayedWeekType = remember(weekType, today, currentPageDate, weekCalendarEntries) {
        weekTypeForDate(today, currentPageDate, weekType, weekCalendarEntries)
    }

    // Телеметрия смены дня — как day_swipe в webapp: `source` — чем сменили
    // (home, calendar, strip), без него — next/prev по направлению. Ловим
    // остановку пейджера, а не каждый кадр: одно событие на действие, и
    // начальная страница (открытие, поворот) события не даёт.
    var swipeSource by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(pagerState) {
        var previous = pagerState.settledPage
        snapshotFlow { pagerState.settledPage }.collect { page ->
            if (page != previous) {
                val source = swipeSource ?: if (page > previous) "next" else "prev"
                track("day_swipe", "Schedule", mapOf("source" to JsonPrimitive(source)))
            }
            swipeSource = null
            previous = page
        }
    }

    val scrollToDate: (LocalDate) -> Unit = { target ->
        val offset = target.toEpochDays() - today.toEpochDays()
        coroutineScope.launch {
            pagerState.animateScrollToPage(CENTER_PAGE + offset.toInt())
        }
    }

    if (sheetLesson != null && sheetDate != null) {
        LessonBottomSheet(
            lesson = sheetLesson!!,
            conflicts = sheetConflicts,
            date = sheetDate!!,
            pins = lessonPins,
            canPin = !nonGroupSubject && ownerConfirmed,
            strings = s,
            onPin = { pin -> viewModel.pinLesson(pin); sheetLesson = null },
            onUnpin = { ws, d, t -> viewModel.unpinLesson(ws, d, t); sheetLesson = null },
            onFindTeacher = { name -> sheetLesson = null; onFindTeacher(name) },
            onOpenMaterials = { kafedra -> sheetLesson = null; onOpenMaterials(kafedra) },
            onNote = if (ownerConfirmed) {
                {
                    noteDialogLesson = sheetLesson
                    noteDialogDate = sheetDate
                    sheetLesson = null
                }
            } else null,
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
                        swipeSource = "calendar"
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

    // Зимой на плитках сугробы, под ними гирлянда; снег идёт из App, пока открыто расписание.
    val winter = winterDecor && isWinterSeason(today)
    Scaffold(
        topBar = {
            TopAppBar(
                modifier = Modifier.snowSky(),
                title = {
                    Column {
                        Text(
                            text = selectedSubject?.displayName ?: s.scheduleTitle,
                            style = MaterialTheme.typography.titleMedium
                        )
                        // Числитель/знаменатель — только у очной группы.
                        val week = when (displayedWeekType) {
                            WeekType.NUMERATOR -> s.numerator
                            WeekType.DENOMINATOR -> s.denominator
                            WeekType.UNKNOWN -> null
                        }.takeUnless { nonGroupSubject }
                        val subtitle = listOfNotNull(week, if (onBack != null) s.text("temporaryView") else null)
                        if (subtitle.isNotEmpty()) {
                            Text(
                                text = subtitle.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                navigationIcon = {
                    if (onBack != null) IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = s.text("navBack"))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                ),
                actions = {
                    IconButton(onClick = { showDatePicker = true }) {
                        Icon(LocalIcons.CalendarMonth, contentDescription = s.goToDate)
                    }
                    if (pagerState.currentPage != CENTER_PAGE) {
                        IconButton(onClick = {
                            swipeSource = "home"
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
            // Неделя, в которой стоит открытый день.
            WeekStrip(
                today = today,
                pagerState = pagerState,
                winter = winter,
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
                            schedule?.let { visibleLessonCount(it.dayFor(date), wt, lessonPins, date) } ?: 0
                        status is DayStatus.ExamSession ->
                            (examState as? ExamScheduleState.Ready)?.exams?.count { it.date == date } ?: 0
                        else -> 0
                    }
                },
                onPageSelected = { page ->
                    coroutineScope.launch { pagerState.animateScrollToPage(page) }
                },
                onWeekSwipe = { weeks ->
                    swipeSource = "strip"
                    coroutineScope.launch {
                        pagerState.animateScrollToPage((pagerState.currentPage + weeks * 7).coerceIn(0, TOTAL_PAGES - 1))
                    }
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
                val date = "${s.dayMonth(dt.date)}, " +
                    formatTime(dt.hour, dt.minute)
                val key = if (su.spyme.madieasy.networkType() == "none") "offlineCachedFrom" else "madiDownCachedFrom"
                CalendarSetupBanner(text = s.text(key).replace("{date}", date), action = s.retry, onClick = viewModel::refresh)
            }

            // График настраивают только своей группе.
            if (calendar == null && onBack == null) {
                CalendarSetupBanner(text = s.calendarSetupBanner, action = s.calendarSetupConfigure, onClick = onSetupCalendar)
            }

            when {
                isLoading && schedule == null && !subjectDataReady -> LoadingIndicator()
                // Ошибка без расписания тоже листается по дням: свои события живут
                // локально и видны без сети.
                schedule != null || nonGroupSubject || error != null -> {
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
                        val events = DayEventsUi(
                            events = if (ownerConfirmed) dayEvents.eventsFor(noteOwner, date) else emptyList(),
                            onAdd = if (ownerConfirmed) {
                                { eventDialogEditing = null; eventDialogDate = date }
                            } else null,
                            onEdit = { eventDialogEditing = it; eventDialogDate = date },
                            onOpenRoute = if (navAvailable) onOpenRoute else null,
                        )

                        // У очной группы без расписания рисовать нечего, даже если на экране
                        // ещё не убраны данные прежнего субъекта.
                        if (error != null && schedule == null && !(nonGroupSubject && subjectDataReady)) WithDayEvents(events, s) {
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
                        } else if (nonGroupSubject) {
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
                                    date, today, zaochLessons, teacherWeek, teacherExams, calendar, weekType, weekCalendarEntries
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
                                // Ни одной пары вообще — значит, МАДИ ещё не выложил
                                // расписание на этот учебный год.
                                val notPublished = zaochLessons.isEmpty() &&
                                    teacherWeek == null && teacherExams.isEmpty()
                                WithDayEvents(events, s) {
                                    StatusPage(
                                        title = null,
                                        subtitle = when {
                                            !notPublished -> s.noLessons
                                            selectedSubject is su.spyme.madieasy.data.model.ScheduleSubject.Teacher ->
                                                s.text("zaochNotPublishedTeacher")
                                            else -> s.text("zaochNotPublishedGroup")
                                        },
                                        date = date,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        strings = s,
                                        next = nextDate?.let { next ->
                                            {
                                                NextLessonDayCard(next, s) { scrollToDate(next) }
                                            }
                                        }
                                    )
                                }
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
                                events = events,
                            )
                        } else if (status != DayStatus.Regular) WithDayEvents(events, s) {
                            when (status) {
                                is DayStatus.Weekend -> StatusPage(
                                    title = s.daySunday,
                                    subtitle = s.dayOff,
                                    date = date,
                                    color = MaterialTheme.colorScheme.primary,
                                    strings = s,
                                    subtitleStyle = MaterialTheme.typography.bodyLarge
                                )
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
                                    onNavigateToDate = scrollToDate
                                )
                                DayStatus.NotInSemester -> StatusPage(
                                    title = s.dayStatusNotInSemester,
                                    subtitle = null,
                                    date = date,
                                    color = MaterialTheme.colorScheme.outline,
                                    strings = s
                                )
                                DayStatus.Regular -> Unit
                            }
                        } else {
                            val daySchedule = schedule?.dayFor(date) ?: DaySchedule(s.daysFull[dayIndex], emptyList())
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
                                events = events,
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

/**
 * Неделя ПН–ВС, в которой стоит открытый день. Под числом — точки по
 * числу пар; сегодняшний день обведён. Тап — открыть день, свайп по
 * полосе — соседняя неделя. Пока листают дни, полоса следует за ними.
 */
@Composable
private fun WeekStrip(
    today: LocalDate,
    pagerState: PagerState,
    winter: Boolean,
    lessonCount: (LocalDate) -> Int,
    onPageSelected: (Int) -> Unit,
    onWeekSwipe: (Int) -> Unit,
) {
    val selected = dateForPage(today, pagerState.currentPage)
    val monday = selected.minus(dayOfWeekIndex(selected), DateTimeUnit.DAY)
    var dragged by remember { mutableFloatStateOf(0f) }
    val threshold = with(LocalDensity.current) { 48.dp.toPx() }
    // Снег прежней недели осыпается до сдвига полосы: в конце анимации плитки стоят уже на чужих местах.
    val snow = LocalSnowfall.current
    DisposableEffect(snow, monday) {
        onDispose { for (i in 0..6) snow?.shake(monday.plus(i, DateTimeUnit.DAY), 1f) }
    }
    // Справа налево следующая неделя – слева.
    val forward = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    AnimatedContent(
        targetState = monday,
        transitionSpec = {
            val dir = if (targetState > initialState) forward else -forward
            (slideInHorizontally(tween(STRIP_ANIM_MS)) { it / 4 * dir } + fadeIn(tween(STRIP_ANIM_MS))) togetherWith
                (slideOutHorizontally(tween(STRIP_ANIM_MS)) { -it / 4 * dir } + fadeOut(tween(STRIP_ANIM_MS / 2)))
        },
        modifier = Modifier
            .fillMaxWidth()
            .draggable(
                state = rememberDraggableState { dragged += it },
                orientation = Orientation.Horizontal,
                onDragStarted = { dragged = 0f },
                onDragStopped = { if (abs(dragged) > threshold) onWeekSwipe(if (dragged < 0) forward else -forward) },
            ),
    ) { weekStart ->
        // Отступы внутри ряда: гирлянда тянется до краёв экрана и въезжает вместе с неделей.
        // Зимой сверху место под сугробы, снизу под гирлянду.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (winter) Modifier.garland(MaterialTheme.colorScheme.outline, sidePad = 16.dp, gap = 6.dp, bottomPad = 30.dp) else Modifier)
                .padding(start = 16.dp, end = 16.dp, top = if (winter) 10.dp else 4.dp, bottom = if (winter) 30.dp else 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (i in 0..6) {
                val date = weekStart.plus(i, DateTimeUnit.DAY)
                val page = CENTER_PAGE + (date.toEpochDays() - today.toEpochDays())
                DayCell(
                    date = date,
                    isSelected = date == selected,
                    isToday = date == today,
                    lessonCount = lessonCount(date),
                    onClick = { onPageSelected(page) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

private const val STRIP_ANIM_MS = 280

@Composable
private fun DayCell(
    date: LocalDate,
    isSelected: Boolean,
    isToday: Boolean,
    lessonCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = LocalStrings.current
    val colors = MaterialTheme.colorScheme
    val dayIndex = dayOfWeekIndex(date)
    val background by animateColorAsState(if (isSelected) colors.primary else colors.surface)
    val content by animateColorAsState(
        when {
            isSelected -> colors.onPrimary
            dayIndex == 6 -> colors.error
            else -> colors.onSurfaceVariant
        }
    )
    val shape = RoundedCornerShape(14.dp)
    val snow = LocalSnowfall.current
    Column(
        modifier = modifier
            .snowSurface(SnowKind.DAY, 14.dp, key = date)
            .clip(shape)
            .background(background)
            .then(if (isToday && !isSelected) Modifier.border(1.5.dp, colors.primary, shape) else Modifier)
            .clickable { snow?.shake(date); onClick() }
            .semantics { contentDescription = "${s.daysFull[dayIndex]}, ${s.dayMonth(date)}" }
            .padding(top = 8.dp, bottom = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(s.daysShort[dayIndex], fontSize = 12.sp, fontWeight = FontWeight.Medium, color = content)
        Text(
            text = date.dayOfMonth.toString(),
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (isSelected) colors.onPrimary else colors.onSurface,
        )
        Row(
            modifier = Modifier.padding(top = 2.dp).height(4.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            repeat(minOf(lessonCount, 5)) {
                Box(Modifier.size(4.dp).clip(CircleShape).background(content.copy(alpha = 0.6f)))
            }
        }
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

/**
 * Страница дня без пар: заголовок статуса, дата, пояснение и, если есть,
 * карточка перехода к ближайшему дню с занятиями или экзаменом.
 */
@Composable
private fun StatusPage(
    title: String?,
    subtitle: String?,
    date: LocalDate,
    color: Color,
    strings: Strings,
    subtitleStyle: TextStyle = MaterialTheme.typography.bodyMedium,
    next: (@Composable () -> Unit)? = null
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(32.dp)
        ) {
            if (title != null) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = color
                )
                Spacer(Modifier.height(8.dp))
            }
            Text(
                text = strings.dayMonth(date),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (subtitle != null) {
                Spacer(Modifier.height(16.dp))
                Text(
                    text = subtitle,
                    style = subtitleStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
            if (next != null) {
                Spacer(Modifier.height(20.dp))
                next()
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
                        ExamCard(
                            exam = examsToday[i],
                            strings = strings,
                            showDate = false,
                            showTeacher = true,
                            onRoute = onOpenRoute?.let { open -> { to: String -> open(DEFAULT_NAV_FROM, to) } }
                        )
                    }
                }
            } else {
                val nextExam = examState.exams.firstOrNull { it.date > date }
                StatusPage(
                    title = strings.dayStatusExamSession,
                    subtitle = strings.noExamsToday,
                    date = date,
                    color = MaterialTheme.colorScheme.error,
                    strings = strings,
                    next = nextExam?.let { exam -> { NextExamCard(exam, strings) { onNavigateToDate(exam.date) } } }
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
private fun NextExamCard(exam: Exam, strings: Strings, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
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
                text = exam.subject,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "${strings.dayMonth(exam.date)}, ${formatTime(exam.dateTime.hour, exam.dateTime.minute)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
        }
    }
}

// Пустой день заочки/препода — быстрый переход к следующему дню с
// занятиями (как переход к следующему экзамену в сессии).
@Composable
private fun NextLessonDayCard(date: LocalDate, strings: Strings, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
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
                text = strings.dayMonth(date),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer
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
    events: DayEventsUi,
) {
    val freqFiltered = daySchedule?.lessons?.filter { it.frequency.occursIn(weekType) }
    val filteredLessons = if (freqFiltered != null && date != null) {
        val weekStart = date.minus(date.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY).toEpochDays()
        val dayIso = date.dayOfWeek.isoDayNumber
        applyPins(freqFiltered, pins, weekStart, dayIso)
    } else freqFiltered
    val allDay = daySchedule?.allDay?.filter { it.frequency.occursIn(weekType) }.orEmpty()

    if (filteredLessons.isNullOrEmpty()) {
        WithDayEvents(events, strings) {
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
                            text = strings.dayMonth(date),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    // День самостоятельной работы и т. п. — это и есть содержимое
                    // дня, «Нет занятий» рядом с ним спорило бы с карточкой.
                    if (allDay.isEmpty()) {
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = strings.noLessons,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    allDay.forEach {
                        Spacer(modifier = Modifier.height(16.dp))
                        AllDayCard(it, strings, Modifier.padding(horizontal = 16.dp))
                    }
                }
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
        allDay.forEachIndexed { index, activity ->
            item(key = "allday_$index") { AllDayCard(activity, strings) }
        }
        // Свои события встают между парами по времени начала: перед первой
        // парой, которая начинается позже события.
        var eventsShown = 0
        filteredLessons.forEachIndexed { index, lesson ->
            val curStart = parseTimeRange(lesson.time)?.first
            // Между парами рисуем «окно» (если перерыв >= 30 минут).
            if (index > 0) {
                val prevEnd = parseTimeRange(filteredLessons[index - 1].time)?.second
                if (prevEnd != null && curStart != null) {
                    val gap = curStart - prevEnd
                    if (gap >= 30) {
                        item(key = "gap_$index") {
                            LessonGap(minutes = gap, strings = strings)
                        }
                    }
                }
            }
            while (curStart != null && eventsShown < events.events.size &&
                (events.events[eventsShown].startMinutes ?: Int.MAX_VALUE) < curStart
            ) dayEventItem(events.events[eventsShown++], filteredLessons, events)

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
                    onOpenRouteTo = if (navAvailable) {
                        { to -> onOpenRoute(pickNavFromForLesson(lesson, filteredLessons, index), to) }
                    } else null,
                )
            }
        }
        events.events.drop(eventsShown).forEach { dayEventItem(it, filteredLessons, events) }
        events.onAdd?.let { item(key = "add_event") { AddEventButton(strings, it) } }
    }
}

/** Подпись полнодневного занятия: «Весь день» и, если оно не еженедельное, неделя. */
internal fun allDayLabel(activity: AllDayActivity, strings: Strings): String {
    val week = when (activity.frequency) {
        Frequency.NUMERATOR, Frequency.NUMERATOR_MONTHLY -> strings.numerator
        Frequency.DENOMINATOR, Frequency.DENOMINATOR_MONTHLY -> strings.denominator
        Frequency.WEEKLY, Frequency.OTHER -> null
    }
    return listOfNotNull(strings.text("allDay"), week?.lowercase()).joinToString(" · ")
}

/** Занятие на весь день из блока МАДИ «Полнодневные занятия» — без времени и аудитории. */
@Composable
private fun AllDayCard(activity: AllDayActivity, strings: Strings, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = allDayLabel(activity, strings).uppercase(),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(text = activity.title, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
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
    onOpenRouteTo: ((to: String) -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val lessonState = if (showProgress) getLessonState(lesson.time, currentTime) else LessonState.UPCOMING
    val isCurrent = lessonState == LessonState.CURRENT

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .snowSurface(SnowKind.CARD, 18.dp)
            // Прошедшая пара приглушена целиком, а не цветом каждой строки.
            .alpha(if (lessonState == LessonState.PAST) 0.62f else 1f)
            .then(
                // Шторка с деталями открывается и обычным тапом: долгое нажатие
                // никто не находил, а тап по карточке ничего не делал.
                if (onOpenDetails != null) Modifier.combinedClickable(
                    onClick = onOpenDetails,
                    onLongClick = onOpenDetails
                ) else Modifier
            ),
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        shape = RoundedCornerShape(18.dp),
        border = if (isCurrent) BorderStroke(1.5.dp, colors.primary.copy(alpha = 0.55f)) else null,
    ) {
        Column(modifier = Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 14.dp)) {
            // Верхняя строка: время, подсказка «через …» и кабинет.
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 30.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = lesson.time,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.primary
                )
                Box(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    if (timeHint != null && !isCurrent) {
                        Text(
                            text = timeHint,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
                if (lesson.room.isNotEmpty()) RoomChip(lesson.room, onOpenRoute)
                else if (isPeLesson(lesson.subject)) PeBadge(onOpenRouteTo)
            }

            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = lesson.subject,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = colors.onSurface
            )

            // Тип пары, преподаватель, закрепление и неделя — одной строкой с переносом.
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                LessonTypeChip(type = lesson.type, strings = strings)
                if (lesson.teacher.isNotEmpty()) {
                    Text(lesson.teacher, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                if (isPinned) Pill(strings.pinnedBadge, colors.primary)
                val freqLabel = frequencyLabel(lesson.frequency, strings)
                if (freqLabel.isNotEmpty()) {
                    Text(freqLabel, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }

            // Сама заметка, а не точка-намёк: чтобы прочесть «сдать отчёт»,
            // не нужно открывать шторку.
            if (note != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.tertiary.copy(alpha = 0.14f))
                        .padding(horizontal = 9.dp, vertical = 7.dp),
                ) {
                    Icon(
                        painterResource(Res.drawable.ms_sticky_note),
                        contentDescription = null,
                        tint = colors.tertiary,
                        modifier = Modifier.size(16.dp).padding(top = 1.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = note,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onTertiaryContainer,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Идущая пара: полоса прогресса и сколько осталось.
            if (isCurrent) {
                Spacer(modifier = Modifier.height(10.dp))
                LessonProgressBar(progress = calculateLessonProgress(lesson.time, currentTime) ?: 0f)
                if (timeHint != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = timeHint,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = colors.primary,
                    )
                }
            }
        }
    }
}

/** Свои события дня и что с ними делать — общее для всех видов страницы. */
private class DayEventsUi(
    val events: List<DayEvent>,
    /** `null` – владелец записей не подтверждён, добавлять некуда. */
    val onAdd: (() -> Unit)?,
    val onEdit: (DayEvent) -> Unit,
    /** `null` — навигация недоступна, кабинет без стрелки. */
    val onOpenRoute: ((from: String, to: String) -> Unit)?,
)

/** Страница без списка пар: свои события и «+» под ней. */
@Composable
private fun WithDayEvents(ui: DayEventsUi, strings: Strings, page: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) { page() }
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ui.events.forEach { DayEventCard(it, DEFAULT_NAV_FROM, ui) }
            ui.onAdd?.let { AddEventButton(strings, it) }
        }
    }
}

private fun LazyListScope.dayEventItem(event: DayEvent, dayLessons: List<Lesson>, ui: DayEventsUi) =
    item(key = "event_${event.id}") {
        DayEventCard(event, pickNavFromForEvent(event.startMinutes, event.room, dayLessons), ui)
    }

@Composable
private fun DayEventCard(event: DayEvent, navFrom: String, ui: DayEventsUi) {
    val colors = MaterialTheme.colorScheme
    val navTo = if (ui.onOpenRoute != null) routableRoom(event.room) else null
    Card(
        modifier = Modifier.fillMaxWidth().snowSurface(SnowKind.CARD, 18.dp).clickable { ui.onEdit(event) },
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, colors.tertiary.copy(alpha = 0.45f)),
    ) {
        Column(modifier = Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 30.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    painterResource(Res.drawable.ms_sticky_note),
                    contentDescription = null,
                    tint = colors.tertiary,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = event.time,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.tertiary
                )
                Spacer(Modifier.weight(1f))
                if (event.room.isNotEmpty()) {
                    RoomChip(event.room, navTo?.let { to -> { ui.onOpenRoute?.invoke(navFrom, to) } })
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = event.text,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = colors.onSurface
            )
        }
    }
}

@Composable
private fun AddEventButton(strings: Strings, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        FilledTonalIconButton(onClick = onClick) {
            Icon(Icons.Default.Add, contentDescription = strings.text("dayEventAdd"))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DayEventDialog(
    initial: DayEvent?,
    dateText: String,
    strings: Strings,
    onSave: (time: String, text: String, room: String) -> Unit,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    var text by remember { mutableStateOf(initial?.text.orEmpty()) }
    var room by remember { mutableStateOf(initial?.room.orEmpty()) }
    val start = initial?.startMinutes ?: (12 * 60)
    val time = rememberTimePickerState(initialHour = start / 60, initialMinute = start % 60, is24Hour = true)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.text(if (initial == null) "dayEventAdd" else "dayEventTitle")) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(dateText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(strings.text("dayEventHint")) },
                    minLines = 2,
                    maxLines = 4
                )
                Text(strings.text("dayEventTime"), style = MaterialTheme.typography.labelLarge)
                TimeInput(state = time)
                OutlinedTextField(
                    value = room,
                    onValueChange = { room = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(strings.text("dayEventRoom")) },
                    singleLine = true
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(formatTime(time.hour, time.minute), text, room) }, enabled = text.isNotBlank()) {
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
private fun LessonProgressBar(progress: Float) {
    // Полоса дорастает до места при появлении, дальше — плавно по минутам.
    var shown by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(progress) { shown = progress }
    val animatedProgress by animateFloatAsState(
        targetValue = shown,
        animationSpec = tween(durationMillis = 700, easing = FastOutSlowInEasing)
    )
    val primary = MaterialTheme.colorScheme.primary
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(primary.copy(alpha = 0.2f))
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(fraction = animatedProgress.coerceIn(0f, 1f))
                .clip(RoundedCornerShape(2.dp))
                .background(primary)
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
 * Пин слота – последний из поставленных на неделю того же типа (чётная разница недель)
 * не позже этой, иначе любой того же типа. У числителя и знаменателя своя ротация,
 * а более свежий пин перебивает старый.
 */
private fun findPin(pins: List<LessonPin>, weekStartEpochDays: Int, dayOfWeekIso: Int, timeSlot: String): LessonPin? {
    val same = pins.filter {
        it.dayOfWeekIso == dayOfWeekIso && it.timeSlot == timeSlot &&
            ((weekStartEpochDays - it.weekStartEpochDays) / 7) % 2 == 0
    }
    return same.filter { it.weekStartEpochDays <= weekStartEpochDays }.maxByOrNull { it.weekStartEpochDays }
        ?: same.firstOrNull()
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
        val pin = findPin(pins, weekStartEpochDays, dayOfWeekIso, timeSlot) ?: return@flatMap group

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
    val pin = findPin(pins, weekStartEpochDays, dayOfWeekIso, lesson.time) ?: return false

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
    onOpenMaterials: (String) -> Unit,
    onNote: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    // Кафедры предмета с «Материалами кафедр» — с сервера, кнопки появятся по ответу.
    val materialKafedras by produceState(emptyList<String>(), lesson.subject) {
        value = su.spyme.madieasy.di.AppDependencies.materialKafedras(lesson.subject)
    }
    val weekStart = date.minus(date.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY).toEpochDays()
    val dayIso = date.dayOfWeek.isoDayNumber
    val existingPin = findPin(pins, weekStart, dayIso, lesson.time)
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

            for (kafedra in materialKafedras) {
                TextButton(
                    onClick = { onOpenMaterials(kafedra) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = strings.text("materialsOfDepartment").replace("{name}", kafedra),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            // Кнопка «Заметка» — открывает диалог редактирования заметки.
            if (onNote != null) TextButton(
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

// Разбор времени пары один на весь модуль — в NavigationHelpers.kt, там
// же проверка диапазона часов и минут.
private fun parseTimeRange(timeStr: String): Pair<Int, Int>? =
    su.spyme.madieasy.ui.navigation.parseTimeRange(timeStr)

private fun getCurrentMinutes(time: Instant): Int {
    val local = time.toLocalDateTime(MadiTimeZone)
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
