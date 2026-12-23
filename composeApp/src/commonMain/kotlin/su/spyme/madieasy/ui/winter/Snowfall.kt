package su.spyme.madieasy.ui.winter

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDate
import kotlinx.datetime.Month
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

// Зимнее оформление расписания: снег оседает на плитках дней и карточках пар,
// стряхивается при смене недели и нажатии на день. Зеркало webapp/js/winter.js.

/** С 25 ноября по 1 марта включительно. */
fun isWinterSeason(date: LocalDate): Boolean = when (date.month) {
    Month.DECEMBER, Month.JANUARY, Month.FEBRUARY -> true
    Month.NOVEMBER -> date.dayOfMonth >= 25
    Month.MARCH -> date.dayOfMonth == 1
    else -> false
}

/** Сколько снега держит поверхность. На парах тонкий рыхлый слой; нижнее меню ловит всё, что до него долетело. */
enum class SnowKind(val max: Float, val catchP: Float, val slope: Float) {
    DAY(9f, 0.9f, 1.1f),
    CARD(4.5f, 0.55f, 0.35f),
    BAR(7f, 1f, 0.5f),
}

val LocalSnowfall = staticCompositionLocalOf<Snowfall?> { null }

private const val COL = 2f   // ширина столбика снега, dp
private const val SNOW_MIN = 0.3f   // тоньше не рисуем
private const val MIN_RUN = 3   // кусок уже стольких столбиков не рисуем: в углах он мерцает

// У каждого дня свой сугроб: вершина смещена, по гребню пара бугров.
private fun dayShape(n: Int): FloatArray {
    val height = 0.55f + 0.45f * Random.nextFloat()
    val peak = 0.15f + 0.7f * Random.nextFloat()
    val freq = 1.5f + 1.5f * Random.nextFloat()
    val ph = Random.nextFloat() * 6.3f
    return FloatArray(n) { i ->
        val u = i / max(1f, n - 1f)
        (height * (1f - 0.7f * abs(u - peak)) + 0.15f * sin(u * freq * 2 * PI.toFloat() + ph)).coerceIn(0.3f, 1f)
    }
}

// Меню ловит всё и быстро заполняется до предела, поэтому неровный сам предел: бугры разной высоты по всей длине.
private fun barShape(n: Int): FloatArray {
    val f1 = 2f + 1.5f * Random.nextFloat()
    val f2 = 5f + 3f * Random.nextFloat()
    val p1 = Random.nextFloat() * 6.3f
    val p2 = Random.nextFloat() * 6.3f
    return FloatArray(n) { i ->
        val a = i / max(1f, n - 1f) * 2 * PI.toFloat()
        (0.58f + 0.27f * sin(a * f1 + p1) + 0.17f * sin(a * f2 + p2)).coerceIn(0.2f, 1f)
    }
}

/**
 * Снег по экрану. Всё считается в dp, поверхности приходят из
 * [snowSurface] в координатах корня. Снег хранится по ключу поверхности:
 * плитка дня ушла из композиции (сменилась неделя) – её снег осыпается.
 * Сугроб рисует сама поверхность, поэтому он едет с ней при прокрутке
 * и растяжке списка; общий слой рисует только падающий снег.
 */
class Snowfall(private val density: Float, light: Boolean) {
    private class Surface(val kind: SnowKind, radius: Float, val w: Float) {
        val n = ceil(w / COL).toInt()
        val h = FloatArray(n)
        val drop = FloatArray(n)   // на сколько верх ниже y: на углах поверхность уходит вниз по дуге скругления
        val cap = FloatArray(n)    // сколько снега держит столбик
        var x = 0f
        var y = 0f
        var visible = false

        init {
            val shape = when (kind) {
                SnowKind.DAY -> dayShape(n)
                SnowKind.BAR -> barShape(n)
                SnowKind.CARD -> null
            }
            for (i in 0 until n) {
                val d = min(i * COL + COL / 2, w - i * COL - COL / 2)
                if (d < radius) {
                    val dx = radius - d
                    drop[i] = radius - sqrt(radius * radius - dx * dx)
                }
                // на крутом скате угла снег не держится
                cap[i] = kind.max * ((d - 2f) / (radius * 0.9f)).coerceIn(0f, 1f).pow(0.8f) * (shape?.get(i) ?: 1f)
            }
        }
    }
    private class Bit(var x: Float, var y: Float, var vx: Float, var vy: Float, val s: Float, val shaken: Boolean = false)
    private class Flake(var x: Float, var y: Float, var vy: Float, var s: Float, var ph: Float, var amp: Float, var a: Float)

    private val surfaces = LinkedHashMap<Any, Surface>()
    private val bits = ArrayList<Bit>()
    private val flakes = ArrayList<Flake>()
    private var frames = 0
    private var originX = 0f
    private var originY = 0f
    private var viewW = 0f
    private var viewH = 0f
    private var skyTop = 0f
    private var t = 0f
    private val path = Path()

    /** Номер кадра: его читают при отрисовке, чтобы перерисовываться каждый шаг. */
    var frame by mutableLongStateOf(0L)
        private set

    private val snowColor = if (light) Color(0xFFDCE7F4) else Color(0xFFF4F8FC)
    private val flakeColor = if (light) Color(160, 185, 215) else Color(240, 246, 252)
    private val capShadow = if (light) Color(30, 60, 110).copy(alpha = 0.55f) else Color.Black.copy(alpha = 0.45f)

    private fun rnd(a: Float, b: Float) = a + Random.nextFloat() * (b - a)

    fun setViewport(xPx: Float, yPx: Float, wPx: Float, hPx: Float) {
        originX = xPx / density; originY = yPx / density
        viewW = wPx / density; viewH = hPx / density
    }

    /** Снег идёт от этой линии вниз: шапку экрана он не задевает. */
    fun setSky(yPx: Float) {
        skyTop = yPx / density
    }

    private val top get() = max(originY, skyTop)

    fun place(key: Any, kind: SnowKind, radius: Float, xPx: Float, yPx: Float, wPx: Float, visible: Boolean) {
        val w = wPx / density
        if (w < 8f) return
        var s = surfaces[key]
        if (s == null || abs(s.w - w) > COL) {
            s = Surface(kind, radius, w)
            surfaces[key] = s
            s.x = xPx / density; s.y = yPx / density
            // первые полсекунды экрана сугробы уже лежат; появившееся позже начинает с нуля
            if (frames <= 30) seed(s)
        }
        s.x = xPx / density; s.y = yPx / density
        s.visible = visible
    }

    fun detach(key: Any) {
        val s = surfaces.remove(key) ?: return
        if (s.kind == SnowKind.DAY) shed(s, 1f, rnd(-0.3f, 0.3f))
    }

    /** Встряхнуть поверхность: часть снега осыпается вниз. */
    fun shake(key: Any, frac: Float = 0.5f) {
        surfaces[key]?.let { shed(it, frac, 0f) }
    }

    private fun baseY(s: Surface, i: Int) = s.y + s.drop[i]

    private val kernel = floatArrayOf(0.25f, 0.6f, 1f, 0.6f, 0.25f)

    private fun deposit(s: Surface, i: Int, amount: Float) {
        for (j in -2..2) {
            val c = i + j
            if (c < 0 || c >= s.n) continue
            s.h[c] += amount * kernel[j + 2] * 0.45f
            val over = s.h[c] - s.cap[c]
            if (over > 0f) {
                s.h[c] -= over
                if (over > 0.5f && Random.nextFloat() < 0.3f) {   // лишнее сползает с края
                    val edge = if (c < s.n / 2) -1f else 1f
                    bits += Bit(s.x + c * COL, baseY(s, c) - 1f, edge * rnd(0.1f, 0.3f), 0f, rnd(1f, 1.8f))
                }
            }
        }
    }

    private fun relax(s: Surface) {   // угол естественного откоса
        val h = s.h
        val slope = s.kind.slope
        for (i in 0 until s.n - 1) {
            val d = h[i] - h[i + 1]
            if (abs(d) > slope) {
                val m = (d - sign(d) * slope) * 0.25f
                // выше предела не сдвигаем: иначе угол то засыпает, то срезает
                h[i] = min(h[i] - m, s.cap[i])
                h[i + 1] = min(h[i + 1] + m, s.cap[i + 1])
            }
        }
    }

    private fun shed(s: Surface, frac: Float, vx: Float) {
        for (i in 0 until s.n) {
            val take = s.h[i] * frac
            s.h[i] -= take
            repeat((take / 1.3f).roundToInt()) {
                val clump = Random.nextFloat() < 0.12f
                // стряхнутое на плитки дней не возвращается: иначе новая неделя тут же ловит его обратно
                bits += Bit(
                    s.x + i * COL + rnd(0f, COL), baseY(s, i) - rnd(0f, take + 1f),
                    vx + rnd(-0.12f, 0.12f), rnd(-0.35f, 0.1f),
                    if (clump) rnd(2.4f, 3.6f) else rnd(1f, 2.2f), shaken = true,
                )
            }
        }
    }

    // первый кадр экрана: сугробы уже лежат, на парах и меню редкие пятна
    private fun seed(s: Surface) {
        when (s.kind) {
            SnowKind.DAY -> {
                val ph = Random.nextFloat() * 10f
                for (i in 0 until s.n) s.h[i] = s.cap[i] * (0.72f + 0.2f * sin(i * 0.55f + ph))
                repeat(6) { relax(s) }
            }
            SnowKind.CARD, SnowKind.BAR -> {
                repeat(s.n / 6) { deposit(s, Random.nextInt(s.n), rnd(1.5f, 4f)) }
                repeat(15) { relax(s) }
            }
        }
    }

    private fun landOn(px: Float, py: Float, ny: Float, catchMul: Float, cardsOnly: Boolean = false): Pair<Surface, Int>? {
        for (s in surfaces.values) {
            if (!s.visible || (cardsOnly && s.kind == SnowKind.DAY)) continue
            val i = floor((px - s.x) / COL).toInt()
            if (i < 0 || i >= s.n) continue
            val surf = baseY(s, i) - s.h[i]
            // сквозь нижнее меню снег не пролетает
            val p = if (s.kind == SnowKind.BAR) 1f else s.kind.catchP * catchMul
            if (py < surf && ny >= surf && Random.nextFloat() < p) return s to i
        }
        return null
    }

    private fun newFlake(f: Flake?, y: Float): Flake {
        val n = f ?: Flake(0f, 0f, 0f, 0f, 0f, 0f, 0f)
        n.x = rnd(0f, viewW) + originX; n.y = y; n.vy = rnd(0.35f, 0.9f); n.s = rnd(1.2f, 3f)
        n.ph = rnd(0f, 6.3f); n.amp = rnd(0.15f, 0.45f); n.a = rnd(0.45f, 0.9f)
        return n
    }

    /** Шаг физики. Шаги рассчитаны на 60 Гц; на 120 Гц снег идёт с той же скоростью. */
    fun step(dtMs: Float) {
        if (viewW <= 0f) return
        val k = min(3f, dtMs / 16.67f)
        t += k
        val bottom = originY + viewH
        if (flakes.isEmpty()) {
            val n = (46f * viewW * viewH / (390f * 760f)).coerceIn(24f, 90f).roundToInt()
            repeat(n) { flakes += newFlake(null, rnd(top - 20f, bottom)) }
        }
        frames++
        for (s in surfaces.values) {
            if (!s.visible) continue
            // на плитках дней снег понемногу нарастает от мелкой крупы
            if (s.kind == SnowKind.DAY && Random.nextFloat() < 0.5f * k) deposit(s, Random.nextInt(s.n), 0.35f)
            relax(s)
        }
        // С конца: deposit() может досыпать новые комья в хвост списка, их обойдём в следующем кадре.
        for (i in bits.indices.reversed()) {
            val b = bits[i]
            val ny = b.y + b.vy * k
            val hit = if (b.vy > 0f) landOn(b.x, b.y, ny, 0.6f, b.shaken) else null
            if (hit != null) { bits.removeAt(i); deposit(hit.first, hit.second, b.s); continue }
            b.x += b.vx * k; b.y = ny
            b.vy = min(b.vy + 0.07f * k, 2.2f); b.vx *= 0.96f.pow(k)
            if (b.y > bottom + 10f) bits.removeAt(i)
        }
        for (f in flakes) {
            val ny = f.y + f.vy * k
            val nx = f.x + sin(f.ph + t * 0.02f) * f.amp * k
            val hit = landOn(nx, f.y, ny, 1f)
            if (hit != null) { deposit(hit.first, hit.second, f.s * 0.9f); newFlake(f, top - 5f); continue }
            f.x = nx; f.y = ny
            if (f.y > bottom + 5f) newFlake(f, top - 5f)
        }
        frame++
    }

    /** Падающий снег и комья; ниже линии [setSky]. */
    fun drawFalling(scope: DrawScope) = with(scope) {
        if (frame < 0) return
        scale(density, pivot = Offset.Zero) {
            translate(-originX, -originY) {
                clipRect(originX, top, originX + viewW, originY + viewH) {
                    for (b in bits) drawCircle(snowColor, b.s / 2, Offset(b.x, b.y))
                    for (f in flakes) drawCircle(flakeColor.copy(alpha = f.a), f.s / 2, Offset(f.x, f.y))
                }
            }
        }
    }

    /** Сугроб поверхности [key] в её собственных координатах. */
    fun drawCap(key: Any, scope: DrawScope) = with(scope) {
        if (frame < 0) return
        val s = surfaces[key] ?: return
        val h = s.h
        val n = s.n
        fun x(i: Int) = i * COL + COL / 2
        path.reset()
        var any = false
        // Каждый лежащий кусок – свой контур. Где снега нет, не рисуем ничего:
        // контур нулевой высоты сглаживание превращает в белый волосок.
        var a = 0
        while (a < n) {
            if (h[a] <= SNOW_MIN) { a++; continue }
            var b = a
            while (b + 1 < n && h[b + 1] > SNOW_MIN) b++
            if (b - a + 1 >= MIN_RUN) {
                any = true
                path.moveTo(x(a) - COL / 2, s.drop[a])
                for (i in a..b) path.lineTo(x(i), s.drop[i] - h[i])
                path.lineTo(x(b) + COL / 2, s.drop[b])
                // нижняя кромка идёт по контуру плитки и чуть нависает там, где снега много
                for (i in b downTo a) path.lineTo(x(i), s.drop[i] + min(2.6f, h[i] * 0.32f))
                path.close()
            }
            a = b + 1
        }
        if (!any) return
        scale(density, pivot = Offset.Zero) {
            translate(0f, 1f) { drawPath(path, capShadow) }
            drawPath(path, snowColor)
        }
    }
}

/** Слой падающего снега поверх содержимого; кадры идут, пока слой на виду. */
fun Modifier.snowOverlay(snow: Snowfall): Modifier = composed {
    LaunchedEffect(snow) {
        var last = 0L
        while (true) withFrameNanos { now ->
            snow.step(if (last == 0L) 16.67f else (now - last) / 1_000_000f)
            last = now
        }
    }
    onGloballyPositioned {
        val p = it.positionInRoot()
        snow.setViewport(p.x, p.y, it.size.width.toFloat(), it.size.height.toFloat())
    }.drawWithContent {
        drawContent()
        snow.drawFalling(this)
    }
}

/** Снег идёт только ниже этого элемента (шапки экрана). */
fun Modifier.snowSky(): Modifier = composed {
    val snow = LocalSnowfall.current ?: return@composed Modifier
    Modifier.onGloballyPositioned { snow.setSky(it.boundsInRoot().bottom) }
}

/**
 * Поверхность, на которую ложится снег, и её сугроб. Карточка, уехавшая верхом
 * под границу списка, снег не ловит. [key] нужен, чтобы встряхнуть плитку.
 */
fun Modifier.snowSurface(kind: SnowKind, radius: Dp, key: Any? = null): Modifier = composed {
    val snow = LocalSnowfall.current ?: return@composed Modifier
    val id = remember(key) { key ?: Any() }
    DisposableEffect(snow, id) { onDispose { snow.detach(id) } }
    Modifier
        .onGloballyPositioned { c ->
            val p = c.positionInRoot()
            val b = c.boundsInRoot()
            val clippedTop = b.top > p.y + 0.5f
            snow.place(id, kind, radius.value, p.x, p.y, c.size.width.toFloat(),
                visible = b.height > 0f && !(kind == SnowKind.CARD && clippedTop))
        }
        .drawWithContent {
            drawContent()
            snow.drawCap(id, this)
        }
}


private val BULBS = listOf(
    Color(0xFFFFD54F), Color(0xFFE57373), Color(0xFF81C784), Color(0xFF64B5F6),
    Color(0xFFFFB74D), Color(0xFFBA68C8), Color(0xFF4DD0E1), Color(0xFFFF8A65),
)
// Сдвиг мигания каждой лампочки, с – как animation-delay в webapp.
private val BULB_DELAYS = floatArrayOf(0f, 0.5f, 1.1f, 1.6f, 2.1f, 0.3f, 0.8f, 1.4f)
private const val TWINKLE_MS = 2400

/**
 * Гирлянда под плитками дней: провод от края к центру низа каждой плитки
 * и дальше к краю, лампочки в нижних точках провисов. [sidePad] и
 * [bottomPad] – отступы ряда плиток, [gap] – зазор между плитками.
 */
fun Modifier.garland(wire: Color, sidePad: Dp, gap: Dp, bottomPad: Dp): Modifier = composed {
    val phase by rememberInfiniteTransition().animateFloat(
        0f, 1f, infiniteRepeatable(tween(TWINKLE_MS, easing = LinearEasing)),
    )
    val wirePath = remember { Path() }
    drawWithContent {
        drawContent()
        val u = density
        val pad = sidePad.toPx()
        val g = gap.toPx()
        val tile = (size.width - 2 * pad - 6 * g) / 7
        val y0 = size.height - bottomPad.toPx()
        val centers = List(7) { pad + tile * (it + 0.5f) + g * it }
        val xs = listOf(0f) + centers + size.width
        wirePath.reset()
        wirePath.moveTo(0f, y0 + 6 * u)
        val bulbs = ArrayList<Pair<Float, Float>>()
        for (i in 0 until xs.size - 1) {
            val a = xs[i]
            val b = xs[i + 1]
            val ya = if (i == 0) y0 + 6 * u else y0
            val yb = if (i == xs.size - 2) y0 + 6 * u else y0
            val c = y0 + 30 * u
            wirePath.quadraticTo((a + b) / 2, c, b, yb)
            bulbs += (a + b) / 2 to (ya + 2 * c + yb) / 4
        }
        drawPath(wirePath, wire, style = Stroke(1.3f * u))
        for (cx in centers) drawCircle(wire, 1.6f * u, Offset(cx, y0))
        bulbs.forEachIndexed { i, (x, wireY) ->
            val color = BULBS[i]
            val p = phase + BULB_DELAYS[i] * 1000f / TWINKLE_MS
            val alpha = 0.675f + 0.325f * cos(2 * PI.toFloat() * p)
            val top = wireY - 1.25f * u
            drawCircle(
                Brush.radialGradient(listOf(color.copy(alpha = 0.55f * alpha), Color.Transparent), Offset(x, top + 7.5f * u), 10 * u),
                10 * u, Offset(x, top + 7.5f * u),
            )
            drawRoundRect(Color(0xFF4A4A4A).copy(alpha = max(alpha, 0.6f)), Offset(x - 3.5f * u, top), Size(7 * u, 3 * u), CornerRadius(1.2f * u))
            drawOval(color.copy(alpha = alpha), Offset(x - 3.5f * u, top + 3 * u), Size(7 * u, 9 * u))
        }
    }
}
