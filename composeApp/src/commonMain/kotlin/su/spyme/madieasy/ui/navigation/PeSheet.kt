package su.spyme.madieasy.ui.navigation

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import su.spyme.madieasy.openUrl
import su.spyme.madieasy.ui.strings.LocalStrings

private val PE_SUBJECT = Regex("физ\\S*\\s*культ|физвоспит", RegexOption.IGNORE_CASE)

/** Физкультура: кабинета в расписании нет, место студент выбирает сам. Зеркало `isPeLesson` в nav-helpers.js. */
fun isPeLesson(subject: String): Boolean = PE_SUBJECT.containsMatchIn(subject)

private val PE_GYMS = listOf("peGymGlk" to "room-sports-hall-glk", "peGymLab" to "room-214-lab")
private val PE_STADIUMS = listOf(Triple("peStadiumOktyabr", 55.792375, 37.449682), Triple("peStadiumGeraklion", 55.838914, 37.459402))

internal fun mapLinks(lat: Double, lon: Double) = listOf(
    "mapYandex" to "https://yandex.ru/maps/?rtext=~$lat,$lon&rtt=mt",
    "map2gis" to "https://2gis.ru/geo/$lon,$lat",
    "mapGoogle" to "https://www.google.com/maps/dir/?api=1&destination=$lat,$lon",
)

/**
 * Плашка «Как пройти» у пары физкультуры. Открывает выбор места: спортзалы ведут
 * маршрутом через [onRouteTo] (есть только при доступной навигации), стадионы – в карты.
 */
@Composable
fun PeBadge(onRouteTo: ((to: String) -> Unit)?) {
    var open by remember { mutableStateOf(false) }
    RoomChip(LocalStrings.current.navHowToGet) { open = true }
    if (open) PeSheet(onRouteTo) { open = false }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun PeSheet(onRouteTo: ((to: String) -> Unit)?, onDismiss: () -> Unit) {
    val s = LocalStrings.current
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(s.text("peWhere"), style = MaterialTheme.typography.titleLarge)
            if (onRouteTo != null) PE_GYMS.forEach { (key, id) ->
                FilledTonalButton(onClick = { onDismiss(); onRouteTo(id) }, modifier = Modifier.fillMaxWidth()) { Text(s.text(key)) }
            }
            PE_STADIUMS.forEach { (key, lat, lon) ->
                Text(s.text(key), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    mapLinks(lat, lon).forEach { (label, url) -> OutlinedButton(onClick = { openUrl(url) }) { Text(s.text(label)) } }
                }
            }
        }
    }
}
