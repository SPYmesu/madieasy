package su.spyme.madieasy.server.tools

import kotlinx.coroutines.runBlocking
import su.spyme.madieasy.data.network.MadiApi
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import su.spyme.madieasy.server.cache.CacheService
import su.spyme.madieasy.server.navigation.AliasResolver
import su.spyme.madieasy.server.navigation.DataLoader
import su.spyme.madieasy.server.service.HttpClientFactory
import su.spyme.madieasy.server.service.MadiService
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Запускается gradle-таском `:server:dumpRoomNames`.
 *
 * Качает расписания всех групп МАДИ, собирает уникальные значения
 * `lesson.room`, прогоняет каждое через [AliasResolver] и пишет три
 * файла с разбивкой:
 *
 *   args[0]/found.txt              — кабинеты, для которых узел в графе уже есть.
 *   args[0]/pattern-missing.txt    — каноничные имена без узла в графе («куда дорисовать план»).
 *   args[0]/unresolved.txt         — то, что не сматчилось ни pattern-ом, ни lookup-ом — это
 *                                    кандидаты для `aliases.json` (именные кабинеты, опечатки,
 *                                    кабинеты ещё не оттрассированных корпусов).
 *
 * Источник навигационных данных — `NAV_DATA_DIR` (как и у самого сервера);
 * если не задан — берётся тестовая фикстура из classpath.
 */
fun main(args: Array<String>) {
    val outDir = File(args.firstOrNull() ?: "room-inventory")
    outDir.mkdirs()

    val httpClient = HttpClientFactory.create()
    val cache = CacheService(SimpleMeterRegistry())
    val service = MadiService(MadiApi(httpClient), cache, SimpleMeterRegistry())

    val navDataDirEnv = System.getenv("NAV_DATA_DIR")
    val navData = if (navDataDirEnv != null) {
        DataLoader.fromDirectory(File(navDataDirEnv))
    } else {
        println("NAV_DATA_DIR не задан — резолвер работает на тестовой фикстуре")
        DataLoader.fromClasspath("navigation")
    }
    val resolver = AliasResolver(navData.graph)

    val roomCounts = ConcurrentHashMap<String, Int>()
    val skipped = mutableListOf<Pair<Int, String>>()

    runBlocking {
        val groups = service.getGroups()
        println("Групп: ${groups.size}")
        for ((idx, group) in groups.withIndex()) {
            if (idx % 50 == 0) println("  обработано $idx/${groups.size}")
            try {
                val schedule = service.getSchedule(group.id)
                for (day in schedule.days) {
                    for (lesson in day.lessons) {
                        if (lesson.room.isBlank()) continue
                        for (room in splitMulti(lesson.room)) {
                            roomCounts.merge(room, 1) { a, b -> a + b }
                        }
                    }
                }
            } catch (e: Exception) {
                skipped += group.id to (e.message ?: e::class.simpleName.orEmpty())
            }
        }
        httpClient.close()
    }

    println("Уникальных строк lesson.room: ${roomCounts.size}")
    if (skipped.isNotEmpty()) {
        println("Не получилось загрузить ${skipped.size} групп — записал в skipped.txt")
        File(outDir, "skipped.txt").writeText(
            skipped.joinToString("\n") { "${it.first}\t${it.second}" }
        )
    }

    val found = mutableListOf<Pair<String, Int>>()
    val patternMissing = mutableListOf<Triple<String, Int, String>>()
    val unresolved = mutableListOf<Pair<String, Int>>()

    for ((room, count) in roomCounts.entries.sortedByDescending { it.value }) {
        when (val out = resolver.resolve(room)) {
            is AliasResolver.Outcome.Found -> found += room to count
            is AliasResolver.Outcome.PatternMatchedButMissing -> patternMissing += Triple(room, count, out.expectedId)
            AliasResolver.Outcome.Unresolved -> unresolved += room to count
        }
    }

    println("  found:           ${found.size}")
    println("  pattern-missing: ${patternMissing.size}")
    println("  unresolved:      ${unresolved.size}")

    File(outDir, "found.txt").writeText(
        found.joinToString("\n") { "${it.second}\t${it.first}" } + "\n"
    )
    File(outDir, "pattern-missing.txt").writeText(
        patternMissing.joinToString("\n") { "${it.second}\t${it.first}\t→ ${it.third}" } + "\n"
    )
    File(outDir, "unresolved.txt").writeText(
        unresolved.joinToString("\n") { "${it.second}\t${it.first}" } + "\n"
    )

    println("Результат записан в ${outDir.absolutePath}/")
}

private fun splitMulti(raw: String): List<String> =
    raw.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
