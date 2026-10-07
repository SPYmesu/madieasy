package su.spyme.madieasy.data.export

import su.spyme.madieasy.ui.theme.DefaultThemeColors
import kotlin.math.roundToInt

/**
 * Рисует матрицу [QrMatrix] в фирменный SVG: скруглённые модули, скруглённые «глаза»,
 * вертикальный градиент в цветах темы и логотип в центре.
 *
 * Оформление совпадает с фирменными печатными QR, чтобы коды из приложения и с плакатов
 * выглядели одинаково.
 *
 * SVG получается самодостаточным: логотип вшивается как `data:`-URI. Это обязательное условие —
 * такой SVG показывается через `<img>` (внешние ссылки там просто не грузятся) и растеризуется
 * webapp'ом на canvas, а внешняя картинка «испортила» бы canvas и запретила `toBlob()`.
 */
object QrSvgRenderer {

    /** Белое поле вокруг кода, в модулях. Меньше 4 — нарушение стандарта, сканеры начинают спотыкаться. */
    private const val QUIET_ZONE = 4

    /** Доля ширины кода под плашку с логотипом. Уровень коррекции H позволяет закрыть центр. */
    private const val LOGO_RATIO = 0.22

    // Скругления подобраны так, чтобы код читался и zxing, и слабым opencv: круглые «точки»
    // проходят zxing, но разваливают opencv, поэтому модули — мягкие квадраты. Менять эти числа
    // без проверки декодерами нельзя.
    private const val MODULE_RADIUS = 0.25
    private const val EYE_RADIUS = 0.5

    private const val PX_PER_MODULE = 12

    /** @param logoDataUri картинка для центра в виде `data:`-URI. */
    fun render(matrix: QrMatrix, logoDataUri: String): String {
        val size = matrix.size
        val total = size + QUIET_ZONE * 2
        val logo = logoSpan(size)

        val sb = StringBuilder()
        sb.append(
            """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" """ +
                """viewBox="0 0 $total $total" width="${total * PX_PER_MODULE}" """ +
                """height="${total * PX_PER_MODULE}" shape-rendering="geometricPrecision">"""
        )
        // Градиент сверху вниз: `primary` светлой темы → её `onPrimaryContainer`.
        sb.append(
            """<defs><linearGradient id="g" x1="0" y1="0" x2="0" y2="1">""" +
                """<stop offset="0" stop-color="${hex(DefaultThemeColors.Light.primary)}"/>""" +
                """<stop offset="1" stop-color="${hex(DefaultThemeColors.Light.onPrimaryContainer)}"/>""" +
                """</linearGradient></defs>"""
        )
        sb.append("""<rect width="$total" height="$total" rx="3" fill="#FFFFFF"/>""")
        sb.append("""<g fill="url(#g)">""")

        // Модули данных. «Глаза» и место под логотип пропускаем — они рисуются отдельно.
        for (y in 0 until size) {
            for (x in 0 until size) {
                if (!matrix[x, y] || matrix.isFinder(x, y)) continue
                if (x in logo && y in logo) continue
                val px = x + QUIET_ZONE
                val py = y + QUIET_ZONE
                sb.append("""<rect x="$px" y="$py" width="1" height="1" rx="$MODULE_RADIUS"/>""")
            }
        }

        // «Глаз» = тёмный квадрат 7x7, поверх белый 5x5, поверх тёмное ядро 3x3.
        // Перебираем левые верхние углы трёх «глаз».
        for ((fx, fy) in listOf(0 to 0, size - 7 to 0, 0 to size - 7)) {
            val ox = fx + QUIET_ZONE
            val oy = fy + QUIET_ZONE
            sb.append("""<rect x="$ox" y="$oy" width="7" height="7" rx="${EYE_RADIUS + 0.5}"/>""")
            sb.append(
                """<rect x="${ox + 1}" y="${oy + 1}" width="5" height="5" """ +
                    """rx="$EYE_RADIUS" fill="#FFFFFF"/>"""
            )
            sb.append(
                """<rect x="${ox + 2}" y="${oy + 2}" width="3" height="3" """ +
                    """rx="${MODULE_RADIUS + 0.25}"/>"""
            )
        }
        sb.append("</g>")

        val lx = logo.first + QUIET_ZONE
        val span = logo.last - logo.first + 1
        val pad = span * 0.16
        sb.append(
            """<rect x="${lx - pad}" y="${lx - pad}" width="${span + pad * 2}" """ +
                """height="${span + pad * 2}" rx="${span * 0.22}" fill="#FFFFFF"/>"""
        )
        // href и xlink:href разом: первый — SVG2, второй нужен старым движкам.
        sb.append(
            """<image x="$lx" y="$lx" width="$span" height="$span" """ +
                """preserveAspectRatio="xMidYMid meet" """ +
                """href="$logoDataUri" xlink:href="$logoDataUri"/>"""
        )

        sb.append("</svg>")
        return sb.toString()
    }

    /**
     * Диапазон модулей, который закрывает плашка с логотипом. Ширину подгоняем по чётности,
     * иначе плашка встанет несимметрично относительно центра кода.
     */
    private fun logoSpan(size: Int): IntRange {
        var span = (size * LOGO_RATIO).roundToInt()
        span += (size - span) % 2
        val start = (size - span) / 2
        return start until (start + span)
    }

    /** 0xFF2D6BA8 -> "#2d6ba8". Альфа отбрасывается: в SVG цвет задаётся без неё. */
    private fun hex(color: Long): String =
        "#" + (color and 0xFFFFFF).toString(16).padStart(6, '0')
}
