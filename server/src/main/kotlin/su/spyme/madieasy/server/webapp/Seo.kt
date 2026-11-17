package su.spyme.madieasy.server.webapp

import io.ktor.http.ContentType
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.request.host
import io.ktor.server.request.uri
import io.ktor.server.response.header
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

/**
 * Имя, под которым сайт должен быть в поиске. Остальные имена той же копии
 * (madieasy.spyme.su — его ждут мобилка, бот и VK; madieasy.ru; прямые адреса)
 * отвечают как обычно, но с `noindex`, чтобы не плодить дубли.
 */
const val SITE_HOST = "madieasy.ru"
internal const val SITE_URL = "https://$SITE_HOST"

/** Страницы для sitemap.xml, пути от корня сайта. */
private val SITEMAP_PATHS = listOf("/", "/promo/", "/history/", "/android/", "/ios/")

val SiteHost = createApplicationPlugin("SiteHost") {
    onCall { call ->
        when (call.request.host()) {
            SITE_HOST -> Unit
            "www.$SITE_HOST" -> call.respondRedirect(SITE_URL + call.request.uri, permanent = true)
            else -> call.response.header("X-Robots-Tag", "noindex")
        }
    }
}

/** [pages] — адреса страниц, которые появляются и исчезают вместе с данными. */
fun Route.seoRoutes(pages: suspend () -> List<String>) {
    // Одинаковый для всех имён: дубли закрывает X-Robots-Tag, а Disallow
    // спрятал бы его от робота, и уже попавшие в поиск адреса там бы застряли.
    // Исключение – /?startapp=…: это та же главная (canonical на /), в индекс
    // не попадала, а робот находил сотни таких ссылок на страницах /raspisanie.
    get("/robots.txt") {
        call.respondText(
            "User-agent: *\nAllow: /\nDisallow: /*?startapp=\n\nSitemap: $SITE_URL/sitemap.xml\n",
            ContentType.Text.Plain,
        )
    }
    get("/sitemap.xml") {
        call.respondText(sitemap(SITEMAP_PATHS + pages()), ContentType.Application.Xml)
    }
    // Лендинг ссылается на картинки относительными путями — без слэша они
    // ушли бы в корень. Короткий адрес /promo раздаёт бот.
    get("/promo") { call.respondRedirect("/promo/", permanent = true) }
    get("/android") { call.respondRedirect("/android/", permanent = true) }
    get("/ios") { call.respondRedirect("/ios/", permanent = true) }
    get("/history") { call.respondRedirect("/history/", permanent = true) }
}

internal fun sitemap(paths: List<String>): String = buildString {
    append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
    append("""<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">""").append('\n')
    for (p in paths) append("  <url><loc>").append(SITE_URL).append(p).append("</loc></url>\n")
    append("</urlset>\n")
}
