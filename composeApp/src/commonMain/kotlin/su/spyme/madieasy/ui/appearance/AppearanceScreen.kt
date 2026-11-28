package su.spyme.madieasy.ui.appearance

import su.spyme.madieasy.ui.settings.MenuSwitchRow
import su.spyme.madieasy.ui.winter.isWinterSeason
import su.spyme.madieasy.data.model.MadiTimeZone
import kotlinx.datetime.toLocalDateTime
import su.spyme.madieasy.ui.components.pressClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import su.spyme.madieasy.ui.components.PillSegments
import su.spyme.madieasy.ui.components.Segment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import su.spyme.madieasy.data.model.AppLanguage
import su.spyme.madieasy.data.model.ThemeMode
import su.spyme.madieasy.analytics.TrackScreenView
import su.spyme.madieasy.ui.strings.LocalStrings
import su.spyme.madieasy.ui.theme.ThemePreset
import su.spyme.madieasy.ui.theme.ThemePresets

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppearanceScreen(
    viewModel: AppearanceViewModel,
    onBack: (() -> Unit)?,
    onOpenThemeEditor: () -> Unit
) {
    val s = LocalStrings.current
    TrackScreenView("Appearance")
    val settings by viewModel.settings.collectAsState()
    val customColors by viewModel.customColors.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(s.appearanceMenu) },
                navigationIcon = {
                    if (onBack != null) IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            val active = ThemePresets.all.firstOrNull {
                settings.themeMode == ThemeMode.CUSTOM && customColors == it.colors
            }

            // Режим — капсулой; «Своя» и готовые темы выбираются ниже, плитками.
            SectionTitle(s.themeSection)
            val modes = listOf(ThemeMode.SYSTEM to s.themeSystem, ThemeMode.LIGHT to s.themeLight, ThemeMode.DARK to s.themeDark)
            PillSegments(
                items = modes.map { Segment(it.second) },
                selected = modes.indexOfFirst { it.first == settings.themeMode },
                onSelect = { viewModel.setTheme(modes[it].first) },
            )

            SectionTitle(s.themePresets)
            // Раскрытая тема — та, чья вариация выбрана; смена выбора раскрывает
            // тему заново, тап по другой теме лишь показывает её вариации.
            var openFamily by remember(active) { mutableStateOf(active?.family?.takeIf { active.variant != null }) }
            // AMOLED без вариаций — отдельной строкой во всю ширину, под ним
            // темы по три в ряд, вариации раскрытой — сразу под её рядом;
            // рамка — у раскрытой темы, галочка — у выбранной.
            val (single, families) = ThemePresets.families.partition { ThemePresets.ofFamily(it).size == 1 }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                single.forEach { family ->
                    val preset = ThemePresets.ofFamily(family).first()
                    PresetCard(
                        preset = preset,
                        name = ThemePresets.name(s, family),
                        selected = preset == active,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            openFamily = null
                            viewModel.applyPreset(preset)
                        },
                    )
                }
                families.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { family ->
                            val own = ThemePresets.ofFamily(family)
                            PresetCard(
                                preset = own.firstOrNull { it == active } ?: own.first(),
                                name = ThemePresets.name(s, family),
                                selected = active?.family == family,
                                open = openFamily == family,
                                modifier = Modifier.weight(1f),
                                // Тап сразу применяет основной вариант темы и раскрывает остальные.
                                onClick = {
                                    openFamily = family
                                    if (active?.family != family) viewModel.applyPreset(own.first())
                                },
                            )
                        }
                    }
                    openFamily?.takeIf { it in row }?.let { family ->
                        ThemePresets.ofFamily(family).chunked(2).forEach { pair ->
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                pair.forEach { preset ->
                                    PresetCard(
                                        preset = preset,
                                        name = ThemePresets.name(s, preset.variant ?: preset.id),
                                        selected = preset == active,
                                        modifier = Modifier.weight(1f),
                                        onClick = { viewModel.applyPreset(preset) },
                                    )
                                }
                            }
                        }
                    }
                }
                // Своя палитра — плиткой в конце: выбирает «Свою» и открывает редактор.
                val own = settings.themeMode == ThemeMode.CUSTOM && active == null
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .pressClickable(RoundedCornerShape(12.dp)) {
                            if (settings.themeMode != ThemeMode.CUSTOM) viewModel.setTheme(ThemeMode.CUSTOM)
                            onOpenThemeEditor()
                        }
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(if (own) 2.dp else 1.dp, if (own) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(Brush.sweepGradient(listOf(Color(0xFFE53935), Color(0xFFFDD835), Color(0xFF43A047), Color(0xFF1E88E5), Color(0xFF8E24AA), Color(0xFFE53935))))
                    )
                    Text(s.text("customThemeTile"), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    Icon(
                        if (own) Icons.Default.Check else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = if (own) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Тумблер виден только в сезон: летом он ничего бы не включал.
            if (isWinterSeason(kotlinx.datetime.Clock.System.now().toLocalDateTime(MadiTimeZone).date)) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(MaterialTheme.colorScheme.surface)
                ) {
                    MenuSwitchRow(
                        title = s.text("winterDecorTitle"),
                        subtitle = s.text("winterDecorSubtitle"),
                        checked = settings.winterDecor,
                        onCheckedChange = viewModel::setWinterDecor,
                    )
                }
            }

            // Раздел языка — переключатели в одной группе.
            SectionTitle(s.languageSection)
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.surface)
            ) {
                AppLanguage.entries.forEachIndexed { i, lang ->
                    val label = when (lang) {
                        AppLanguage.RU -> s.languageRu
                        AppLanguage.EN -> s.languageEn
                        AppLanguage.AR -> s.languageAr
                        AppLanguage.FR -> s.languageFr
                        AppLanguage.PT -> s.text("languagePt")
                    }
                    if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    OptionRow(
                        label = label,
                        selected = settings.language == lang,
                        onClick = { viewModel.setLanguage(lang) }
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        modifier = Modifier.padding(start = 4.dp),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun OptionRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface
        )
        RadioButton(selected = selected, onClick = onClick)
    }
}

/** Превью готовой темы: её фон, кружки основного и акцентных цветов, название. */
@Composable
private fun PresetCard(
    preset: ThemePreset,
    name: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    open: Boolean = false,
    onClick: () -> Unit,
) {
    val c = preset.colors
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier
            .pressClickable(shape, onClick)
            .clip(shape)
            .background(Color(c.background))
            .border(
                width = if (selected || open) 2.dp else 1.dp,
                color = if (selected || open) MaterialTheme.colorScheme.primary else Color(c.outlineVariant),
                shape = shape,
            )
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf(c.primary, c.secondary, c.tertiary).forEach {
                Box(Modifier.size(16.dp).clip(CircleShape).background(Color(it)))
            }
            Spacer(Modifier.weight(1f))
            if (selected) Icon(Icons.Default.Check, contentDescription = null, tint = Color(c.primary), modifier = Modifier.size(16.dp))
        }
        Text(text = name, style = MaterialTheme.typography.bodyMedium, color = Color(c.onBackground), maxLines = 1)
    }
}
