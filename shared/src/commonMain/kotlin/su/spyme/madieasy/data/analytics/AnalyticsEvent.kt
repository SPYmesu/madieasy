package su.spyme.madieasy.data.analytics

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * Формат, который клиент отправляет в `POST /api/_events`. Зеркалит
 * валидацию в `server/.../api/EventsRoute.kt` — имена полей и их типы
 * должны совпадать с тем, что сервер ожидает.
 *
 * Два вида:
 * - `"event"` — маркер действия в UI или метрики использования, с полем `name`.
 * - `"error"` — пойманный Throwable: класс, сообщение, стектрейс.
 */
@Serializable
data class AnalyticsEvent(
    val kind: String,
    val app: String,
    val appVersion: String,
    val buildNumber: String,
    val platform: String,
    val anonymousId: String,
    val ts: Long,
    val screen: String? = null,
    val name: String? = null,
    val errorClass: String? = null,
    val errorMessage: String? = null,
    val stackTrace: String? = null,
    val extra: JsonObject? = null,
)
