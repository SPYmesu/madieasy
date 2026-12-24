package su.spyme.madieasy.server.webapp

import io.ktor.server.request.path
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.Json
import su.spyme.madieasy.data.link.ShareLink
import su.spyme.madieasy.data.link.parseShareLink
import su.spyme.madieasy.data.model.Teacher
import su.spyme.madieasy.data.model.ZaochIndex
import su.spyme.madieasy.data.model.academicYearStart
import su.spyme.madieasy.data.model.madiToday
import su.spyme.madieasy.data.model.mergeTeachers
import su.spyme.madieasy.data.repository.ZaochRepository
import su.spyme.madieasy.server.kb.KnowledgeService
import su.spyme.madieasy.server.navigation.NavigationService
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.seconds

/** Превью ссылки в мессенджере. */
class LinkPreview(val title: String, val description: String)

/**
 * Короткие ссылки «Поделиться» (`/link/<вид>/<токен>`, [ShareLink]): та же главная
 * webapp, только с превью под ссылку. Экран по пути открывает main.js. Испорченный
 * токен – на главную; не нашли, о ком ссылка, – общее превью сайта. Без лимитера:
 * по QR в корпусе страницу открывает много людей с одного IP, им нужна сама главная.
 * Превью – из кешей и небольшого index.json, и не дольше [PREVIEW_TIMEOUT]: холодный
 * справочник МАДИ не должен держать страницу.
 */
fun Route.shareLinkRoutes(dir: File, preview: suspend (ShareLink) -> LinkPreview?) {
    // Слэш на конце дописывают мессенджеры и люди; парсеры его принимают, маршрут – тоже.
    for (pattern in listOf("/link/{kind}/{token}", "/link/{kind}/{token}/")) get(pattern) {
        val path = call.request.path()
        val link = parseShareLink(path) ?: return@get call.respondRedirect("/")
        val p = runCatching { withTimeoutOrNull(PREVIEW_TIMEOUT) { preview(link) } }.getOrNull()
        call.respondIndex(dir) { html -> p?.let { withPreview(html, it, SITE_URL + path.trimEnd('/')) } ?: html }
    }
}

private val PREVIEW_TIMEOUT = 2.seconds

/** Подписи из тех же справочников, что у клиентов: в токене только идентификаторы. */
suspend fun sharePreview(
    link: ShareLink,
    teachers: suspend () -> List<Teacher>,
    zaochDir: File,
    navigation: NavigationService?,
    knowledge: KnowledgeService,
): LinkPreview? = when (link) {
    is ShareLink.Teacher -> {
        // Справочник МАДИ лёг – заочным хватит локального индекса.
        // Ссылке по id нужен очный список. Заочной (по хешу) – свой срок внутри PREVIEW_TIMEOUT:
        // висящий справочник не должен съесть и заочных.
        val fullTime = try {
            // Срок превью обрывает только ожидание: сама загрузка доживает в фоне и кладёт
            // ответ в кеш, а не прерывается посреди пробы МАДИ.
            // Одна на все превью: при висящем МАДИ каждое открытие QR иначе ставило бы свою.
            val load = synchronized(teachersLoad) {
                teachersLoad.get()?.takeIf { it.isActive } ?: previewLoads.async { teachers() }.also(teachersLoad::set)
            }
            if (link.fullTimeId != null) load.await() else withTimeoutOrNull(1.seconds) { load.await() }.orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        // Индекс недочитан (перезапись при выкладке) – ссылке по id он и не нужен.
        // Чтение и разбор синхронные: в фоне, чтобы PREVIEW_TIMEOUT обрывал и их ожидание.
        val extramural = try {
            previewLoads.async { extramuralTeacherKeys(zaochDir) }.await()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        val all = mergeTeachers(fullTime, extramural, navigation?.teacherFullNames.orEmpty())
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

/** Загрузки справочника, которые превью перестало ждать. */
private val previewLoads = CoroutineScope(SupervisorJob() + Dispatchers.IO)
private val teachersLoad = AtomicReference<Deferred<List<Teacher>>?>(null)

// Превью строится на каждое открытие ссылки, а индекс меняется только при выкладке – держим
// по mtime и учебному году: с 1 сентября прошлогодняя секция устаревает без выкладки.
@Volatile
private var zaochKeys: Pair<Pair<Long, Int>, List<String>>? = null

private fun extramuralTeacherKeys(zaochDir: File): List<String> {
    val file = File(zaochDir, "index.json").takeIf { it.isFile } ?: return emptyList()
    val today = madiToday()
    val version = file.lastModified() to academicYearStart(today)
    zaochKeys?.takeIf { it.first == version }?.let { return it.second }
    val index = zaochJson.decodeFromString<ZaochIndex>(file.readText())
    val keys = index.keysOf(ZaochRepository.ZAOCH_TEACHER_SECTIONS, today)
    zaochKeys = version to keys
    return keys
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
