package su.spyme.madieasy.server.service

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.datetime.Instant
import su.spyme.madieasy.data.model.DaySchedule
import su.spyme.madieasy.data.model.Frequency
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.Lesson
import su.spyme.madieasy.data.model.LessonType
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.server.cache.CacheService
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class RoomIndexTest {

    @Test
    fun nextCrawlIsAtHalfPastThreeMoscowTime() {
        // 03:00 по Москве — до обхода полчаса.
        assertEquals(30.minutes, RoomIndex.untilNight(Instant.parse("2026-10-07T00:00:00Z")))
        // 04:00 по Москве — обход уже был, следующий завтра.
        assertEquals(23.hours + 30.minutes, RoomIndex.untilNight(Instant.parse("2026-10-07T01:00:00Z")))
    }

    @Test
    fun afterRestartAnswersFromSavedSnapshot() {
        val service = MadiService(MadiApi(HttpClientFactory.create(emptyList())), CacheService(SimpleMeterRegistry()), SimpleMeterRegistry())
        val file = Files.createTempDirectory("state").resolve("rooms.json.gz").toFile()
        val lesson = Lesson("09:00-10:30", "Z9_TEST_NONEXISTENT", LessonType.LECTURE, Frequency.WEEKLY, "999z", "Z9_TEST_NONEXISTENT")
        val week = WeekSchedule(listOf(DaySchedule("Понедельник", listOf(lesson))))
        RoomIndex(service, file).save(ScheduleSnapshot(mapOf(Group(1, "Z9_TEST_NONEXISTENT") to week), Instant.parse("2026-10-12T00:30:00Z")))

        val restarted = RoomIndex(service, file)
        assertNull(restarted.search("999z", 5))
        restarted.load()
        assertEquals(listOf("999z"), restarted.search("999z", 5)?.map { it.room })
        assertEquals(week, restarted.snapshot?.groups?.get(Group(1, "Z9_TEST_NONEXISTENT")))
    }
}
