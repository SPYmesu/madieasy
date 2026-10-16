package su.spyme.madieasy.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import su.spyme.madieasy.di.AppDependencies
import su.spyme.madieasy.ui.strings.LocalStrings

/**
 * Спиннер загрузки на весь экран. Пока сайт МАДИ не отвечает и данные идут
 * с нашего сервера, под ним объяснение — иначе ожидание выглядит зависанием.
 */
@Composable
fun LoadingIndicator() {
    val madiDown by AppDependencies.reserveApi.madiDown.collectAsState()
    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        if (madiDown) {
            Spacer(Modifier.height(16.dp))
            Text(
                LocalStrings.current.text("madiDownLoadingReserve"),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}
