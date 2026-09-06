package su.spyme.madieasy.ui.compare

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.strings.resolveErrorText

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompareScreen(
    viewModel: CompareViewModel,
    onBack: () -> Unit
) {
    val s = LocalStrings.current
    TrackScreenView("Compare")
    val leftGroup by viewModel.leftGroup.collectAsState()
    val rightGroup by viewModel.rightGroup.collectAsState()
    val pickingSide by viewModel.pickingSide.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val filteredGroups by viewModel.filteredGroups.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val error by viewModel.error.collectAsState()
    val leftSchedule by viewModel.leftSchedule.collectAsState()
    val rightSchedule by viewModel.rightSchedule.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(s.compareTitle) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                actions = {
                    if (rightGroup != null) {
                        IconButton(onClick = { viewModel.clearSide(1) }) {
                            Icon(Icons.Default.Close, contentDescription = null)
                        }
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
            if (error != null) {
                Text(
                    text = s.resolveErrorText(error),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (pickingSide >= 0) {
                // Выбор группы для той стороны, которая ещё пуста.
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = viewModel::onSearchQueryChanged,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    placeholder = { Text(s.compareSearchHint) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    singleLine = true
                )
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    items(filteredGroups, key = { it.id }) { group ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            onClick = { viewModel.selectGroup(pickingSide, group) },
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                text = group.name,
                                modifier = Modifier.padding(16.dp),
                                style = MaterialTheme.typography.bodyLarge
                            )
                        }
                    }
                }
            } else if (isLoading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
                // Шапка с именами групп: тап по имени меняет эту сторону.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Spacer(Modifier.width(90.dp))
                    listOf(0 to leftGroup, 1 to rightGroup).forEach { (side, group) ->
                        Text(
                            text = group?.name.orEmpty(),
                            modifier = Modifier
                                .weight(1f)
                                .clickable { viewModel.clearSide(side) },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                HorizontalDivider()

                // Ищем день в данных по русскому названию (так их отдаёт
                // парсер), а показываем — локализованное.
                val dayNames = listOf("понедельник", "вторник", "среда", "четверг", "пятница", "суббота")

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    dayNames.forEachIndexed { index, dayName ->
                        val leftDay = leftSchedule?.days?.find { it.dayOfWeek.lowercase().contains(dayName) }
                        val rightDay = rightSchedule?.days?.find { it.dayOfWeek.lowercase().contains(dayName) }

                        if (leftDay != null || rightDay != null) {
                            item(key = dayName) {
                                ComparisonDayCard(
                                    dayName = s.daysFull[index],
                                    leftLessons = leftDay?.lessons.orEmpty(),
                                    rightLessons = rightDay?.lessons.orEmpty()
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ComparisonDayCard(
    dayName: String,
    leftLessons: List<Lesson>,
    rightLessons: List<Lesson>
) {
    // Собираем все различные временные слоты с обеих сторон сравнения.
    val allTimes = (leftLessons.map { it.time } + rightLessons.map { it.time }).distinct().sorted()

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = dayName,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(8.dp))

            allTimes.forEach { time ->
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = time,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.width(78.dp)
                    )
                    listOf(leftLessons, rightLessons).forEach { lessons ->
                        val lesson = lessons.find { it.time == time }
                        Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
                            if (lesson != null) {
                                Text(
                                    text = lesson.subject,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                if (lesson.room.isNotEmpty()) {
                                    Text(
                                        text = lesson.room,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            } else {
                                Text(
                                    text = "—",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}
