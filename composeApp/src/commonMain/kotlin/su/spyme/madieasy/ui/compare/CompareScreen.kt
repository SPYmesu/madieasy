package su.spyme.madieasy.ui.compare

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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompareScreen(
    viewModel: CompareViewModel,
    onBack: () -> Unit
) {
    val s = LocalStrings.current
    TrackScreenView("Compare")
    val myGroup by viewModel.myGroup.collectAsState()
    val selectedGroup by viewModel.selectedGroup.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val filteredGroups by viewModel.filteredGroups.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val mySchedule by viewModel.mySchedule.collectAsState()
    val otherSchedule by viewModel.otherSchedule.collectAsState()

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
                    if (selectedGroup != null) {
                        IconButton(onClick = viewModel::clearSelection) {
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
            if (selectedGroup == null) {
                // Поиск группы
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
                            onClick = { viewModel.selectGroup(group) },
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
            } else if (mySchedule != null && otherSchedule != null) {
                // Вид сравнения
                Text(
                    text = "${myGroup?.name ?: ""} ↔ ${selectedGroup?.name ?: ""}",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )

                // Ищем день в данных по русскому названию (так их отдаёт
                // парсер), а показываем — локализованное.
                val dayNames = listOf("понедельник", "вторник", "среда", "четверг", "пятница", "суббота")

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    dayNames.forEachIndexed { index, dayName ->
                        val myDay = mySchedule!!.days.find { it.dayOfWeek.lowercase().contains(dayName) }
                        val otherDay = otherSchedule!!.days.find { it.dayOfWeek.lowercase().contains(dayName) }

                        if (myDay != null || otherDay != null) {
                            item(key = dayName) {
                                ComparisonDayCard(
                                    dayName = s.daysFull[index],
                                    myLessons = myDay?.lessons.orEmpty(),
                                    otherLessons = otherDay?.lessons.orEmpty(),
                                    myGroupName = myGroup?.name ?: "",
                                    otherGroupName = selectedGroup?.name ?: ""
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
    myLessons: List<Lesson>,
    otherLessons: List<Lesson>,
    myGroupName: String,
    otherGroupName: String
) {
    // Собираем все различные временные слоты с обеих сторон сравнения.
    val allTimes = (myLessons.map { it.time } + otherLessons.map { it.time }).distinct().sorted()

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
                val myLesson = myLessons.find { it.time == time }
                val otherLesson = otherLessons.find { it.time == time }
                val bothFree = myLesson == null && otherLesson == null

                if (!bothFree) {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = time,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.width(90.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            if (myLesson != null) {
                                Text(
                                    text = "${myLesson.subject} ($myGroupName)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            if (otherLesson != null) {
                                Text(
                                    text = "${otherLesson.subject} ($otherGroupName)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                            if (myLesson == null || otherLesson == null) {
                                val freeGroup = if (myLesson == null) myGroupName else otherGroupName
                                Text(
                                    text = LocalStrings.current.compareGroupFree.replace("{group}", freeGroup),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }
            }
        }
    }
}
