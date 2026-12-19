package su.spyme.madieasy.data.link

import su.spyme.madieasy.data.model.ScheduleSubject
import su.spyme.madieasy.data.model.Teacher
import su.spyme.madieasy.data.model.mergeTeachers
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ShareLinkTest {
    private val exKey = "Аббасов Эльшан Магеррам оглы (Электротехники)"

    // Те же токены в webapp/tests/share-link.test.js: приложение и сайт собирают и читают одинаково.
    private val golden = listOf(
        ShareLink.Teacher.of(2162, null) to "/link/prep/AfMQISGp",
        ShareLink.Teacher.of(-1, exKey) to "/link/prep/AQDMCBcfeHdS",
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
        assertNull(parseShareLink(ShareLink.Route("", "").url("")))
        // Пути – как у share-link.js и маршрута сервера: один слэш на конце, не больше.
        assertEquals(ShareLink.Kb(123), parseShareLink("/link/kb/BHtpRDs/"))
        assertNull(parseShareLink("/link/kb/BHtpRDs//"))
        // Неразрывные пробелы режутся как в JS (`\s`), иначе хеш разошёлся бы с сайтом.
        assertEquals(teacherHash("Иванов Иван Иванович"), teacherHash("Иванов\u00a0Иван\u202fИванович"))
        assertNull(parseShareLink("link/kb/BHtpRDs"))
        // Длина строки сверх Int.MAX_VALUE с верной суммой – null, а не исключение.
        val payload = byteArrayOf(2, -1, -1, -1, -1, 0x0f, 0)
        val token = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(payload + check("nav", payload))
        assertNull(parseShareLink("/link/nav/$token"))
    }

    @Test
    fun `преподаватель ищется по id, а без очного – по заочному ключу`() {
        val teachers = listOf(
            ScheduleSubject.Teacher("Иванов", fullTimeId = 2162, fullTimeName = "Иванов И.И."),
            ScheduleSubject.Teacher("Аббасов", extramuralKey = exKey),
        )
        assertEquals("Иванов", (parseShareLink(golden[0].second) as ShareLink.Teacher).find(teachers)?.displayName)
        assertEquals("Аббасов", (parseShareLink(golden[1].second) as ShareLink.Teacher).find(teachers)?.displayName)
        // Кафедра в скобках сменилась (новый семестр, другой ключ при объединении) – ссылка та же.
        val moved = listOf(ScheduleSubject.Teacher("Аббасов", extramuralKey = "Аббасов Эльшан Магеррам оглы (Физики)"))
        assertEquals("Аббасов", ShareLink.Teacher.of(null, exKey).find(moved)?.displayName)
        // Однофамильцы с теми же инициалами в объединённом списке не схлопываются: ссылка на каждого открывается.
        val namesakes = mergeTeachers(listOf(Teacher(101, "Иванов И.И."), Teacher(205, "Иванов И.И.")), emptyList())
        assertEquals(101, ShareLink.Teacher.of(101, null).find(namesakes)?.fullTimeId)
        assertEquals(205, ShareLink.Teacher.of(205, null).find(namesakes)?.fullTimeId)
        // Ссылка по хешу – к тому, у кого заочный ключ, а не к однофамильцу с тем же коротким именем.
        val withEx = mergeTeachers(listOf(Teacher(101, "Иванов И.И."), Teacher(205, "Иванов И.И.")), listOf("Иванов Иван Иванович (Каф)"))
        assertEquals(101, ShareLink.Teacher.of(null, "Иванов Иван Иванович (Каф)").find(withEx)?.fullTimeId)
    }
}
