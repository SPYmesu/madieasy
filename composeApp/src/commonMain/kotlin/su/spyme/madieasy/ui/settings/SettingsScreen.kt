package su.spyme.madieasy.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import su.spyme.madieasy.data.model.currentPeriod
import su.spyme.madieasy.ui.strings.periodText
import su.spyme.madieasy.ui.icons.LocalIcons
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.analytics.track
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.strings.Strings
import kotlinx.datetime.todayIn
import su.spyme.madieasy.ui.strings.dayMonth
import su.spyme.madieasy.ui.formatDate
import org.jetbrains.compose.resources.vectorResource
import su.spyme.madieasy.ui.navigation.centerInfo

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
    onOpenPrivacyPolicy: () -> Unit,
    onOpenCenterAction: () -> Unit
) {
    val s = LocalStrings.current
    val settings by viewModel.settings.collectAsState()
    val selectedSubject by viewModel.selectedSubject.collectAsState()
    val cachedCalendar by viewModel.cachedCalendar.collectAsState()
    val cachedCurriculum by viewModel.cachedCurriculum.collectAsState()
    val today = remember {
        kotlinx.datetime.Clock.System.todayIn(kotlinx.datetime.TimeZone.currentSystemDefault())
    }
    val examState by viewModel.examState.collectAsState()
    val notifSettings by viewModel.notificationSettings.collectAsState()
    TrackScreenView("Settings")

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(s.settingsTitle) },
                navigationIcon = {
                    if (onBack != null) IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = null
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            // Верхние пункты меню — одной группой, с тем же шагом, что внутри
            // разделов ниже, а не с шагом между разделами.
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Новости — перед кнопкой оформления.
                ExtraEntry(
                    icon = LocalIcons.Newspaper,
                    title = s.newsMenu,
                    subtitle = null,
                    onClick = onOpenNews
                )

                ExtraEntry(
                    icon = LocalIcons.Leaderboard,
                    title = s.text("ratingsMenu"),
                    subtitle = null,
                    onClick = onOpenRatings
                )

                // Внешний вид (тема и язык вынесены на отдельный экран).
                ExtraEntry(
                    icon = LocalIcons.Palette,
                    title = s.appearanceMenu,
                    subtitle = null,
                    onClick = onOpenAppearance
                )

                val center = centerInfo(settings.centerAction, s)
                ExtraEntry(
                    icon = vectorResource(center.icon),
                    title = s.text("centerActionTitle"),
                    subtitle = center.title,
                    onClick = onOpenCenterAction
                )
            }

            // Уведомления.
            SettingsSection(title = s.notificationsSection) {
                // Уведомление перед первой парой дня — лимит 4 часа (240 мин).
                NotifCard(
                    label = s.notifFirstLesson,
                    enabled = notifSettings.firstLessonEnabled,
                    minutes = notifSettings.firstLessonMinutes,
                    minutesLabel = s.notifMinutesBefore,
                    maxMinutes = 240,
                    onToggle = {
                        viewModel.setNotificationSettings(notifSettings.copy(firstLessonEnabled = it))
                    },
                    onMinutesChange = {
                        viewModel.setNotificationSettings(notifSettings.copy(firstLessonMinutes = it))
                    }
                )
                // Уведомление перед парой после «окна» — лимит ~75 %
                // от типичного окна (≈90 мин), иначе оно будет звенеть
                // раньше, чем пользователь успел уйти с прошлой пары.
                NotifCard(
                    label = s.notifAfterGap,
                    enabled = notifSettings.afterGapEnabled,
                    minutes = notifSettings.afterGapMinutes,
                    minutesLabel = s.notifMinutesBefore,
                    maxMinutes = 90,
                    onToggle = {
                        viewModel.setNotificationSettings(notifSettings.copy(afterGapEnabled = it))
                    },
                    onMinutesChange = {
                        viewModel.setNotificationSettings(notifSettings.copy(afterGapMinutes = it))
                    }
                )
            }

            // Группа
            SettingsSection(title = s.groupSection) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onChangeGroup),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = s.currentGroup,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = selectedSubject?.displayName ?: "—",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Icon(
                            LocalIcons.SwapHoriz,
                            contentDescription = s.changeGroup,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            // Дополнительно
            // Состояние сессии видно сразу под пунктом — без захода внутрь.
            val examSubtitle: String? = when (val st = examState) {
                is su.spyme.madieasy.data.model.ExamScheduleState.NotYet ->
                    s.examsAvailableFromShort.replace("{date}", formatDate(st.availableFrom))
                su.spyme.madieasy.data.model.ExamScheduleState.NoData -> s.text("examsNotPublishedShort")
                is su.spyme.madieasy.data.model.ExamScheduleState.Ready -> {
                    val today = kotlinx.datetime.Clock.System.todayIn(kotlinx.datetime.TimeZone.currentSystemDefault())
                    st.exams.firstOrNull { it.date >= today }?.let {
                        s.text("examsNextShort").replace("{date}", s.dayMonth(it.date))
                    }
                }
                null -> null
            }
            SettingsSection(title = s.extraSection) {
                // 2 — Расписание экзаменов
                ExtraEntry(
                    icon = LocalIcons.EventNote,
                    title = s.examScheduleMenu,
                    subtitle = examSubtitle,
                    onClick = onOpenExamSchedule
                )
                // 4 — Расписание преподавателей
                ExtraEntry(
                    icon = Icons.Default.Person,
                    title = s.teacherScheduleMenu,
                    subtitle = null,
                    onClick = onOpenTeacherSchedule
                )
                // 6 — Поиск аудитории
                ExtraEntry(
                    icon = Icons.Default.Place,
                    title = s.roomSearchMenu,
                    subtitle = null,
                    onClick = onOpenRoomSearch
                )
                // 5 — Сравнить расписания
                ExtraEntry(
                    icon = LocalIcons.SwapHoriz,
                    title = s.compareMenu,
                    subtitle = null,
                    onClick = onOpenCompare
                )
                // 7 — Экспорт расписания
                ExtraEntry(
                    icon = Icons.Default.DateRange,
                    title = s.exportSchedule,
                    subtitle = null,
                    onClick = onExportSchedule
                )
                // 1 — График учебного процесса
                ExtraEntry(
                    icon = LocalIcons.CalendarMonth,
                    title = s.academicCalendarMenu,
                    // Вместо «Настроен» — что идёт сейчас: студент ничего не настраивал,
                    // а «сейчас занятия, до 29 декабря» ему полезно.
                    subtitle = cachedCalendar?.let { cached ->
                        cached.calendar.currentPeriod(today)?.let { s.periodText(it) } ?: s.academicCalendarConfigured
                    } ?: s.academicCalendarNotConfigured,
                    onClick = onOpenCalendar
                )
                // 3 — Рабочий учебный план
                ExtraEntry(
                    icon = LocalIcons.MenuBook,
                    title = s.curriculumMenu,
                    subtitle = cachedCurriculum?.let { it.curriculum.meta.courseSemester.ifBlank { s.academicCalendarConfigured } }
                        ?: s.curriculumNotConfigured,
                    onClick = onOpenCurriculum
                )
            }

            // Конфиденциальность
            val shareAnalytics by viewModel.shareAnalytics.collectAsState()
            SettingsSection(title = s.privacySection) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.setShareAnalytics(!shareAnalytics) }
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = s.shareAnalyticsTitle,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = s.shareAnalyticsDescription,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(
                            checked = shareAnalytics,
                            onCheckedChange = { enabled ->
                                viewModel.setShareAnalytics(enabled)
                            }
                        )
                    }
                }
            }

            // О приложении
            SettingsSection(title = s.aboutSection) {
                // Сообщить об ошибке
                var bugReportOpen by remember { mutableStateOf(false) }
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { bugReportOpen = true },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        text = s.bugReportMenu,
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                if (bugReportOpen) {
                    BugReportDialog(
                        viewModel = viewModel,
                        strings = s,
                        onDismiss = { bugReportOpen = false }
                    )
                }
                // Политика конфиденциальности
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            track("privacy_policy_opened", screen = "Settings")
                            onOpenPrivacyPolicy()
                        },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        text = s.privacyPolicy,
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                // Поддержать автора
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            track("support_author_clicked", screen = "Settings")
                            su.spyme.madieasy.openUrl("https://boosty.to/spy_me/donate")
                        },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        text = s.supportAuthor,
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                // Версия
                Text(
                    // Номер сборки студенту ничего не говорит; он уходит в форму обращения.
                    text = "${s.appVersion} ${su.spyme.madieasy.BuildInfo.VERSION_NAME}",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            }
        }
    }
}

/**
 * Форма «Сообщить об ошибке»: текст обращения и тумблер, прикладывать
 * ли обезличенный снимок состояния приложения. Зеркалит диалог из
 * webapp (webapp/js/bug-report.js).
 */
@Composable
private fun BugReportDialog(
    viewModel: SettingsViewModel,
    strings: Strings,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    var attach by remember { mutableStateOf(true) }
    var contact by remember { mutableStateOf("") }
    val state by viewModel.bugReportState.collectAsState()

    fun close() {
        viewModel.resetBugReportState()
        onDismiss()
    }

    // Отправилось — даём увидеть подтверждение и закрываем сами.
    LaunchedEffect(state) {
        if (state == SettingsViewModel.BugReportState.SENT) {
            kotlinx.coroutines.delay(1500)
            close()
        }
    }

    AlertDialog(
        onDismissRequest = { close() },
        title = { Text(strings.bugReportMenu) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { if (it.length <= BUG_REPORT_MAX_TEXT) text = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(strings.bugReportHint) },
                    minLines = 3,
                    maxLines = 6,
                )
                Spacer(Modifier.height(8.dp))
                // Без контакта студент не знает, ответят ли ему.
                OutlinedTextField(
                    value = contact,
                    onValueChange = { if (it.length <= 100) contact = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(strings.text("bugReportContactHint")) },
                    singleLine = true,
                )
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = strings.bugReportAttachTitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = strings.bugReportAttachDescription,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = attach, onCheckedChange = { attach = it })
                }
                val status = when (state) {
                    SettingsViewModel.BugReportState.SENT -> strings.bugReportSent
                    SettingsViewModel.BugReportState.FAILED -> strings.bugReportFailed
                    else -> null
                }
                if (status != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = status,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state == SettingsViewModel.BugReportState.FAILED) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { viewModel.sendBugReport(text.trim(), attach, contact.trim()) },
                enabled = text.isNotBlank() && state != SettingsViewModel.BugReportState.SENDING,
            ) { Text(strings.bugReportSend) }
        },
        dismissButton = {
            TextButton(onClick = { close() }) { Text(strings.colorCancel) }
        },
    )
}

private const val BUG_REPORT_MAX_TEXT = 1000

@Composable
private fun NotifCard(
    label: String,
    enabled: Boolean,
    minutes: Int,
    minutesLabel: String,
    maxMinutes: Int,
    onToggle: (Boolean) -> Unit,
    onMinutesChange: (Int) -> Unit
) {
    var textValue by remember(minutes) { mutableStateOf(minutes.toString()) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = enabled,
                    onCheckedChange = { on ->
                        if (on) su.spyme.madieasy.requestNotificationPermission()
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

@Composable
private fun ExtraEntry(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String?,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SettingsSection(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        content()
    }
}

