package su.spyme.madieasy.analytics

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import su.spyme.madieasy.di.AppDependencies

/**
 * Returns a [CoroutineExceptionHandler] that ships uncaught coroutine errors
 * through [AppDependencies.analytics.error]. Use on `viewModelScope.launch`
 * calls in any ViewModel whose failures currently die silently inside
 * `try { ... } catch (_: Exception) { }` blocks.
 *
 * Cancellation is ignored — that's normal flow when a screen leaves the
 * back stack mid-load.
 */
fun analyticsExceptionHandler(screen: String): CoroutineExceptionHandler =
    CoroutineExceptionHandler { _, error ->
        if (error is CancellationException) return@CoroutineExceptionHandler
        runCatching {
            AppDependencies.analytics.error(error, screen = screen)
        }
    }
