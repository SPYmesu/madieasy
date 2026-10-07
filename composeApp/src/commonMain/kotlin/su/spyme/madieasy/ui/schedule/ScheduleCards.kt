package su.spyme.madieasy.ui.schedule

import androidx.compose.foundation.layout.*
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
 * Карточка экзамена. На странице дня дата уже в заголовке, поэтому без
 * [showDate] наверху только время; в списках сессии — дата, под ней время.
 */
@Composable
internal fun ExamCard(
    exam: Exam,
    strings: Strings,
    showDate: Boolean,
    showTeacher: Boolean,
    onRoute: ((to: String) -> Unit)?
) {
    val time = "${exam.dateTime.hour.toString().padStart(2, '0')}:${exam.dateTime.minute.toString().padStart(2, '0')}"
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(if (showDate) 14.dp else 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (showDate) {
                        "${exam.date.dayOfMonth} ${strings.monthsGenitive[exam.date.monthNumber - 1]} ${exam.date.year}"
                    } else time,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error
                )
                if (exam.room.isNotEmpty()) RoomBadge(exam.room, onRoute)
            }
            if (showDate) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = time,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = exam.subject,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (showTeacher && exam.teacher.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = exam.teacher,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
