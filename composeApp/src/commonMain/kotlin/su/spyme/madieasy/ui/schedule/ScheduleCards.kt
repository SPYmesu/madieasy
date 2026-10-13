package su.spyme.madieasy.ui.schedule

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.clip
import kotlinx.datetime.daysUntil
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.todayIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import su.spyme.madieasy.data.model.Exam
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.ui.navigation.RoomBadge
import su.spyme.madieasy.ui.strings.Strings
import su.spyme.madieasy.ui.strings.dayMonth
import su.spyme.madieasy.ui.formatTime

/** Цветная плашка-метка: тип пары, форма контроля, «закреплено». [alpha] гасит её у прошедших пар. */
@Composable
internal fun Pill(label: String, color: Color, alpha: Float = 1f) {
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

@Composable
internal fun LessonTypeChip(type: LessonType, strings: Strings, alpha: Float = 1f) {
    val (label, color) = when (type) {
        LessonType.LECTURE -> strings.lecture to MaterialTheme.colorScheme.secondary
        LessonType.PRACTICE -> strings.practice to MaterialTheme.colorScheme.primary
        LessonType.LAB -> strings.lab to MaterialTheme.colorScheme.tertiary
        LessonType.OTHER -> strings.lesson to MaterialTheme.colorScheme.onSurfaceVariant
        LessonType.EXAM -> strings.examLabel to MaterialTheme.colorScheme.error
    }
    Pill(label, color, alpha)
}

internal fun frequencyLabel(frequency: Frequency, s: Strings): String = when (frequency) {
    Frequency.WEEKLY -> ""
    Frequency.NUMERATOR -> s.numerator
    Frequency.DENOMINATOR -> s.denominator
    Frequency.NUMERATOR_MONTHLY -> s.numeratorMonthly
    Frequency.DENOMINATOR_MONTHLY -> s.denominatorMonthly
    Frequency.OTHER -> ""
}

/**
 * Карточка экзамена. В списках сессии ([showDate]) дата — плиткой слева,
 * под предметом «через N дней»; на странице дня дата уже в заголовке —
 * наверху только время.
 */
@Composable
internal fun ExamCard(
    exam: Exam,
    strings: Strings,
    showDate: Boolean,
    showTeacher: Boolean,
    onRoute: ((to: String) -> Unit)?
) {
    val colors = MaterialTheme.colorScheme
    val time = formatTime(exam.dateTime.hour, exam.dateTime.minute)
    val today = remember { kotlinx.datetime.Clock.System.todayIn(kotlinx.datetime.TimeZone.currentSystemDefault()) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(colors.surface)
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (showDate) {
            Column(
                modifier = Modifier
                    .width(54.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.primaryContainer)
                    .padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(exam.date.dayOfMonth.toString(), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = colors.onPrimaryContainer)
                Text(strings.monthsShort[exam.date.monthNumber - 1], style = MaterialTheme.typography.labelMedium, color = colors.onPrimaryContainer)
                Text(strings.daysShort[exam.date.dayOfWeek.isoDayNumber - 1].lowercase(), style = MaterialTheme.typography.labelSmall, color = colors.onPrimaryContainer.copy(alpha = 0.8f))
            }
        }
        Column(Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 30.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(time, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = colors.primary)
                if (exam.room.isNotEmpty()) RoomBadge(exam.room, onRoute)
            }
            Spacer(Modifier.height(2.dp))
            Text(exam.subject, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            val days = today.daysUntil(exam.date)
            val soon = if (!showDate || days < 0) null else when (days) {
                0 -> strings.text("today")
                1 -> strings.text("tomorrow")
                else -> strings.text("inDays").replace("{n}", days.toString())
            }
            val teacher = exam.teacher.takeIf { showTeacher && it.isNotEmpty() }
            if (teacher != null || soon != null) {
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (teacher != null) Text(teacher, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    if (soon != null) Text(soon, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, color = colors.primary)
                }
            }
        }
    }
}
