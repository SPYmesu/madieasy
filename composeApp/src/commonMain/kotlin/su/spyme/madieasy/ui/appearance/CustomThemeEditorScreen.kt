package su.spyme.madieasy.ui.appearance

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import su.spyme.madieasy.data.model.CustomThemeColors
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.strings.Strings

private data class ColorEntry(
    val label: String,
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

    if (editingEntry != null) {
        ColorPickerDialog(
            title = editingEntry!!.label,
            currentColor = editingEntry!!.getValue(colors),
            strings = s,
            onApply = { newColor ->
                viewModel.setCustomColors(editingEntry!!.setValue(colors, newColor))
                editingEntry = null
            },
            onDismiss = { editingEntry = null }
        )
    }

    val groups = remember(s) { buildColorGroups(s) }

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
                    IconButton(onClick = viewModel::resetCustomColors) {
                        Icon(Icons.Default.Refresh, contentDescription = s.resetColors)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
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
            groups.forEach { (groupTitle, entries) ->
                item(key = "h_$groupTitle") {
                    Text(
                        text = groupTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)
                    )
                }
                entries.forEach { entry ->
                    item(key = "c_${entry.label}") {
                        ColorRow(
                            label = entry.label,
                            color = Color(entry.getValue(colors)),
                            onClick = { editingEntry = entry }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ColorRow(label: String, color: Color, onClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(color)
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

private fun buildColorGroups(s: Strings): List<Pair<String, List<ColorEntry>>> = listOf(
    s.colorGroupMain to listOf(
        ColorEntry("Primary", { it.primary }, { c, v -> c.copy(primary = v) }),
        ColorEntry("On Primary", { it.onPrimary }, { c, v -> c.copy(onPrimary = v) }),
        ColorEntry("Primary Container", { it.primaryContainer }, { c, v -> c.copy(primaryContainer = v) }),
        ColorEntry("On Primary Container", { it.onPrimaryContainer }, { c, v -> c.copy(onPrimaryContainer = v) }),
    ),
    s.colorGroupSecondary to listOf(
        ColorEntry("Secondary", { it.secondary }, { c, v -> c.copy(secondary = v) }),
        ColorEntry("On Secondary", { it.onSecondary }, { c, v -> c.copy(onSecondary = v) }),
        ColorEntry("Secondary Container", { it.secondaryContainer }, { c, v -> c.copy(secondaryContainer = v) }),
        ColorEntry("On Secondary Container", { it.onSecondaryContainer }, { c, v -> c.copy(onSecondaryContainer = v) }),
    ),
    s.colorGroupTertiary to listOf(
        ColorEntry("Tertiary", { it.tertiary }, { c, v -> c.copy(tertiary = v) }),
        ColorEntry("On Tertiary", { it.onTertiary }, { c, v -> c.copy(onTertiary = v) }),
        ColorEntry("Tertiary Container", { it.tertiaryContainer }, { c, v -> c.copy(tertiaryContainer = v) }),
        ColorEntry("On Tertiary Container", { it.onTertiaryContainer }, { c, v -> c.copy(onTertiaryContainer = v) }),
    ),
    s.colorGroupError to listOf(
        ColorEntry("Error", { it.error }, { c, v -> c.copy(error = v) }),
        ColorEntry("On Error", { it.onError }, { c, v -> c.copy(onError = v) }),
    ),
    s.colorGroupSurface to listOf(
        ColorEntry("Background", { it.background }, { c, v -> c.copy(background = v) }),
        ColorEntry("On Background", { it.onBackground }, { c, v -> c.copy(onBackground = v) }),
        ColorEntry("Surface", { it.surface }, { c, v -> c.copy(surface = v) }),
        ColorEntry("On Surface", { it.onSurface }, { c, v -> c.copy(onSurface = v) }),
        ColorEntry("Surface Variant", { it.surfaceVariant }, { c, v -> c.copy(surfaceVariant = v) }),
        ColorEntry("On Surface Variant", { it.onSurfaceVariant }, { c, v -> c.copy(onSurfaceVariant = v) }),
    ),
    s.colorGroupOutline to listOf(
        ColorEntry("Outline", { it.outline }, { c, v -> c.copy(outline = v) }),
        ColorEntry("Outline Variant", { it.outlineVariant }, { c, v -> c.copy(outlineVariant = v) }),
    ),
)
