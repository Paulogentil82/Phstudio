package com.example.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.ColorChannelSettings
import com.example.domain.model.ColorGradingSettings
import com.example.domain.model.ColorWheelSettings
import com.example.domain.model.CurvePoint
import com.example.domain.model.DetailSettings
import com.example.domain.model.EffectsSettings
import com.example.domain.model.HSLSettings
import com.example.domain.model.HslColorChannel
import com.example.domain.model.ToneCurve
import com.example.domain.model.ToneCurveSettings
import com.example.histogram.HistogramData
import com.example.imageprocessing.ToneCurveMath
import com.example.ui.theme.HslChannelAqua
import com.example.ui.theme.HslChannelBlue
import com.example.ui.theme.HslChannelGreen
import com.example.ui.theme.HslChannelMagenta
import com.example.ui.theme.HslChannelOrange
import com.example.ui.theme.HslChannelPurple
import com.example.ui.theme.HslChannelRed
import com.example.ui.theme.HslChannelYellow
import com.example.ui.theme.NumericReadoutStyle
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

private enum class CurveChannelTab(val labelPt: String, val color: Color) {
    MASTER("RGB", Color(0xFFF5F5F5)),
    RED("R", Color(0xFFEF4444)),
    GREEN("G", Color(0xFF22C55E)),
    BLUE("B", Color(0xFF3B82F6))
}

@Composable
fun CurvesToolPanel(
    curves: ToneCurveSettings,
    histogram: HistogramData,
    onInteractive: (ToneCurveSettings) -> Unit,
    onCommit: (String) -> Unit,
    onResetAll: () -> Unit
) {
    var activeTab by remember { mutableStateOf(CurveChannelTab.MASTER) }
    var draggedIndex by remember { mutableIntStateOf(-1) }

    val activeCurve = when (activeTab) {
        CurveChannelTab.MASTER -> curves.master
        CurveChannelTab.RED -> curves.red
        CurveChannelTab.GREEN -> curves.green
        CurveChannelTab.BLUE -> curves.blue
    }

    fun updateActiveCurve(newCurve: ToneCurve) {
        val next = when (activeTab) {
            CurveChannelTab.MASTER -> curves.copy(master = newCurve)
            CurveChannelTab.RED -> curves.copy(red = newCurve)
            CurveChannelTab.GREEN -> curves.copy(green = newCurve)
            CurveChannelTab.BLUE -> curves.copy(blue = newCurve)
        }
        onInteractive(next)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CurveChannelTab.entries.forEach { tab ->
                    FilterChip(
                        selected = activeTab == tab,
                        onClick = { activeTab = tab },
                        label = { Text(tab.labelPt, color = if (activeTab == tab) tab.color else MaterialTheme.colorScheme.onSurfaceVariant) }
                    )
                }
            }
            Row {
                TextButton(
                    onClick = {
                        updateActiveCurve(ToneCurve())
                        onCommit("Redefinir curva ${activeTab.labelPt}")
                    },
                    contentPadding = PaddingValues(horizontal = 6.dp)
                ) {
                    Text("Canal", style = MaterialTheme.typography.labelMedium)
                }
                TextButton(onClick = onResetAll, contentPadding = PaddingValues(horizontal = 6.dp)) {
                    Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(15.dp))
                    Text("Todas", style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(148.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0xFF121418))
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(6.dp))
        ) {
            HistogramCanvas(
                histogram = histogram,
                modifier = Modifier.fillMaxSize()
            )
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(activeTab, activeCurve) {
                        detectTapGestures(
                            onTap = { pos ->
                                val nx = (pos.x / size.width.toFloat()).coerceIn(0.02f, 0.98f)
                                val ny = (1f - pos.y / size.height.toFloat()).coerceIn(0f, 1f)
                                val pts = activeCurve.points.toMutableList()
                                if (pts.size < 10 && pts.none { kotlin.math.abs(it.x - nx) < 0.05f }) {
                                    pts.add(CurvePoint(nx, ny))
                                    pts.sortBy { it.x }
                                    updateActiveCurve(ToneCurve(pts))
                                    onCommit("Ponto de curva")
                                }
                            },
                            onDoubleTap = { pos ->
                                val nx = pos.x / size.width.toFloat()
                                val ny = 1f - pos.y / size.height.toFloat()
                                val pts = activeCurve.points.toMutableList()
                                // Find closest interior point and remove it
                                val targetIdx = pts.indices
                                    .filter { it > 0 && it < pts.lastIndex }
                                    .minByOrNull { hypot(pts[it].x - nx, pts[it].y - ny) }
                                if (targetIdx != null && hypot(pts[targetIdx].x - nx, pts[targetIdx].y - ny) < 0.14f) {
                                    pts.removeAt(targetIdx)
                                    updateActiveCurve(ToneCurve(pts))
                                    onCommit("Remover ponto de curva")
                                }
                            }
                        )
                    }
                    .pointerInput(activeTab, activeCurve) {
                        detectDragGestures(
                            onDragStart = { pos ->
                                val nx = pos.x / size.width.toFloat()
                                val ny = 1f - pos.y / size.height.toFloat()
                                val pts = activeCurve.points
                                val closest = pts.indices.minByOrNull { hypot(pts[it].x - nx, pts[it].y - ny) }
                                draggedIndex = if (closest != null && hypot(pts[closest].x - nx, pts[closest].y - ny) < 0.16f) {
                                    closest
                                } else -1
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                if (draggedIndex !in activeCurve.points.indices) return@detectDragGestures
                                val pts = activeCurve.points.toMutableList()
                                val nx = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                                val ny = (1f - change.position.y / size.height.toFloat()).coerceIn(0f, 1f)
                                val newX = when (draggedIndex) {
                                    0 -> 0f
                                    pts.lastIndex -> 1f
                                    else -> nx.coerceIn(pts[draggedIndex - 1].x + 0.02f, pts[draggedIndex + 1].x - 0.02f)
                                }
                                pts[draggedIndex] = CurvePoint(newX, ny)
                                updateActiveCurve(ToneCurve(pts))
                            },
                            onDragEnd = {
                                if (draggedIndex >= 0) {
                                    draggedIndex = -1
                                    onCommit("Curva ${activeTab.labelPt}")
                                }
                            }
                        )
                    }
            ) {
                val w = size.width
                val h = size.height

                // Reference diagonal & 4x4 grid
                for (i in 1..3) {
                    val gx = w * (i / 4f)
                    val gy = h * (i / 4f)
                    drawLine(Color.White.copy(alpha = 0.08f), Offset(gx, 0f), Offset(gx, h), 1f)
                    drawLine(Color.White.copy(alpha = 0.08f), Offset(0f, gy), Offset(w, gy), 1f)
                }
                drawLine(Color.White.copy(alpha = 0.18f), Offset(0f, h), Offset(w, 0f), 1.5f)

                // Spline LUT path
                val lut = ToneCurveMath.buildLut(activeCurve)
                val path = Path().apply {
                    for (i in 0..255 step 2) {
                        val px = (i / 255f) * w
                        val py = (1f - lut[i]) * h
                        if (i == 0) moveTo(px, py) else lineTo(px, py)
                    }
                }
                drawPath(path, activeTab.color, style = Stroke(width = 3f))

                // Control points
                activeCurve.points.forEach { pt ->
                    val center = Offset(pt.x * w, (1f - pt.y) * h)
                    drawCircle(Color(0xFF101114), radius = 10f, center = center)
                    drawCircle(activeTab.color, radius = 10f, center = center, style = Stroke(width = 3f))
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Toque para adicionar ponto • Arraste para moldar • Toque duplo no ponto para remover",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun HslToolPanel(
    hsl: HSLSettings,
    hapticsEnabled: Boolean,
    onInteractive: (HSLSettings) -> Unit,
    onCommit: (String) -> Unit,
    onResetAll: () -> Unit
) {
    var activeChannel by remember { mutableStateOf(HslColorChannel.RED) }
    val channelSettings = hsl.get(activeChannel)

    val channelMeta = remember {
        listOf(
            HslColorChannel.RED to ("Vermelho" to HslChannelRed),
            HslColorChannel.ORANGE to ("Laranja" to HslChannelOrange),
            HslColorChannel.YELLOW to ("Amarelo" to HslChannelYellow),
            HslColorChannel.GREEN to ("Verde" to HslChannelGreen),
            HslColorChannel.AQUA to ("Ciano" to HslChannelAqua),
            HslColorChannel.BLUE to ("Azul" to HslChannelBlue),
            HslColorChannel.PURPLE to ("Roxo" to HslChannelPurple),
            HslColorChannel.MAGENTA to ("Magenta" to HslChannelMagenta)
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            channelMeta.forEach { (ch, pair) ->
                val (_, color) = pair
                val selected = activeChannel == ch
                val modified = !hsl.get(ch).isNeutral()
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .clickable { activeChannel = ch }
                        .border(
                            width = if (selected) 2.5.dp else if (modified) 1.5.dp else 0.dp,
                            color = if (selected) Color.White else if (modified) color else Color.Transparent,
                            shape = CircleShape
                        )
                        .padding(4.dp)
                        .clip(CircleShape)
                        .background(color)
                )
            }
        }

        Spacer(Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val activeLabel = channelMeta.first { it.first == activeChannel }.second.first
            Text(activeLabel, style = MaterialTheme.typography.titleSmall)
            Row {
                TextButton(
                    onClick = {
                        onInteractive(hsl.withChannel(activeChannel, ColorChannelSettings()))
                        onCommit("Redefinir $activeLabel")
                    },
                    contentPadding = PaddingValues(horizontal = 6.dp)
                ) {
                    Text("Redefinir cor", style = MaterialTheme.typography.labelMedium)
                }
                TextButton(onClick = onResetAll, contentPadding = PaddingValues(horizontal = 6.dp)) {
                    Text("Todas", style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        PrecisionSlider(
            label = stringResource(R.string.hsl_hue),
            value = channelSettings.hue,
            valueRange = -100f..100f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onInteractive(hsl.withChannel(activeChannel, channelSettings.copy(hue = it))) },
            onValueChangeFinished = { onCommit("HSL Matiz") }
        )
        PrecisionSlider(
            label = stringResource(R.string.hsl_saturation),
            value = channelSettings.saturation,
            valueRange = -100f..100f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onInteractive(hsl.withChannel(activeChannel, channelSettings.copy(saturation = it))) },
            onValueChangeFinished = { onCommit("HSL Saturação") }
        )
        PrecisionSlider(
            label = stringResource(R.string.hsl_luminance),
            value = channelSettings.luminance,
            valueRange = -100f..100f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onInteractive(hsl.withChannel(activeChannel, channelSettings.copy(luminance = it))) },
            onValueChangeFinished = { onCommit("HSL Luminância") }
        )
    }
}

private enum class GradingWheelTab(val labelPt: String) {
    SHADOWS("Sombras"),
    MIDTONES("Meios-tons"),
    HIGHLIGHTS("Realces"),
    GLOBAL("Global")
}

@Composable
fun ColorGradingToolPanel(
    grading: ColorGradingSettings,
    hapticsEnabled: Boolean,
    onInteractive: (ColorGradingSettings) -> Unit,
    onCommit: (String) -> Unit,
    onResetAll: () -> Unit
) {
    var activeTab by remember { mutableStateOf(GradingWheelTab.SHADOWS) }
    val wheel = when (activeTab) {
        GradingWheelTab.SHADOWS -> grading.shadows
        GradingWheelTab.MIDTONES -> grading.midtones
        GradingWheelTab.HIGHLIGHTS -> grading.highlights
        GradingWheelTab.GLOBAL -> grading.global
    }

    fun updateWheel(nextWheel: ColorWheelSettings) {
        val next = when (activeTab) {
            GradingWheelTab.SHADOWS -> grading.copy(shadows = nextWheel)
            GradingWheelTab.MIDTONES -> grading.copy(midtones = nextWheel)
            GradingWheelTab.HIGHLIGHTS -> grading.copy(highlights = nextWheel)
            GradingWheelTab.GLOBAL -> grading.copy(global = nextWheel)
        }
        onInteractive(next)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                GradingWheelTab.entries.forEach { tab ->
                    FilterChip(
                        selected = activeTab == tab,
                        onClick = { activeTab = tab },
                        label = { Text(tab.labelPt, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
            TextButton(onClick = onResetAll, contentPadding = PaddingValues(horizontal = 4.dp)) {
                Icon(Icons.Default.RestartAlt, contentDescription = "Redefinir Color Grading", modifier = Modifier.size(16.dp))
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            ColorWheelControl(
                hue = wheel.hue,
                saturation = wheel.saturation,
                onChange = { h, s -> updateWheel(wheel.copy(hue = h, saturation = s)) },
                onCommit = { onCommit("Color Grading ${activeTab.labelPt}") },
                onReset = {
                    updateWheel(ColorWheelSettings())
                    onCommit("Redefinir ${activeTab.labelPt}")
                }
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "H ${wheel.hue.toInt()}° • S ${wheel.saturation.toInt()}%",
                    style = NumericReadoutStyle,
                    color = MaterialTheme.colorScheme.primary
                )
                PrecisionSlider(
                    label = "Luminância",
                    value = wheel.luminance,
                    valueRange = -100f..100f,
                    hapticsEnabled = hapticsEnabled,
                    onValueChange = { updateWheel(wheel.copy(luminance = it)) },
                    onValueChangeFinished = { onCommit("Luminância ${activeTab.labelPt}") }
                )
                PrecisionSlider(
                    label = stringResource(R.string.grading_blending),
                    value = grading.blending,
                    valueRange = 0f..100f,
                    defaultValue = 50f,
                    hapticsEnabled = hapticsEnabled,
                    onValueChange = { onInteractive(grading.copy(blending = it)) },
                    onValueChangeFinished = { onCommit("Mesclagem") }
                )
                PrecisionSlider(
                    label = stringResource(R.string.grading_balance),
                    value = grading.balance,
                    valueRange = -100f..100f,
                    hapticsEnabled = hapticsEnabled,
                    onValueChange = { onInteractive(grading.copy(balance = it)) },
                    onValueChangeFinished = { onCommit("Equilíbrio") }
                )
            }
        }
    }
}

@Composable
private fun ColorWheelControl(
    hue: Float,
    saturation: Float,
    onChange: (Float, Float) -> Unit,
    onCommit: () -> Unit,
    onReset: () -> Unit
) {
    val hueColors = remember {
        listOf(
            Color(0xFFFF3B30),
            Color(0xFFFFCC00),
            Color(0xFF34C759),
            Color(0xFF00C7BE),
            Color(0xFF007AFF),
            Color(0xFFAF52DE),
            Color(0xFFFF2D55),
            Color(0xFFFF3B30)
        )
    }

    Canvas(
        modifier = Modifier
            .size(116.dp)
            .clip(CircleShape)
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { onReset() })
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDrag = { change, _ ->
                        change.consume()
                        val cx = size.width * 0.5f
                        val cy = size.height * 0.5f
                        val radius = (size.width * 0.48f).coerceAtLeast(1f)
                        val dx = change.position.x - cx
                        val dy = change.position.y - cy
                        val dist = (hypot(dx, dy) / radius).coerceIn(0f, 1f)
                        val angle = ((Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()) + 360f) % 360f
                        onChange(angle, dist * 100f)
                    },
                    onDragEnd = { onCommit() }
                )
            }
    ) {
        val center = Offset(size.width * 0.5f, size.height * 0.5f)
        val radius = size.minDimension * 0.48f

        drawCircle(
            brush = Brush.sweepGradient(hueColors, center),
            radius = radius,
            center = center
        )
        drawCircle(
            brush = Brush.radialGradient(
                listOf(Color(0xFF1F2229), Color.Transparent),
                center = center,
                radius = radius
            ),
            radius = radius,
            center = center
        )
        drawCircle(Color.White.copy(alpha = 0.25f), radius = radius, center = center, style = Stroke(2f))
        // Crosshair
        drawLine(Color.White.copy(alpha = 0.2f), Offset(center.x - 8f, center.y), Offset(center.x + 8f, center.y), 1.5f)
        drawLine(Color.White.copy(alpha = 0.2f), Offset(center.x, center.y - 8f), Offset(center.x, center.y + 8f), 1.5f)

        val rad = Math.toRadians(hue.toDouble())
        val normSat = (saturation / 100f).coerceIn(0f, 1f)
        val knob = Offset(
            center.x + (cos(rad) * radius * normSat).toFloat(),
            center.y + (sin(rad) * radius * normSat).toFloat()
        )
        drawLine(Color.White.copy(alpha = 0.6f), center, knob, 2f)
        drawCircle(Color.White, radius = 8f, center = knob)
        drawCircle(Color(0xFF101114), radius = 4f, center = knob)
    }
}

@Composable
fun EffectsToolPanel(
    effects: EffectsSettings,
    hapticsEnabled: Boolean,
    onInteractive: (EffectsSettings) -> Unit,
    onCommit: (String) -> Unit,
    onResetCategory: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onResetCategory, contentPadding = PaddingValues(horizontal = 6.dp)) {
                Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("Redefinir Efeitos", style = MaterialTheme.typography.labelMedium)
            }
        }
        PrecisionSlider(
            label = stringResource(R.string.effect_texture),
            value = effects.texture,
            valueRange = -100f..100f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onInteractive(effects.copy(texture = it)) },
            onValueChangeFinished = { onCommit("Textura") }
        )
        PrecisionSlider(
            label = stringResource(R.string.effect_clarity),
            value = effects.clarity,
            valueRange = -100f..100f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onInteractive(effects.copy(clarity = it)) },
            onValueChangeFinished = { onCommit("Claridade") }
        )
        PrecisionSlider(
            label = stringResource(R.string.effect_dehaze),
            value = effects.dehaze,
            valueRange = -100f..100f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onInteractive(effects.copy(dehaze = it)) },
            onValueChangeFinished = { onCommit("Desembaçar") }
        )
        PrecisionSlider(
            label = stringResource(R.string.effect_vignette_amount),
            value = effects.vignetteAmount,
            valueRange = -100f..100f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onInteractive(effects.copy(vignetteAmount = it)) },
            onValueChangeFinished = { onCommit("Vinheta") }
        )
        if (kotlin.math.abs(effects.vignetteAmount) > 0.5f) {
            PrecisionSlider(
                label = stringResource(R.string.effect_vignette_midpoint),
                value = effects.vignetteMidpoint,
                valueRange = 0f..100f,
                defaultValue = 50f,
                hapticsEnabled = hapticsEnabled,
                onValueChange = { onInteractive(effects.copy(vignetteMidpoint = it)) },
                onValueChangeFinished = { onCommit("Ponto médio vinheta") }
            )
            PrecisionSlider(
                label = stringResource(R.string.effect_vignette_roundness),
                value = effects.vignetteRoundness,
                valueRange = -100f..100f,
                hapticsEnabled = hapticsEnabled,
                onValueChange = { onInteractive(effects.copy(vignetteRoundness = it)) },
                onValueChangeFinished = { onCommit("Arredondamento vinheta") }
            )
            PrecisionSlider(
                label = stringResource(R.string.effect_vignette_feather),
                value = effects.vignetteFeather,
                valueRange = 0f..100f,
                defaultValue = 50f,
                hapticsEnabled = hapticsEnabled,
                onValueChange = { onInteractive(effects.copy(vignetteFeather = it)) },
                onValueChangeFinished = { onCommit("Difusão vinheta") }
            )
        }
        PrecisionSlider(
            label = stringResource(R.string.effect_grain_amount),
            value = effects.grainAmount,
            valueRange = 0f..100f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onInteractive(effects.copy(grainAmount = it)) },
            onValueChangeFinished = { onCommit("Granulação") }
        )
        if (effects.grainAmount > 0.5f) {
            PrecisionSlider(
                label = stringResource(R.string.effect_grain_size),
                value = effects.grainSize,
                valueRange = 0f..100f,
                defaultValue = 35f,
                hapticsEnabled = hapticsEnabled,
                onValueChange = { onInteractive(effects.copy(grainSize = it)) },
                onValueChangeFinished = { onCommit("Tamanho do grão") }
            )
            PrecisionSlider(
                label = stringResource(R.string.effect_grain_roughness),
                value = effects.grainRoughness,
                valueRange = 0f..100f,
                defaultValue = 50f,
                hapticsEnabled = hapticsEnabled,
                onValueChange = { onInteractive(effects.copy(grainRoughness = it)) },
                onValueChangeFinished = { onCommit("Aspereza do grão") }
            )
        }
        PrecisionSlider(
            label = stringResource(R.string.effect_matte),
            value = effects.matte,
            valueRange = 0f..100f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onInteractive(effects.copy(matte = it)) },
            onValueChangeFinished = { onCommit("Efeito Matte") }
        )
        PrecisionSlider(
            label = stringResource(R.string.effect_soft_glow),
            value = effects.softGlow,
            valueRange = 0f..100f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onInteractive(effects.copy(softGlow = it)) },
            onValueChangeFinished = { onCommit("Brilho Suave") }
        )
    }
}

@Composable
fun DetailToolPanel(
    detail: DetailSettings,
    hapticsEnabled: Boolean,
    onInteractive: (DetailSettings) -> Unit,
    onCommit: (String) -> Unit,
    onResetCategory: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onResetCategory, contentPadding = PaddingValues(horizontal = 6.dp)) {
                Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("Redefinir Detalhes", style = MaterialTheme.typography.labelMedium)
            }
        }
        PrecisionSlider(
            label = stringResource(R.string.detail_sharpening),
            value = detail.sharpening,
            valueRange = 0f..150f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onInteractive(detail.copy(sharpening = it)) },
            onValueChangeFinished = { onCommit("Nitidez") }
        )
        PrecisionSlider(
            label = stringResource(R.string.detail_radius),
            value = detail.sharpeningRadius,
            valueRange = 0.5f..3.0f,
            defaultValue = 1.0f,
            formatValue = { String.format("%.1f px", it) },
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onInteractive(detail.copy(sharpeningRadius = it)) },
            onValueChangeFinished = { onCommit("Raio nitidez") }
        )
        PrecisionSlider(
            label = stringResource(R.string.detail_enhancement),
            value = detail.detailEnhancement,
            valueRange = 0f..100f,
            defaultValue = 25f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onInteractive(detail.copy(detailEnhancement = it)) },
            onValueChangeFinished = { onCommit("Detalhe nitidez") }
        )
        PrecisionSlider(
            label = stringResource(R.string.detail_masking),
            value = detail.sharpeningMasking,
            valueRange = 0f..100f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onInteractive(detail.copy(sharpeningMasking = it)) },
            onValueChangeFinished = { onCommit("Máscara de nitidez") }
        )
        PrecisionSlider(
            label = stringResource(R.string.detail_lum_nr),
            value = detail.luminanceNoiseReduction,
            valueRange = 0f..100f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onInteractive(detail.copy(luminanceNoiseReduction = it)) },
            onValueChangeFinished = { onCommit("Redução ruído luminância") }
        )
        PrecisionSlider(
            label = stringResource(R.string.detail_color_nr),
            value = detail.colorNoiseReduction,
            valueRange = 0f..100f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onInteractive(detail.copy(colorNoiseReduction = it)) },
            onValueChangeFinished = { onCommit("Redução ruído cor") }
        )
    }
}
