package su.spyme.madieasy.data.link

import su.spyme.madieasy.data.model.ScheduleSubject
import su.spyme.madieasy.data.model.normalizeTeacherKey
import kotlin.io.encoding.Base64

/** Основное имя сайта: на нём App Links, туда и ведут ссылки «Поделиться». */
const val SHARE_ORIGIN = "https://madieasy.ru"

/**
 * Метки источника для аналитики (`ref`), в ссылке – номером. Номер входит в формат
 * ссылок: новые метки только в конец. Тот же список в webapp/js/share-link.js.
 */
val SHARE_REFS = listOf("", "teacher-share", "nav-share", "nav-qr", "kb-share")

/**
 * Короткая ссылка «Поделиться»: `/link/<вид>/<токен>`. В токене (base64url) только
 * идентификаторы, номер метки `ref` и три байта контрольной суммы: имена и подписи
 * клиент берёт из своих справочников, поэтому подставить в ссылку свой текст нельзя,
 * а исправленный вручную токен не проходит проверку. Зеркало – webapp/js/share-link.js,
 * общие эталонные токены пинят ShareLinkTest и webapp/tests/share-link.test.js.
 */
sealed interface ShareLink {
    val ref: String

    /**
     * Преподаватель: очный id, а у кого его нет – хеш [normalizeTeacherKey] заочного ключа.
     * Хешируем нормализованное имя, а не сырой ключ: кафедра в скобках меняется от семестра
     * к семестру, а при объединении списков ([su.spyme.madieasy.data.model.mergeTeachers])
     * из нескольких сырых ключей человека остаётся любой.
     */
    data class Teacher(val fullTimeId: Int?, val extramuralHash: Int?, override val ref: String = "teacher-share") : ShareLink {
        /** Тот же человек в объединённом списке ([su.spyme.madieasy.data.model.mergeTeachers]). */
        fun find(teachers: List<ScheduleSubject.Teacher>): ScheduleSubject.Teacher? = teachers.firstOrNull {
            if (fullTimeId != null) it.fullTimeId == fullTimeId
            // Хеш собирается только из заочного ключа: сверка с очным именем открыла бы однофамильца.
            else !it.extramuralKey.isNullOrEmpty() && teacherHash(it.extramuralKey) == extramuralHash
        }

        companion object {
            fun of(fullTimeId: Int?, extramuralKey: String?): Teacher {
                // id + 1 в ссылке: Int.MAX_VALUE переполнился бы в 0 («заочный»).
                val id = fullTimeId?.takeIf { it in 0 until Int.MAX_VALUE }
                return Teacher(id, if (id == null) teacherHash(extramuralKey.orEmpty()) else null)
            }
        }
    }

    /** Маршрут навигатора; пустая строка – точка не задана. */
    data class Route(val from: String, val to: String, override val ref: String = "nav-share") : ShareLink

    /** Вопрос базы знаний. */
    data class Kb(val id: Int, override val ref: String = "kb-share") : ShareLink
}

private val TOKEN = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

private val ShareLink.segment: String
    get() = when (this) {
        is ShareLink.Teacher -> "prep"
        is ShareLink.Route -> "nav"
        is ShareLink.Kb -> "kb"
    }

fun ShareLink.url(origin: String = SHARE_ORIGIN): String {
    val out = ArrayList<Byte>()
    out += SHARE_REFS.indexOf(ref).coerceAtLeast(0).toByte()
    when (this) {
        is ShareLink.Teacher -> if (fullTimeId != null) out.varint(fullTimeId + 1) else {
            out.varint(0)
            val h = extramuralHash ?: 0
            for (shift in intArrayOf(24, 16, 8, 0)) out += (h ushr shift).toByte()
        }
        is ShareLink.Route -> for (s in listOf(from, to)) s.encodeToByteArray().let { out.varint(it.size); out.addAll(it.toList()) }
        is ShareLink.Kb -> out.varint(id)
    }
    val payload = out.toByteArray()
    return "${origin.trimEnd('/')}/link/$segment/${TOKEN.encode(payload + check(segment, payload))}"
}

/** Путь `/link/<вид>/<токен>` (query и хэш допустимы) → ссылка; чужой путь и испорченный токен – null. */
fun parseShareLink(path: String): ShareLink? {
    // Как в share-link.js: ровно `/link/<вид>/<токен>`, слэш на конце – не больше одного.
    val clean = path.substringBefore('?').substringBefore('#').removeSuffix("/")
    if (!clean.startsWith("/link/")) return null
    val parts = clean.removePrefix("/").split('/')
    if (parts.size != 3) return null
    val segment = parts[1]
    val bytes = runCatching { TOKEN.decode(parts[2]) }.getOrNull() ?: return null
    // Одна ссылка – одна запись: хвостовые биты base64 не дают вариантов того же токена.
    if (bytes.size < 4 || TOKEN.encode(bytes) != parts[2]) return null
    val payload = bytes.copyOfRange(0, bytes.size - 3)
    if (!check(segment, payload).contentEquals(bytes.copyOfRange(bytes.size - 3, bytes.size))) return null
    val r = Reader(payload)
    // Метка из версии новее этой – просто без атрибуции.
    val ref = SHARE_REFS.getOrElse(r.byte()) { "" }
    val link = when (segment) {
        "prep" -> when (val v = r.varint()) {
            0 -> ShareLink.Teacher(null, (r.byte() shl 24) or (r.byte() shl 16) or (r.byte() shl 8) or r.byte(), ref)
            else -> ShareLink.Teacher(v - 1, null, ref)
        }
        // Маршрут без обеих точек некуда открыть.
        "nav" -> ShareLink.Route(r.string(), r.string(), ref).takeIf { it.from.isNotEmpty() || it.to.isNotEmpty() } ?: return null
        "kb" -> ShareLink.Kb(r.varint(), ref)
        else -> return null
    }
    return link.takeIf { r.done }
}

/** FNV-1a 32 по UTF-8 от [normalizeTeacherKey]: тот же человек при любой кафедре в скобках. */
fun teacherHash(name: String): Int = fnv(normalizeTeacherKey(name).encodeToByteArray())

private fun fnv(bytes: ByteArray): Int {
    var h = 0x811c9dc5.toInt()
    for (b in bytes) h = (h xor (b.toInt() and 0xff)) * 0x01000193
    return h
}

/**
 * Старшие три байта FNV от вида и данных. Не подпись: код открыт, и подделать токен
 * можно, но он всё равно укажет только на существующего преподавателя, точку или вопрос.
 */
internal fun check(segment: String, payload: ByteArray): ByteArray {
    val h = fnv("madieasy:$segment:".encodeToByteArray() + payload)
    return byteArrayOf((h ushr 24).toByte(), (h ushr 16).toByte(), (h ushr 8).toByte())
}

private fun MutableList<Byte>.varint(value: Int) {
    var v = value
    while (v >= 0x80) { add(((v and 0x7f) or 0x80).toByte()); v = v ushr 7 }
    add(v.toByte())
}

private class Reader(private val bytes: ByteArray) {
    private var pos = 0
    private var broken = false
    val done get() = !broken && pos == bytes.size

    fun byte(): Int = if (pos < bytes.size) bytes[pos++].toInt() and 0xff else { broken = true; 0 }

    // Не больше Int.MAX_VALUE: старшие биты пятого байта дали бы отрицательную длину.
    fun varint(): Int {
        var v = 0
        for (shift in 0..28 step 7) {
            val b = byte()
            if (shift == 28 && b > 0x07) break
            v = v or ((b and 0x7f) shl shift)
            if (b and 0x80 == 0) return v
        }
        broken = true
        return 0
    }

    fun string(): String {
        val n = varint()
        if (n > bytes.size - pos) { broken = true; return "" }
        return bytes.decodeToString(pos, pos + n).also { pos += n }
    }
}
