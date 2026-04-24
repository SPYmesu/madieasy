package su.spyme.madieasy.ui.appearance

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import su.spyme.madieasy.ui.strings.Strings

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
    fun toHex(v: Int): String = v.toString(16).uppercase().padStart(2, '0')
    var hexInput by remember {
        mutableStateOf("${toHex(r)}${toHex(g)}${toHex(b)}")
    }

    fun colorLong(): Long = (0xFF000000) or (r.toLong() shl 16) or (g.toLong() shl 8) or b.toLong()
    fun syncHex() { hexInput = "${toHex(r)}${toHex(g)}${toHex(b)}" }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // Предпросмотр
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(colorLong()))
                )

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
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    prefix = { Text("#") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters)
                )

                // Ползунок R
                ColorSlider(label = "R", value = r, color = Color.Red) {
                    r = it; syncHex()
                }
                // Ползунок G
                ColorSlider(label = "G", value = g, color = Color.Green) {
                    g = it; syncHex()
                }
                // Ползунок B
                ColorSlider(label = "B", value = b, color = Color.Blue) {
                    b = it; syncHex()
                }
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
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.width(20.dp)
        )
        Slider(
            value = value.toFloat(),
            onValueChange = { onValueChange(it.toInt()) },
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
