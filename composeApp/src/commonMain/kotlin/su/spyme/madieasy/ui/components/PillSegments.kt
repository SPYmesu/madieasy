package su.spyme.madieasy.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.ui.strings.Strings

/** Пункт переключателя: подпись и, по желанию, строка мельче под ней. */
data class Segment(val label: String, val sub: String? = null)

/**
 * Переключатель-капсула: выбранный пункт стоит на подложке, она переезжает
 * к нажатому. Зеркало `pillSegments` в webapp/js/components.js.
 */
@Composable
fun PillSegments(
    items: List<Segment>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val tall = items.any { it.sub != null }
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(if (tall) 50.dp else 44.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(colors.surfaceVariant)
            .padding(3.dp)
    ) {
        val itemWidth = maxWidth / items.size
        val thumbX by animateDpAsState(itemWidth * selected.coerceAtLeast(0), tween(240), label = "thumb")
        if (selected >= 0) {
            Box(
                Modifier
                    .offset(x = thumbX)
                    .width(itemWidth)
                    .fillMaxHeight()
                    .shadow(1.dp, RoundedCornerShape(11.dp))
                    .background(colors.surface, RoundedCornerShape(11.dp))
            )
        }
        Row(Modifier.fillMaxWidth()) {
            items.forEachIndexed { i, item ->
                val color by animateColorAsState(
                    if (i == selected) colors.onSurface else colors.onSurfaceVariant, tween(150), label = "segment",
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .heightIn(min = 38.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .clickable(role = Role.Tab) { onSelect(i) }
                        .semantics { this.selected = i == selected },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(item.label, color = color, fontSize = 14.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center, maxLines = 1)
                    if (item.sub != null) {
                        Text(item.sub, color = color, fontSize = 11.sp, textAlign = TextAlign.Center, maxLines = 1)
                    }
                }
            }
        }
    }
}

/**
 * «Эта неделя / Следующая», под ними — числитель или знаменатель каждой.
 * [current] — тип текущей недели, известный (не UNKNOWN).
 */
fun weekSegments(current: WeekType, s: Strings): List<Segment> {
    val next = if (current == WeekType.NUMERATOR) WeekType.DENOMINATOR else WeekType.NUMERATOR
    fun name(type: WeekType) = (if (type == WeekType.NUMERATOR) s.numerator else s.denominator).lowercase()
    return listOf(Segment(s.text("thisWeek"), name(current)), Segment(s.text("nextWeek"), name(next)))
}
