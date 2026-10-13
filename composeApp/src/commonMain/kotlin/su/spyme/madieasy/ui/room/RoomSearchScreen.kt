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
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.RoomSlot
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.strings.Strings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoomSearchScreen(
    viewModel: RoomSearchViewModel,
    schedule: WeekSchedule?,
    groupName: String,
    onBack: (() -> Unit)?,
    onOpenRoute: (String) -> Unit = {},
    navAvailable: Boolean = false,
) {
    val s = LocalStrings.current
    TrackScreenView("RoomSearch")
    val query by viewModel.query.collectAsState()
    val rooms by viewModel.rooms.collectAsState()
    val hasOwn by viewModel.hasOwn.collectAsState()

    LaunchedEffect(schedule, groupName) {
        viewModel.setSchedule(schedule, groupName)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(s.roomSearchTitle) },
                navigationIcon = {
                    if (onBack != null) IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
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

            // Без своей группы (преподаватель, заочка) до запроса показывать
            // нечего — подсказываем, что искать можно по всему МАДИ.
            if (!hasOwn && query.isBlank()) {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(s.roomSearchHint, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (rooms.isEmpty()) item {
                        su.spyme.madieasy.ui.groups.EmptyListHint(s.nothingFound)
                    }
                    rooms.forEach { occupancy ->
                        val room = occupancy.room
                        item(key = room) {
                            RoomCard(
                                room = room,
                                slots = occupancy.slots,
                                strings = s,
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
    strings: Strings,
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
                        // «ПН», а не обрезок «Пон» от названия дня.
                        text = strings.daysShort[slot.day],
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
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = slot.subject,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1
                        )
                        // В какие недели и чья пара (неделя первой — список групп
                        // длинный и обрезается): без этого две пары в одном слоте
                        // выглядели как накладка.
                        val meta = listOf(weekMark(slot.frequency, strings), slot.groups.joinToString(", "))
                            .filter { it.isNotEmpty() }.joinToString(" · ")
                        if (meta.isNotEmpty()) Text(
                            text = meta,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}

private fun weekMark(frequency: Frequency, s: Strings): String = when (frequency) {
    Frequency.NUMERATOR -> s.numerator
    Frequency.DENOMINATOR -> s.denominator
    Frequency.NUMERATOR_MONTHLY -> s.numeratorMonthly
    Frequency.DENOMINATOR_MONTHLY -> s.denominatorMonthly
    Frequency.WEEKLY, Frequency.OTHER -> ""
}
