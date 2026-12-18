package su.spyme.madieasy.server.webapp

import io.ktor.server.request.path
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.serialization.json.Json
import su.spyme.madieasy.data.link.ShareLink
import su.spyme.madieasy.data.link.parseShareLink
import su.spyme.madieasy.data.model.Teacher
import su.spyme.madieasy.data.model.ZaochIndex
import su.spyme.madieasy.data.model.mergeTeachers
import su.spyme.madieasy.data.repository.ZaochRepository
import su.spyme.madieasy.server.kb.KnowledgeService
import su.spyme.madieasy.server.navigation.NavigationService
import java.io.File

/** Превью ссылки в мессенджере. */
class LinkPreview(val title: String, val description: String)

/**
 * Короткие ссылки «Поделиться» (`/link/<вид>/<токен>`, [ShareLink]): та же главная
 * webapp, только с превью под ссылку. Экран по пути открывает main.js. Испорченный
 * токен – на главную; не нашли, о ком ссылка, – общее превью сайта. Превью тянет
 * справочники, поэтому маршрут в Routing.kt за лимитером `share-link`.
 */
fun Route.shareLinkRoutes(dir: File, preview: suspend (ShareLink) -> LinkPreview?) {
    get("/link/{kind}/{token}") {
        val path = call.request.path()
        val link = parseShareLink(path) ?: return@get call.respondRedirect("/")
        val p = runCatching { preview(link) }.getOrNull()
        call.respondIndex(dir) { html -> p?.let { withPreview(html, it, SITE_URL + path) } ?: html }
    }
}

/** Подписи из тех же справочников, что у клиентов: в токене только идентификаторы. */
suspend fun sharePreview(
    link: ShareLink,
    teachers: suspend () -> List<Teacher>,
    zaochDir: File,
    navigation: NavigationService?,
    knowledge: KnowledgeService,
): LinkPreview? = when (link) {
    is ShareLink.Teacher -> {
        val all = mergeTeachers(teachers(), extramuralTeacherKeys(zaochDir), navigation?.teacherFullNames.orEmpty())
        link.find(all)?.let { LinkPreview(it.displayName, "Расписание преподавателя: занятия и экзамены. MadiEasy – расписание МАДИ.") }
    }
    is ShareLink.Route -> {
        // Только имена из графа: строки токена в превью не попадают, иначе любой
        // собрал бы ссылку madieasy.ru с подписью на свой вкус (контрольная сумма не подпись).
        fun name(id: String) = if (id.isEmpty()) "" else navigation?.roomInfo(id)?.room?.displayName
        val from = name(link.from)
        val to = name(link.to)
        val title = when {
            from == null || to == null -> null
            from.isEmpty() -> "Маршрут до $to"
            to.isEmpty() -> "Маршрут от $from"
            else -> "Маршрут: $from → $to"
        }
        title?.let { LinkPreview(it, "Как пройти по корпусам МАДИ – навигатор MadiEasy.") }
    }
    is ShareLink.Kb -> knowledge.entry(link.id)?.let { LinkPreview(it.question, "Ответ из базы знаний MadiEasy.") }
}

private val zaochJson = Json { ignoreUnknownKeys = true }

// ponytail: индекс читается на каждое превью – их открывают боты мессенджеров изредка; кешировать по mtime, если станет заметно
private fun extramuralTeacherKeys(zaochDir: File): List<String> {
    val file = File(zaochDir, "index.json").takeIf { it.isFile } ?: return emptyList()
    val index = zaochJson.decodeFromString<ZaochIndex>(file.readText())
    return index.sections[ZaochRepository.ZAOCH_TEACHER_SECTIONS.first()]?.periods?.values?.flatten()?.distinct().orEmpty()
}

private val PREVIEW_META = Regex("""(<meta (?:property|name)="(og:title|og:description|og:url|description)" content=")[^"]*"""")
private val TITLE = Regex("<title>[^<]*</title>")

/** Заголовок, описание и адрес index.html – под ссылку. */
internal fun withPreview(html: String, p: LinkPreview, url: String): String {
    val values = mapOf("og:title" to p.title, "og:description" to p.description, "description" to p.description, "og:url" to url)
    return PREVIEW_META.replace(TITLE.replace(html) { "<title>${esc(p.title)}</title>" }) { m ->
        m.groupValues[1] + esc(values.getValue(m.groupValues[2])) + "\""
    }
}
