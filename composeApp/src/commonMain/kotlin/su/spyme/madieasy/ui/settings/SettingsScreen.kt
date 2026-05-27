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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import su.spyme.madieasy.ui.icons.LocalIcons
import androidx.compose.runtime.Composable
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
import su.spyme.madieasy.analytics.extraOf
import su.spyme.madieasy.analytics.track
import su.spyme.madieasy.data.model.AppLanguage
import su.spyme.madieasy.data.model.ThemeMode
import su.spyme.madieasy.ui.strings.LocalStrings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit,
    onChangeGroup: () -> Unit,
    onOpenCalendar: () -> Unit,
    onOpenExamSchedule: () -> Unit,
    onOpenCurriculum: () -> Unit,
    onOpenTeacherSchedule: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenCompare: () -> Unit,
    onOpenRoomSearch: () -> Unit,
    onExportSchedule: () -> Unit,
    onOpenZaoch: () -> Unit,
    onOpenPrivacyPolicy: () -> Unit
) {
    val s = LocalStrings.current
    val settings by viewModel.settings.collectAsState()
    val selectedGroup by viewModel.selectedGroup.collectAsState()
    val cachedCalendar by viewModel.cachedCalendar.collectAsState()
    val cachedCurriculum by viewModel.cachedCurriculum.collectAsState()
    val examState by viewModel.examState.collectAsState()
    val notifSettings by viewModel.notificationSettings.collectAsState()
    TrackScreenView("Settings")

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(s.settingsTitle) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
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
            // Appearance (theme + language moved to sub-screen)
            ExtraEntry(
                icon = LocalIcons.Palette,
                title = s.appearanceMenu,
                subtitle = null,
                onClick = onOpenAppearance
            )

            // Уведомления
            SettingsSection(title = s.notificationsSection) {
                // First lesson of the day — max 4 hours (240 min)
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
                // Lesson after a gap — max 75% of typical gap (~90 min)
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
                                text = selectedGroup?.name ?: "—",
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
            val examSubtitle: String? = when (val st = examState) {
                is su.spyme.madieasy.data.model.ExamScheduleState.NotYet ->
                    s.examsAvailableFromShort.replace("{date}", formatShortDate(st.availableFrom))
                else -> null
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
                    icon = LocalIcons.Person,
                    title = s.teacherScheduleMenu,
                    subtitle = null,
                    onClick = onOpenTeacherSchedule
                )
                // 6 — Поиск аудитории
                ExtraEntry(
                    icon = LocalIcons.CalendarMonth,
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
                    icon = LocalIcons.SwapHoriz,
                    title = s.exportSchedule,
                    subtitle = null,
                    onClick = onExportSchedule
                )
                // 8 — Заочное отделение
                ExtraEntry(
                    icon = LocalIcons.EventNote,
                    title = s.zaochMenu,
                    subtitle = null,
                    onClick = onOpenZaoch
                )
                // 1 — График учебного процесса
                ExtraEntry(
                    icon = LocalIcons.CalendarMonth,
                    title = s.academicCalendarMenu,
                    subtitle = if (cachedCalendar != null) s.academicCalendarConfigured else s.academicCalendarNotConfigured,
                    onClick = onOpenCalendar
                )
                // 3 — Рабочий учебный план
                ExtraEntry(
                    icon = LocalIcons.MenuBook,
                    title = s.curriculumMenu,
                    subtitle = if (cachedCurriculum != null) s.academicCalendarConfigured else s.curriculumNotConfigured,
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
                                track(
                                    name = "share_analytics_changed",
                                    screen = "Settings",
                                    extra = extraOf("enabled" to enabled),
                                )
                                viewModel.setShareAnalytics(enabled)
                            }
                        )
                    }
                }
            }

            // О приложении
            SettingsSection(title = s.aboutSection) {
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
                    text = "${s.appVersion} ${su.spyme.madieasy.BuildInfo.VERSION_NAME} (${su.spyme.madieasy.BuildInfo.BUILD_NUMBER})",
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

private fun formatShortDate(date: kotlinx.datetime.LocalDate): String {
    val d = date.dayOfMonth.toString().padStart(2, '0')
    val m = date.monthNumber.toString().padStart(2, '0')
    return "$d.$m.${date.year}"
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

