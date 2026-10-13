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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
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

/**
 * Шторка выбора цвета: «было / стало», круг оттенков, ползунки яркости и
 * насыщенности и HEX. Зеркало openColorPicker в webapp/js/screens/appearance.js.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ColorPickerDialog(
    title: String,
    currentColor: Long,
    strings: Strings,
    onApply: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    // Круг и ползунки правят HSV, HEX — RGB; у серого оттенок не теряется.
    var hsv by remember {
        mutableStateOf(rgbToHsv(((currentColor shr 16) and 0xFF).toInt(), ((currentColor shr 8) and 0xFF).toInt(), (currentColor and 0xFF).toInt()))
    }
    val color = Color.hsv(hsv.first, hsv.second, hsv.third)
    fun hexOf(c: Color) = listOf(c.red, c.green, c.blue).joinToString("") { (it * 255).roundToInt().toString(16).uppercase().padStart(2, '0') }
    var hexInput by remember { mutableStateOf(hexOf(color)) }
    fun setHsv(h: Float, s: Float, v: Float) {
        hsv = Triple(h, s, v)
        hexInput = hexOf(Color.hsv(h, s, v))
    }
    val colorLong = 0xFF000000 or (color.toArgb().toLong() and 0xFFFFFF)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Text(strings.text("colorPickerHint"), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

            // Было → стало
            Row(Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(14.dp))) {
                listOf(Color(currentColor) to strings.text("colorWas"), color to strings.text("colorNow")).forEach { (c, label) ->
                    Box(Modifier.weight(1f).fillMaxHeight().background(c), contentAlignment = Alignment.Center) {
                        Text(label, style = MaterialTheme.typography.labelMedium, color = if (c.luminance() > 0.5f) Color.Black else Color.White)
                    }
                }
            }

            ColorWheel(
                hue = hsv.first,
                saturation = hsv.second,
                value = hsv.third,
                onChange = { h, sat -> setHsv(h, sat, hsv.third) },
                modifier = Modifier.align(Alignment.CenterHorizontally).size(220.dp),
            )
            ColorSlider(
                label = strings.text("colorBrightness"),
                value = (hsv.third * 100).roundToInt(),
                color = Color.hsv(hsv.first, hsv.second, 1f),
            ) { setHsv(hsv.first, hsv.second, it / 100f) }
            ColorSlider(
                label = strings.text("colorSaturation"),
                value = (hsv.second * 100).roundToInt(),
                color = Color.hsv(hsv.first, 1f, hsv.third.coerceAtLeast(0.4f)),
            ) { setHsv(hsv.first, it / 100f, hsv.third) }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("HEX", style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(110.dp))
                OutlinedTextField(
                    value = hexInput,
                    onValueChange = { input ->
                        val clean = input.replace("#", "").take(6)
                        hexInput = clean
                        val parsed = clean.takeIf { it.length == 6 }?.toLongOrNull(16)
                        if (parsed != null) {
                            val (h, sat, v) = rgbToHsv(((parsed shr 16) and 0xFF).toInt(), ((parsed shr 8) and 0xFF).toInt(), (parsed and 0xFF).toInt())
                            hsv = Triple(if (sat == 0f) hsv.first else h, sat, v)
                        }
                    },
                    modifier = Modifier.weight(1f),
                    prefix = { Text("#") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters)
                )
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(onClick = onDismiss) { Text(strings.colorCancel) }
                Button(onClick = { onApply(colorLong) }) { Text(strings.colorApply) }
            }
        }
    }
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
    onValueChange: (Int) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.width(110.dp)
        )
        Slider(
            value = value.toFloat(),
            onValueChange = { onValueChange(it.roundToInt()) },
            valueRange = 0f..100f,
            modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(
                thumbColor = color,
                activeTrackColor = color
            )
        )
        Text(
            text = value.toString(),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.width(32.dp).padding(start = 8.dp)
        )
    }
}
