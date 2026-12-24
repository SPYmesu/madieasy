package su.spyme.madieasy

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalDensity
import androidx.navigation.NavBackStackEntry
import su.spyme.madieasy.data.model.Group
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.currentBackStackEntryAsState
import su.spyme.madieasy.data.model.CenterAction
import su.spyme.madieasy.ui.navigation.AppBottomBar
import su.spyme.madieasy.ui.winter.LocalSnowfall
import su.spyme.madieasy.ui.winter.Snowfall
import su.spyme.madieasy.ui.winter.isWinterSeason
import su.spyme.madieasy.ui.winter.snowOverlay
import su.spyme.madieasy.data.model.MadiTimeZone
import kotlinx.datetime.toLocalDateTime
import androidx.compose.ui.graphics.luminance
import su.spyme.madieasy.ui.navigation.AppTab
import su.spyme.madieasy.ui.navigation.BottomBarSpace
import su.spyme.madieasy.ui.navigation.CenterActionSheet
import org.jetbrains.compose.resources.painterResource
import su.spyme.madieasy.resources.Res
import su.spyme.madieasy.resources.ic_launcher_round
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import su.spyme.madieasy.analytics.extraOf
import su.spyme.madieasy.data.model.AppLanguage
import su.spyme.madieasy.data.model.ScheduleSubject
import su.spyme.madieasy.data.model.findTeacher
import su.spyme.madieasy.data.link.ShareLink
import su.spyme.madieasy.data.repository.loadAllTeachers
import su.spyme.madieasy.data.model.mergeTeachers
import su.spyme.madieasy.data.model.stripKafedra
import su.spyme.madieasy.di.AppDependencies
import su.spyme.madieasy.ui.appearance.AppearanceScreen
import su.spyme.madieasy.ui.appearance.AppearanceViewModel
import su.spyme.madieasy.ui.appearance.CustomThemeEditorScreen
import su.spyme.madieasy.ui.about.PrivacyPolicyScreen
import su.spyme.madieasy.ui.compare.CompareScreen
import su.spyme.madieasy.ui.compare.CompareViewModel
import su.spyme.madieasy.ui.room.RoomSearchScreen
import su.spyme.madieasy.ui.room.RoomSearchViewModel
import su.spyme.madieasy.ui.calendar.CalendarScreen
import su.spyme.madieasy.ui.calendar.CalendarViewModel
import su.spyme.madieasy.ui.curriculum.CurriculumScreen
import su.spyme.madieasy.ui.curriculum.CurriculumViewModel
import su.spyme.madieasy.ui.exams.ExamScheduleScreen
import su.spyme.madieasy.ui.exams.ExamScheduleViewModel
import su.spyme.madieasy.ui.teacher.TeacherSearchScreen
import su.spyme.madieasy.ui.teacher.TeacherSearchViewModel
import su.spyme.madieasy.ui.teacher.TeacherScheduleScreen
import su.spyme.madieasy.ui.teacher.TeacherScheduleViewModel
import su.spyme.madieasy.ui.groups.GroupSelectionScreen
import su.spyme.madieasy.ui.groups.GroupSelectionViewModel
import su.spyme.madieasy.ui.navigation.AppearanceRoute
import su.spyme.madieasy.ui.navigation.CalendarRoute
import su.spyme.madieasy.ui.navigation.CompareScheduleRoute
import su.spyme.madieasy.ui.navigation.PrivacyPolicyRoute
import su.spyme.madieasy.ui.navigation.RoomSearchRoute
import su.spyme.madieasy.ui.navigation.CustomThemeEditorRoute
import su.spyme.madieasy.ui.navigation.CalendarSetupRoute
import su.spyme.madieasy.ui.navigation.CurriculumRoute
import su.spyme.madieasy.ui.navigation.CurriculumSetupRoute
import su.spyme.madieasy.ui.navigation.ExamScheduleRoute
import su.spyme.madieasy.ui.navigation.GroupViewRoute
import su.spyme.madieasy.ui.navigation.GroupSelectionRoute
import su.spyme.madieasy.ui.navigation.NavigationRoute
import su.spyme.madieasy.ui.navigation.NavigationScreen
import su.spyme.madieasy.ui.navigation.NewsRoute
import su.spyme.madieasy.ui.navigation.RatingsRoute
import su.spyme.madieasy.ui.materials.MaterialsScreen
import su.spyme.madieasy.ui.navigation.MaterialsRoute
import su.spyme.madieasy.ui.news.NewsScreen
import su.spyme.madieasy.ui.ratings.RatingsScreen
import su.spyme.madieasy.ui.navigation.ScheduleRoute
import su.spyme.madieasy.ui.navigation.SettingsRoute
import su.spyme.madieasy.ui.navigation.TeacherSearchRoute
import su.spyme.madieasy.ui.navigation.TeacherScheduleRoute
import su.spyme.madieasy.ui.navigation.PendingAppLink
import su.spyme.madieasy.ui.navigation.WebPageRoute
import su.spyme.madieasy.ui.navigation.WebPageScreen
import su.spyme.madieasy.ui.navigation.parseAppLink
import su.spyme.madieasy.ui.schedule.ScheduleScreen
import su.spyme.madieasy.ui.setup.StudySetupScreen
import su.spyme.madieasy.ui.schedule.ScheduleViewModel
import su.spyme.madieasy.ui.settings.SettingsScreen
import su.spyme.madieasy.ui.settings.SettingsViewModel
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.strings.stringsFor
import su.spyme.madieasy.ui.theme.MadiEasyTheme
import su.spyme.madieasy.ui.strings.dayMonth

/** Временный просмотр группы открывали в этом запуске: после перезапуска показываем свою. */
private var groupViewOpened = false

@Composable
fun App() {
    val settings by AppDependencies.settingsRepository.settings.collectAsState(
        initial = su.spyme.madieasy.data.model.AppSettings()
    )
    val customColors by AppDependencies.settingsRepository.customColorsFlow.collectAsState(
        initial = su.spyme.madieasy.data.model.CustomThemeColors()
    )
    // Виджет красится темой приложения и говорит на его языке.
    androidx.compose.runtime.LaunchedEffect(settings.themeMode, settings.language, customColors) {
        runCatching { refreshWidget() }
    }

    // Шлём событие `app_started` один раз при запуске. По этому событию
    // в Loki строятся не только панели DAU (по `name="app_started"`),
    // но и распределение тем оформления и языков. LaunchedEffect(Unit)
    // гарантирует, что при перекомпозициях ничего повторно не уйдёт.
    androidx.compose.runtime.LaunchedEffect(Unit) {
        // Берём актуальные значения из DataStore через .first(),
        // а не через collectAsState. Если читать из state, мы поймаем
        // его дефолт (null-группа, выключенные уведомления) — эффект
        // успевает выстрелить раньше, чем Flow доедет первую эмиссию.
        // Из-за этого раньше каждый `app_started` уходил с
        // groupId=null, и панель «Топ групп» в дашборде была пустой.
        val notifs = AppDependencies.settingsRepository.notificationSettingsFlow
            .first()
        val group = AppDependencies.scheduleRepository.selectedGroupFlow()
            .first()
        val subject = AppDependencies.scheduleRepository.selectedSubjectFlow()
            .first()
        AppDependencies.analytics.event(
            name = "app_started",
            extra = extraOf(
                "theme" to settings.themeMode.name,
                "lang" to settings.language.code,
                "network" to networkType(),
                "count" to millisSinceStart(),
                // Отделяет нативную установку от webapp-источников
                // (tg-/direct) на пай-чарте «Откуда приходят пользователи»
                // дашборда «Продукт». У мобильного клиента нет ни
                // браузера, ни Telegram-поверхности, так что одного
                // бакета "native" достаточно.
                "source" to "native",
                // Снимок текущих продуктовых настроек — питает дашборд
                // «Продукт»: общий тогл уведомлений, текущая группа
                // (для «Топ групп по пользователям»), смещение
                // уведомлений в минутах. notifEnabled = true, если
                // включён хоть один тип уведомлений — этого хватает
                // плитке «Пользователи с уведомлениями».
                "notifEnabled" to (notifs.firstLessonEnabled || notifs.afterGapEnabled),
                "notifFirstLesson" to notifs.firstLessonEnabled,
                "notifAfterGap" to notifs.afterGapEnabled,
                "notifBefore" to notifs.firstLessonMinutes,
                "groupId" to group?.id,
                // Субъект расписания: очная/заочная группа или преподаватель —
                // для продуктовых панелей (заочка, режим преподавателя).
                "groupName" to when (subject) {
                    is ScheduleSubject.FullTimeGroup -> subject.name
                    is ScheduleSubject.ExtramuralGroup -> subject.name
                    else -> null
                },
                "extramural" to when (subject) {
                    is ScheduleSubject.FullTimeGroup -> false
                    is ScheduleSubject.ExtramuralGroup -> true
                    else -> null
                },
                "teacher" to (subject as? ScheduleSubject.Teacher)?.displayName,
            ),
        )
        // Краш прошлого запуска: обработчик падения сохранил его в файл.
        runCatching { takeCrashRecord()?.let(AppDependencies.analytics::enqueueSaved) }
    }

    val strings = stringsFor(settings.language)
    val layoutDirection = if (settings.language == AppLanguage.AR) {
        LayoutDirection.Rtl
    } else {
        LayoutDirection.Ltr
    }

    MadiEasyTheme(themeMode = settings.themeMode, customColors = customColors) {
        CompositionLocalProvider(
            LocalStrings provides strings,
            LocalLayoutDirection provides layoutDirection
        ) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background
            ) {
                val navController = rememberNavController()
                val appScope = rememberCoroutineScope()

                val scheduleViewModel = viewModel {
                    ScheduleViewModel(
                        AppDependencies.scheduleRepository,
                        AppDependencies.calendarRepository,
                        AppDependencies.settingsRepository,
                        AppDependencies.curriculumRepository,
                        AppDependencies.pinRepository,
                        AppDependencies.noteRepository,
                        AppDependencies.zaochRepository,
                        AppDependencies.teacherRepository
                    )
                }
                val isReady by scheduleViewModel.isReady.collectAsState()
                val selectedSubject by scheduleViewModel.selectedSubject.collectAsState()

                // Рантайм-гейт indoor-навигации. По умолчанию false — вся
                // nav-UI скрыта, пока проба не подтвердит, что бэкенд отдаёт
                // навигацию. Включится сама, без релиза.
                val navAvailable by AppDependencies.navAvailable.collectAsState()
                androidx.compose.runtime.LaunchedEffect(Unit) {
                    AppDependencies.awaitNavAvailability()
                }

                if (!isReady) {
                    SplashScreen()
                    return@Surface
                }

                val startDestination: Any =
                    if (selectedSubject != null) ScheduleRoute else GroupSelectionRoute

                // Вкладка — та, что выбрали последней в нижней панели. Экраны,
                // открытые из неё, её не меняют; возврат к расписанию — меняет.
                var currentTab by rememberSaveable { mutableStateOf(AppTab.SCHEDULE) }
                var showCenterSheet by rememberSaveable { mutableStateOf(false) }
                val backEntry by navController.currentBackStackEntryAsState()
                LaunchedEffect(backEntry) {
                    if (backEntry?.destination?.hasRoute<ScheduleRoute>() == true) currentTab = AppTab.SCHEDULE
                }
                val onGroupSelection = backEntry?.destination?.hasRoute<GroupSelectionRoute>() != false
                val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
                // В навигаторе клавиатура накрывает меню: оно стоит на месте, а поле ввода – сразу над ней.
                val onNavigator = backEntry?.destination?.hasRoute<NavigationRoute>() == true
                val barVisible = !onGroupSelection && (!imeVisible || onNavigator)

                fun tabRoot(tab: AppTab, action: CenterAction = settings.centerAction): Any = when (tab) {
                    AppTab.SCHEDULE -> ScheduleRoute
                    AppTab.NAVIGATOR -> NavigationRoute()
                    AppTab.CENTER -> when (action) {
                        CenterAction.TEACHER -> TeacherSearchRoute()
                        CenterAction.ROOM -> RoomSearchRoute
                        CenterAction.CURRICULUM -> CurriculumRoute
                        CenterAction.EXAMS -> ExamScheduleRoute
                        CenterAction.COMPARE -> CompareScheduleRoute
                        CenterAction.APPEARANCE -> AppearanceRoute
                        CenterAction.NEWS -> NewsRoute
                    }
                    AppTab.MENU -> SettingsRoute
                }

                // У каждой вкладки свой стек: уходя, сохраняем его, возвращаясь —
                // восстанавливаем. Повторное нажатие на текущую вкладку ведёт к её корню.
                fun openTab(tab: AppTab, action: CenterAction = settings.centerAction) {
                    val root = tabRoot(tab, action)
                    if (tab == currentTab && action == settings.centerAction) {
                        navController.popBackStack(root, inclusive = false)
                        return
                    }
                    currentTab = tab
                    navController.navigate(root) {
                        popUpTo(ScheduleRoute) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                }

                // Маршрут из WebView или ссылки: корень вкладки переключает её, остальное – в стек.
                // Меню – именно корень: openTab восстановил бы сохранённый стек вкладки.
                fun openRoute(route: Any) {
                    when (route) {
                        ScheduleRoute -> openTab(AppTab.SCHEDULE)
                        SettingsRoute -> {
                            openTab(AppTab.MENU)
                            navController.popBackStack(SettingsRoute, inclusive = false)
                        }
                        else -> navController.navigate(route)
                    }
                }

                // Корень вкладки открывается без стрелки «назад».
                fun backOrRoot(tab: AppTab): (() -> Unit)? =
                    if (currentTab == tab && navController.previousBackStackEntry?.destination?.hasRoute<ScheduleRoute>() == true) null
                    else { { navController.popBackStack() } }

                // Своё расписание и временный просмотр группы из сравнения (со стрелкой «назад»).
                @Composable
                fun SchedulePage(entry: NavBackStackEntry, viewModel: ScheduleViewModel, onBack: (() -> Unit)? = null) {
                    ScheduleScreen(
                        viewModel = viewModel,
                        winterDecor = settings.winterDecor,
                        onSetupCalendar = {
                            navController.navigate(CalendarSetupRoute)
                        },
                        onFindTeacher = { teacherName ->
                            appScope.launch {
                                // Тот же объединённый список, что в поиске: у заочной
                                // пары имя полное и с кафедрой, в очном списке его нет.
                                val fullTime = runCatching { AppDependencies.teacherRepository.getTeachers() }.getOrDefault(emptyList())
                                val extramural = runCatching { AppDependencies.zaochRepository.getTeacherKeys() }.getOrDefault(emptyList())
                                val teacher = findTeacher(mergeTeachers(fullTime, extramural), teacherName)
                                // Пока список грузился, пользователь мог уйти с экрана расписания.
                                if (navController.currentBackStackEntry?.id != entry.id) return@launch
                                if (teacher != null) {
                                    navController.navigate(
                                        TeacherScheduleRoute(
                                            displayName = teacher.displayName,
                                            fullTimeId = teacher.fullTimeId ?: -1,
                                            fullTimeName = teacher.fullTimeName ?: "",
                                            extramuralKey = teacher.extramuralKey ?: ""
                                        )
                                    )
                                } else {
                                    navController.navigate(TeacherSearchRoute(query = stripKafedra(teacherName)))
                                }
                            }
                        },
                        onOpenMaterials = { kafedra -> navController.navigate(MaterialsRoute(kafedra)) },
                        onOpenRoute = { from, to ->
                            navController.navigate(NavigationRoute(from = from, to = to))
                        },
                        navAvailable = navAvailable,
                        onBack = onBack,
                    )
                }

                // Зимой в расписании идёт снег; он ложится и на нижнее меню, поэтому слой здесь, а не в экране.
                val onSchedule = backEntry?.destination?.let { it.hasRoute<ScheduleRoute>() || it.hasRoute<GroupViewRoute>() } == true
                val winter = onSchedule && settings.winterDecor &&
                    isWinterSeason(Clock.System.now().toLocalDateTime(MadiTimeZone).date)
                val density = LocalDensity.current.density
                val lightTheme = MaterialTheme.colorScheme.background.luminance() > 0.5f
                val snowfall = remember(winter, density, lightTheme) { if (winter) Snowfall(density, lightTheme) else null }

                CompositionLocalProvider(LocalSnowfall provides snowfall) {
                Box(Modifier.fillMaxSize().then(snowfall?.let { Modifier.snowOverlay(it) } ?: Modifier)) {
                NavHost(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (barVisible) Modifier
                                .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
                                .padding(bottom = BottomBarSpace)
                                .consumeWindowInsets(PaddingValues(bottom = BottomBarSpace))
                            else Modifier
                        ),
                    navController = navController,
                    startDestination = startDestination,
                    enterTransition = {
                        slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Start, tween(300)) + fadeIn(tween(300))
                    },
                    exitTransition = {
                        slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Start, tween(300)) + fadeOut(tween(300))
                    },
                    popEnterTransition = {
                        slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.End, tween(300)) + fadeIn(tween(300))
                    },
                    popExitTransition = {
                        slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.End, tween(300)) + fadeOut(tween(300))
                    }
                ) {
                    composable<GroupSelectionRoute> {
                        val groupViewModel = viewModel {
                            GroupSelectionViewModel(
                                AppDependencies.scheduleRepository,
                                AppDependencies.zaochRepository,
                                AppDependencies.teacherRepository,
                                AppDependencies.favoriteGroupRepository,
                            )
                        }
                        GroupSelectionScreen(
                            viewModel = groupViewModel,
                            // Уходить назад некуда, пока субъект не выбран:
                            // выбор группы — стартовый экран первого запуска.
                            onBack = if (selectedSubject != null) {
                                { navController.popBackStack() }
                            } else null,
                            onSubjectSelected = {
                                // Новая группа — стеки вкладок начинаются заново, как в webapp.
                                listOf(NavigationRoute(), TeacherSearchRoute(), RoomSearchRoute, CurriculumRoute, CompareScheduleRoute, SettingsRoute)
                                    .forEach { navController.clearBackStack(it) }
                                navController.navigate(ScheduleRoute) {
                                    popUpTo(GroupSelectionRoute) { inclusive = true }
                                    popUpTo(SettingsRoute) { inclusive = true }
                                }
                            }
                        )
                    }

                    composable<ScheduleRoute> { entry ->
                        SchedulePage(entry, scheduleViewModel)
                    }

                    composable<SettingsRoute> {
                        var showExportDialog by androidx.compose.runtime.saveable.rememberSaveable {
                            androidx.compose.runtime.mutableStateOf(false)
                        }
                        val settingsViewModel = viewModel {
                            SettingsViewModel(
                                AppDependencies.settingsRepository,
                                AppDependencies.scheduleRepository,
                                AppDependencies.calendarRepository,
                                AppDependencies.curriculumRepository
                            )
                        }
                        SettingsScreen(
                            viewModel = settingsViewModel,
                            onBack = backOrRoot(AppTab.MENU),
                            onOpenCenterAction = { showCenterSheet = true },
                            onChangeGroup = {
                                navController.navigate(GroupSelectionRoute)
                            },
                            onOpenCalendar = {
                                navController.navigate(CalendarRoute)
                            },
                            onOpenExamSchedule = {
                                navController.navigate(ExamScheduleRoute)
                            },
                            onOpenCurriculum = {
                                navController.navigate(CurriculumRoute)
                            },
                            onOpenTeacherSchedule = {
                                navController.navigate(TeacherSearchRoute())
                            },
                            onOpenAppearance = {
                                navController.navigate(AppearanceRoute)
                            },
                            onOpenCompare = {
                                navController.navigate(CompareScheduleRoute)
                            },
                            onOpenRoomSearch = {
                                navController.navigate(RoomSearchRoute)
                            },
                            onOpenPrivacyPolicy = {
                                navController.navigate(PrivacyPolicyRoute)
                            },
                            onOpenNews = {
                                navController.navigate(NewsRoute)
                            },
                            onOpenRatings = {
                                navController.navigate(RatingsRoute)
                            },
                            onOpenMaterials = {
                                navController.navigate(MaterialsRoute())
                            },
                            // База знаний живёт только в webapp (screens/knowledge.js).
                            onOpenKnowledge = { navController.navigate(WebPageRoute("#/kb")) },
                            onExportSchedule = {
                                if (scheduleViewModel.schedule.value != null &&
                                    scheduleViewModel.selectedGroup.value != null
                                ) showExportDialog = true
                            }
                        )
                        if (showExportDialog) {
                            ExportDialog(
                                strings = strings,
                                scheduleViewModel = scheduleViewModel,
                                onDismiss = { showExportDialog = false },
                            )
                        }
                    }

                    composable<PrivacyPolicyRoute> {
                        PrivacyPolicyScreen(
                            language = settings.language,
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable<RoomSearchRoute> {
                        val sched by scheduleViewModel.schedule.collectAsState()
                        val roomGroup by scheduleViewModel.selectedGroup.collectAsState()
                        val roomVm = viewModel { RoomSearchViewModel(AppDependencies::searchRooms) }
                        RoomSearchScreen(
                            viewModel = roomVm,
                            schedule = sched,
                            groupName = roomGroup?.name.orEmpty(),
                            onBack = backOrRoot(AppTab.CENTER),
                            onOpenRoute = { room ->
                                navController.navigate(NavigationRoute(to = room))
                            },
                            navAvailable = navAvailable
                        )
                    }

                    composable<CompareScheduleRoute> {
                        val compareVm = viewModel {
                            CompareViewModel(
                                AppDependencies.scheduleRepository,
                                AppDependencies.favoriteGroupRepository,
                                scheduleViewModel.weekType.value,
                            )
                        }
                        CompareScreen(
                            viewModel = compareVm,
                            onOpenGroup = {
                                groupViewOpened = true
                                navController.navigate(GroupViewRoute(it.id, it.name)) { launchSingleTop = true }
                            },
                            onBack = backOrRoot(AppTab.CENTER)
                        )
                    }

                    composable<GroupViewRoute> { entry ->
                        // После выгрузки приложения система возвращает стек экранов, но просмотр был временным.
                        if (!groupViewOpened) {
                            LaunchedEffect(Unit) { navController.popBackStack(ScheduleRoute, inclusive = false) }
                            return@composable
                        }
                        val route = entry.toRoute<GroupViewRoute>()
                        val viewedVm = viewModel {
                            ScheduleViewModel(
                                AppDependencies.scheduleRepository,
                                AppDependencies.calendarRepository,
                                AppDependencies.settingsRepository,
                                AppDependencies.curriculumRepository,
                                AppDependencies.pinRepository,
                                AppDependencies.noteRepository,
                                AppDependencies.zaochRepository,
                                AppDependencies.teacherRepository,
                                viewed = Group(route.id, route.name),
                            )
                        }
                        SchedulePage(entry, viewedVm, onBack = { navController.popBackStack() })
                    }

                    composable<AppearanceRoute> {
                        val appearanceVm = viewModel {
                            AppearanceViewModel(AppDependencies.settingsRepository)
                        }
                        AppearanceScreen(
                            viewModel = appearanceVm,
                            onBack = backOrRoot(AppTab.CENTER),
                            onOpenThemeEditor = {
                                navController.navigate(CustomThemeEditorRoute)
                            }
                        )
                    }

                    composable<CustomThemeEditorRoute> {
                        val appearanceVm = viewModel {
                            AppearanceViewModel(AppDependencies.settingsRepository)
                        }
                        CustomThemeEditorScreen(
                            viewModel = appearanceVm,
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable<ExamScheduleRoute> {
                        val examViewModel = viewModel {
                            ExamScheduleViewModel(AppDependencies.scheduleRepository, AppDependencies.calendarRepository)
                        }
                        ExamScheduleScreen(
                            viewModel = examViewModel,
                            onBack = backOrRoot(AppTab.CENTER),
                            onOpenRoute = { from, to ->
                                navController.navigate(NavigationRoute(from = from, to = to))
                            },
                            navAvailable = navAvailable
                        )
                    }

                    composable<CurriculumRoute> {
                        val curriculumViewModel = viewModel {
                            CurriculumViewModel(AppDependencies.curriculumRepository)
                        }
                        CurriculumScreen(
                            viewModel = curriculumViewModel,
                            onBack = backOrRoot(AppTab.CENTER),
                            onEdit = { navController.navigate(CurriculumSetupRoute) }
                        )
                    }

                    composable<CurriculumSetupRoute> {
                        val curriculumViewModel = viewModel {
                            CurriculumViewModel(AppDependencies.curriculumRepository)
                        }
                        StudySetupScreen(
                            viewModel = curriculumViewModel,
                            screenName = "CurriculumSetup",
                            title = strings.curriculumSetupTitle,
                            courseTitle = strings.stepCourseSemester,
                            courseId = { it.id },
                            courseLabel = { it.displayName },
                            onBack = { navController.popBackStack() },
                            onFinished = {
                                navController.popBackStack(CurriculumSetupRoute, inclusive = true)
                            }
                        )
                    }

                    composable<CalendarRoute> {
                        val calendarViewModel = viewModel {
                            CalendarViewModel(AppDependencies.calendarRepository)
                        }
                        CalendarScreen(
                            viewModel = calendarViewModel,
                            onBack = { navController.popBackStack() },
                            onEdit = { navController.navigate(CalendarSetupRoute) }
                        )
                    }

                    composable<CalendarSetupRoute> {
                        val calendarViewModel = viewModel {
                            CalendarViewModel(AppDependencies.calendarRepository)
                        }
                        StudySetupScreen(
                            viewModel = calendarViewModel,
                            screenName = "CalendarSetup",
                            title = strings.calendarSetupTitle,
                            courseTitle = strings.stepCourse,
                            courseId = { it },
                            courseLabel = { "$it" },
                            onBack = { navController.popBackStack() },
                            onFinished = {
                                navController.popBackStack(CalendarSetupRoute, inclusive = true)
                            }
                        )
                    }


                    composable<NewsRoute> {
                        NewsScreen(
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable<MaterialsRoute> { backStackEntry ->
                        MaterialsScreen(
                            kafedra = backStackEntry.toRoute<MaterialsRoute>().kafedra,
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable<RatingsRoute> {
                        // Заочные группы в рейтинге тоже есть, поэтому не selectedGroup.
                        val subject by scheduleViewModel.selectedSubject.collectAsState()
                        RatingsScreen(
                            groupName = subject?.takeIf { it !is ScheduleSubject.Teacher }?.displayName,
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable<TeacherSearchRoute> { backStackEntry ->
                        val route = backStackEntry.toRoute<TeacherSearchRoute>()
                        val searchVm = viewModel {
                            TeacherSearchViewModel(
                                AppDependencies.teacherRepository,
                                AppDependencies.zaochRepository,
                                AppDependencies.favoriteTeacherRepository,
                                initialQuery = route.query
                            )
                        }
                        TeacherSearchScreen(
                            viewModel = searchVm,
                            onBack = backOrRoot(AppTab.CENTER),
                            onTeacherSelected = { teacher ->
                                navController.navigate(
                                    TeacherScheduleRoute(
                                        displayName = teacher.displayName,
                                        fullTimeId = teacher.fullTimeId ?: -1,
                                        fullTimeName = teacher.fullTimeName ?: "",
                                        extramuralKey = teacher.extramuralKey ?: ""
                                    )
                                )
                            }
                        )
                    }

                    composable<TeacherScheduleRoute> { backStackEntry ->
                        val route = backStackEntry.toRoute<TeacherScheduleRoute>()
                        val schedVm = viewModel {
                            TeacherScheduleViewModel(
                                AppDependencies.teacherRepository,
                                AppDependencies.zaochRepository,
                                AppDependencies.favoriteTeacherRepository,
                                displayName = route.displayName,
                                fullTimeId = route.fullTimeId,
                                fullTimeName = route.fullTimeName,
                                extramuralKey = route.extramuralKey,
                                currentWeekType = scheduleViewModel.weekType.value,
                            )
                        }
                        TeacherScheduleScreen(
                            viewModel = schedVm,
                            onBack = { navController.popBackStack() },
                            onOpenRoute = if (navAvailable) {
                                { room -> navController.navigate(NavigationRoute(to = room)) }
                            } else null,
                        )
                    }

                    composable<NavigationRoute> { backStackEntry ->
                        // Защитный гейт: все точки входа в навигацию скрыты,
                        // когда navAvailable=false, но если экран всё же
                        // открыли (глубокая ссылка/бэкстек) — уводим назад.
                        if (!navAvailable) {
                            androidx.compose.runtime.LaunchedEffect(Unit) { navController.popBackStack() }
                        } else {
                            val route = backStackEntry.toRoute<NavigationRoute>()
                            NavigationScreen(
                                from = route.from,
                                to = route.to,
                                building = route.building,
                                group = selectedSubject as? ScheduleSubject.FullTimeGroup,
                                language = settings.language.code,
                                onBack = backOrRoot(AppTab.NAVIGATOR),
                                onOpen = ::openRoute,
                            )
                        }
                    }

                    composable<WebPageRoute> { backStackEntry ->
                        WebPageScreen(
                            hash = backStackEntry.toRoute<WebPageRoute>().hash,
                            group = selectedSubject as? ScheduleSubject.FullTimeGroup,
                            language = settings.language.code,
                            onBack = { navController.popBackStack() },
                            onOpen = ::openRoute,
                        )
                    }
                }

                // Ссылка madieasy.ru, которой открыли приложение (App Links).
                // collectLatest, а не LaunchedEffect(ссылка): обнуление ссылки перезапускало
                // эффект и отменяло ожидание пробы навигации. Новая ссылка отменяет разбор
                // предыдущей, чтобы та не открылась следом. Обнуляем, когда экран уже
                // выбран: поворот во время загрузки справочника отменяет этот эффект, и
                // новая композиция подхватывает ту же ссылку (MainActivity её второй раз не кладёт).
                LaunchedEffect(Unit) {
                    PendingAppLink.url.filterNotNull().collectLatest { link ->
                        // Ушёл на другой экран, пока грузился справочник, – ссылку поверх не открываем.
                        val entryId = link.startEntryId ?: navController.currentBackStackEntry?.id.also { link.startEntryId = it }
                        val route = when (val parsed = parseAppLink(link.url)) {
                            // В ссылке только id: имена – из того же справочника, что в поиске.
                            // Справочник не загрузился или человека в нём нет – поиск преподавателей
                            // (покажет свою ошибку сети), а не молча главная.
                            // Не дольше, чем ждёт сайт: иначе экран выскочил бы поверх уже начатой работы.
                            is ShareLink.Teacher -> runCatching {
                                withTimeoutOrNull(8_000) {
                                    // Ссылке по id очный список нужен, ждём его; заочной (по хешу) хватит индекса.
                                    loadAllTeachers(AppDependencies.teacherRepository, AppDependencies.zaochRepository, forShareLink = true, fullTimeOptional = parsed.fullTimeId == null)
                                }
                            }.getOrNull()?.let(parsed::find)?.let {
                                TeacherScheduleRoute(
                                    displayName = it.displayName,
                                    fullTimeId = it.fullTimeId ?: -1,
                                    fullTimeName = it.fullTimeName ?: "",
                                    extramuralKey = it.extramuralKey ?: ""
                                )
                            } ?: TeacherSearchRoute()
                            else -> parsed
                        }
                        // runCatching глотает и отмену: поворот во время загрузки иначе обнулил бы
                        // ссылку ниже, и новая композиция её уже не получила бы.
                        currentCoroutineContext().ensureActive()
                        // Экран навигатора сам закрывается, пока проба не подтвердила бэкенд.
                        val ready = route !is NavigationRoute ||
                            withTimeoutOrNull(10_000) { AppDependencies.navAvailable.first { it } } != null
                        // Пока ждали, могла прийти новая ссылка – её не трогаем.
                        val consumed = PendingAppLink.url.compareAndSet(link, null)
                        val stayed = navController.currentBackStackEntry?.id == entryId
                        if (consumed && stayed && route != null && ready) openRoute(route)
                    }
                }

                AnimatedVisibility(
                    visible = barVisible,
                    modifier = Modifier.align(Alignment.BottomCenter),
                    enter = slideInVertically { it } + fadeIn(),
                    exit = slideOutVertically { it } + fadeOut(),
                ) {
                    AppBottomBar(
                        current = currentTab,
                        centerAction = settings.centerAction,
                        showNavigator = navAvailable,
                        onSelect = { openTab(it) },
                        onCenterLongPress = { showCenterSheet = true },
                        modifier = Modifier
                            .navigationBarsPadding()
                            .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                    )
                }
                }
                }

                if (showCenterSheet) {
                    CenterActionSheet(
                        current = settings.centerAction,
                        onPick = { action ->
                            showCenterSheet = false
                            appScope.launch { AppDependencies.settingsRepository.setCenterAction(action) }
                            if (currentTab == AppTab.CENTER && action != settings.centerAction) openTab(AppTab.CENTER, action)
                        },
                        onDismiss = { showCenterSheet = false },
                    )
                }
            }
        }
    }
}

@Composable
private fun SplashScreen() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Image(
                painter = painterResource(Res.drawable.ic_launcher_round),
                contentDescription = "MadiEasy",
                modifier = Modifier.size(96.dp)
            )
            Spacer(modifier = Modifier.height(24.dp))
            CircularProgressIndicator(
                modifier = Modifier.size(32.dp),
                color = MaterialTheme.colorScheme.primary,
                strokeWidth = 3.dp
            )
        }
    }
}

/**
 * Перед выгрузкой объясняет, что попадёт в календарь: без этого файл .ics
 * открывался молча, и было непонятно, на какой срок и с какими неделями.
 */
@Composable
private fun ExportDialog(
    strings: su.spyme.madieasy.ui.strings.Strings,
    scheduleViewModel: su.spyme.madieasy.ui.schedule.ScheduleViewModel,
    onDismiss: () -> Unit,
) {
    val today = su.spyme.madieasy.data.model.madiToday()
    val calendar = scheduleViewModel.academicCalendar.value
    val end = su.spyme.madieasy.data.export.IcsExporter.exportEnd(today, calendar)
    val endText = strings.dayMonth(end)
    val body = strings.text(if (calendar != null) "icsExportBody" else "icsExportNoCalendar")
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { androidx.compose.material3.Text(strings.exportSchedule) },
        text = { androidx.compose.material3.Text(body.replace("{date}", endText)) },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = {
                onDismiss()
                val sched = scheduleViewModel.schedule.value ?: return@TextButton
                val group = scheduleViewModel.selectedGroup.value ?: return@TextButton
                val ics = su.spyme.madieasy.data.export.IcsExporter.export(
                    schedule = sched,
                    groupName = group.name,
                    today = today,
                    currentWeekType = scheduleViewModel.weekType.value,
                    weekCalendar = scheduleViewModel.weekCalendar.value,
                    calendar = calendar,
                    stamp = Clock.System.now(),
                )
                // Имя группы — с сайта МАДИ: `/` и `..` в нём ломали бы путь во временной папке.
                shareText(ics, "${group.name.replace(Regex("""[\\/:*?"<>|]|\.\."""), "_")}.ics")
            }) { androidx.compose.material3.Text(strings.text("icsExportConfirm")) }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) {
                androidx.compose.material3.Text(strings.colorCancel)
            }
        },
    )
}
