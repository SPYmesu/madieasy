package su.spyme.madieasy.server.tools

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.encodeToString
import su.spyme.madieasy.data.model.AppLanguage
import su.spyme.madieasy.data.model.CustomThemeColors
import su.spyme.madieasy.ui.about.PRIVACY_POLICY_EN
import su.spyme.madieasy.ui.about.PRIVACY_POLICY_RU
import su.spyme.madieasy.ui.strings.Strings
import su.spyme.madieasy.ui.strings.stringsAr
import su.spyme.madieasy.ui.strings.stringsEn
import su.spyme.madieasy.ui.strings.stringsFr
import su.spyme.madieasy.ui.strings.stringsPt
import su.spyme.madieasy.ui.strings.stringsRu
import su.spyme.madieasy.ui.theme.DefaultThemeColors
import su.spyme.madieasy.ui.theme.ThemePresets
import java.io.File

/**
 * Запускается gradle-таском `:server:generateWebappAssets`.
 * Кладёт в директорию из args[0] три файла, которые потом подхватит WebApp:
 *   - i18n.json     словарь lang-code → Strings (все языки)
 *   - theme.json    {light, dark} с цветами #rrggbb
 *   - version.json  {version, buildTime}
 */
fun main(args: Array<String>) {
    val outDir = File(args.firstOrNull() ?: error("нужен путь к папке для вывода"))
    outDir.mkdirs()

    val json = Json {
        prettyPrint = true
        encodeDefaults = true
    }

    // ---- i18n ----
    val i18n: Map<String, Strings> = mapOf(
        AppLanguage.RU.code to stringsRu(),
        AppLanguage.EN.code to stringsEn(),
        AppLanguage.AR.code to stringsAr(),
        AppLanguage.FR.code to stringsFr(),
        AppLanguage.PT.code to stringsPt(),
    )
    File(outDir, "i18n.json").writeText(
        json.encodeToString(i18n)
    )

    // ---- тема ----
    val theme = buildJsonObject {
        put("light", DefaultThemeColors.Light.toHexJson())
        put("dark", DefaultThemeColors.Dark.toHexJson())
        put("presets", JsonArray(ThemePresets.all.map { p ->
            buildJsonObject {
                put("id", JsonPrimitive(p.id))
                put("family", JsonPrimitive(p.family))
                p.variant?.let { put("variant", JsonPrimitive(it)) }
                put("colors", p.colors.toHexJson())
            }
        }))
    }
    File(outDir, "theme.json").writeText(json.encodeToString(JsonObject.serializer(), theme))

    // ---- политика конфиденциальности ----
    // Тот же текст, что показывает мобильный экран. Остальные локали
    // читают английскую редакцию — как в мобилке.
    val privacy = buildJsonObject {
        put("ru", JsonPrimitive(PRIVACY_POLICY_RU))
        put("en", JsonPrimitive(PRIVACY_POLICY_EN))
    }
    File(outDir, "privacy.json").writeText(json.encodeToString(JsonObject.serializer(), privacy))

    // ---- версия ----
    // Версия приходит вторым аргументом из gradle.properties — тем же,
    // из которого собираются versionName и BuildInfo мобилки. Ключи
    // читает webapp/js/main.js, менять их в одиночку нельзя.
    val buildTime = System.currentTimeMillis()
    val version = buildJsonObject {
        put("version", JsonPrimitive(args.getOrNull(1) ?: "dev"))
        put("buildNumber", JsonPrimitive(buildTime.toString()))
        put("buildTime", JsonPrimitive(buildTime))
    }
    File(outDir, "version.json").writeText(json.encodeToString(JsonObject.serializer(), version))

    println("Собрал webapp-ассеты в ${outDir.absolutePath}:")
    outDir.listFiles()?.sortedBy { it.name }?.forEach { println("  • ${it.name} (${it.length()} байт)") }
}

private fun CustomThemeColors.toHexJson(): JsonElement = buildJsonObject {
    put("primary", hex(primary))
    put("onPrimary", hex(onPrimary))
    put("primaryContainer", hex(primaryContainer))
    put("onPrimaryContainer", hex(onPrimaryContainer))
    put("secondary", hex(secondary))
    put("onSecondary", hex(onSecondary))
    put("secondaryContainer", hex(secondaryContainer))
    put("onSecondaryContainer", hex(onSecondaryContainer))
    put("tertiary", hex(tertiary))
    put("onTertiary", hex(onTertiary))
    put("tertiaryContainer", hex(tertiaryContainer))
    put("onTertiaryContainer", hex(onTertiaryContainer))
    put("error", hex(error))
    put("onError", hex(onError))
    put("background", hex(background))
    put("onBackground", hex(onBackground))
    put("surface", hex(surface))
    put("onSurface", hex(onSurface))
    put("surfaceVariant", hex(surfaceVariant))
    put("onSurfaceVariant", hex(onSurfaceVariant))
    put("outline", hex(outline))
    put("outlineVariant", hex(outlineVariant))
}

private fun hex(colorLong: Long): JsonPrimitive {
    val rgb = (colorLong and 0xFFFFFFL).toString(16).padStart(6, '0')
    return JsonPrimitive("#$rgb")
}
