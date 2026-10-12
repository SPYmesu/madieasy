package su.spyme.madieasy.server.ratings

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RatingsServiceTest {

    @Test
    fun equalCountsShareAPlace() {
        val ranked = rank(mapOf("1НТ4" to 5, "2бИТСн3" to 40, "1бМН1" to 5, "1бНК1" to 4, "1бИВТ2" to 11))
        assertEquals(
            listOf("2бИТСн3" to 1, "1бИВТ2" to 2, "1НТ4" to 3, "1бМН1" to 3, "1бНК1" to 5),
            ranked.map { it.name to it.place },
        )
    }

    @Test
    fun readsLokiVectorByLabel() {
        val body = """{"status":"success","data":{"resultType":"vector","result":[
            {"metric":{"plat":"telegram"},"value":[1791813383.591,"107"]},
            {"metric":{"plat":"android"},"value":[1791813383.591,"96"]},
            {"metric":{},"value":[1791813383.591,"3"]}]}}"""
        assertEquals(mapOf("telegram" to 107, "android" to 96), parseLokiVector(body, "plat"))
    }

    @Test
    fun queriesKeepSmokeFilterAndPeriod() {
        val q = groupsQuery(7)
        assertTrue("""anonymousId !~ "(smoke.*|bot|e2e.*)" | groupName != "" [7d]""" in q, q)
        assertTrue(platformsQuery(1).endsWith("""{{ end }}` [1d])))"""), platformsQuery(1))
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
