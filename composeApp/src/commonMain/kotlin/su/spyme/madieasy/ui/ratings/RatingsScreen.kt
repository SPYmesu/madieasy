package su.spyme.madieasy.ui.ratings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.data.model.RatingEntry
import su.spyme.madieasy.data.model.Ratings
import su.spyme.madieasy.di.AppDependencies
import su.spyme.madieasy.ui.components.PillSegments
import su.spyme.madieasy.ui.components.Segment
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.strings.Strings
import kotlin.math.roundToInt

// В топе первые 10 строк и все, у кого столько же, сколько у десятой.
private const val TOP_ROWS = 10
private val DEVICES = listOf("pc", "android", "ios")
private val PERIODS = listOf(1, 7, 30)

// Период живёт, пока живёт приложение, — как в webapp до перезагрузки страницы.
private var lastDays = 30

/** Ответ за период [days]; [ratings] null — сервер не ответил. */
private class Loaded(val days: Int, val ratings: Ratings?)

/**
 * Рейтинги групп, устройств и источников и список поддержавших. Зеркало
 * `webapp/screens/ratings.js`: вид правится в обоих местах.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RatingsScreen(
    groupName: String?,
    onBack: () -> Unit,
) {
    val s = LocalStrings.current
    val colors = MaterialTheme.colorScheme
    TrackScreenView("Ratings")

    var days by remember { mutableIntStateOf(lastDays) }
    // Значение переживает смену периода: прежние цифры видны, пока не пришли новые.
    val loaded by produceState<Loaded?>(null, days) { value = Loaded(days, AppDependencies.ratings(days)) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(s.text("ratingsMenu")) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background),
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
        ) {
            PillSegments(
                items = listOf(Segment(s.text("ratingsDays1")), Segment(s.text("ratingsDays7")), Segment(s.text("ratingsDays30"))),
                selected = PERIODS.indexOf(days),
                onSelect = { days = PERIODS[it]; lastDays = days },
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp),
            )
            val current = loaded
            if (current == null) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                return@Column
            }
            val ratings = current.ratings
            Column(Modifier.alpha(if (current.days == days) 1f else 0.5f)) {
                SectionTitle(s.text("ratingsGroups"))
                Text(
                    s.text("ratingsGroupsHint"),
                    Modifier.padding(horizontal = 16.dp),
                    fontSize = 12.sp,
                    color = colors.onSurfaceVariant,
                )
                GroupsCard(ratings?.groups, groupName, s)
                SectionTitle(s.text("ratingsDevices"))
                ShareCard(ratings?.devices, s, colored = true) { deviceName(it, s) }
                SectionTitle(s.text("ratingsSources"))
                ShareCard(ratings?.sources, s, colored = false) { sourceName(it, s) }
            }
            val donors = ratings?.donors.orEmpty()
            if (donors.isNotEmpty()) {
                SectionTitle(s.text("ratingsDonors"))
                FlowRow(
                    Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    donors.forEach { name ->
                        Row(
                            Modifier
                                .background(colors.surface, RoundedCornerShape(10.dp))
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Filled.Favorite, contentDescription = null, Modifier.size(16.dp), tint = colors.error)
                            Text(name, fontSize = 14.sp, color = colors.onSurface)
                        }
                    }
                }
            }
        }
    }
}

private fun deviceName(key: String, s: Strings) = when (key) {
    "pc" -> s.text("ratingsPc")
    "android" -> "Android"
    "ios" -> "iOS"
    else -> key
}

private fun sourceName(key: String, s: Strings) = when (key) {
    "web" -> s.text("ratingsBrowser")
    "telegram" -> "Telegram"
    "vk" -> "VK"
    "max" -> "MAX"
    "app" -> s.text("ratingsApp")
    else -> key
}

/** Цвета устройств — общие для полосок групп, секции «Устройства» и легенды. */
@Composable
private fun deviceColor(key: String?): Color = when (key) {
    "pc" -> MaterialTheme.colorScheme.tertiary
    "android" -> MaterialTheme.colorScheme.secondary
    else -> MaterialTheme.colorScheme.primary
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 8.dp),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun RatingCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(vertical = 4.dp),
        content = content,
    )
}

@Composable
private fun Unavailable(s: Strings) {
    Text(
        s.text("ratingsUnavailable"),
        Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
            .padding(horizontal = 16.dp, vertical = 20.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        fontSize = 14.sp,
    )
}

@Composable
private fun GroupsCard(groups: List<RatingEntry>?, myGroup: String?, s: Strings) {
    if (groups.isNullOrEmpty()) {
        Unavailable(s)
        return
    }
    val leader = groups.first().users
    val cut = groups[minOf(TOP_ROWS, groups.size) - 1].users
    val top = groups.filter { it.users >= cut }
    val mine = groups.find { it.name == myGroup }
    RatingCard {
        Row(
            Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            DEVICES.forEach { key ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(deviceColor(key)))
                    Spacer(Modifier.width(5.dp))
                    Text(deviceName(key, s), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        top.forEach { RatingRow(it, leader, s, mine = it == mine) }
        if (mine != null && mine !in top) {
            Text(
                "⋮",
                Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                lineHeight = 14.sp,
            )
            RatingRow(mine, leader, s, mine = true)
        }
    }
}

// Доля — от суммы секции: аккаунт Telegram с двух устройств посчитан в обоих.
@Composable
private fun ShareCard(entries: List<RatingEntry>?, s: Strings, colored: Boolean, name: (String) -> String) {
    if (entries.isNullOrEmpty()) {
        Unavailable(s)
        return
    }
    val leader = entries.first().users
    val total = entries.sumOf { it.users }
    RatingCard {
        entries.forEach { e ->
            val share = if (e.users * 100 < total) "<1" else "${(e.users * 100f / total).roundToInt()}"
            RatingRow(e, leader, s, label = name(e.name), value = "${e.users} · $share%", device = if (colored) e.name else null)
        }
    }
}

@Composable
private fun RatingRow(
    entry: RatingEntry,
    leader: Int,
    s: Strings,
    mine: Boolean = false,
    label: String = entry.name,
    value: String = entry.users.toString(),
    device: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    val muted = if (mine) colors.onPrimaryContainer else colors.onSurfaceVariant
    val numbers = TextStyle(fontSize = 14.sp, fontFeatureSettings = "tnum")
    Column(
        Modifier
            .fillMaxWidth()
            .then(if (mine) Modifier.background(colors.primaryContainer) else Modifier)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(entry.place.toString(), Modifier.width(28.dp), color = muted, style = numbers, textAlign = TextAlign.End)
            Spacer(Modifier.width(10.dp))
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(label, fontSize = 14.sp, color = if (mine) colors.onPrimaryContainer else colors.onSurface)
                if (mine) Text(
                    s.text("ratingsYourGroup"),
                    Modifier
                        .padding(start = 6.dp)
                        .background(colors.surface, RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                    fontSize = 11.sp,
                    color = colors.primary,
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(value, color = muted, style = numbers)
        }
        RatingBar(entry, leader, device, Modifier.padding(start = 38.dp))
    }
}

/** Полоска — доля от лидера; у групп она поделена по устройствам. */
@Composable
private fun RatingBar(entry: RatingEntry, leader: Int, device: String?, modifier: Modifier) {
    val parts = entry.devices
        ?.let { counts -> DEVICES.mapNotNull { key -> counts[key]?.takeIf { it > 0 }?.let { key to it.toFloat() } } }
        ?: listOf(device to 1f)
    Box(
        modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
    ) {
        Row(
            Modifier
                .fillMaxWidth((entry.users.toFloat() / leader.coerceAtLeast(1)).coerceIn(0.01f, 1f))
                .fillMaxHeight()
                .clip(RoundedCornerShape(2.dp))
        ) {
            parts.forEach { (key, weight) ->
                Box(Modifier.weight(weight).fillMaxHeight().background(deviceColor(key).copy(alpha = 0.75f)))
            }
        }
    }
}
