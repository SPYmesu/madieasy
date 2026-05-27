package su.spyme.madieasy

import androidx.compose.ui.window.ComposeUIViewController

fun MainViewController() = ComposeUIViewController {
    // Ставим NSSetUncaughtExceptionHandler на первой композиции — идемпотентно.
    installAnalyticsCrashHandler()
    App()
}
