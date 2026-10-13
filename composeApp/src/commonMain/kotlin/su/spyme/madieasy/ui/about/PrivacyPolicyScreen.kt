package su.spyme.madieasy.ui.about

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import su.spyme.madieasy.data.model.AppLanguage
import su.spyme.madieasy.openUrl
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.ui.strings.LocalStrings

private const val PRIVACY_POLICY_URL = "https://spyme.su/jobs/madieasy/privacy.html"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivacyPolicyScreen(
    language: AppLanguage,
    onBack: () -> Unit
) {
    val s = LocalStrings.current
    TrackScreenView("PrivacyPolicy")
    val text = if (language == AppLanguage.EN || language == AppLanguage.FR || language == AppLanguage.PT) PRIVACY_POLICY_EN
    else PRIVACY_POLICY_RU
    val openOnlineLabel = when (language) {
        AppLanguage.EN -> "Open online version"
        AppLanguage.FR -> "Ouvrir la version en ligne"
        AppLanguage.PT -> "Abrir a versão online"
        AppLanguage.AR -> "فتح النسخة عبر الإنترنت"
        AppLanguage.RU -> "Открыть онлайн-версию"
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(s.privacyPolicy) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { openUrl(PRIVACY_POLICY_URL) },
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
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
                            text = openOnlineLabel,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = PRIVACY_POLICY_URL,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
