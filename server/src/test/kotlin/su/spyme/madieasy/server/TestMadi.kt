package su.spyme.madieasy.server

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.runBlocking
import su.spyme.madieasy.data.network.MadiApi
import su.spyme.madieasy.server.cache.CacheService
import su.spyme.madieasy.server.service.MadiService
import kotlin.time.Duration.Companion.hours

/**
 * [MadiService], у которого МАДИ недоступен: любой запрос в сеть получает 502.
 * Всё, что нужно тесту, кладётся в [cache] через [seed] заранее.
 */
fun offlineMadi(cache: CacheService = CacheService(SimpleMeterRegistry())): MadiService =
    MadiService(MadiApi(HttpClient(MockEngine { respondError(HttpStatusCode.BadGateway) })), cache, SimpleMeterRegistry())

/** Кладёт готовое значение под ключ кэша [MadiService] (`groups`, `schedule:<id>`, `weekType`…). */
fun <T : Any> CacheService.seed(key: String, value: T) {
    runBlocking { getOrLoad(key, 1.hours) { value } }
}
