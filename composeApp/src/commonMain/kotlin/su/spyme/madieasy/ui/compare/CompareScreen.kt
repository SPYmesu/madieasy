package su.spyme.madieasy.ui.compare

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import su.spyme.madieasy.ui.components.LoadingIndicator
import su.spyme.madieasy.ui.components.PillSegments
import su.spyme.madieasy.ui.components.Segment
import su.spyme.madieasy.ui.components.weekSegments
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.datetime.isoDayNumber
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.data.model.WEEKDAY_NAMES
import su.spyme.madieasy.data.model.WeekType
import su.spyme.madieasy.data.model.madiToday
import su.spyme.madieasy.data.model.occursIn
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.ui.groups.GroupList
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.strings.resolveErrorText

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompareScreen(
    viewModel: CompareViewModel,
    onOpenGroup: (Group) -> Unit,
    onBack: (() -> Unit)?
) {
    val s = LocalStrings.current
    TrackScreenView("Compare")
    val leftGroup by viewModel.leftGroup.collectAsState()
    val rightGroup by viewModel.rightGroup.collectAsState()
    val pickingSide by viewModel.pickingSide.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val filteredGroups by viewModel.filteredGroups.collectAsState()
    val favorites by viewModel.favorites.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val error by viewModel.error.collectAsState()
    val leftSchedule by viewModel.leftSchedule.collectAsState()
    val rightSchedule by viewModel.rightSchedule.collectAsState()
    val weekType by viewModel.weekType.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(s.compareTitle) },
                navigationIcon = {
                    if (onBack != null) IconButton(onClick = onBack) {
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
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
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
                key(pickingSide) {
                    GroupList(
                        groups = filteredGroups,
                        favorites = favorites,
                        query = searchQuery,
                        onToggleFavorite = viewModel::toggleFavorite,
                        onSelect = { viewModel.selectGroup(pickingSide, it) },
                    )
                }
            } else if (isLoading) {
                LoadingIndicator()
            } else {
                // Неделя словами — эта или следующая; тип текущей неизвестен — только названия.
                val current = viewModel.currentWeekType
                val known = current != WeekType.UNKNOWN
                val order = if (known) listOf(current, if (current == WeekType.NUMERATOR) WeekType.DENOMINATOR else WeekType.NUMERATOR)
                    else listOf(WeekType.NUMERATOR, WeekType.DENOMINATOR)
                PillSegments(
                    items = if (known) weekSegments(current, s) else listOf(Segment(s.numerator), Segment(s.denominator)),
                    selected = order.indexOf(weekType),
                    onSelect = { viewModel.setWeekType(order[it]) },
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp),
                )
                // Имена групп плашками своих цветов: тап по имени – открыть её расписание или сменить группу.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp + TIME_COLUMN, end = 16.dp, top = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(0 to leftGroup, 1 to rightGroup).forEach { (side, group) ->
                        val (bg, fg) = sideColors(side)
                        var menuOpen by remember { mutableStateOf(false) }
                        Box(Modifier.weight(1f)) {
                            Text(
                                text = group?.name.orEmpty(),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(bg)
                                    .clickable { menuOpen = true }
                                    .padding(vertical = 6.dp),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = fg,
                                textAlign = TextAlign.Center,
                            )
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text(s.text("openGroupSchedule")) },
                                    onClick = { menuOpen = false; group?.let(onOpenGroup) },
                                )
                                DropdownMenuItem(
                                    text = { Text(s.changeGroup) },
                                    onClick = { menuOpen = false; viewModel.clearSide(side) },
                                )
                            }
                        }
                    }
                }

                // Ищем день в данных по русскому названию (так их отдаёт
                // парсер), а показываем — локализованное.
                val days = WEEKDAY_NAMES.mapIndexed { index, dayName ->
                    index to listOf(leftSchedule, rightSchedule).map { schedule ->
                        schedule?.days?.find { it.dayOfWeek.lowercase().contains(dayName) }
                            ?.lessons.orEmpty().filter { it.frequency.occursIn(weekType) }
                    }
                }.filter { (_, sides) -> sides.any { it.isNotEmpty() } }
                // Текущая неделя открывается на сегодняшнем дне, другая – с начала.
                val listState = rememberSaveable(weekType, leftSchedule, rightSchedule, saver = LazyListState.Saver) {
                    LazyListState(
                        if (weekType == current) startDayPosition(days.map { it.first }, madiToday().dayOfWeek.isoDayNumber - 1) else 0
                    )
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(days, key = { it.first }) { (index, sides) ->
                        ComparisonDayCard(
                            dayName = s.daysFull[index],
                            leftLessons = sides[0],
                            rightLessons = sides[1],
                            bothLabel = s.text("bothGroups"),
                            noLessonLabel = s.text("noLesson"),
                        )
                    }
                }
            }
        }
    }
}

/**
 * С какого из показанных дней ([days] – индексы от понедельника по порядку) открыть неделю:
 * сегодня или ближайший следующий с парами; до конца недели пар нет – с начала.
 */
internal fun startDayPosition(days: List<Int>, today: Int): Int = days.indexOfFirst { it >= today }.coerceAtLeast(0)

/** Ширина колонки времени слева — по ней выровнены имена групп в шапке. */
private val TIME_COLUMN = 52.dp

/** Плашка группы: левая — основного цвета, правая — третичного. */
@Composable
private fun sideColors(side: Int) = MaterialTheme.colorScheme.let {
    if (side == 0) it.primaryContainer to it.onPrimaryContainer else it.tertiaryContainer to it.onTertiaryContainer
}

/**
 * День сравнения: по слоту времени строка. Одинаковые пары у обеих групп
 * — одна ячейка «у обеих», различия — в две колонки, пустое место — «нет пары».
 */
@Composable
private fun ComparisonDayCard(
    dayName: String,
    leftLessons: List<Lesson>,
    rightLessons: List<Lesson>,
    bothLabel: String,
    noLessonLabel: String,
) {
    val colors = MaterialTheme.colorScheme
    val allTimes = (leftLessons.map { it.time } + rightLessons.map { it.time }).distinct().sorted()
    // В одном слоте бывает несколько пар — у подгрупп. Практика и лабораторная
    // по одному предмету в одной аудитории здесь одна строка.
    fun slot(lessons: List<Lesson>, time: String) = lessons.filter { it.time == time }.distinctBy { it.subject to it.room }

    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(colors.surface)
            .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp)
    ) {
        Text(dayName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 8.dp))
        allTimes.forEachIndexed { i, time ->
            if (i > 0) HorizontalDivider(color = colors.outlineVariant, modifier = Modifier.padding(vertical = 6.dp))
            val left = slot(leftLessons, time)
            val right = slot(rightLessons, time)
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(bottom = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val parts = time.split('-', '–', '—').map { it.trim() }
                Column(Modifier.width(TIME_COLUMN - 8.dp)) {
                    Text(parts.first(), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = colors.primary)
                    if (parts.size > 1) Text(parts[1], style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }
                if (left.isNotEmpty() && left == right) {
                    CompareCell(left, Modifier.weight(1f), colors.secondary.copy(alpha = 0.14f), badge = bothLabel)
                } else {
                    listOf(left, right).forEach { lessons ->
                        if (lessons.isEmpty()) {
                            Box(
                                Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(12.dp))
                                    .border(1.dp, colors.outlineVariant, RoundedCornerShape(12.dp))
                                    .padding(8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(noLessonLabel, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                            }
                        } else {
                            CompareCell(lessons, Modifier.weight(1f).fillMaxHeight(), colors.surfaceVariant)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun CompareCell(lessons: List<Lesson>, modifier: Modifier, background: androidx.compose.ui.graphics.Color, badge: String? = null) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(background)
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            lessons.forEach { lesson ->
                Text(lesson.subject, style = MaterialTheme.typography.bodySmall, color = colors.onSurface)
                if (lesson.room.isNotEmpty()) {
                    Text(lesson.room, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                }
            }
        }
        if (badge != null) {
            Text(badge, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium, color = colors.secondary, modifier = Modifier.padding(start = 8.dp))
        }
    }
}
