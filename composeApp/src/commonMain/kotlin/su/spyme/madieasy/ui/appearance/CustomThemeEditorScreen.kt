package su.spyme.madieasy.ui.appearance

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import su.spyme.madieasy.data.model.CustomThemeColors
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.strings.Strings

/** Цвет темы по ключу — тому же, что в CustomThemeColors и в webapp. */
private class ColorEntry(
    val key: String,
    val getValue: (CustomThemeColors) -> Long,
    val setValue: (CustomThemeColors, Long) -> CustomThemeColors
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomThemeEditorScreen(
    viewModel: AppearanceViewModel,
    onBack: () -> Unit
) {
    val s = LocalStrings.current
    TrackScreenView("AppearanceEditor")
    val colors by viewModel.customColors.collectAsState()

    var editingEntry by remember { mutableStateOf<ColorEntry?>(null) }
    val groups = remember(s) { buildColorGroups(s) }
    val byKey = remember(groups) { groups.flatMap { it.second }.associateBy { it.key } }

    editingEntry?.let { entry ->
        ColorPickerDialog(
            title = roleName(s, entry.key),
            currentColor = entry.getValue(colors),
            strings = s,
            onApply = { newColor ->
                viewModel.setCustomColors(entry.setValue(colors, newColor))
                editingEntry = null
            },
            onDismiss = { editingEntry = null }
        )
    }

    var menuOpen by remember { mutableStateOf(false) }
    var copiedShown by remember { mutableStateOf(false) }
    var pasteShown by remember { mutableStateOf(false) }

    if (copiedShown) {
        AlertDialog(
            onDismissRequest = { copiedShown = false },
            title = { Text(s.text("themeCopied")) },
            text = { Text(s.text("themeCopiedHint")) },
            confirmButton = { TextButton(onClick = { copiedShown = false }) { Text(s.text("gotIt")) } }
        )
    }
    if (pasteShown) {
        PasteThemeDialog(s, onPaste = viewModel::pasteTheme, onDismiss = { pasteShown = false })
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(s.themeEditorTitle) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                actions = {
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = s.text("moreActions"))
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text(s.text("themeCopy")) },
                                onClick = { menuOpen = false; viewModel.copyTheme(); copiedShown = true }
                            )
                            DropdownMenuItem(
                                text = { Text(s.text("themePaste")) },
                                onClick = { menuOpen = false; pasteShown = true }
                            )
                            DropdownMenuItem(
                                text = { Text(s.resetColors) },
                                onClick = { menuOpen = false; viewModel.resetCustomColors() }
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "preview") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = s.text("colorPreviewHint"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    ThemePreview(colors, s) { key -> editingEntry = byKey[key] }
                }
            }
            // Цвета группами на общей подложке, у каждого — образец и HEX.
            groups.forEach { (groupTitle, entries) ->
                item(key = "g_$groupTitle") {
                    Text(
                        text = groupTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, top = 12.dp, bottom = 8.dp)
                    )
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(MaterialTheme.colorScheme.surface)
                    ) {
                        entries.forEachIndexed { i, entry ->
                            if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            ColorRow(
                                label = roleName(s, entry.key),
                                hint = s.colorRoleHints[entry.key],
                                color = Color(entry.getValue(colors)),
                                onClick = { editingEntry = entry }
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun roleName(s: Strings, key: String): String = s.colorRoleNames[key] ?: key

/** Поле для текста темы, присланного сообщением. Зеркалит webapp (screens/appearance.js). */
@Composable
private fun PasteThemeDialog(s: Strings, onPaste: (String) -> Boolean, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(s.text("themePaste")) },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it; failed = false },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(s.text("themePasteHint")) },
                    minLines = 3,
                    maxLines = 6,
                )
                if (failed) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = s.text("themePasteError"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (onPaste(text)) onDismiss() else failed = true },
                enabled = text.isNotBlank()
            ) { Text(s.apply) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(s.colorCancel) } }
    )
}

@Composable
private fun ColorRow(label: String, hint: String?, color: Color, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(color)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (hint != null) {
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Text(
            text = "#" + (color.toArgb() and 0xFFFFFF).toString(16).uppercase().padStart(6, '0'),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp)
        )
    }
}

/**
 * Уменьшенный экран расписания в цветах редактируемой палитры: каждая
 * его часть по тапу открывает свой цвет. Текст предметов нарисован
 * полосками — образец не зависит от языка и данных.
 */
@Composable
private fun ThemePreview(c: CustomThemeColors, s: Strings, onPick: (String) -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    fun Modifier.pick(key: String) = clickable { onPick(key) }

    @Composable
    fun bar(width: Dp, height: Dp, color: Long, key: String) = Box(
        Modifier.pick(key).padding(vertical = 3.dp)
            .size(width, height).clip(RoundedCornerShape(height / 2)).background(Color(color))
    )

    @Composable
    fun label(text: String, color: Long, key: String, bg: Long? = null, bgKey: String? = null) {
        // Отступ у плашки, а не у текста — иначе до цвета плашки не дотянуться.
        val box = if (bg != null) Modifier.clip(RoundedCornerShape(6.dp)).background(Color(bg)).pick(bgKey!!)
        else Modifier
        Box(box.padding(horizontal = 6.dp, vertical = 2.dp)) {
            Text(
                text = text,
                color = Color(color),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.pick(key)
            )
        }
    }

    @Composable
    fun RowScope.day(n: String, bg: Long, bgKey: String, fg: Long, fgKey: String) = Box(
        Modifier.weight(1f).height(36.dp).clip(RoundedCornerShape(10.dp)).background(Color(bg)).pick(bgKey),
        contentAlignment = Alignment.Center,
    ) {
        Text(n, color = Color(fg), fontWeight = FontWeight.Bold, modifier = Modifier.pick(fgKey).padding(6.dp))
    }

    Column(
        Modifier.fillMaxWidth().clip(shape).border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .background(Color(c.background)).pick("background")
    ) {
        // Шапка и лента дат
        Column(
            Modifier.fillMaxWidth().background(Color(c.surface)).pick("surface").padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    bar(110.dp, 10.dp, c.onSurface, "onSurface")
                    bar(70.dp, 7.dp, c.onSurfaceVariant, "onSurfaceVariant")
                }
                Box(Modifier.size(20.dp).clip(CircleShape).background(Color(c.primary)).pick("primary"))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                day("6", c.surfaceVariant, "surfaceVariant", c.onSurfaceVariant, "onSurfaceVariant")
                day("7", c.primaryContainer, "primaryContainer", c.onPrimaryContainer, "onPrimaryContainer")
                day("8", c.primary, "primary", c.onPrimary, "onPrimary")
                day("9", c.surfaceVariant, "surfaceVariant", c.error, "error")
            }
        }
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Идущая пара
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(c.primaryContainer))
                    .pick("primaryContainer").padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                label("9:00 – 10:30", c.onPrimaryContainer, "onPrimaryContainer")
                bar(150.dp, 9.dp, c.onSurface, "onSurface")
                Box(
                    Modifier.pick("onPrimaryContainer").padding(vertical = 4.dp).fillMaxWidth().height(4.dp)
                        .clip(RoundedCornerShape(2.dp)).background(Color(c.onPrimaryContainer).copy(alpha = 0.2f))
                ) {
                    Box(Modifier.fillMaxWidth(0.6f).fillMaxHeight().background(Color(c.onPrimaryContainer)))
                }
            }
            // Перерыв
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f).pick("outlineVariant").padding(vertical = 6.dp).height(1.dp).background(Color(c.outlineVariant)))
                bar(40.dp, 7.dp, c.onSurfaceVariant, "onSurfaceVariant")
                Box(Modifier.weight(1f).pick("outlineVariant").padding(vertical = 6.dp).height(1.dp).background(Color(c.outlineVariant)))
            }
            // Обычная пара
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(c.surfaceVariant))
                    .pick("surfaceVariant").padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    label("10:40 – 12:10", c.primary, "primary")
                    Spacer(Modifier.weight(1f))
                    label("214", c.onSecondaryContainer, "onSecondaryContainer", c.secondaryContainer, "secondaryContainer")
                }
                bar(130.dp, 9.dp, c.onSurface, "onSurface")
                bar(90.dp, 7.dp, c.onSurfaceVariant, "onSurfaceVariant")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    label(s.lecture, c.secondary, "secondary", c.secondary.withAlpha15(), "secondary")
                    label(s.practice, c.primary, "primary", c.primary.withAlpha15(), "primary")
                    label(s.lab, c.tertiary, "tertiary", c.tertiary.withAlpha15(), "tertiary")
                }
            }
        }
    }
}

/** Фон плашки типа пары — её цвет на 15%, как в расписании. */
private fun Long.withAlpha15(): Long = (this and 0xFFFFFF) or 0x26000000

private fun buildColorGroups(s: Strings): List<Pair<String, List<ColorEntry>>> = listOf(
    s.colorGroupMain to listOf(
        ColorEntry("primary", { it.primary }, { c, v -> c.copy(primary = v) }),
        ColorEntry("onPrimary", { it.onPrimary }, { c, v -> c.copy(onPrimary = v) }),
        ColorEntry("primaryContainer", { it.primaryContainer }, { c, v -> c.copy(primaryContainer = v) }),
        ColorEntry("onPrimaryContainer", { it.onPrimaryContainer }, { c, v -> c.copy(onPrimaryContainer = v) }),
    ),
    s.colorGroupSecondary to listOf(
        ColorEntry("secondary", { it.secondary }, { c, v -> c.copy(secondary = v) }),
        ColorEntry("onSecondary", { it.onSecondary }, { c, v -> c.copy(onSecondary = v) }),
        ColorEntry("secondaryContainer", { it.secondaryContainer }, { c, v -> c.copy(secondaryContainer = v) }),
        ColorEntry("onSecondaryContainer", { it.onSecondaryContainer }, { c, v -> c.copy(onSecondaryContainer = v) }),
    ),
    s.colorGroupTertiary to listOf(
        ColorEntry("tertiary", { it.tertiary }, { c, v -> c.copy(tertiary = v) }),
        ColorEntry("onTertiary", { it.onTertiary }, { c, v -> c.copy(onTertiary = v) }),
        ColorEntry("tertiaryContainer", { it.tertiaryContainer }, { c, v -> c.copy(tertiaryContainer = v) }),
        ColorEntry("onTertiaryContainer", { it.onTertiaryContainer }, { c, v -> c.copy(onTertiaryContainer = v) }),
    ),
    s.colorGroupError to listOf(
        ColorEntry("error", { it.error }, { c, v -> c.copy(error = v) }),
        ColorEntry("onError", { it.onError }, { c, v -> c.copy(onError = v) }),
    ),
    s.colorGroupSurface to listOf(
        ColorEntry("background", { it.background }, { c, v -> c.copy(background = v) }),
        ColorEntry("onBackground", { it.onBackground }, { c, v -> c.copy(onBackground = v) }),
        ColorEntry("surface", { it.surface }, { c, v -> c.copy(surface = v) }),
        ColorEntry("onSurface", { it.onSurface }, { c, v -> c.copy(onSurface = v) }),
        ColorEntry("surfaceVariant", { it.surfaceVariant }, { c, v -> c.copy(surfaceVariant = v) }),
        ColorEntry("onSurfaceVariant", { it.onSurfaceVariant }, { c, v -> c.copy(onSurfaceVariant = v) }),
    ),
    s.colorGroupOutline to listOf(
        ColorEntry("outline", { it.outline }, { c, v -> c.copy(outline = v) }),
        ColorEntry("outlineVariant", { it.outlineVariant }, { c, v -> c.copy(outlineVariant = v) }),
    ),
)
