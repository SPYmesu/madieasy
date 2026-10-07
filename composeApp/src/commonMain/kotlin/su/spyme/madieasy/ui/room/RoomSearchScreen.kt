package su.spyme.madieasy.ui.room

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.ui.strings.LocalStrings

data class RoomSlot(
    val dayOfWeek: String,
    val time: String,
    val subject: String,
    val teacher: String
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoomSearchScreen(
    viewModel: RoomSearchViewModel,
    schedule: WeekSchedule?,
    onBack: () -> Unit,
    onOpenRoute: (String) -> Unit = {},
    navAvailable: Boolean = false,
) {
    val s = LocalStrings.current
    TrackScreenView("RoomSearch")
    val query by viewModel.query.collectAsState()
    val allRooms by viewModel.allRooms.collectAsState()
    val filteredRooms by viewModel.filteredRoomKeys.collectAsState()

    LaunchedEffect(schedule) {
        viewModel.setSchedule(schedule)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(s.roomSearchTitle) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = viewModel::onQueryChanged,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                placeholder = { Text(s.roomSearchHint) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true
            )

            if (schedule == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(s.loadingError, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (filteredRooms.isEmpty()) item {
                        su.spyme.madieasy.ui.groups.EmptyListHint(s.nothingFound)
                    }
                    filteredRooms.forEach { room ->
                        item(key = room) {
                            RoomCard(
                                room = room,
                                slots = allRooms[room].orEmpty(),
                                // Кнопку маршрута показываем только при доступной навигации
                                // и если кабинет есть на схемах.
                                onRoute = if (navAvailable && su.spyme.madieasy.ui.navigation.routableRoom(room) != null) {
                                    { onOpenRoute(room) }
                                } else null,
                                routeLabel = s.navBuild,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RoomCard(
    room: String,
    slots: List<RoomSlot>,
    onRoute: (() -> Unit)? = null,
    routeLabel: String,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = room,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )
                if (onRoute != null) {
                    TextButton(onClick = onRoute) {
                        Text(routeLabel)
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            slots.forEach { slot ->
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = slot.dayOfWeek.take(3),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.width(35.dp)
                    )
                    Text(
                        text = slot.time,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.width(95.dp)
                    )
                    Text(
                        text = slot.subject,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                        maxLines = 1
                    )
                }
                Spacer(Modifier.height(2.dp))
            }
        }
    }
}
