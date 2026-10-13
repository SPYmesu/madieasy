package su.spyme.madieasy.ui.theme

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import su.spyme.madieasy.data.model.CustomThemeColors

private val json = Json { encodeDefaults = true }
private val hexColor = Regex("#?[0-9a-fA-F]{6}")

/** Цвета ключами [CustomThemeColors] в виде `#rrggbb` — как в theme.json webapp. */
fun CustomThemeColors.toHexJson(): JsonObject = JsonObject(
    json.encodeToJsonElement(CustomThemeColors.serializer(), this).jsonObject.mapValues { (_, v) ->
        JsonPrimitive("#" + (v.jsonPrimitive.long and 0xFFFFFF).toString(16).padStart(6, '0'))
    }
)

/**
 * Своя тема текстом, которым её пересылают друг другу:
 * `{"app":"MadiEasy","appVersion":"…","colors":{"primary":"#5b9bd5",…}}`.
 * Тот же формат пишет и читает webapp (screens/appearance.js).
 */
object ThemeShare {

    fun encode(colors: CustomThemeColors, appVersion: String): String = buildJsonObject {
        put("app", "MadiEasy")
        put("appVersion", appVersion)
        put("colors", colors.toHexJson())
    }.toString()

    /**
     * Палитра из текста темы или null, если это не она. JSON ищется между
     * первой `{` и последней `}` — текст мог прийти сообщением с подписью.
     * Цвет — только JSON-строка `#rrggbb`: число вроде 255000 цветом не считается.
     * Недостающие цвета берутся из тёмной темы, незнакомые ключи пропускаются.
     */
    fun decode(text: String): CustomThemeColors? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val root = runCatching { Json.parseToJsonElement(text.substring(start, end + 1)) }.getOrNull()
        val colors = ((root as? JsonObject)?.get("colors") as? JsonObject) ?: return null
        val known = DefaultThemeColors.Dark.toHexJson().keys
        val parsed = colors.filterKeys { it in known }.mapNotNull { (key, value) ->
            val hex = (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            if (hex == null || !hexColor.matches(hex)) null
            else key to JsonPrimitive(hex.removePrefix("#").toLong(16) or 0xFF000000)
        }.toMap()
        if (parsed.isEmpty()) return null
        return json.decodeFromJsonElement(CustomThemeColors.serializer(), JsonObject(parsed))
    }
}
