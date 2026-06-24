package su.spyme.madieasy.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Локально встроенные иконки из Material Icons Extended.
 *
 * Зачем: пакет `compose.materialIconsExtended` весит ~30 МБ (тысячи иконок),
 * а нам из него нужно всего три. Дешевле встроить SVG-пути этих трёх вручную.
 *
 * Если в будущем понадобится много иконок из extended-набора —
 * проще вернуть зависимость в build.gradle.kts:
 *   implementation(compose.materialIconsExtended)
 */
object LocalIcons {

    val CalendarMonth: ImageVector by lazy { buildIcon(CALENDAR_MONTH_PATH) }
    val EventNote: ImageVector by lazy { buildIcon(EVENT_NOTE_PATH) }
    val SwapHoriz: ImageVector by lazy { buildIcon(SWAP_HORIZ_PATH) }
    val MenuBook: ImageVector by lazy { buildIcon(MENU_BOOK_PATH) }
    val Person: ImageVector by lazy { buildIcon(PERSON_PATH) }
    val Palette: ImageVector by lazy { buildIcon(PALETTE_PATH) }
    val Newspaper: ImageVector by lazy { buildIcon(NEWSPAPER_PATH) }

    private fun buildIcon(pathData: String): ImageVector =
        ImageVector.Builder(
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).addPath(
            pathData = addPathNodes(pathData),
            pathFillType = PathFillType.NonZero,
            name = "",
            fill = SolidColor(Color.Black),
            fillAlpha = 1f,
            stroke = null,
            strokeAlpha = 1f,
            strokeLineWidth = 1f,
            strokeLineCap = StrokeCap.Butt,
            strokeLineJoin = StrokeJoin.Miter,
            strokeLineMiter = 1f,
            trimPathStart = 0f,
            trimPathEnd = 1f,
            trimPathOffset = 0f
        ).build()

    // Material Icons Filled — стандартные SVG-пути 24dp.
    private const val CALENDAR_MONTH_PATH =
        "M19,4h-1V2h-2v2H8V2H6v2H5C3.89,4 3.01,4.9 3.01,6L3,20c0,1.1 0.89,2 2,2h14c1.1,0 2,-0.9 2,-2V6C21,4.9 20.1,4 19,4zM19,20H5V10h14V20zM9,14H7v-2h2V14zM13,14h-2v-2h2V14zM17,14h-2v-2h2V14zM9,18H7v-2h2V18zM13,18h-2v-2h2V18zM17,18h-2v-2h2V18z"

    private const val EVENT_NOTE_PATH =
        "M17,10H7v2h10V10zM19,3h-1V1h-2v2H8V1H6v2H5C3.9,3 3,3.9 3,5l0.01,14c0,1.1 0.89,2 1.99,2h14c1.1,0 2,-0.9 2,-2V5C21,3.9 20.1,3 19,3zM19,19H5V8h14V19zM14,14H7v2h7V14z"

    private const val SWAP_HORIZ_PATH =
        "M6.99,11L3,15l3.99,4v-3H14v-2H6.99v-3zM21,9l-3.99,-4v3H10v2h7.01v3L21,9z"

    // Иконка «книга» (одним SVG-path) — для учебного плана.
    private const val MENU_BOOK_PATH =
        "M18,2H6C4.9,2 4,2.9 4,4v16c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V4C20,2.9 19.1,2 18,2zM6,4h5v8l-2.5,-1.5L6,12V4z"

    private const val PERSON_PATH =
        "M12,12c2.21,0 4,-1.79 4,-4s-1.79,-4 -4,-4 -4,1.79 -4,4 1.79,4 4,4zM12,14c-2.67,0 -8,1.34 -8,4v2h16v-2c0,-2.66 -5.33,-4 -8,-4z"

    private const val PALETTE_PATH =
        "M12,2C6.49,2 2,6.49 2,12s4.49,10 10,10c1.38,0 2.5,-1.12 2.5,-2.5 0,-0.61 -0.23,-1.2 -0.64,-1.67 -0.08,-0.1 -0.13,-0.21 -0.13,-0.33 0,-0.28 0.22,-0.5 0.5,-0.5L16,17c3.31,0 6,-2.69 6,-6C22,6.04 17.51,2 12,2zM6.5,13C5.67,13 5,12.33 5,11.5S5.67,10 6.5,10 8,10.67 8,11.5 7.33,13 6.5,13zM9.5,9C8.67,9 8,8.33 8,7.5S8.67,6 9.5,6 11,6.67 11,7.5 10.33,9 9.5,9zM14.5,9C13.67,9 13,8.33 13,7.5S13.67,6 14.5,6 16,6.67 16,7.5 15.33,9 14.5,9zM17.5,13C16.67,13 16,12.33 16,11.5S16.67,10 17.5,10 19,10.67 19,11.5 18.33,13 17.5,13z"

    // Material Icons «newspaper» — для раздела новостей.
    private const val NEWSPAPER_PATH =
        "M22,3l-1.67,1.67L18.67,3 17,4.67 15.33,3l-1.66,1.67L12,3l-1.67,1.67L8.67,3 7,4.67 5.33,3 3.67,4.67 2,3v16c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V3zM11,17H5v-2h6v2zM11,14H5v-2h6v2zM11,11H5V9h6v2zM19,17h-6v-2h6v2zM19,14h-6v-2h6v2zM19,11h-6V9h6v2z"
}
