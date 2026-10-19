package su.spyme.madieasy.server.plugins

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.hooks.ResponseSent
import io.ktor.server.application.install
import io.ktor.server.metrics.micrometer.MicrometerMetrics
import io.ktor.server.request.contentLength
import io.ktor.server.request.path
import io.micrometer.core.instrument.Meter
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.binder.MeterBinder
import io.micrometer.core.instrument.config.MeterFilter
import io.micrometer.core.instrument.binder.jvm.ClassLoaderMetrics
import io.micrometer.core.instrument.binder.jvm.JvmCompilationMetrics
import io.micrometer.core.instrument.binder.jvm.JvmGcMetrics
import io.micrometer.core.instrument.binder.jvm.JvmHeapPressureMetrics
import io.micrometer.core.instrument.binder.jvm.JvmInfoMetrics
import io.micrometer.core.instrument.binder.jvm.JvmMemoryMetrics
import io.micrometer.core.instrument.binder.jvm.JvmThreadMetrics
import io.micrometer.core.instrument.binder.system.FileDescriptorMetrics
import io.micrometer.core.instrument.binder.system.ProcessorMetrics
import io.micrometer.core.instrument.binder.system.UptimeMetrics
import io.micrometer.core.instrument.distribution.DistributionStatisticConfig
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry

/**
 * Создаёт единый Prometheus-registry и сразу навешивает на него весь
 * стандартный набор JVM/системных binders. Вызывается один раз из
 * `main()` — потом этот же экземпляр пробрасывается в MadiService,
 * CacheService, TelegramBot и Ktor-плагин MicrometerMetrics, чтобы
 * все подсистемы писали метрики в один общий `/metrics`.
 */
fun buildMeterRegistry(): PrometheusMeterRegistry {
    val registry = PrometheusMeterRegistry(PrometheusConfig.DEFAULT)

    // Навешиваем гистограммы с p50/p95/p99 и стандартными RED-бакетами
    // на каждый Timer (запросы к МАДИ, загрузка кэша, хэндлеры бота,
    // что появится потом). У Ktor-таймеров эти настройки идут из плагина
    // MicrometerMetrics, а вот ручные `registry.timer(...)` без этого
    // фильтра дают только count/sum — без квантилей и без heatmap.
    registry.config().meterFilter(object : MeterFilter {
        override fun configure(
            id: Meter.Id,
            config: DistributionStatisticConfig,
        ): DistributionStatisticConfig = if (id.type == Meter.Type.TIMER) {
            DistributionStatisticConfig.Builder()
                .percentilesHistogram(true)
                .percentiles(0.5, 0.95, 0.99)
                .serviceLevelObjectives(
                    0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 5.0, 10.0,
                )
                .build()
                .merge(config)
        } else {
            config
        }
    })

    val binders: List<MeterBinder> = listOf(
        // JVM-внутрянка: heap/non-heap, паузы GC, потоки, JIT, классы.
        JvmMemoryMetrics(),
        JvmGcMetrics(),
        JvmThreadMetrics(),
        JvmHeapPressureMetrics(),
        JvmCompilationMetrics(),
        JvmInfoMetrics(),
        ClassLoaderMetrics(),
        // Хост и процесс: CPU, load average, uptime, дескрипторы файлов.
        ProcessorMetrics(),
        UptimeMetrics(),
        FileDescriptorMetrics(),
    )
    binders.forEach { it.bindTo(registry) }
    return registry
}

/**
 * Подключает Ktor-плагин [MicrometerMetrics] — он сам начинает писать
 * `ktor_http_server_requests_seconds` (таймер с тегами route/method/status)
 * и gauge `ktor_http_server_requests_active`.
 */
fun Application.configureMetrics(registry: PrometheusMeterRegistry) {
    install(MicrometerMetrics) {
        this.registry = registry
        // Гистограммы с высокой точностью по перцентилям и стандартный
        // RED-набор бакетов — чтобы heatmap-панель в Grafana работала
        // «из коробки», без подкручивания запросов.
        distributionStatisticConfig = DistributionStatisticConfig.Builder()
            .percentilesHistogram(true)
            .percentiles(0.5, 0.95, 0.99)
            .serviceLevelObjectives(
                0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 5.0, 10.0,
            )
            .build()
    }
    installHttpBodySizeMetrics(registry)
}

/**
 * Считает размер тел запросов/ответов в `http_request_bytes` и
 * `http_response_bytes` (DistributionSummary с тегом route). У штатного
 * Ktor-плагина этого нет, а данные полезные: помогают планировать
 * нагрузку и ловить ситуации, когда какой-то роут вдруг начал отдавать
 * подозрительно много (например, парсер словил странную страницу МАДИ).
 *
 * Чтобы не плодить кардинальность на id-роутах вроде
 * /api/teacher-schedule/42, лейбл route сворачиваем (см. [routeTag]):
 * получится /api/teacher-schedule.
 */
private fun Application.installHttpBodySizeMetrics(registry: MeterRegistry) {
    val plugin = createApplicationPlugin(name = "HttpBodySizeMetrics") {
        on(ResponseSent) { call ->
            val req = call.request.contentLength() ?: 0L
            if (req > 0) {
                registry.summary("http_request_bytes", "route", routeTag(call)).record(req.toDouble())
            }
            val res = call.response.headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: 0L
            if (res > 0) {
                registry.summary("http_response_bytes", "route", routeTag(call)).record(res.toDouble())
            }
        }
    }
    install(plugin)
}

// Серии Micrometer не удаляются, поэтому в метку не должен попадать произвольный
// путь: 404 сканеров — одной серией, а вне /api второй сегмент — это уже имя
// группы или id преподавателя (/raspisanie/<имя>), берём только первый.
private fun routeTag(call: ApplicationCall): String {
    if (call.response.status() == HttpStatusCode.NotFound) return "404"
    val segments = call.request.path().split('/').filter { it.isNotEmpty() }
    val depth = if (segments.firstOrNull() == "api") 2 else 1
    return segments.take(depth).joinToString("/", prefix = "/")
}
