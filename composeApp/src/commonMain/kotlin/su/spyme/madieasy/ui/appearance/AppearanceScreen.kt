package su.spyme.madieasy.ui.appearance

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
import androidx.compose.ui.graphics.Color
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
    onBack: () -> Unit,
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
                    IconButton(onClick = onBack) {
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

            // Раздел темы
            SectionTitle(s.themeSection)
            ThemeMode.entries.forEach { mode ->
                val label = when (mode) {
                    ThemeMode.SYSTEM -> s.themeSystem
                    ThemeMode.LIGHT -> s.themeLight
                    ThemeMode.DARK -> s.themeDark
                    ThemeMode.CUSTOM -> s.themeCustom
                }
                OptionRow(
                    label = label,
                    // Готовая тема хранится как «Своя», но студент ничего своего не
                    // делал — отметка стоит на готовой теме ниже, а не здесь.
                    selected = settings.themeMode == mode && !(mode == ThemeMode.CUSTOM && active != null),
                    onClick = { viewModel.setTheme(mode) }
                )
            }

            // Кнопка «Настроить цвета» — показываем только если выбрана
            // кастомная тема.
            if (settings.themeMode == ThemeMode.CUSTOM) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenThemeEditor),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    ),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = s.customizeColors,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }

            SectionTitle(s.themePresets)
            // Раскрытая тема — та, чья вариация выбрана; смена выбора раскрывает
            // тему заново, тап по другой теме лишь показывает её вариации.
            var openFamily by remember(active) { mutableStateOf(active?.family?.takeIf { active.variant != null }) }
            // AMOLED без вариаций — отдельной строкой во всю ширину, под ним
            // темы по три в ряд; рамка — у раскрытой темы, галочка — у темы,
            // чья вариация выбрана, и у самой вариации внизу.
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
                                // Тап сразу применяет основной вариант темы и раскрывает
                                // остальные: раньше он только раскрывал, и тема не менялась.
                                onClick = {
                                    openFamily = family
                                    if (active?.family != family) viewModel.applyPreset(own.first())
                                },
                            )
                        }
                    }
                }
            }
            openFamily?.let { family ->
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ThemePresets.ofFamily(family).chunked(2).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            row.forEach { preset ->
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

            // Раздел языка
            SectionTitle(s.languageSection)
            AppLanguage.entries.forEach { lang ->
                val label = when (lang) {
                    AppLanguage.RU -> s.languageRu
                    AppLanguage.EN -> s.languageEn
                    AppLanguage.AR -> s.languageAr
                    AppLanguage.FR -> s.languageFr
                    AppLanguage.PT -> s.text("languagePt")
                }
                OptionRow(
                    label = label,
                    selected = settings.language == lang,
                    onClick = { viewModel.setLanguage(lang) }
                )
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary
    )
}

@Composable
private fun OptionRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceVariant
        ),
        shape = RoundedCornerShape(10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurface
            )
            if (selected) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }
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
            .clip(shape)
            .background(Color(c.background))
            .border(
                width = if (selected || open) 2.dp else 1.dp,
                color = if (selected || open) MaterialTheme.colorScheme.primary else Color(c.outlineVariant),
                shape = shape,
            )
            .clickable(onClick = onClick)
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
