package su.spyme.madieasy.ui.zaoch

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import su.spyme.madieasy.openUrl
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.strings.resolveErrorText

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ZaochScreen(
    viewModel: ZaochViewModel,
    onBack: () -> Unit
) {
    val s = LocalStrings.current
    TrackScreenView("Zaoch")
    val isLoading by viewModel.isLoading.collectAsState()
    val error by viewModel.error.collectAsState()
    val urls by viewModel.urls.collectAsState()
    val selectedTab by viewModel.selectedTab.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(s.zaochTitle) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            ScrollableTabRow(
                selectedTabIndex = ZaochTab.entries.indexOf(selectedTab),
                edgePadding = 16.dp
            ) {
                ZaochTab.entries.forEach { tab ->
                    Tab(
                        selected = tab == selectedTab,
                        onClick = { viewModel.selectTab(tab) },
                        text = {
                            Text(
                                when (tab) {
                                    ZaochTab.SCHEDULE -> s.zaochSchedule
                                    ZaochTab.EXAMS -> s.zaochExams
                                    ZaochTab.TEACHERS_SCHEDULE -> s.zaochTeachersSchedule
                                    ZaochTab.TEACHERS_EXAMS -> s.zaochTeachersExams
                                }
                            )
                        }
                    )
                }
            }

            if (isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            val currentUrl = urls[selectedTab]

            when {
                error != null -> {
                    Box(
                        Modifier.fillMaxSize().padding(horizontal = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = s.resolveErrorText(error),
                                color = MaterialTheme.colorScheme.error,
                                textAlign = TextAlign.Center
                            )
                            Spacer(Modifier.height(16.dp))
                            Button(onClick = viewModel::load) { Text(s.retry) }
                        }
                    }
                }
                currentUrl != null -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(32.dp)
                        ) {
                            Text(
                                text = s.zaochGoogleSheets,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(16.dp))
                            Button(onClick = { openUrl(currentUrl) }) {
                                Text(s.zaochOpenButton)
                            }
                        }
                    }
                }
                !isLoading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            s.zaochNoData,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
