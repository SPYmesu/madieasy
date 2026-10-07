package su.spyme.madieasy.server.service

import kotlinx.datetime.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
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
}
