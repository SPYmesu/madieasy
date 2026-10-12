package su.spyme.madieasy.server.ratings

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RatingsServiceTest {

    @Test
    fun equalCountsShareAPlaceWithoutGaps() {
        val ranked = rank(
            mapOf("1НТ4" to 5, "2бИТСн3" to 40, "1бМН1" to 5, "1бНК1" to 4, "1бИВТ2" to 11),
            mapOf("1бНК1" to mapOf("ios" to 2, "android" to 2)),
        )
        assertEquals(
            listOf("2бИТСн3" to 1, "1бИВТ2" to 2, "1НТ4" to 3, "1бМН1" to 3, "1бНК1" to 4),
            ranked.map { it.name to it.place },
        )
        assertEquals(mapOf("ios" to 2, "android" to 2), ranked.last().devices)
        assertEquals(null, ranked.first().devices)
    }

    @Test
    fun readsLokiVectorByLabel() {
        val rows = parseLokiVector("""{"status":"success","data":{"resultType":"vector","result":[
            {"metric":{"groupName":"1бНК1","dev":"ios"},"value":[1791813383.591,"2"]},
            {"metric":{"dev":"android"},"value":[1791813383.591,"96"]},
            {"metric":{},"value":[1791813383.591,"3"]}]}}""")
        assertEquals(mapOf("ios" to 2, "android" to 96), byLabel(rows, "dev"))
        assertEquals(mapOf("1бНК1" to 2), byLabel(rows, "groupName"))
    }

    @Test
    fun queriesKeepSmokeFilterAndPeriod() {
        val q = groupsQuery(7)
        assertTrue("""anonymousId !~ "(smoke.*|bot|e2e.*)" | groupName != "" [7d]""" in q, q)
        assertTrue(groupDevicesQuery(30).startsWith("count by (groupName, dev) (count by (groupName, dev, anonymousId)"))
        assertTrue(devicesQuery(1).endsWith("""{{ end }}` [1d])))"""), devicesQuery(1))
        assertTrue("""hasPrefix "tg-" .anonymousId }}telegram""" in sourcesQuery(1))
    }

    @Test
    fun donorsKeepFileOrderAndSkipComments() {
        val file = File.createTempFile("donors", ".txt").apply {
            deleteOnExit()
            writeText("# комментарий\n\nГруппа 4бТТ\n  Z9_TEST_NONEXISTENT  \n")
        }
        assertEquals(listOf("Группа 4бТТ", "Z9_TEST_NONEXISTENT"), readDonors(file))
        assertEquals(emptyList(), readDonors(File(file.parentFile, "нет-такого-файла.txt")))
    }
}
