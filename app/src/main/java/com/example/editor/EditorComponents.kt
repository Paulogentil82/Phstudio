package com.example.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.histogram.HistogramData
import com.example.ui.theme.NumericReadoutStyle
import kotlin.math.abs

@Composable
fun PrecisionSlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    defaultValue: Float = 0f,
    formatValue: (Float) -> String = { v ->
        val i = v.toInt()
        if (i > 0) "+$i" else "$i"
    },
    hapticsEnabled: Boolean = true,
    testTagName: String? = null,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    var showManualInput by remember { mutableStateOf(false) }
    val isModified = abs(value - defaultValue) > 0.005f

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .pointerInput(defaultValue) {
                detectTapGestures(
                    onDoubleTap = {
                        if (hapticsEnabled) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onValueChange(defaultValue)
                        onValueChangeFinished()
                    }
                )
            }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = if (isModified) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = formatValue(value),
                style = NumericReadoutStyle,
                color = if (isModified) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .clickable { showManualInput = true }
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = if (isModified) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                activeTrackColor = MaterialTheme.colorScheme.primary,
                inactiveTrackColor = MaterialTheme.colorScheme.outline
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(30.dp)
                .then(if (testTagName != null) Modifier.testTag(testTagName) else Modifier)
        )
    }

    if (showManualInput) {
        var inputText by remember(value) { mutableStateOf(String.format("%.2f", value).replace(",", ".")) }
        AlertDialog(
            onDismissRequest = { showManualInput = false },
            title = { Text(label) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Intervalo: ${valueRange.start} até ${valueRange.endInclusive} (Toque duplo no controle para redefinir)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        label = { Text("Valor numérico") }
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val parsed = inputText.replace(",", ".").toFloatOrNull()
                    if (parsed != null) {
                        onValueChange(parsed.coerceIn(valueRange.start, valueRange.endInclusive))
                        onValueChangeFinished()
                    }
                    showManualInput = false
                }) {
                    Text("Aplicar")
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        onValueChange(defaultValue)
                        onValueChangeFinished()
                        showManualInput = false
                    }) {
                        Text("Redefinir")
                    }
                    TextButton(onClick = { showManualInput = false }) {
                        Text("Cancelar")
                    }
                }
            }
        )
    }
}

@Composable
fun HistogramOverlay(
    histogram: HistogramData,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .width(176.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xCC101114))
            .padding(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (histogram.shadowClippingPercent > 0.5f) {
                    "▼ ${String.format("%.1f%%", histogram.shadowClippingPercent)}"
                } else "RGB",
                style = NumericReadoutStyle,
                color = if (histogram.shadowClippingPercent > 0.5f) Color(0xFF60A5FA) else Color(0xFFA1A1AA)
            )
            Text(
                text = if (histogram.highlightClippingPercent > 0.5f) {
                    "▲ ${String.format("%.1f%%", histogram.highlightClippingPercent)}"
                } else "HIST",
                style = NumericReadoutStyle,
                color = if (histogram.highlightClippingPercent > 0.5f) Color(0xFFEF4444) else Color(0xFFA1A1AA)
            )
        }
        Spacer(Modifier.height(4.dp))
        HistogramCanvas(
            histogram = histogram,
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
        )
    }
}

@Composable
fun HistogramCanvas(
    histogram: HistogramData,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        fun drawChannel(bins: FloatArray, color: Color) {
            val path = Path().apply {
                moveTo(0f, h)
                for (i in 0..255 step 2) {
                    val x = (i / 255f) * w
                    val y = h - bins[i].coerceIn(0f, 1f) * h
                    lineTo(x, y)
                }
                lineTo(w, h)
                close()
            }
            drawPath(path, color)
        }

        // Subtle grid thirds
        for (i in 1..3) {
            val gx = w * (i / 4f)
            drawLine(Color.White.copy(alpha = 0.08f), Offset(gx, 0f), Offset(gx, h), strokeWidth = 1f)
        }

        drawChannel(histogram.luminance, Color.White.copy(alpha = 0.22f))
        drawChannel(histogram.red, Color(0xFFEF4444).copy(alpha = 0.36f))
        drawChannel(histogram.green, Color(0xFF22C55E).copy(alpha = 0.34f))
        drawChannel(histogram.blue, Color(0xFF3B82F6).copy(alpha = 0.38f))
    }
}

/**
 * PH Studio 1.7 Extended HDR Histogram showing both the SDR [0..1] range and the
 * highlighted extended HDR range (+0..+4 EV above SDR reference white) with vertical
 * SDR reference white divider and out-of-gamut / clipping readouts.
 */
@Composable
fun HdrHistogramOverlay(
    hdrHistogram: com.example.hdr.HdrHistogramData,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .width(204.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xD9101114))
            .padding(8.dp)
            .testTag("editor_hdr_histogram_overlay")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "SDR | HDR +${String.format("%.1f", hdrHistogram.maxStopsAboveSdrWhite)} EV",
                style = NumericReadoutStyle,
                color = Color(0xFF38BDF8)
            )
            Text(
                text = if (hdrHistogram.outOfGamutPercent > 0.2f) {
                    "OOG ${String.format("%.1f%%", hdrHistogram.outOfGamutPercent)}"
                } else {
                    "▲ ${String.format("%.1f%%", hdrHistogram.hdrClippingPercent)}"
                },
                style = NumericReadoutStyle,
                color = if (hdrHistogram.hdrClippingPercent > 0.5f || hdrHistogram.outOfGamutPercent > 1f) {
                    Color(0xFFF59E0B)
                } else {
                    Color(0xFFA1A1AA)
                }
            )
        }
        Spacer(Modifier.height(4.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
        ) {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) return@Canvas
            val totalBins = hdrHistogram.totalBins.coerceAtLeast(1)
            val sdrWhiteX = (hdrHistogram.sdrWhiteMarkerIndex.toFloat() / totalBins.toFloat()) * w

            // Subtle amber highlight tint for the extended HDR region beyond SDR diffuse white
            drawRect(
                color = Color(0x26F59E0B),
                topLeft = Offset(sdrWhiteX, 0f),
                size = androidx.compose.ui.geometry.Size(w - sdrWhiteX, h)
            )

            fun drawBins(bins: FloatArray, color: Color) {
                val path = Path().apply {
                    moveTo(0f, h)
                    for (i in bins.indices) {
                        val x = (i.toFloat() / (bins.size - 1).coerceAtLeast(1)) * w
                        val y = h - bins[i].coerceIn(0f, 1f) * h
                        lineTo(x, y)
                    }
                    lineTo(w, h)
                    close()
                }
                drawPath(path, color)
            }

            drawBins(hdrHistogram.luminanceBins, Color.White.copy(alpha = 0.28f))
            drawBins(hdrHistogram.redBins, Color(0xFFEF4444).copy(alpha = 0.36f))
            drawBins(hdrHistogram.greenBins, Color(0xFF22C55E).copy(alpha = 0.34f))
            drawBins(hdrHistogram.blueBins, Color(0xFF3B82F6).copy(alpha = 0.38f))

            // Vertical SDR Reference White Marker
            drawLine(
                color = Color(0xFFF59E0B),
                start = Offset(sdrWhiteX, 0f),
                end = Offset(sdrWhiteX, h),
                strokeWidth = 1.5f
            )
        }
    }
}

