package su.spyme.madieasy.server.plugins

import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.metrics.micrometer.MicrometerMetrics
import io.micrometer.core.instrument.Meter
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
 * Builds the shared Prometheus registry and attaches the full JVM/system
 * meter binder set. Call once from `main()` so the same registry instance
 * can be threaded into MadiService, CacheService, TelegramBot, and the
 * Ktor MicrometerMetrics plugin — keeping every subsystem reporting into
 * a single `/metrics` exporter.
 */
fun buildMeterRegistry(): PrometheusMeterRegistry {
    val registry = PrometheusMeterRegistry(PrometheusConfig.DEFAULT)

    // Apply percentile histograms + p50/p95/p99 + standard RED buckets to every
    // Timer (MadiService upstream, CacheService loads, bot handlers, future
    // additions). HTTP server timers already get this from MicrometerMetrics,
    // but `registry.timer(...)` calls from app code would otherwise produce
    // count/sum only — no quantiles, no Grafana heatmaps.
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
        // JVM internals — heap/non-heap, GC pauses, threads, JIT, classes
        JvmMemoryMetrics(),
        JvmGcMetrics(),
        JvmThreadMetrics(),
        JvmHeapPressureMetrics(),
        JvmCompilationMetrics(),
        JvmInfoMetrics(),
        ClassLoaderMetrics(),
        // Host / process — CPU, load average, uptime, FDs
        ProcessorMetrics(),
        UptimeMetrics(),
        FileDescriptorMetrics(),
    )
    binders.forEach { it.bindTo(registry) }
    return registry
}

/**
 * Installs the Ktor [MicrometerMetrics] plugin which auto-records
 * `ktor_http_server_requests_seconds` (timer with route/method/status
 * tags) plus the `ktor_http_server_requests_active` gauge.
 */
fun Application.configureMetrics(registry: PrometheusMeterRegistry) {
    install(MicrometerMetrics) {
        this.registry = registry
        // Native histograms for high-resolution percentiles + the standard
        // RED bucket set so Grafana's heatmap panel works out of the box.
        distributionStatisticConfig = DistributionStatisticConfig.Builder()
            .percentilesHistogram(true)
            .percentiles(0.5, 0.95, 0.99)
            .serviceLevelObjectives(
                0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 5.0, 10.0,
            )
            .build()
    }
}
