package su.spyme.madieasy.ui.schedule

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import su.spyme.madieasy.data.model.Exam
import su.spyme.madieasy.ui.navigation.RoomBadge
import su.spyme.madieasy.ui.strings.Strings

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
