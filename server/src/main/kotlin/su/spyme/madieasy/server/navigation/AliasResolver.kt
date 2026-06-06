package su.spyme.madieasy.server.navigation

/**
 * Резолвит строку из `Lesson.room` (например, `"302н"`, `"Акт. Зал"`,
 * `"225 (РТФ)"`) в узел графа.
 *
 * Работает в два уровня:
 * 1) **Pattern.** Каноничные кабинеты МАДИ именуются как
 *    `<этаж><NN>[аб]?` (главный корпус), `<этаж><NN>н` (новый),
 *    `<этаж><NN>л` (лабораторный). Из этой схемы id узла выводится
 *    программно — `aliases.json` для пронумерованных кабинетов не
 *    нужен.
 * 2) **Lookup.** Если pattern не сматчился, ищем в индексе имён
 *    (canonicalName + aliases) — это покрывает именные помещения
 *    (актовый зал, спортзал) и опечатки.
 *
 * Если ни pattern, ни lookup не дали результата, пробуем отбросить
 * хвост после пробела или скобки и резолвить заново — это вылавливает
 * варианты вроде `"225 (РТФ)"` → `"225"`.
 *
 * Параллельно с результатом возвращается [Outcome], который различает:
 * успех, валидное каноничное имя без узла (= планная дыра, узел не
 * оттрассирован) и полный фейл.
 */
class AliasResolver(
    private val graph: NavGraph,
) {

    private val pattern = Regex("""^(\d{1,2})(\d{2})([абнл])?$""", RegexOption.IGNORE_CASE)

    fun resolve(raw: String): Outcome {
        if (raw.isBlank()) return Outcome.Unresolved
        // Прямое попадание по id — для случая, когда клиент уже знает
        // стабильный id узла (например, ссылка из QR с `from=room-101-glk`).
        graph.node(raw.trim())?.let { return Outcome.Found(it) }
        return resolveInternal(raw, depth = 0)
    }

    private fun resolveInternal(raw: String, depth: Int): Outcome {
        val n = normalize(raw)

        // 1. Pattern. Если строка похожа на «этаж + кабинет + суффикс»,
        // нам не нужен лookup — id вычисляется детерминированно.
        val byPattern = resolveByPattern(n)
        if (byPattern != null) return byPattern

        // 2. Lookup по индексу имён.
        graph.findBySearchKey(n)?.let { return Outcome.Found(it) }

        // 3. Фолбэк: отбрасываем всё после пробела или скобки и
        // пробуем ещё раз. Глубину ограничиваем, чтобы рекурсия точно
        // завершилась.
        if (depth < 2) {
            val head = n.substringBefore(' ').substringBefore('(').trim()
            if (head.isNotEmpty() && head != n) {
                val again = resolveInternal(head, depth + 1)
                if (again !is Outcome.Unresolved) return again
            }
        }

        return Outcome.Unresolved
    }

    private fun resolveByPattern(normalized: String): Outcome? {
        val m = pattern.matchEntire(normalized) ?: return null
        val (floorRaw, numberRaw, suffix) = m.destructured
        val floor = floorRaw.toInt()

        val building = when (suffix.lowercase()) {
            "н" -> "nk"
            "л" -> "lab"
            "", "а", "б" -> "glk"
            else -> return null
        }
        if (building == "glk" && floor !in 1..5) return null
        if (building == "nk" && floor !in 1..10) return null
        if (building == "lab" && floor !in 1..10) return null

        // Подкабинеты «а»/«б» в id храним латинскими «a»/«b»: иначе
        // URL с кириллицей в id поломается при шаринге через мессенджеры.
        val suffixForId = when (suffix.lowercase()) {
            "а" -> "a"
            "б" -> "b"
            else -> ""
        }
        val shortName = "$floor$numberRaw$suffixForId"
        val nodeId = "room-$shortName-$building"

        val node = graph.node(nodeId)
        return if (node != null && node.kind == NodeKind.ROOM) {
            Outcome.Found(node)
        } else {
            Outcome.PatternMatchedButMissing(nodeId)
        }
    }

    /** Результат резолва. */
    sealed interface Outcome {
        /** Кабинет найден в графе. */
        data class Found(val node: Node) : Outcome

        /**
         * Строка валидна по каноничному шаблону, но соответствующего
         * узла в графе нет — этот этаж/корпус ещё не оттрассирован.
         * Это сигнал «куда дорисовать план», логируется отдельно.
         */
        data class PatternMatchedButMissing(val expectedId: NodeId) : Outcome

        /** Строка не разбирается ни pattern-ом, ни lookup-ом. */
        data object Unresolved : Outcome
    }
}
