package su.spyme.madieasy.data.parser

import com.fleeksoft.ksoup.Ksoup

object ZaochParser {

    fun parseIframeUrl(html: String): String? {
        val doc = Ksoup.parse(html)
        val iframe = doc.selectFirst("iframe") ?: return null
        val src = iframe.attr("src").trim()
        return src.ifEmpty { null }
    }
}
