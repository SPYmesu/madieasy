package su.spyme.madieasy.ui.settings

import su.spyme.madieasy.ui.components.pressClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlinx.datetime.todayIn
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.analytics.track
import su.spyme.madieasy.data.model.ExamScheduleState
import su.spyme.madieasy.data.model.ThemeMode
import su.spyme.madieasy.data.model.currentPeriod
import su.spyme.madieasy.resources.*
import su.spyme.madieasy.ui.formatDate
import su.spyme.madieasy.ui.navigation.centerInfo
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.strings.Strings
import su.spyme.madieasy.ui.strings.dayMonth
import su.spyme.madieasy.ui.strings.periodText
import su.spyme.madieasy.ui.theme.ThemePresets

private const val DONATE_URL = "https://boosty.to/spy_me/donate"

/**
 * «Меню»: карточка группы и пункты группами — «Учёба», «Приложение»,
 * «Уведомления», «О приложении». Зеркало webapp/js/screens/settings.js.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: (() -> Unit)?,
    onChangeGroup: () -> Unit,
    onOpenCalendar: () -> Unit,
    onOpenExamSchedule: () -> Unit,
    onOpenCurriculum: () -> Unit,
    onOpenTeacherSchedule: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenCompare: () -> Unit,
    onOpenRoomSearch: () -> Unit,
    onExportSchedule: () -> Unit,
    onOpenNews: () -> Unit,
    onOpenRatings: () -> Unit,
    onOpenMaterials: () -> Unit,
    onOpenKnowledge: () -> Unit,
    onOpenPrivacyPolicy: () -> Unit,
    onOpenCenterAction: () -> Unit
) {
    val s = LocalStrings.current
    val settings by viewModel.settings.collectAsState()
    val customColors by viewModel.customColors.collectAsState()
    val selectedSubject by viewModel.selectedSubject.collectAsState()
    val cachedCalendar by viewModel.cachedCalendar.collectAsState()
    val cachedCurriculum by viewModel.cachedCurriculum.collectAsState()
    val examState by viewModel.examState.collectAsState()
    val notifSettings by viewModel.notificationSettings.collectAsState()
    val shareAnalytics by viewModel.shareAnalytics.collectAsState()
    val today = remember {
        su.spyme.madieasy.data.model.madiToday()
    }
    var bugReportOpen by remember { mutableStateOf(false) }
    TrackScreenView("Settings")

    // Состояние сессии, графика и плана видно сразу под пунктом — без захода внутрь.
    val examSubtitle: String? = when (val st = examState) {
        is ExamScheduleState.NotYet -> s.examsAvailableFromShort.replace("{date}", formatDate(st.availableFrom))
        ExamScheduleState.NoData -> s.text("examsNotPublishedShort")
        is ExamScheduleState.Ready -> st.exams.firstOrNull { it.date >= today }?.let {
            s.text("examsNextShort").replace("{date}", s.dayMonth(it.date))
        }
        null -> null
    }
    // Вместо «Настроен» — что идёт сейчас: студент ничего не настраивал,
    // а «сейчас занятия, до 29 декабря» ему полезно.
    val calendarSubtitle = cachedCalendar?.let { cached ->
        cached.calendar.currentPeriod(today)?.let { s.periodText(it) } ?: s.academicCalendarConfigured
    } ?: s.academicCalendarNotConfigured
    val curriculumSubtitle = cachedCurriculum?.let { it.curriculum.meta.courseSemester.ifBlank { s.academicCalendarConfigured } }
        ?: s.curriculumNotConfigured
    // Готовая тема хранится как «Своя» — называем её по имени.
    val themeLabel = when (settings.themeMode) {
        ThemeMode.SYSTEM -> s.themeSystem
        ThemeMode.LIGHT -> s.themeLight
        ThemeMode.DARK -> s.themeDark
        ThemeMode.CUSTOM -> ThemePresets.all.firstOrNull { it.colors == customColors }
            ?.let { s.themePresetNames[it.family] } ?: s.themeCustom
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(s.settingsTitle, fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    if (onBack != null) IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = s.text("navBack"))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp)
        ) {
            GroupCard(
                name = selectedSubject?.displayName ?: "—",
                caption = s.text("yourGroup"),
                action = s.text("changeShort"),
                onClick = onChangeGroup,
            )

            MenuSectionTitle(s.text("menuStudy"))
            MenuGroup(
                { MenuRow(Res.drawable.ms_person_search, s.teacherScheduleMenu, onClick = onOpenTeacherSchedule) },
                { MenuRow(Res.drawable.ms_meeting_room, s.roomSearchMenu, onClick = onOpenRoomSearch) },
                { MenuRow(Res.drawable.ms_event_note, s.examScheduleMenu, examSubtitle, onClick = onOpenExamSchedule) },
                { MenuRow(Res.drawable.ms_compare_arrows, s.compareMenu, onClick = onOpenCompare) },
                { MenuRow(Res.drawable.ms_calendar_add_on, s.exportSchedule, onClick = onExportSchedule) },
                { MenuRow(Res.drawable.ms_date_range, s.academicCalendarMenu, calendarSubtitle, onClick = onOpenCalendar) },
                { MenuRow(Res.drawable.ms_menu_book, s.curriculumMenu, curriculumSubtitle, onClick = onOpenCurriculum) },
                { MenuRow(Res.drawable.ms_description, s.text("materialsMenu"), onClick = onOpenMaterials) },
                { MenuRow(Res.drawable.ms_quiz, s.text("kbMenu"), onClick = onOpenKnowledge) },
            )

            val center = centerInfo(settings.centerAction, s)
            MenuSectionTitle(s.text("menuApp"))
            MenuGroup(
                { MenuRow(center.icon, s.text("centerActionTitle"), center.title, tint = false, onClick = onOpenCenterAction) },
                { MenuRow(Res.drawable.ms_palette, s.appearanceMenu, themeLabel, tint = false, onClick = onOpenAppearance) },
                { MenuRow(Res.drawable.ms_newspaper, s.newsMenu, tint = false, onClick = onOpenNews) },
                { MenuRow(Res.drawable.ms_leaderboard, s.text("ratingsMenu"), tint = false, onClick = onOpenRatings) },
            )

            MenuSectionTitle(s.notificationsSection)
            // Включённое напоминание без системного разрешения не придёт: предупреждаем. Перепроверяем
            // при каждом возврате на экран: пользователь мог выдать его в настройках телефона.
            var notifAllowed by remember { mutableStateOf(true) }
            val notifScope = rememberCoroutineScope()
            androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
                val job = notifScope.launch { notifAllowed = su.spyme.madieasy.notificationsAllowed() }
                onPauseOrDispose { job.cancel() }
            }
            if (!notifAllowed && (notifSettings.firstLessonEnabled || notifSettings.afterGapEnabled)) {
                Text(
                    text = s.text("notifPermissionDenied"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                TextButton(onClick = { su.spyme.madieasy.openNotificationSettings() }) {
                    Text(s.text("notifOpenSettings"))
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Уведомление перед первой парой дня — лимит 4 часа (240 мин).
                NotifCard(
                    label = s.notifFirstLesson,
                    enabled = notifSettings.firstLessonEnabled,
                    allowed = notifAllowed,
                    minutes = notifSettings.firstLessonMinutes,
                    minutesLabel = s.notifMinutesBefore,
                    maxMinutes = 240,
                    onToggle = { viewModel.setNotificationSettings(notifSettings.copy(firstLessonEnabled = it)) },
                    onMinutesChange = { viewModel.setNotificationSettings(notifSettings.copy(firstLessonMinutes = it)) }
                )
                // Уведомление перед парой после «окна» — лимит ~75 % от типичного
                // окна (≈90 мин), иначе оно звенит раньше, чем студент ушёл с прошлой пары.
                NotifCard(
                    label = s.notifAfterGap,
                    enabled = notifSettings.afterGapEnabled,
                    allowed = notifAllowed,
                    minutes = notifSettings.afterGapMinutes,
                    minutesLabel = s.notifMinutesBefore,
                    maxMinutes = 90,
                    onToggle = { viewModel.setNotificationSettings(notifSettings.copy(afterGapEnabled = it)) },
                    onMinutesChange = { viewModel.setNotificationSettings(notifSettings.copy(afterGapMinutes = it)) }
                )
            }

            MenuSectionTitle(s.aboutSection)
            MenuGroup(
                { MenuRow(Res.drawable.ms_bug_report, s.bugReportMenu, tint = false, chevron = false, onClick = { bugReportOpen = true }) },
                {
                    MenuRow(Res.drawable.ms_shield, s.privacyPolicy, tint = false, chevron = false, onClick = {
                        track("privacy_policy_opened", screen = "Settings")
                        onOpenPrivacyPolicy()
                    })
                },
                {
                    MenuSwitchRow(
                        title = s.shareAnalyticsTitle,
                        subtitle = s.shareAnalyticsDescription,
                        checked = shareAnalytics,
                        onCheckedChange = { viewModel.setShareAnalytics(it) },
                    )
                },
                {
                    MenuRow(
                        Res.drawable.ms_favorite, s.supportAuthor, tint = false, chevron = false,
                        titleColor = MaterialTheme.colorScheme.primary,
                        onClick = {
                            track("support_author_clicked", screen = "Settings")
                            su.spyme.madieasy.openUrl(DONATE_URL)
                        },
                    )
                },
            )
            Text(
                // Номер сборки студенту ничего не говорит; он уходит в форму обращения.
                text = "MadiEasy ${su.spyme.madieasy.BuildInfo.VERSION_NAME}",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 18.dp, bottom = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }

    if (bugReportOpen) {
        BugReportSheet(viewModel = viewModel, strings = s, onDismiss = { bugReportOpen = false })
    }
}

/** Карточка группы наверху «Меню»: имя крупно, «Сменить» справа. */
@Composable
private fun GroupCard(name: String, caption: String, action: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressClickable(RoundedCornerShape(20.dp), onClick)
            .clip(RoundedCornerShape(20.dp))
            .background(colors.primaryContainer)
            .padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = colors.onPrimaryContainer)
            Text(caption, style = MaterialTheme.typography.bodySmall, color = colors.onPrimaryContainer, modifier = Modifier.alpha(0.85f))
        }
        Text(action, style = MaterialTheme.typography.labelLarge, color = colors.onPrimaryContainer)
        Icon(painterResource(Res.drawable.ms_chevron_right), contentDescription = null, tint = colors.onPrimaryContainer, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun MenuSectionTitle(text: String) {
    Text(
        text = text,
        modifier = Modifier.padding(start = 4.dp, top = 20.dp, bottom = 8.dp),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Пункты одной группы на общей подложке, между ними — тонкие линии. */
@Composable
private fun MenuGroup(vararg rows: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surface)
    ) {
        rows.forEachIndexed { i, row ->
            if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            row()
        }
    }
}

/**
 * Пункт меню: значок в плашке, название, подпись. `tint` — плашка цвета
 * акцента (пункты «Учёба»), иначе нейтральная.
 */
@Composable
private fun MenuRow(
    icon: DrawableResource,
    title: String,
    subtitle: String? = null,
    tint: Boolean = true,
    chevron: Boolean = true,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (tint) colors.primary.copy(alpha = 0.14f) else colors.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(icon), contentDescription = null, tint = if (tint) colors.primary else colors.onSurfaceVariant, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = titleColor)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
        if (chevron) {
            Icon(
                painterResource(Res.drawable.ms_chevron_right),
                contentDescription = null,
                tint = colors.onSurfaceVariant,
                modifier = Modifier.size(20.dp).alpha(0.7f),
            )
        }
    }
}

@Composable
internal fun MenuSwitchRow(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(2.dp))
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/**
 * Шторка «Сообщить об ошибке»: что пошло не так, контакт и тумблер,
 * прикладывать ли обезличенный снимок состояния приложения. После
 * отправки — благодарность. Зеркало webapp/js/bug-report.js.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BugReportSheet(
    viewModel: SettingsViewModel,
    strings: Strings,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    var attach by remember { mutableStateOf(true) }
    var contact by remember { mutableStateOf("") }
    val state by viewModel.bugReportState.collectAsState()
    val colors = MaterialTheme.colorScheme

    fun close() {
        viewModel.resetBugReportState()
        onDismiss()
    }

    // Отправилось — даём прочитать благодарность и закрываем сами.
    LaunchedEffect(state) {
        if (state == SettingsViewModel.BugReportState.SENT) {
            kotlinx.coroutines.delay(2500)
            close()
        }
    }

    ModalBottomSheet(
        onDismissRequest = { close() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface,
    ) {
        if (state == SettingsViewModel.BugReportState.SENT) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 40.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.size(64.dp).clip(CircleShape).background(colors.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(painterResource(Res.drawable.ms_check), contentDescription = null, tint = colors.onPrimaryContainer, modifier = Modifier.size(32.dp))
                }
                Spacer(Modifier.height(16.dp))
                Text(strings.bugReportSent, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Text(
                    strings.text(if (contact.isNotBlank()) "bugReportThanksContact" else "bugReportThanksNoContact"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            return@ModalBottomSheet
        }
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
        ) {
            Text(strings.bugReportMenu, style = MaterialTheme.typography.headlineSmall, fontSize = 22.sp)
            Spacer(Modifier.height(6.dp))
            Text(strings.text("bugReportIntro"), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)

            Spacer(Modifier.height(16.dp))
            Text(strings.text("bugReportWhat"), style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = text,
                onValueChange = { if (it.length <= BUG_REPORT_MAX_TEXT) text = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(strings.text("bugReportWhatHint")) },
                shape = RoundedCornerShape(16.dp),
                minLines = 4,
                maxLines = 8,
            )
            Text(
                "${text.length} / $BUG_REPORT_MAX_TEXT",
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.End,
            )

            Spacer(Modifier.height(8.dp))
            // Без контакта студент не знает, ответят ли ему.
            Text(strings.text("bugReportContactLabel"), style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = contact,
                onValueChange = { if (it.length <= 100) contact = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(strings.text("bugReportContactPlaceholder")) },
                shape = RoundedCornerShape(16.dp),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            )

            Spacer(Modifier.height(12.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { attach = !attach }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(strings.bugReportAttachTitle, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(2.dp))
                    Text(strings.bugReportAttachDescription, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                Spacer(Modifier.width(12.dp))
                Switch(checked = attach, onCheckedChange = { attach = it })
            }

            if (state == SettingsViewModel.BugReportState.FAILED) {
                Spacer(Modifier.height(8.dp))
                Text(strings.bugReportFailed, style = MaterialTheme.typography.bodySmall, color = colors.error)
            }

            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(onClick = { close() }) { Text(strings.colorCancel) }
                Button(
                    onClick = { viewModel.sendBugReport(text.trim(), attach, contact.trim()) },
                    enabled = text.isNotBlank() && state != SettingsViewModel.BugReportState.SENDING,
                ) {
                    Icon(painterResource(Res.drawable.ms_send), contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(strings.bugReportSend)
                }
            }
        }
    }
}

private const val BUG_REPORT_MAX_TEXT = 1000

@Composable
private fun NotifCard(
    label: String,
    enabled: Boolean,
    allowed: Boolean,
    minutes: Int,
    minutesLabel: String,
    maxMinutes: Int,
    onToggle: (Boolean) -> Unit,
    onMinutesChange: (Int) -> Unit
) {
    var textValue by remember(minutes) { mutableStateOf(minutes.toString()) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(modifier = Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = enabled,
                    onCheckedChange = { on ->
                        if (on && !allowed) su.spyme.madieasy.requestNotificationPermission()
                        onToggle(on)
                    }
                )
            }
            if (enabled) {
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = minutesLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = textValue,
                        onValueChange = { input ->
                            val clean = input.filter { c -> c.isDigit() }.take(3)
                            textValue = clean
                            val parsed = clean.toIntOrNull()
                            if (parsed != null && parsed in 1..maxMinutes) {
                                onMinutesChange(parsed)
                            }
                        },
                        modifier = Modifier.width(80.dp),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        textStyle = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "(1–$maxMinutes)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
