package su.spyme.madieasy

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import io.ktor.client.*

expect fun createDataStore(): DataStore<Preferences>

expect fun createHttpClient(block: HttpClientConfig<*>.() -> Unit): HttpClient

expect fun shareText(text: String, fileName: String)

/** Системное «Поделиться» ссылкой; [text] – подпись перед ней. */
expect fun shareLink(text: String, url: String)

expect fun copyText(text: String)

expect fun requestNotificationPermission()

/** Разрешены ли приложению уведомления в системе (запрос мог быть отклонён). */
expect suspend fun notificationsAllowed(): Boolean

/** Открывает системные настройки уведомлений приложения. */
expect fun openNotificationSettings()

expect fun refreshWidget()

expect fun openUrl(url: String)

expect fun scheduleNotification(id: Int, title: String, body: String, triggerAtMillis: Long)

expect fun cancelAllNotifications()

/** Короткая метка платформы для лейблов в аналитике — `"android"` либо `"ios"`. */
expect fun platformShortName(): String

/** Человекочитаемая строка платформы, например `"Android 14 (SDK 34)"` или `"iOS 17.5"`. */
expect fun getPlatformName(): String

/**
 * Размеры экрана и системный масштаб — их прикладывает к себе форма
 * «Сообщить об ошибке»: часть жалоб на вёрстку воспроизводится только
 * на узком экране или при увеличенном системном шрифте.
 */
expect fun screenMetrics(): String

/**
 * Ставит обработчик неперехваченных исключений (JVM на Android,
 * NSException на iOS), который сначала сообщает о падении через
 * [su.spyme.madieasy.di.AppDependencies.analytics], а потом передаёт
 * управление дефолтному обработчику ОС — чтобы краш всё равно дошёл
 * до пользователя / Play Console. Звать можно сколько угодно раз —
 * повторные вызовы no-op.
 */
expect fun installAnalyticsCrashHandler()

/** Кладёт запись о краше в файл — синхронно, из обработчика падения. */
expect fun saveCrashRecord(record: String)

/** Запись о краше прошлого запуска, если была; файл при этом удаляется. */
expect fun takeCrashRecord(): String?

/**
 * Возвращает короткую метку текущего сетевого транспорта. Используется
 * как ещё одно измерение для аналитики, чтобы отличать «МАДИ тормозит»
 * от «у пользователя слабый 3G». Значения: `wifi` / `cellular` /
 * `none` / `unknown`.
 *
 * Реализация — best-effort. На iOS возвращаем `unknown`, потому что
 * NWPathMonitor работает асинхронно и держать его живым ради одного
 * чтения дороже, чем оно того стоит.
 */
expect fun networkType(): String

/**
 * Сколько миллисекунд прошло с момента старта процесса приложения
 * (на Android — это Application.onCreate, на iOS — старт приложения).
 * Кладём это в поле `count` события `app_started`, чтобы в продакшене
 * мерить cold-start latency.
 */
expect fun millisSinceStart(): Long

/**
 * Подстраивает системное оформление под тему приложения, а не под тему
 * телефона: значки статус-бара и панели навигации, на Android 12+ ещё и
 * заставку при запуске. [followSystem] — тема выбрана «как в системе».
 */
expect fun applySystemTheme(dark: Boolean, followSystem: Boolean)

/** Локаль для DatePicker по тегу вида «ru-RU». */
expect fun calendarLocale(languageTag: String): androidx.compose.material3.CalendarLocale

/**
 * Даёт [content] локаль [languageTag]. DatePicker берёт названия месяцев и
 * первый день недели из конфигурации, а не из DatePickerState.
 */
@androidx.compose.runtime.Composable
expect fun WithCalendarLocale(languageTag: String, content: @androidx.compose.runtime.Composable () -> Unit)
