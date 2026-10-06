package su.spyme.madieasy.ui.appearance

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import su.spyme.madieasy.ui.strings.Strings
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun ColorPickerDialog(
    title: String,
    currentColor: Long,
    strings: Strings,
    onApply: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    var r by remember { mutableIntStateOf(((currentColor shr 16) and 0xFF).toInt()) }
    var g by remember { mutableIntStateOf(((currentColor shr 8) and 0xFF).toInt()) }
    var b by remember { mutableIntStateOf((currentColor and 0xFF).toInt()) }
    // Круг и яркость правят HSV, ползунки и HEX — RGB; держим оба и
    // пересчитываем одно из другого, чтобы у серого не терялся оттенок.
    var hsv by remember { mutableStateOf(rgbToHsv(r, g, b)) }
    fun toHex(v: Int): String = v.toString(16).uppercase().padStart(2, '0')
    var hexInput by remember {
        mutableStateOf("${toHex(r)}${toHex(g)}${toHex(b)}")
    }

    fun colorLong(): Long = (0xFF000000) or (r.toLong() shl 16) or (g.toLong() shl 8) or b.toLong()
    fun syncHex() { hexInput = "${toHex(r)}${toHex(g)}${toHex(b)}" }
    fun fromRgb() {
        val (h, s, v) = rgbToHsv(r, g, b)
        hsv = Triple(if (s == 0f) hsv.first else h, if (v == 0f) hsv.second else s, v)
        syncHex()
    }
    fun fromHsv(h: Float, s: Float, v: Float) {
        hsv = Triple(h, s, v)
        val c = Color.hsv(h, s, v)
        r = (c.red * 255).roundToInt(); g = (c.green * 255).roundToInt(); b = (c.blue * 255).roundToInt()
        syncHex()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Было → стало
                Row(Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(8.dp))) {
                    Box(Modifier.weight(1f).fillMaxHeight().background(Color(currentColor)))
                    Box(Modifier.weight(2f).fillMaxHeight().background(Color(colorLong())))
                }

                ColorWheel(
                    hue = hsv.first,
                    saturation = hsv.second,
                    value = hsv.third,
                    onChange = { h, s -> fromHsv(h, s, hsv.third) },
                    modifier = Modifier.align(Alignment.CenterHorizontally).size(220.dp),
                )
                ColorSlider(
                    label = strings.text("colorBrightness"),
                    value = (hsv.third * 255).roundToInt(),
                    color = Color.hsv(hsv.first, hsv.second, 1f),
                    labelWidth = 64,
                ) { fromHsv(hsv.first, hsv.second, it / 255f) }

                // Ввод HEX
                OutlinedTextField(
                    value = hexInput,
                    onValueChange = { input ->
                        val clean = input.replace("#", "").take(6)
                        hexInput = clean
                        if (clean.length == 6) {
                            val parsed = clean.toLongOrNull(16)
                            if (parsed != null) {
                                r = ((parsed shr 16) and 0xFF).toInt()
                                g = ((parsed shr 8) and 0xFF).toInt()
                                b = (parsed and 0xFF).toInt()
                                val (h, s, v) = rgbToHsv(r, g, b)
                                hsv = Triple(if (s == 0f) hsv.first else h, s, v)
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    prefix = { Text("#") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters)
                )

                ColorSlider(label = "R", value = r, color = Color.Red) { r = it; fromRgb() }
                ColorSlider(label = "G", value = g, color = Color.Green) { g = it; fromRgb() }
                ColorSlider(label = "B", value = b, color = Color.Blue) { b = it; fromRgb() }
            }
        },
        confirmButton = {
            TextButton(onClick = { onApply(colorLong()) }) {
                Text(strings.colorApply)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.colorCancel)
            }
        }
    )
}

/**
 * Круг оттенков: угол — оттенок (0° справа, по часовой), расстояние от
 * центра — насыщенность. Яркость задаётся отдельным ползунком и здесь
 * только затемняет круг.
 */
@Composable
private fun ColorWheel(
    hue: Float,
    saturation: Float,
    value: Float,
    onChange: (hue: Float, saturation: Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val hues = remember { listOf(0f, 60f, 120f, 180f, 240f, 300f, 360f).map { Color.hsv(it, 1f, 1f) } }
    val latest by rememberUpdatedState(onChange)
    fun pick(p: Offset, w: Int, h: Int) {
        val radius = min(w, h) / 2f
        val dx = p.x - w / 2f
        val dy = p.y - h / 2f
        val angle = (atan2(dy, dx) * 180 / kotlin.math.PI).toFloat()
        latest((angle + 360) % 360, (hypot(dx, dy) / radius).coerceIn(0f, 1f))
    }
    Canvas(
        modifier
            .pointerInput(Unit) { detectTapGestures { pick(it, size.width, size.height) } }
            .pointerInput(Unit) {
                detectDragGestures(onDragStart = { pick(it, size.width, size.height) }) { change, _ ->
                    change.consume()
                    pick(change.position, size.width, size.height)
                }
            }
    ) {
        val radius = size.minDimension / 2
        drawCircle(Brush.sweepGradient(hues, center), radius)
        drawCircle(Brush.radialGradient(listOf(Color.White, Color.White.copy(alpha = 0f)), center, radius), radius)
        if (value < 1f) drawCircle(Color.Black.copy(alpha = 1f - value), radius)

        val rad = hue * kotlin.math.PI.toFloat() / 180
        val thumb = Offset(center.x + cos(rad) * saturation * radius, center.y + sin(rad) * saturation * radius)
        drawCircle(Color.hsv(hue, saturation, value), 11.dp.toPx(), thumb)
        drawCircle(Color.White, 11.dp.toPx(), thumb, style = Stroke(3.dp.toPx()))
        drawCircle(Color.Black.copy(alpha = 0.4f), 12.5.dp.toPx(), thumb, style = Stroke(1.dp.toPx()))
    }
}

/** RGB 0..255 → (оттенок 0..360, насыщенность 0..1, яркость 0..1). */
internal fun rgbToHsv(r: Int, g: Int, b: Int): Triple<Float, Float, Float> {
    val rf = r / 255f; val gf = g / 255f; val bf = b / 255f
    val max = maxOf(rf, gf, bf)
    val d = max - minOf(rf, gf, bf)
    val h = when {
        d == 0f -> 0f
        max == rf -> 60 * (((gf - bf) / d) % 6)
        max == gf -> 60 * ((bf - rf) / d + 2)
        else -> 60 * ((rf - gf) / d + 4)
    }
    return Triple((h + 360) % 360, if (max == 0f) 0f else d / max, max)
}

@Composable
private fun ColorSlider(
    label: String,
    value: Int,
    color: Color,
    labelWidth: Int = 20,
    onValueChange: (Int) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.width(labelWidth.dp)
        )
        Slider(
            value = value.toFloat(),
            onValueChange = { onValueChange(it.roundToInt()) },
            valueRange = 0f..255f,
            modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(
                thumbColor = color,
                activeTrackColor = color
            )
        )
        Text(
            text = value.toString().padStart(3),
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.width(30.dp)
        )
    }
}
