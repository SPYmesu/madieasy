package su.spyme.madieasy.ui.navigation

import su.spyme.madieasy.resources.ms_newspaper
import su.spyme.madieasy.resources.ms_palette_fill
import su.spyme.madieasy.resources.ms_palette
import su.spyme.madieasy.resources.ms_compare_arrows
import su.spyme.madieasy.resources.ms_event_note_fill
import su.spyme.madieasy.resources.ms_event_note
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import su.spyme.madieasy.data.model.CenterAction
import su.spyme.madieasy.resources.Res
import su.spyme.madieasy.resources.ms_calendar_month
import su.spyme.madieasy.resources.ms_calendar_month_fill
import su.spyme.madieasy.resources.ms_map
import su.spyme.madieasy.resources.ms_map_fill
import su.spyme.madieasy.resources.ms_meeting_room
import su.spyme.madieasy.resources.ms_meeting_room_fill
import su.spyme.madieasy.resources.ms_menu
import su.spyme.madieasy.resources.ms_menu_book
import su.spyme.madieasy.resources.ms_menu_book_fill
import su.spyme.madieasy.resources.ms_person_search
import su.spyme.madieasy.resources.ms_person_search_fill
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.strings.Strings
import su.spyme.madieasy.ui.winter.SnowKind
import su.spyme.madieasy.ui.winter.snowSurface

enum class AppTab { SCHEDULE, NAVIGATOR, CENTER, MENU }

/** Высота панели вместе с отступом снизу — столько места оставляем экранам. */
val BottomBarSpace = 78.dp

internal class CenterInfo(val icon: DrawableResource, val iconSelected: DrawableResource, val label: String, val title: String, val desc: String)

internal fun centerInfo(action: CenterAction, s: Strings) = when (action) {
    CenterAction.TEACHER -> CenterInfo(Res.drawable.ms_person_search, Res.drawable.ms_person_search_fill, s.text("centerTeacher"), s.teacherSearchTitle, s.text("centerTeacherDesc"))
    CenterAction.ROOM -> CenterInfo(Res.drawable.ms_meeting_room, Res.drawable.ms_meeting_room_fill, s.text("centerRoom"), s.roomSearchTitle, s.text("centerRoomDesc"))
    CenterAction.CURRICULUM -> CenterInfo(Res.drawable.ms_menu_book, Res.drawable.ms_menu_book_fill, s.text("centerCurriculum"), s.curriculumTitle, s.text("centerCurriculumDesc"))
    CenterAction.EXAMS -> CenterInfo(Res.drawable.ms_event_note, Res.drawable.ms_event_note_fill, s.text("centerExams"), s.examScheduleTitle, s.text("centerExamsDesc"))
    CenterAction.COMPARE -> CenterInfo(Res.drawable.ms_compare_arrows, Res.drawable.ms_compare_arrows, s.text("centerCompare"), s.compareTitle, s.text("centerCompareDesc"))
    CenterAction.APPEARANCE -> CenterInfo(Res.drawable.ms_palette, Res.drawable.ms_palette_fill, s.text("centerAppearance"), s.appearanceMenu, s.text("centerAppearanceDesc"))
    CenterAction.NEWS -> CenterInfo(Res.drawable.ms_newspaper, Res.drawable.ms_newspaper, s.text("centerNews"), s.newsTitle, s.text("centerNewsDesc"))
}

/**
 * Нижняя панель-капсула: расписание, навигатор, кнопка в центре, меню.
 * Все четыре кнопки одинаковые; у выбранной — подложка и подпись.
 * Долгое нажатие на центральную открывает выбор её действия.
 */
@Composable
fun AppBottomBar(
    current: AppTab,
    centerAction: CenterAction,
    showNavigator: Boolean,
    onSelect: (AppTab) -> Unit,
    onCenterLongPress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = LocalStrings.current
    val center = centerInfo(centerAction, s)
    Surface(
        modifier = modifier.fillMaxWidth().height(64.dp).snowSurface(SnowKind.BAR, 32.dp),
        shape = RoundedCornerShape(32.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        shadowElevation = 8.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TabItem(Res.drawable.ms_calendar_month, Res.drawable.ms_calendar_month_fill, s.text("tabSchedule"), current == AppTab.SCHEDULE) { onSelect(AppTab.SCHEDULE) }
            if (showNavigator) {
                TabItem(Res.drawable.ms_map, Res.drawable.ms_map_fill, s.text("tabNavigator"), current == AppTab.NAVIGATOR) { onSelect(AppTab.NAVIGATOR) }
            }
            TabItem(center.icon, center.iconSelected, center.label, current == AppTab.CENTER, onLongClick = onCenterLongPress) { onSelect(AppTab.CENTER) }
            TabItem(Res.drawable.ms_menu, Res.drawable.ms_menu, s.settingsTitle, current == AppTab.MENU) { onSelect(AppTab.MENU) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TabItem(
    icon: DrawableResource,
    iconSelected: DrawableResource,
    label: String,
    selected: Boolean,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val background by animateColorAsState(if (selected) colors.secondaryContainer else Color.Transparent)
    val content by animateColorAsState(if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f)
    val haptic = LocalHapticFeedback.current
    Row(
        modifier = Modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .height(44.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(background)
            .semantics { contentDescription = label; this.selected = selected }
            .combinedClickable(
                interactionSource = interaction,
                indication = ripple(),
                role = Role.Tab,
                onLongClick = onLongClick?.let { { haptic.performHapticFeedback(HapticFeedbackType.LongPress); it() } },
                onClick = onClick,
            )
            .padding(horizontal = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Crossfade(targetState = if (selected) iconSelected else icon) { res ->
            Icon(painterResource(res), contentDescription = null, tint = content, modifier = Modifier.size(24.dp))
        }
        AnimatedVisibility(
            visible = selected,
            enter = expandHorizontally() + fadeIn(),
            exit = shrinkHorizontally() + fadeOut(),
        ) {
            Text(
                text = label,
                modifier = Modifier.padding(start = 6.dp),
                color = content,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

/** Шторка выбора, что открывает кнопка в центре. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CenterActionSheet(
    current: CenterAction,
    onPick: (CenterAction) -> Unit,
    onDismiss: () -> Unit,
) {
    val s = LocalStrings.current
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp).padding(bottom = 24.dp)) {
            Text(s.text("centerActionTitle"), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 12.dp))
            Text(
                s.text("centerActionHint"),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 10.dp),
            )
            Column(Modifier.selectableGroup()) {
                CenterAction.entries.forEach { action ->
                    val info = centerInfo(action, s)
                    val chosen = action == current
                    val colors = MaterialTheme.colorScheme
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(if (chosen) colors.primary.copy(alpha = 0.10f) else Color.Transparent)
                            .selectable(selected = chosen, role = Role.RadioButton, onClick = { onPick(action) })
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (chosen) colors.primary else colors.surfaceVariant),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painterResource(info.icon),
                                contentDescription = null,
                                tint = if (chosen) colors.onPrimary else colors.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(info.title, style = MaterialTheme.typography.titleSmall)
                            Text(info.desc, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                        RadioButton(selected = chosen, onClick = null)
                    }
                }
            }
        }
    }
}
