package su.spyme.madieasy.ui.groups

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import su.spyme.madieasy.data.model.GroupChoice
import su.spyme.madieasy.ui.strings.LocalStrings

/**
 * Список групп со звёздочками; пока поиск пуст, избранные стоят сверху.
 * Верхний блок собирается при открытии списка, а не по нажатию: карточка не
 * уезжает из-под пальца, и случайное нажатие можно сразу отменить.
 * [favorites] – `null`, пока избранное не прочитано.
 */
@Composable
fun GroupList(
    groups: List<GroupChoice>,
    favorites: Set<String>?,
    query: String,
    onToggleFavorite: (String) -> Unit,
    onSelect: (GroupChoice) -> Unit,
    emptyText: String? = null,
) {
    if (favorites == null) return
    val searching = query.isNotBlank()
    val onTop = remember(searching) { if (searching) emptySet() else favorites }
    val (top, rest) = remember(groups, onTop) { groups.partition { it.name in onTop } }
    // Новый запрос – список с начала: иначе он держится за прежнюю карточку и прячет избранное выше экрана.
    val listState = rememberSaveable(query, saver = LazyListState.Saver) { LazyListState() }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    ) {
        if (groups.isEmpty() && emptyText != null) item { EmptyListHint(emptyText) }
        if (top.isNotEmpty()) {
            item {
                Text(
                    text = "★",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
            items(top, key = ::groupKey) { GroupItem(it, true, it.name in favorites, onToggleFavorite, onSelect) }
            item { Spacer(Modifier.height(8.dp)) }
        }
        items(rest, key = ::groupKey) { GroupItem(it, false, it.name in favorites, onToggleFavorite, onSelect) }
    }
}

private fun groupKey(group: GroupChoice) = "${group.fullTimeId}:${group.name}"

@Composable
private fun GroupItem(
    group: GroupChoice,
    highlighted: Boolean,
    isFavorite: Boolean,
    onToggleFavorite: (String) -> Unit,
    onSelect: (GroupChoice) -> Unit,
) {
    val s = LocalStrings.current
    val colors = MaterialTheme.colorScheme
    Card(
        onClick = { onSelect(group) },
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        shape = RoundedCornerShape(10.dp),
        colors = if (highlighted) CardDefaults.cardColors(containerColor = colors.tertiaryContainer) else CardDefaults.cardColors(),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 12.dp)) {
                Text(group.name, style = MaterialTheme.typography.bodyLarge)
                if (group.isExtramural) Text(
                    s.educationExtramural,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.primary,
                )
            }
            IconToggleButton(checked = isFavorite, onCheckedChange = { onToggleFavorite(group.name) }) {
                Icon(
                    Icons.Filled.Star,
                    contentDescription = s.text("favoriteGroup"),
                    tint = if (isFavorite) colors.tertiary else colors.onSurfaceVariant.copy(alpha = 0.3f),
                )
            }
        }
    }
}
