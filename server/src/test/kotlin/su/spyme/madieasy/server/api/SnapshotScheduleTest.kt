package su.spyme.madieasy.server.api

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.Instant
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.WeekSchedule
import su.spyme.madieasy.server.cache.CacheService
import su.spyme.madieasy.server.offlineMadi
import su.spyme.madieasy.server.seed
import su.spyme.madieasy.server.service.ScheduleSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals

class SnapshotScheduleTest {

    @Test
    fun `расписание из снимка не достаётся группе, получившей прежний id`() = runBlocking {
        val week = WeekSchedule(days = emptyList())
        val snapshot = ScheduleSnapshot(mapOf(Group(1, "Z9_OLD") to week), Instant.parse("2026-10-12T00:30:00Z"))
        // null – справочник недоступен: сверить не с чем, прежнее расписание лучше ошибки.
        for ((name, expected) in listOf("Z9_OLD" to week, "Z9_NEW" to null, null to week)) {
            val cache = CacheService(SimpleMeterRegistry())
            name?.let { cache.seed("groups", listOf(Group(1, it))) }
            assertEquals(expected, snapshot.scheduleOf(1, offlineMadi(cache)), name)
        }
    }
}
