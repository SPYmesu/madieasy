package su.spyme.madieasy.analytics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import su.spyme.madieasy.di.AppDependencies

/**
 * Возвращает [CoroutineExceptionHandler], который отправляет
 * неперехваченные ошибки корутин в
 * [AppDependencies.analytics.error]. Удобно навесить на
 * `viewModelScope.launch` в ViewModel'ях, где ошибки сейчас тонут
 * в блоках `try { ... } catch (_: Exception) { }`.
 *
 * CancellationException игнорируем — это нормальная ситуация, когда
 * экран ушёл из back stack посреди загрузки.
 */
fun analyticsExceptionHandler(screen: String): CoroutineExceptionHandler =
    CoroutineExceptionHandler { _, error ->
        if (error is CancellationException) return@CoroutineExceptionHandler
        runCatching {
            AppDependencies.analytics.error(error, screen = screen)
        }
    }

/** Хелпер: разово отправить событие из не-композабельного кода. */
fun track(name: String, screen: String? = null, extra: Map<String, JsonElement>? = null) {
    runCatching { AppDependencies.analytics.event(name = name, screen = screen, extra = extra) }
}

/**
 * Композабельный side-effect: при первом монтировании композиции шлёт
 * событие `screen_view`. Вставляется в самое начало каждого экрана.
 */
@Composable
fun TrackScreenView(screen: String) {
    LaunchedEffect(screen) {
        runCatching {
            AppDependencies.analytics.event(name = "screen_view", screen = screen)
        }
    }
}

/** Сокращение для `mapOf("k" to JsonPrimitive("v"))`. */
fun extraOf(vararg pairs: Pair<String, Any?>): Map<String, JsonElement> = buildMap {
    for ((k, v) in pairs) {
        if (v == null) continue
        put(k, when (v) {
            is JsonElement -> v
            is Number -> JsonPrimitive(v)
            is Boolean -> JsonPrimitive(v)
            else -> JsonPrimitive(v.toString())
        })
    }
}
