package su.spyme.madieasy.server.navigation

/**
 * Категории полезных точек на планах. `id` — то, что стоит в исходном плане
 * (`poi-<id>-<n>`, см. `tools/nav-align/graph.mjs`) и в поле `category`
 * узла. По [words] поиск предлагает «ближайший» пункт этой категории.
 * [sameBuilding] — «ближайший» ищется только в корпусе отправления: за
 * туалетом в соседний корпус через двор никто не пойдёт.
 */
enum class PoiCategory(val id: String, val title: String, val nearestTitle: String, words: String, val sameBuilding: Boolean = false) {
    FOOD("food", "Автомат с едой", "Ближайший автомат с едой", "еда поесть перекус перекусить снеки снек автомат вендинг food snack vending"),
    COFFEE("coffee", "Кофейный автомат", "Ближайший кофейный автомат", "кофе кофейный автомат coffee"),
    ATM("atm", "Банкомат", "Ближайший банкомат", "банкомат деньги наличные atm cash"),
    WC_M("wc-m", "Туалет (М)", "Ближайший мужской туалет", "туалет уборная санузел wc toilet мужской мужчины м men male", sameBuilding = true),
    WC_F("wc-f", "Туалет (Ж)", "Ближайший женский туалет", "туалет уборная санузел wc toilet женский женщины ж women female", sameBuilding = true),
    CANTEEN("canteen", "Столовая", "Ближайшая столовая", "столовая буфет кафе поесть обед еда canteen cafe"),
    COWORKING("coworking", "Коворкинг", "Ближайший коворкинг", "коворкинг coworking"),
    WARDROBE("wardrobe", "Гардероб", "Ближайший гардероб", "гардероб раздевалка wardrobe cloakroom"),
    LIBRARY("library", "Библиотека", "Ближайшая библиотека", "библиотека library"),
    ;

    private val words = words.split(' ')

    /** Каждое слово запроса — начало какого-то слова категории: «туал м» → мужской туалет. */
    fun matches(query: String): Boolean {
        val tokens = query.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty() || tokens.sumOf { it.length } < 2) return false
        return tokens.all { token -> words.any { it.startsWith(token) } }
    }

    companion object {
        fun byId(id: String?): PoiCategory? = entries.find { it.id == id }
    }
}

/** `to=nearest:wc-m` — ближайшая от «откуда» точка категории. */
const val NEAREST_PREFIX = "nearest:"
