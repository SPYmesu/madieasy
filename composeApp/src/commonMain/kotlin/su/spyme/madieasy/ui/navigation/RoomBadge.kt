package su.spyme.madieasy.ui.navigation

import su.spyme.madieasy.ui.components.pressClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.painterResource
import su.spyme.madieasy.resources.Res
import su.spyme.madieasy.resources.ic_footprints
import su.spyme.madieasy.ui.strings.LocalStrings

/**
 * Плашка кабинета. С [onRoute] — кнопка с шагами «как пройти»: тап ведёт
 * маршрут до первого кабинета из строки («403л, 405л» → «403л»).
 * Вызывающий передаёт [onRoute] только при доступной навигации.
 */
@Composable
fun RoomBadge(room: String, onRoute: ((to: String) -> Unit)? = null) {
    val target = if (onRoute != null) routableRoom(room) else null
    RoomChip(room, if (target != null && onRoute != null) { { onRoute(target) } } else null)
}

/** Пилюля кабинета; с [onOpen] — кнопка с шагами, ведёт в маршрут. */
@Composable
fun RoomChip(room: String, onOpen: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val howToGet = LocalStrings.current.navHowToGet
    val content = if (onOpen != null) colors.onSecondaryContainer else colors.onSurfaceVariant
    Row(
        modifier = Modifier
            .height(30.dp)
            .then(
                if (onOpen != null) Modifier
                    .pressClickable(RoundedCornerShape(15.dp), onOpen)
                    .semantics { contentDescription = "$howToGet: $room" }
                else Modifier
            )
            .clip(RoundedCornerShape(15.dp))
            .background(if (onOpen != null) colors.secondaryContainer else colors.surfaceVariant)
            .padding(start = if (onOpen != null) 8.dp else 10.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onOpen != null) {
            Icon(painterResource(Res.drawable.ic_footprints), contentDescription = null, tint = content, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(room, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = content, maxLines = 1)
    }
}
