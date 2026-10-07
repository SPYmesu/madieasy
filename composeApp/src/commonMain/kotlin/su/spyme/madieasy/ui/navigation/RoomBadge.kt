package su.spyme.madieasy.ui.navigation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Плашка кабинета. С [onRoute] — со стрелкой «как пройти»: тап ведёт
 * маршрут до первого кабинета из строки («403л, 405л» → «403л»).
 * Вызывающий передаёт [onRoute] только при доступной навигации.
 */
@Composable
fun RoomBadge(room: String, onRoute: ((to: String) -> Unit)? = null) {
    val target = if (onRoute != null) routableRoom(room) else null
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = if (target != null && onRoute != null) Modifier.clickable { onRoute(target) } else Modifier,
    ) {
        Text(
            text = room + if (target != null) "  →" else "",
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}
