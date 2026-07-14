package su.spyme.madieasy.server.navigation

import java.util.Base64

/**
 * Логотип приложения для центра QR-кода, готовый к вставке в SVG.
 *
 * Лежит в ресурсах сервера, чтобы попасть в jar и docker-образ и быть доступным в проде.
 *
 * Картинка вшивается в SVG как `data:`-URI, поэтому держим её маленькой: 128x128 (~5 КБ),
 * что даёт ~7 КБ base64 на каждый ответ.
 */
internal object QrLogo {

    val dataUri: String by lazy {
        val bytes = checkNotNull(QrLogo::class.java.getResourceAsStream("/qr/logo.png")) {
            "не найден ресурс /qr/logo.png"
        }.use { it.readBytes() }
        "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes)
    }
}
