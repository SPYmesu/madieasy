package su.spyme.madieasy.di

import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logging
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.encodeURLParameter
import io.ktor.http.isSuccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import su.spyme.madieasy.BuildInfo
import su.spyme.madieasy.createDataStore
import su.spyme.madieasy.createHttpClient
import su.spyme.madieasy.data.analytics.AnalyticsClient
import su.spyme.madieasy.data.model.Ratings
import su.spyme.madieasy.data.model.Retake
import su.spyme.madieasy.data.model.RoomOccupancy
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.data.network.ReserveApi
import su.spyme.madieasy.data.repository.CalendarRepository
import su.spyme.madieasy.data.repository.CurriculumRepository
import su.spyme.madieasy.data.repository.FavoriteGroupRepository
import su.spyme.madieasy.data.repository.FavoriteTeacherRepository
import su.spyme.madieasy.data.repository.NoteRepository
import su.spyme.madieasy.data.repository.PinRepository
import su.spyme.madieasy.data.repository.ScheduleRepository
import su.spyme.madieasy.data.repository.SettingsRepository
import su.spyme.madieasy.data.repository.TeacherRepository
import su.spyme.madieasy.data.repository.ZaochRepository
import su.spyme.madieasy.getPlatformName
import su.spyme.madieasy.platformShortName

object AppDependencies {
    // Прод-хост нашего бэкенда. НЕ путать с BuildInfo.NAV_WEBAPP_URL —
    // тот берётся из local.properties (nav.url) и в дебаге указывает на
    // локальный dev-сервер для indoor-навигации. Аналитика и заочная
    // статика должны ходить на реальный прод независимо от этого.
    private const val PROD_BASE_URL = "https://madieasy.spyme.su"

    private val dataStore by lazy { createDataStore() }

    private val httpClient by lazy {
        createHttpClient {
            // Прокидываем сетевые ошибки (connect, TLS) и события запрос/ответ
            // через SLF4J. На Android slf4j-android уводит их в logcat под
            // тегом "io.ktor.client.HttpClient", на iOS их подхватывает
            // NSLog. Уровень INFO — пишем URL, статус и тайминги, без тел.
            install(Logging) {
                level = LogLevel.INFO
            }
            // Сайт МАДИ при сбое принимает соединение и молчит: без потолка
            // Android ждал 10 с, iOS — минуту, прежде чем перейти на резерв.
            // Таймаут сокета — пауза между пакетами, большие загрузки не рвёт.
            install(HttpTimeout) {
                connectTimeoutMillis = 5_000
                socketTimeoutMillis = 8_000
            }
        }
    }

    private val madiApi by lazy { MadiApi(httpClient) }

    /** Наш сервер — резерв, когда сайт МАДИ не отвечает. */
    val reserveApi by lazy { ReserveApi(httpClient, PROD_BASE_URL) }

    val scheduleRepository by lazy { ScheduleRepository(madiApi, dataStore, reserveApi) }

    val settingsRepository by lazy { SettingsRepository(dataStore) }

    val calendarRepository by lazy { CalendarRepository(madiApi, dataStore, reserveApi) }

    val curriculumRepository by lazy { CurriculumRepository(madiApi, dataStore, reserveApi) }

    val pinRepository by lazy { PinRepository(dataStore) }

    val noteRepository by lazy { NoteRepository(dataStore) }

    val teacherRepository by lazy { TeacherRepository(madiApi, reserveApi) }

    // Заочка — статика с прода (не с nav.url, который в дебаге локальный).
    val zaochRepository by lazy { ZaochRepository(httpClient, PROD_BASE_URL) }

    val favoriteGroupRepository by lazy { FavoriteGroupRepository(dataStore) }
    val favoriteTeacherRepository by lazy { FavoriteTeacherRepository(dataStore) }

    private val _navAvailable = MutableStateFlow(false)

    /**
     * Доступна ли indoor-навигация. Рантайм-гейт: пока бэкенд
     * (NAV_WEBAPP_URL) не отдаёт каталог корпусов, вся nav-UI (стрелки
     * «как пройти» в расписании/экзаменах, кнопка в поиске аудиторий,
     * экран маршрута) скрыта. Включится сама, без релиза приложения, как
     * только сервер начнёт отдавать данные навигации.
     */
    val navAvailable: StateFlow<Boolean> = _navAvailable

    /** Столько же ждёт проба навигации в webapp (main.js). */
    private val NAV_PROBE_TIMEOUT_MS = 3_000L

    /**
     * Пробует навигацию, пока она не ответит. Зовётся при старте из App.kt.
     * Одна проба на медленном старте или в метро гасила nav-UI до
     * перезапуска приложения, поэтому повторяем с паузой до минуты.
     */
    suspend fun awaitNavAvailability() {
        var pause = 5_000L
        while (true) {
            refreshNavAvailability()
            if (_navAvailable.value) return
            delay(pause)
            pause = (pause * 2).coerceAtMost(60_000L)
        }
    }

    private val _navRooms = MutableStateFlow<Map<String, Boolean>>(emptyMap())

    /** Есть ли кабинет на схемах навигации. Нет ключа — сервер ещё не спрашивали. */
    val navRooms: StateFlow<Map<String, Boolean>> = _navRooms

    // Плашки кабинетов просят проверку по одной, а уходит она пачкой:
    // запросы, пришедшие за короткое окно, копятся здесь. Всё на главном
    // потоке — зовут из композиции, гонок нет.
    private val navScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val pendingRooms = mutableSetOf<String>()
    private val askedRooms = mutableSetOf<String>()

    /** Ставит [room] в очередь проверки «есть ли на схемах», если её ещё не спрашивали. */
    fun requestNavRoom(room: String) {
        if (!askedRooms.add(room)) return
        val first = pendingRooms.isEmpty()
        pendingRooms += room
        if (first) navScope.launch {
            delay(50)
            val batch = pendingRooms.toList()
            pendingRooms.clear()
            val known = runCatching {
                val url = BuildInfo.NAV_WEBAPP_URL.trimEnd('/') + "/api/navigation/known?client=web" +
                    batch.joinToString("") { "&room=" + it.encodeURLParameter() }
                val resp = httpClient.get(url)
                if (!resp.status.isSuccess()) error("HTTP ${resp.status}")
                Json.parseToJsonElement(resp.bodyAsText()).jsonArray.map { it.jsonPrimitive.content }.toSet()
            }.getOrElse {
                // Не ответил — спросим снова при следующей отрисовке.
                askedRooms -= batch.toSet()
                return@launch
            }
            _navRooms.value = _navRooms.value + batch.associateWith { it in known }
        }
    }

    /**
     * Занятость аудиторий по всему МАДИ с нашего сервера. null — сервер не
     * ответил или ещё собирает данные после перезапуска.
     */
    suspend fun searchRooms(query: String): List<RoomOccupancy>? = runCatching {
        val url = BuildInfo.NAV_WEBAPP_URL.trimEnd('/') + "/api/rooms/search?q=" + query.encodeURLParameter()
        val resp = httpClient.get(url)
        if (!resp.status.isSuccess()) return null
        lenientJson.decodeFromString<List<RoomOccupancy>>(resp.bodyAsText())
    }.getOrNull()

    /** Рейтинги за [days] дней с прода. null — сервер не ответил. */
    suspend fun ratings(days: Int): Ratings? = runCatching {
        val resp = httpClient.get("$PROD_BASE_URL/api/ratings?days=$days")
        if (!resp.status.isSuccess()) return null
        lenientJson.decodeFromString<Ratings>(resp.bodyAsText())
    }.getOrNull()

    /** Кафедры предмета, у которых есть «Материалы кафедр». Пусто — нет или сервер не ответил. */
    suspend fun materialKafedras(subject: String): List<String> = runCatching {
        val resp = httpClient.get("$PROD_BASE_URL/api/materials/subject?name=" + subject.encodeURLParameter())
        if (!resp.status.isSuccess()) return emptyList()
        Json.parseToJsonElement(resp.bodyAsText()).jsonArray.map { it.jsonObject.getValue("kafedra").jsonPrimitive.content }
    }.getOrDefault(emptyList())

    /** Будущие пересдачи группы или преподавателя из графиков МАДИ. Пусто – пересдач нет, null – сервер не ответил или график недоступен (503). */
    suspend fun retakes(group: String? = null, teacher: String? = null): List<Retake>? = runCatching {
        val query = listOfNotNull(group?.let { "group=" + it.encodeURLParameter() }, teacher?.let { "teacher=" + it.encodeURLParameter() })
        val resp = httpClient.get("$PROD_BASE_URL/api/retakes?" + query.joinToString("&"))
        if (!resp.status.isSuccess()) return null
        lenientJson.decodeFromString<List<Retake>>(resp.bodyAsText())
    }.getOrNull()

    private val lenientJson = Json { ignoreUnknownKeys = true }

    private suspend fun refreshNavAvailability() {
        // Тот же трёхсекундный потолок, что и у пробы в webapp: проба
        // висит на старте приложения, и зависший запрос задерживал бы его
        // сколько угодно долго.
        _navAvailable.value = withTimeoutOrNull(NAV_PROBE_TIMEOUT_MS) {
            runCatching {
                // Метка client=web обязательна: пока навигация в демо-фазе,
                // сервер отдаёт каталог только с ней, а без неё проба всегда
                // получала 404 и nav-UI в приложении не включался никогда.
                val url = BuildInfo.NAV_WEBAPP_URL.trimEnd('/') +
                    "/api/navigation/buildings?client=web"
                val resp = httpClient.get(url)
                resp.status.isSuccess() &&
                    Json.parseToJsonElement(resp.bodyAsText()).jsonArray.isNotEmpty()
            }.getOrDefault(false)
        } ?: false
    }

    /**
     * Клиент аналитики. Создаётся при первом обращении. Внутри короткий
     * runBlocking, чтобы из DataStore вытащить anonymousId и состояние
     * shareAnalytics — это всего пара ключей и происходит один раз за
     * жизнь процесса. После этого клиент готов, и его можно использовать
     * в хэндлере uncaught-исключений на обеих платформах.
     */
    val analytics: AnalyticsClient by lazy {
        val (anonymousId, enabled) = runBlocking {
            settingsRepository.getOrCreateAnonymousId() to settingsRepository.getShareAnalytics()
        }
        AnalyticsClient(
            httpClient = httpClient,
            endpoint = "$PROD_BASE_URL/api/_events",
            app = platformShortName(),
            appVersion = BuildInfo.VERSION_NAME,
            buildNumber = BuildInfo.BUILD_NUMBER,
            platform = getPlatformName(),
            anonymousId = anonymousId,
            initiallyEnabled = enabled,
        )
    }
}
