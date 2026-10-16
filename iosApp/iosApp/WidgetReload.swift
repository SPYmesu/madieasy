import WidgetKit

/// WidgetCenter доступен только из Swift; Kotlin находит эту функцию через dlsym
/// после того, как записал свежий снимок виджета (`refreshWidget()` в Platform.ios.kt).
@_cdecl("madieasy_reload_widgets")
public func madieasyReloadWidgets() {
    WidgetCenter.shared.reloadAllTimelines()
}
