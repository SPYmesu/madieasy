package su.spyme.madieasy.data.link

import su.spyme.madieasy.data.model.ScheduleSubject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ShareLinkTest {
    private val exKey = "Аббасов Эльшан Магеррам оглы (Электротехники)"

    // Те же токены в webapp/tests/share-link.test.js: приложение и сайт собирают и читают одинаково.
    private val golden = listOf(
        ShareLink.Teacher.of(2162, null) to "/link/prep/AfMQISGp",
        ShareLink.Teacher.of(-1, exKey) to "/link/prep/AQCmgtQHKu_X",
        ShareLink.Route("room-101-glk", "Актовый", ref = "nav-qr") to "/link/nav/Awxyb29tLTEwMS1nbGsO0JDQutGC0L7QstGL0Lm_Yuk",
        ShareLink.Route("", "913н") to "/link/nav/AgAFOTEz0L38U2I",
        ShareLink.Kb(123) to "/link/kb/BHtpRDs",
    )

    @Test
    fun `токены совпадают с сайтом и читаются обратно`() {
        for ((link, path) in golden) {
            assertEquals(SHARE_ORIGIN + path, link.url())
            assertEquals(link, parseShareLink(path))
        }
    }

    @Test
    fun `исправленный токен и чужой вид не открываются`() {
        assertNull(parseShareLink("/link/prep/AfMQISGq"))
        assertNull(parseShareLink("/link/kb/AfMQISGp"))
        assertNull(parseShareLink("/link/kb/BHtpRDt"))
        assertNull(parseShareLink("/link/prep/"))
        assertNull(parseShareLink("/"))
    }

    @Test
    fun `преподаватель ищется по id, а без очного – по заочному ключу`() {
        val teachers = listOf(
            ScheduleSubject.Teacher("Иванов", fullTimeId = 2162, extramuralKey = exKey),
            ScheduleSubject.Teacher("Аббасов", extramuralKey = exKey),
        )
        assertEquals("Иванов", (parseShareLink(golden[0].second) as ShareLink.Teacher).find(teachers)?.displayName)
        assertEquals("Аббасов", (parseShareLink(golden[1].second) as ShareLink.Teacher).find(teachers)?.displayName)
    }
}
