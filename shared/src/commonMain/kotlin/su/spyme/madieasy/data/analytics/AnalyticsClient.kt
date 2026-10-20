package su.spyme.madieasy.data.analytics

import io.ktor.client.HttpClient
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile
import kotlinx.datetime.Clock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Клиент пакетной телеметрии. Используется мобильным приложением и (в
 * виде JS-зеркала) WebApp'ом для отправки анонимных событий и ошибок
 * на сервер в `/api/_events`. На сервере данные дополнительно
 * проверяются и помечаются метаданными.
 *
 * Как устроено:
 * - **Очередь только в памяти.** Нет сети — события теряются. Хранить
 *   их на диске не стали: единственный сценарий потерь — «у телефона
 *   нет интернета прямо сейчас». Доставить их через час не даст
 *   ничего ценного, а сложности с дисковым IO в `:shared` лишние.
 * - **Очередь ограничена** (100 событий). При переполнении выкидываем
 *   самое старое — чтобы баг с циклическим логированием за минуту не
 *   съел всю память.
 * - **Когда отправляем:** по таймеру (раз в 30 секунд, пока есть что
 *   отправлять), при накоплении 50 событий, или принудительно через
 *   `flushNow()` (например, когда приложение уходит в фон).
 * - **При opt-out очередь сбрасывается.** Если пользователь в
 *   настройках выключил аналитику, то отправлять то, что лежало в
 *   очереди до этого момента, было бы нечестно — поэтому просто
 *   дропаем.
 *
 * HttpClient передаётся снаружи: в `:shared` уже есть один — для
 * MadiApi, его и переиспользуем. Создатели (мобилка и WebApp) ставят
 * `expectSuccess = false` — нам не важны детали ответа, важно только,
 * что вызов в принципе вернулся.
 */
class AnalyticsClient(
    private val httpClient: HttpClient,
    private val endpoint: String,
    private val app: String,
    private val appVersion: String,
    private val buildNumber: String,
    private val platform: String,
    /** Нужен и webapp в WebView приложения: он считает человека тем же id. */
    val anonymousId: String,
    initiallyEnabled: Boolean = true,
) {
    companion object {
        const val MAX_QUEUE = 100
        const val FLUSH_THRESHOLD = 50
        const val FLUSH_INTERVAL_MS = 30_000L
        const val MAX_BATCH_SIZE = 50

        private const val MAX_MSG = 1024
        private const val MAX_STACK = 4096
        private const val MAX_CONTACT = 100

        /** Имя события формы «Сообщить об ошибке» — то же, что знает сервер. */
        const val BUG_REPORT_EVENT = "bug_report"
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private val queue = ArrayDeque<AnalyticsEvent>()

    @Volatile private var enabled: Boolean = initiallyEnabled

    /** Сюда «звякаем», когда в очереди стало больше [FLUSH_THRESHOLD] событий или позвали `flushNow()`. */
    private val flushTrigger = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch {
            while (isActive) {
                // Просыпаемся либо когда сработал порог (канал CONFLATED
                // схлопывает пачку сигналов в одно пробуждение), либо
                // когда прошло 30 секунд.
                withTimeoutOrNull(FLUSH_INTERVAL_MS) { flushTrigger.receive() }
                runCatching { flushNow() }
            }
        }
    }

    private fun base(kind: String, screen: String?) = AnalyticsEvent(
        kind = kind,
        app = app,
        appVersion = appVersion,
        buildNumber = buildNumber,
        platform = platform,
        anonymousId = anonymousId,
        ts = Clock.System.now().toEpochMilliseconds(),
        screen = screen,
    )

    fun event(name: String, screen: String? = null, extra: Map<String, JsonElement>? = null) {
        if (!enabled) return
        enqueue(
            base("event", screen).copy(
                name = name,
                extra = extra?.takeIf { it.isNotEmpty() }?.let { JsonObject(it) },
            )
        )
    }

    fun error(error: Throwable, screen: String? = null, extra: Map<String, JsonElement>? = null) {
        if (!enabled) return
        enqueue(errorEvent(error, screen, extra))
    }

    /**
     * Краш одной строкой JSON. Обработчик падения пишет её в файл синхронно:
     * сеть в умирающем процессе не успевает, а очередь в памяти умирает
     * вместе с ним. Отправляет [enqueueSaved] при следующем запуске.
     */
    fun crashRecord(error: Throwable, screen: String?): String? =
        if (!enabled) null else json.encodeToString(AnalyticsEvent.serializer(), errorEvent(error, screen, null))

    /** Краш прошлого запуска из [crashRecord] — в очередь с исходным временем и сразу на отправку. */
    fun enqueueSaved(record: String) {
        if (!enabled) return
        val event = runCatching { json.decodeFromString(AnalyticsEvent.serializer(), record) }.getOrNull() ?: return
        enqueue(event)
        flushTrigger.trySend(Unit)
    }

    private fun errorEvent(error: Throwable, screen: String?, extra: Map<String, JsonElement>?): AnalyticsEvent {
        // На Kotlin/Native для анонимных лямбд `simpleName` бывает null.
        // Сначала пробуем qualifiedName, потом simpleName, в крайнем
        // случае — берём начало toString() до двоеточия.
        val errorClass = error::class.qualifiedName
            ?: error::class.simpleName
            ?: error.toString().substringBefore(':').ifEmpty { "Unknown" }
        return base("error", screen).copy(
            errorClass = errorClass.take(80),
            errorMessage = error.message?.take(MAX_MSG),
            stackTrace = error.stackTraceToString().take(MAX_STACK),
            extra = extra?.takeIf { it.isNotEmpty() }?.let { JsonObject(it) },
        )
    }

    /**
     * Критические секции очереди короткие и не приостанавливаются, поэтому
     * вместо `withLock` ждём замок активно: так `event()` и `disable()`
     * меняют очередь до возврата, и следующий `flushNow()` уже её видит.
     */
    private inline fun <T> locked(block: () -> T): T {
        while (!mutex.tryLock()) { /* занято на доли микросекунды */ }
        try {
            return block()
        } finally {
            mutex.unlock()
        }
    }

    private fun enqueue(e: AnalyticsEvent) {
        val needFlush = locked {
            if (queue.size >= MAX_QUEUE) queue.removeFirst()
            queue.add(e)
            queue.size >= FLUSH_THRESHOLD
        }
        if (needFlush) flushTrigger.trySend(Unit)
    }

    /**
     * Отправляет очередь одним HTTP POST. Безопасно звать сколько угодно
     * раз — если очередь пуста, это no-op. При сетевой ошибке батч
     * молча теряется: возвращать события обратно в очередь нельзя —
     * на длительном падении сети это превратится в бесконечный цикл.
     * Зовут эту функцию и таймер/порог-loop внутри клиента, и снаружи —
     * когда понятно, что момент подходящий (например, `onPause()`
     * приложения).
     */
    suspend fun flushNow() {
        val batch = locked { List(minOf(queue.size, MAX_BATCH_SIZE)) { queue.removeFirst() } }
        if (batch.isEmpty()) return
        send(batch)
    }

    /** POST пачки событий; `true` — сервер ответил 2xx. */
    private suspend fun send(batch: List<AnalyticsEvent>): Boolean = runCatching {
        httpClient.post(endpoint) {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(ListSerializer(AnalyticsEvent.serializer()), batch))
        }.status.value in 200..299
    }.getOrDefault(false)

    /**
     * Отправляет отчёт формы «Сообщить об ошибке» — сразу и мимо
     * очереди, чтобы сказать человеку, дошло или нет. Уходит и при
     * выключенной аналитике: это осознанное действие, и кроме текста с
     * приложенной диагностикой мы ничего не отправляем.
     *
     * Текст обращения кладём в `errorMessage` (в Loki он становится
     * строкой лога), снимок состояния — в `stackTrace`: сервер хранит
     * его для события `bug_report` так же, как стектрейс у ошибки.
     */
    suspend fun reportBug(text: String, diagnostics: String?, screen: String? = null, contact: String? = null): Boolean {
        val record = base("event", screen).copy(
            name = BUG_REPORT_EVENT,
            errorMessage = text.take(MAX_MSG),
            stackTrace = diagnostics?.take(MAX_STACK),
            // Контакт человек оставляет сам, чтобы ему ответили.
            extra = contact?.takeIf { it.isNotBlank() }
                ?.let { JsonObject(mapOf("contact" to JsonPrimitive(it.take(MAX_CONTACT)))) },
        )
        return send(listOf(record))
    }

    /** Opt-out: перестаём принимать новые события и выкидываем всё, что было в очереди. */
    fun disable() {
        enabled = false
        locked { queue.clear() }
    }

    /** Opt-in (или возврат после opt-out). */
    fun enable() {
        enabled = true
    }

    fun isEnabled(): Boolean = enabled
}

