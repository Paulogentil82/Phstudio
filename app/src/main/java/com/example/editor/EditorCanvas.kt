package com.example.editor

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.CropSettings
import com.example.domain.model.GeometryGuideLine
import com.example.domain.model.GuideLineOrientation
import com.example.domain.model.MaskType
import com.example.domain.model.RestorationToolType
import com.example.imageprocessing.RuntimeShaderPreview
import com.example.ui.theme.NumericReadoutStyle
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
fun EditorCanvas(
    uiState: EditorUiState,
    onSetHoldingOriginal: (Boolean) -> Unit,
    onSampleEyedropper: (Float, Float) -> Unit,
    onSampleRawEyedropper: (Float, Float) -> Unit,
    onUpdateCropInteractive: (CropSettings) -> Unit,
    onCommitCrop: () -> Unit,
    onBrushStroke: (Float, Float) -> Unit,
    onBrushCommit: () -> Unit,
    onTapAiObject: (Float, Float) -> Unit,
    onRestorationStroke: (Float, Float) -> Unit = { _, _ -> },
    onRestorationLassoPoint: (Float, Float) -> Unit = { _, _ -> },
    onRestorationSpotTap: (Float, Float) -> Unit = { _, _ -> },
    onRestorationPickSource: (Float, Float) -> Unit = { _, _ -> },
    onSampleDefringeEyedropper: (Float, Float) -> Unit = { _, _ -> },
    onUpdateGuideLine: (GeometryGuideLine) -> Unit = {},
    onGpuFallback: () -> Unit,
    modifier: Modifier = Modifier
) {
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var splitFraction by remember { mutableFloatStateOf(0.5f) }

    val activeMask = uiState.adjustments.masks.layers.find { it.id == uiState.selectedMaskId }
    val isBrushMode = uiState.selectedTool == EditorToolCategory.MASKS &&
        activeMask != null &&
        (activeMask.type == MaskType.BRUSH || uiState.isRefinementBrushActive) &&
        !uiState.isAiObjectSelectActive
    val isCropMode = uiState.selectedTool == EditorToolCategory.CROP
    val isRestorationMode = uiState.selectedTool == EditorToolCategory.RESTORATION && !uiState.isSplitCompare

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF0A0B0D))
            .clipToBounds()
            .testTag("editor_canvas")
    ) {
        val boxW = constraints.maxWidth.toFloat()
        val boxH = constraints.maxHeight.toFloat()

        val activeGpuEffect = if (
            uiState.isGpuPreviewActive &&
            !uiState.isHoldingOriginal &&
            !uiState.isSplitCompare &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        ) {
            remember(uiState.adjustments) {
                RuntimeShaderPreview.createPreviewEffect(uiState.adjustments)?.asComposeRenderEffect()
            }
        } else null

        // Automatically recover on CPU if RuntimeShader creation fails at runtime
        LaunchedEffect(uiState.isGpuPreviewActive, activeGpuEffect, uiState.isHoldingOriginal, uiState.isSplitCompare) {
            if (uiState.isGpuPreviewActive && !uiState.isHoldingOriginal && !uiState.isSplitCompare && activeGpuEffect == null) {
                onGpuFallback()
            }
        }

        val displayBmp = when {
            uiState.isHoldingOriginal -> uiState.originalBitmap
            activeGpuEffect != null -> uiState.originalBitmap
            else -> uiState.processedBitmap ?: uiState.originalBitmap
        }

        if (displayBmp == null) {
            if (uiState.isLoading) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            }
            return@BoxWithConstraints
        }

        // Compute exact fitted image rectangle inside the viewport
        val bmpAspect = displayBmp.width.toFloat() / displayBmp.height.toFloat().coerceAtLeast(1f)
        val boxAspect = boxW / boxH.coerceAtLeast(1f)
        val fitW: Float
        val fitH: Float
        if (bmpAspect > boxAspect) {
            fitW = boxW
            fitH = boxW / bmpAspect
        } else {
            fitH = boxH
            fitW = boxH * bmpAspect
        }
        val fitLeft = (boxW - fitW) * 0.5f
        val fitTop = (boxH - fitH) * 0.5f
        val imageRect = Rect(fitLeft, fitTop, fitLeft + fitW, fitTop + fitH)

        // Interactive gesture layer
        val gestureModifier = when {
            uiState.isRawEyedropperActive -> Modifier.pointerInput(imageRect) {
                detectTapGestures { offset ->
                    val nx = ((offset.x - imageRect.left) / imageRect.width).coerceIn(0f, 1f)
                    val ny = ((offset.y - imageRect.top) / imageRect.height).coerceIn(0f, 1f)
                    onSampleRawEyedropper(nx, ny)
                }
            }

            uiState.isEyedropperActive -> Modifier.pointerInput(imageRect) {
                detectTapGestures { offset ->
                    val nx = ((offset.x - imageRect.left) / imageRect.width).coerceIn(0f, 1f)
                    val ny = ((offset.y - imageRect.top) / imageRect.height).coerceIn(0f, 1f)
                    onSampleEyedropper(nx, ny)
                }
            }

            uiState.isDefringeEyedropperActive -> Modifier.pointerInput(imageRect) {
                detectTapGestures { offset ->
                    val nx = ((offset.x - imageRect.left) / imageRect.width).coerceIn(0f, 1f)
                    val ny = ((offset.y - imageRect.top) / imageRect.height).coerceIn(0f, 1f)
                    onSampleDefringeEyedropper(nx, ny)
                }
            }

            uiState.isGuidedGeometryActive -> Modifier // handled by GuidedGeometryOverlay below

            uiState.isAiObjectSelectActive -> Modifier.pointerInput(imageRect) {
                detectTapGestures { offset ->
                    val nx = ((offset.x - imageRect.left) / imageRect.width).coerceIn(0f, 1f)
                    val ny = ((offset.y - imageRect.top) / imageRect.height).coerceIn(0f, 1f)
                    onTapAiObject(nx, ny)
                }
            }

            isBrushMode -> Modifier.pointerInput(imageRect, uiState.selectedMaskId, uiState.isRefinementBrushActive) {
                detectDragGestures(
                    onDragStart = { offset ->
                        val nx = ((offset.x - imageRect.left) / imageRect.width).coerceIn(0f, 1f)
                        val ny = ((offset.y - imageRect.top) / imageRect.height).coerceIn(0f, 1f)
                        onBrushStroke(nx, ny)
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        val nx = ((change.position.x - imageRect.left) / imageRect.width).coerceIn(0f, 1f)
                        val ny = ((change.position.y - imageRect.top) / imageRect.height).coerceIn(0f, 1f)
                        onBrushStroke(nx, ny)
                    },
                    onDragEnd = { onBrushCommit() }
                )
            }

            isRestorationMode && uiState.restorationIsPickingSource -> Modifier.pointerInput(imageRect) {
                detectTapGestures { offset ->
                    val nx = ((offset.x - imageRect.left) / imageRect.width).coerceIn(0f, 1f)
                    val ny = ((offset.y - imageRect.top) / imageRect.height).coerceIn(0f, 1f)
                    onRestorationPickSource(nx, ny)
                }
            }

            isRestorationMode && uiState.restorationTool == RestorationToolType.SPOT_REMOVAL -> Modifier.pointerInput(imageRect) {
                detectTapGestures { offset ->
                    val nx = ((offset.x - imageRect.left) / imageRect.width).coerceIn(0f, 1f)
                    val ny = ((offset.y - imageRect.top) / imageRect.height).coerceIn(0f, 1f)
                    onRestorationSpotTap(nx, ny)
                }
            }

            isRestorationMode && uiState.restorationIsLassoMode -> Modifier.pointerInput(imageRect, uiState.restorationTool) {
                detectDragGestures(
                    onDragStart = { offset ->
                        val nx = ((offset.x - imageRect.left) / imageRect.width).coerceIn(0f, 1f)
                        val ny = ((offset.y - imageRect.top) / imageRect.height).coerceIn(0f, 1f)
                        onRestorationLassoPoint(nx, ny)
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        val nx = ((change.position.x - imageRect.left) / imageRect.width).coerceIn(0f, 1f)
                        val ny = ((change.position.y - imageRect.top) / imageRect.height).coerceIn(0f, 1f)
                        onRestorationLassoPoint(nx, ny)
                    }
                )
            }

            isRestorationMode -> Modifier.pointerInput(imageRect, uiState.restorationTool, uiState.restorationIsEraser) {
                detectDragGestures(
                    onDragStart = { offset ->
                        val nx = ((offset.x - imageRect.left) / imageRect.width).coerceIn(0f, 1f)
                        val ny = ((offset.y - imageRect.top) / imageRect.height).coerceIn(0f, 1f)
                        onRestorationStroke(nx, ny)
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        val nx = ((change.position.x - imageRect.left) / imageRect.width).coerceIn(0f, 1f)
                        val ny = ((change.position.y - imageRect.top) / imageRect.height).coerceIn(0f, 1f)
                        onRestorationStroke(nx, ny)
                    }
                )
            }

            isCropMode -> Modifier // handled by CropOverlay below

            uiState.isSplitCompare -> Modifier.pointerInput(boxW) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    splitFraction = (splitFraction + dragAmount.x / boxW.coerceAtLeast(1f)).coerceIn(0.05f, 0.95f)
                }
            }

            else -> Modifier
                .pointerInput(Unit) {
                    detectTransformGestures { _, panChange, zoomChange, _ ->
                        val newZoom = (zoom * zoomChange).coerceIn(1f, 5f)
                        zoom = newZoom
                        if (newZoom <= 1.02f) {
                            pan = Offset.Zero
                        } else {
                            val maxPanX = (boxW * (newZoom - 1f)) * 0.5f
                            val maxPanY = (boxH * (newZoom - 1f)) * 0.5f
                            pan = Offset(
                                (pan.x + panChange.x).coerceIn(-maxPanX, maxPanX),
                                (pan.y + panChange.y).coerceIn(-maxPanY, maxPanY)
                            )
                        }
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (zoom > 1.2f) {
                                zoom = 1f
                                pan = Offset.Zero
                            } else {
                                zoom = 2.4f
                            }
                        },
                        onPress = {
                            tryAwaitRelease()
                            onSetHoldingOriginal(false)
                        },
                        onLongPress = {
                            onSetHoldingOriginal(true)
                        }
                    )
                }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(gestureModifier)
        ) {
            if (uiState.isSplitCompare && uiState.originalBitmap != null && uiState.processedBitmap != null) {
                SplitCompareImage(
                    original = uiState.originalBitmap,
                    edited = uiState.processedBitmap,
                    splitFraction = splitFraction,
                    imageRect = imageRect
                )
            } else {
                val imageBitmap = remember(displayBmp) { displayBmp.asImageBitmap() }
                Image(
                    bitmap = imageBitmap,
                    contentDescription = uiState.project?.original?.displayName ?: "Fotografia em edição",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            renderEffect = activeGpuEffect
                            scaleX = if (isCropMode || isRestorationMode) 1f else zoom
                            scaleY = if (isCropMode || isRestorationMode) 1f else zoom
                            translationX = if (isCropMode || isRestorationMode) 0f else pan.x
                            translationY = if (isCropMode || isRestorationMode) 0f else pan.y
                        }
                )
            }

            if (isRestorationMode) {
                RestorationCanvasOverlay(
                    uiState = uiState,
                    imageRect = imageRect
                )
            }

            if ((uiState.selectedTool == EditorToolCategory.GEOMETRY || uiState.selectedTool == EditorToolCategory.OPTICS) &&
                !uiState.isSplitCompare &&
                uiState.adjustments.geometry.gridOpacity > 0.02f
            ) {
                AlignmentGridOverlay(
                    imageRect = imageRect,
                    opacity = uiState.adjustments.geometry.gridOpacity
                )
            }

            if (uiState.isGuidedGeometryActive && !uiState.isSplitCompare) {
                GuidedGeometryOverlay(
                    guides = uiState.adjustments.geometry.guidedLines,
                    imageRect = imageRect,
                    onUpdateGuideLine = onUpdateGuideLine
                )
            }

            if (isCropMode) {
                CropInteractiveOverlay(
                    crop = uiState.adjustments.crop,
                    imageRect = imageRect,
                    onUpdate = onUpdateCropInteractive,
                    onCommit = onCommitCrop
                )
            }
        }

        // Release hold-to-compare if user lifts finger
        if (uiState.isHoldingOriginal) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.78f))
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = stringResource(R.string.editor_original_badge),
                    style = NumericReadoutStyle,
                    color = Color.White
                )
            }
        }

        if (uiState.isShowingTemporaryEmbeddedPreview) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xD91E293B))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("editor_embedded_preview_badge")
            ) {
                Text(
                    text = "PRÉVIA EMBUTIDA — DECODIFICANDO RAW…",
                    style = NumericReadoutStyle,
                    color = Color(0xFFFBBF24)
                )
            }
        }

        if (uiState.isEyedropperActive || uiState.isRawEyedropperActive || uiState.isDefringeEyedropperActive) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.92f))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("editor_eyedropper_prompt_badge")
            ) {
                Text(
                    text = when {
                        uiState.isDefringeEyedropperActive -> "Toque na borda com franja roxa ou verde para amostrar"
                        uiState.isRawEyedropperActive -> "Toque em uma área neutra para balanço de branco RAW"
                        else -> "Toque em uma área neutra (branco/cinza) da foto"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White
                )
            }
        } else if (uiState.isGuidedGeometryActive) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xD91E293B))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("editor_guided_geometry_badge")
            ) {
                Text(
                    text = "Arraste as extremidades das guias sobre linhas reais e toque em Aplicar",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFF38BDF8)
                )
            }
        }

        if (uiState.isAiObjectSelectActive) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.92f))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("editor_ai_object_tap_badge")
            ) {
                Text(
                    text = stringResource(R.string.mask_ai_tap_object_prompt),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White
                )
            }
        } else if (uiState.isAiMaskingInProgress) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xD91E293B))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("editor_ai_processing_badge")
            ) {
                Text(
                    text = uiState.aiMaskingLabel ?: stringResource(R.string.mask_ai_processing),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFF38BDF8)
                )
            }
        } else if (isRestorationMode) {
            val prompt = when {
                uiState.restorationIsPickingSource -> "Toque na foto para definir o ponto de origem"
                uiState.restorationTool == RestorationToolType.SPOT_REMOVAL -> "Toque sobre uma mancha ou poeira para remover"
                uiState.restorationIsLassoMode -> "Desenhe o contorno da área e toque em Aplicar"
                uiState.restorationIsEraser -> "Arraste para apagar a seleção de recuperação"
                else -> "Pinte sobre o objeto/área e toque em Aplicar"
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.Black.copy(alpha = 0.80f))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("editor_restoration_prompt_badge")
            ) {
                Text(
                    text = prompt,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (uiState.restorationIsPickingSource) Color(0xFF4ADE80) else Color.White
                )
            }
        } else if (isBrushMode) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.Black.copy(alpha = 0.78f))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(
                    text = if (uiState.isBrushEraser) "Arraste para apagar a máscara" else "Arraste sobre a foto para pintar a máscara",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White
                )
            }
        }

        if (uiState.showHistogram && !uiState.isFullScreen) {
            val hdrHist = uiState.hdrHistogram
            if (uiState.isHdrActive && hdrHist != null) {
                HdrHistogramOverlay(
                    hdrHistogram = hdrHist,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                )
            } else {
                HistogramOverlay(
                    histogram = uiState.histogram,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                )
            }
        }

        if (zoom > 1.05f && !isCropMode) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(10.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.7f))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = "${String.format("%.1f", zoom)}×",
                    style = NumericReadoutStyle,
                    color = Color.White
                )
            }
        }

        if (uiState.isRendering) {
            CircularProgressIndicator(
                strokeWidth = 2.dp,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(12.dp)
                    .size(18.dp)
            )
        } else if (!uiState.isFullScreen && (uiState.isHdrActive || uiState.hdrMetadata?.isUltraHdr == true || uiState.hdrMetadata?.detectedColorSpace?.isWideGamut == true)) {
            val badgeText = buildString {
                when {
                    uiState.hdrMetadata?.isUltraHdr == true -> append("Ultra HDR")
                    uiState.hdrMetadata?.sourceKind == com.example.domain.model.HdrSourceKind.HDR_MERGED_RADIANCE -> append("HDR Mesclado")
                    uiState.isHdrActive -> append(uiState.adjustments.hdr.mode.labelPt)
                    else -> append("Ampla gama")
                }
                if (uiState.isRawProject) append(" • RAW")
                uiState.hdrDisplayReport?.let { rep ->
                    append(" • ")
                    append(rep.status.labelPt)
                }
                if (uiState.adjustments.hdr.softProofing.enabled) {
                    append(" • Prova: ${uiState.adjustments.hdr.softProofing.targetColorSpace.labelPt}")
                }
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(10.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.76f))
                    .padding(horizontal = 7.dp, vertical = 3.dp)
                    .testTag("editor_hdr_pipeline_badge")
            ) {
                Text(
                    text = badgeText,
                    style = NumericReadoutStyle,
                    color = if (uiState.hdrDisplayReport?.status == com.example.domain.model.HdrDisplayStatus.HDR_ACTIVE) {
                        Color(0xFF4ADE80)
                    } else {
                        Color(0xFF38BDF8)
                    }
                )
            }
        } else if (uiState.isRawProject && !uiState.isFullScreen) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(10.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.72f))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
                    .testTag("editor_raw_pipeline_badge")
            ) {
                val label = uiState.rawMetadata?.let { "${it.format.badgeText} ${it.bitDepth}-bit • Float 32" } ?: "RAW • Float 32"
                Text(
                    text = label,
                    style = NumericReadoutStyle,
                    color = Color(0xFF38BDF8)
                )
            }
        } else if (activeGpuEffect != null && !uiState.isFullScreen) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(10.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.65f))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
                    .testTag("editor_gpu_badge")
            ) {
                Text(
                    text = "GPU",
                    style = NumericReadoutStyle,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
private fun SplitCompareImage(
    original: Bitmap,
    edited: Bitmap,
    splitFraction: Float,
    imageRect: Rect
) {
    val origImg = remember(original) { original.asImageBitmap() }
    val editImg = remember(edited) { edited.asImageBitmap() }

    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val splitX = size.width * splitFraction
            val dstOffset = IntOffset(imageRect.left.roundToInt(), imageRect.top.roundToInt())
            val dstSize = IntSize(imageRect.width.roundToInt(), imageRect.height.roundToInt())

            // Left side: Original
            clipRect(left = 0f, top = 0f, right = splitX, bottom = size.height) {
                drawImage(
                    image = origImg,
                    dstOffset = dstOffset,
                    dstSize = dstSize
                )
            }
            // Right side: Edited
            clipRect(left = splitX, top = 0f, right = size.width, bottom = size.height) {
                drawImage(
                    image = editImg,
                    dstOffset = dstOffset,
                    dstSize = dstSize
                )
            }
            // Divider line & handle
            drawLine(
                color = Color.White,
                start = Offset(splitX, imageRect.top),
                end = Offset(splitX, imageRect.bottom),
                strokeWidth = 2.5f
            )
            drawCircle(
                color = Color(0xFF3B82F6),
                radius = 16f,
                center = Offset(splitX, imageRect.center.y)
            )
            drawCircle(
                color = Color.White,
                radius = 16f,
                center = Offset(splitX, imageRect.center.y),
                style = Stroke(width = 2.5f)
            )
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(10.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(Color.Black.copy(alpha = 0.72f))
                .padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Text(stringResource(R.string.editor_original_badge), style = NumericReadoutStyle, color = Color.White)
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(10.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(Color(0xCC3B82F6))
                .padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Text(stringResource(R.string.editor_edited_badge), style = NumericReadoutStyle, color = Color.White)
        }
    }
}

private enum class CropDragHandle { NONE, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT, MOVE }

@Composable
private fun CropInteractiveOverlay(
    crop: CropSettings,
    imageRect: Rect,
    onUpdate: (CropSettings) -> Unit,
    onCommit: () -> Unit
) {
    var activeHandle by remember { mutableStateOf(CropDragHandle.NONE) }

    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(imageRect, crop) {
                detectDragGestures(
                    onDragStart = { pos ->
                        val left = imageRect.left + crop.left * imageRect.width
                        val top = imageRect.top + crop.top * imageRect.height
                        val right = imageRect.left + crop.right * imageRect.width
                        val bottom = imageRect.top + crop.bottom * imageRect.height
                        val threshold = 64f
                        activeHandle = when {
                            (pos - Offset(left, top)).getDistance() < threshold -> CropDragHandle.TOP_LEFT
                            (pos - Offset(right, top)).getDistance() < threshold -> CropDragHandle.TOP_RIGHT
                            (pos - Offset(left, bottom)).getDistance() < threshold -> CropDragHandle.BOTTOM_LEFT
                            (pos - Offset(right, bottom)).getDistance() < threshold -> CropDragHandle.BOTTOM_RIGHT
                            pos.x in left..right && pos.y in top..bottom -> CropDragHandle.MOVE
                            else -> CropDragHandle.NONE
                        }
                    },
                    onDrag = { change, drag ->
                        change.consume()
                        if (activeHandle == CropDragHandle.NONE) return@detectDragGestures
                        val dx = drag.x / imageRect.width.coerceAtLeast(1f)
                        val dy = drag.y / imageRect.height.coerceAtLeast(1f)
                        val minSpan = 0.12f
                        var l = crop.left
                        var t = crop.top
                        var r = crop.right
                        var b = crop.bottom

                        when (activeHandle) {
                            CropDragHandle.TOP_LEFT -> {
                                l = (l + dx).coerceIn(0f, r - minSpan)
                                t = (t + dy).coerceIn(0f, b - minSpan)
                            }
                            CropDragHandle.TOP_RIGHT -> {
                                r = (r + dx).coerceIn(l + minSpan, 1f)
                                t = (t + dy).coerceIn(0f, b - minSpan)
                            }
                            CropDragHandle.BOTTOM_LEFT -> {
                                l = (l + dx).coerceIn(0f, r - minSpan)
                                b = (b + dy).coerceIn(t + minSpan, 1f)
                            }
                            CropDragHandle.BOTTOM_RIGHT -> {
                                r = (r + dx).coerceIn(l + minSpan, 1f)
                                b = (b + dy).coerceIn(t + minSpan, 1f)
                            }
                            CropDragHandle.MOVE -> {
                                val w = r - l
                                val h = b - t
                                l = (l + dx).coerceIn(0f, 1f - w)
                                t = (t + dy).coerceIn(0f, 1f - h)
                                r = l + w
                                b = t + h
                            }
                            CropDragHandle.NONE -> Unit
                        }
                        onUpdate(crop.copy(left = l, top = t, right = r, bottom = b))
                    },
                    onDragEnd = {
                        activeHandle = CropDragHandle.NONE
                        onCommit()
                    }
                )
            }
    ) {
        val left = imageRect.left + crop.left * imageRect.width
        val top = imageRect.top + crop.top * imageRect.height
        val right = imageRect.left + crop.right * imageRect.width
        val bottom = imageRect.top + crop.bottom * imageRect.height
        val cropW = right - left
        val cropH = bottom - top

        // Dim outside crop bounds
        val scrim = Color.Black.copy(alpha = 0.58f)
        drawRect(scrim, Offset(0f, 0f), Size(size.width, top))
        drawRect(scrim, Offset(0f, bottom), Size(size.width, size.height - bottom))
        drawRect(scrim, Offset(0f, top), Size(left, cropH))
        drawRect(scrim, Offset(right, top), Size(size.width - right, cropH))

        // Rule-of-thirds grid
        val gridColor = Color.White.copy(alpha = 0.42f)
        for (i in 1..2) {
            val gx = left + cropW * (i / 3f)
            val gy = top + cropH * (i / 3f)
            drawLine(gridColor, Offset(gx, top), Offset(gx, bottom), strokeWidth = 1f)
            drawLine(gridColor, Offset(left, gy), Offset(right, gy), strokeWidth = 1f)
        }

        // Crop border
        drawRect(
            color = Color.White,
            topLeft = Offset(left, top),
            size = Size(cropW, cropH),
            style = Stroke(width = 2.5f)
        )

        // Corner L-brackets
        val cornerLen = min(32f, min(cropW, cropH) * 0.25f)
        val accent = Color(0xFF3B82F6)
        val strokeW = 6f
        // Top-left
        drawLine(accent, Offset(left, top), Offset(left + cornerLen, top), strokeW)
        drawLine(accent, Offset(left, top), Offset(left, top + cornerLen), strokeW)
        // Top-right
        drawLine(accent, Offset(right, top), Offset(right - cornerLen, top), strokeW)
        drawLine(accent, Offset(right, top), Offset(right, top + cornerLen), strokeW)
        // Bottom-left
        drawLine(accent, Offset(left, bottom), Offset(left + cornerLen, bottom), strokeW)
        drawLine(accent, Offset(left, bottom), Offset(left, bottom - cornerLen), strokeW)
        // Bottom-right
        drawLine(accent, Offset(right, bottom), Offset(right - cornerLen, bottom), strokeW)
        drawLine(accent, Offset(right, bottom), Offset(right, bottom - cornerLen), strokeW)
    }
}

@Composable
private fun RestorationCanvasOverlay(
    uiState: EditorUiState,
    imageRect: Rect
) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val longEdgePx = max(imageRect.width, imageRect.height)

        // 1. Draft brush strokes in translucent ruby red
        for (st in uiState.restorationDraftStrokes) {
            val cx = imageRect.left + st.x * imageRect.width
            val cy = imageRect.top + st.y * imageRect.height
            val rad = max(4f, st.radius * longEdgePx)
            drawCircle(
                color = if (st.isEraser) Color(0x66000000) else Color(0x66EF4444),
                radius = rad,
                center = Offset(cx, cy)
            )
            drawCircle(
                color = if (st.isEraser) Color.White else Color(0xCCEF4444),
                radius = rad,
                center = Offset(cx, cy),
                style = Stroke(width = 1.5f)
            )
        }

        // 2. Draft freehand lasso polygon
        val lasso = uiState.restorationDraftLasso
        if (lasso.size >= 2) {
            val path = androidx.compose.ui.graphics.Path().apply {
                moveTo(imageRect.left + lasso[0].x * imageRect.width, imageRect.top + lasso[0].y * imageRect.height)
                for (i in 1 until lasso.size) {
                    lineTo(imageRect.left + lasso[i].x * imageRect.width, imageRect.top + lasso[i].y * imageRect.height)
                }
                if (lasso.size >= 3) close()
            }
            drawPath(path = path, color = Color(0x44EF4444))
            drawPath(path = path, color = Color(0xFF38BDF8), style = Stroke(width = 2.5f))
        }

        // 3. Source crosshair indicator & target link line (Clone / Healing / Patch)
        val sxNorm = uiState.restorationSourceX
        val syNorm = uiState.restorationSourceY
        if (sxNorm != null && syNorm != null) {
            val sx = imageRect.left + sxNorm * imageRect.width
            val sy = imageRect.top + syNorm * imageRect.height
            val srcCenter = Offset(sx, sy)
            val srcColor = Color(0xFF22C55E)
            drawCircle(color = srcColor, radius = 16f, center = srcCenter, style = Stroke(width = 2.5f))
            drawLine(srcColor, Offset(sx - 22f, sy), Offset(sx + 22f, sy), strokeWidth = 2f)
            drawLine(srcColor, Offset(sx, sy - 22f), Offset(sx, sy + 22f), strokeWidth = 2f)

            val firstTarget = uiState.restorationDraftStrokes.firstOrNull { !it.isEraser }
            if (firstTarget != null) {
                val tx = imageRect.left + firstTarget.x * imageRect.width
                val ty = imageRect.top + firstTarget.y * imageRect.height
                drawLine(
                    color = Color(0xAA22C55E),
                    start = srcCenter,
                    end = Offset(tx, ty),
                    strokeWidth = 2f
                )
            }
        }
    }
}

@Composable
private fun AlignmentGridOverlay(
    imageRect: Rect,
    opacity: Float
) {
    val alpha = opacity.coerceIn(0f, 0.85f)
    Canvas(modifier = Modifier.fillMaxSize()) {
        val minorColor = Color.White.copy(alpha = alpha * 0.55f)
        val majorColor = Color.White.copy(alpha = alpha)
        val divisions = 6
        for (i in 1 until divisions) {
            val frac = i.toFloat() / divisions.toFloat()
            val isMajor = (i == divisions / 2)
            val color = if (isMajor) majorColor else minorColor
            val sw = if (isMajor) 1.8f else 1.0f
            val gx = imageRect.left + imageRect.width * frac
            val gy = imageRect.top + imageRect.height * frac
            drawLine(color, Offset(gx, imageRect.top), Offset(gx, imageRect.bottom), strokeWidth = sw)
            drawLine(color, Offset(imageRect.left, gy), Offset(imageRect.right, gy), strokeWidth = sw)
        }
    }
}

@Composable
private fun GuidedGeometryOverlay(
    guides: List<GeometryGuideLine>,
    imageRect: Rect,
    onUpdateGuideLine: (GeometryGuideLine) -> Unit
) {
    var activeGuideId by remember { mutableStateOf<String?>(null) }
    var activeEndpoint by remember { mutableStateOf(0) } // 1 = start, 2 = end

    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .testTag("guided_geometry_overlay")
            .pointerInput(imageRect, guides) {
                detectDragGestures(
                    onDragStart = { pos ->
                        var bestId: String? = null
                        var bestEp = 0
                        var bestDist = 72f
                        for (g in guides) {
                            val p1 = Offset(imageRect.left + g.x1 * imageRect.width, imageRect.top + g.y1 * imageRect.height)
                            val p2 = Offset(imageRect.left + g.x2 * imageRect.width, imageRect.top + g.y2 * imageRect.height)
                            val d1 = (pos - p1).getDistance()
                            if (d1 < bestDist) {
                                bestDist = d1
                                bestId = g.id
                                bestEp = 1
                            }
                            val d2 = (pos - p2).getDistance()
                            if (d2 < bestDist) {
                                bestDist = d2
                                bestId = g.id
                                bestEp = 2
                            }
                        }
                        activeGuideId = bestId
                        activeEndpoint = bestEp
                    },
                    onDrag = { change, _ ->
                        val id = activeGuideId ?: return@detectDragGestures
                        val line = guides.firstOrNull { it.id == id } ?: return@detectDragGestures
                        change.consume()
                        val nx = ((change.position.x - imageRect.left) / imageRect.width.coerceAtLeast(1f)).coerceIn(0.02f, 0.98f)
                        val ny = ((change.position.y - imageRect.top) / imageRect.height.coerceAtLeast(1f)).coerceIn(0.02f, 0.98f)
                        val updated = if (activeEndpoint == 1) {
                            line.copy(x1 = nx, y1 = ny)
                        } else {
                            line.copy(x2 = nx, y2 = ny)
                        }
                        onUpdateGuideLine(updated)
                    },
                    onDragEnd = {
                        activeGuideId = null
                        activeEndpoint = 0
                    }
                )
            }
    ) {
        for (g in guides) {
            val p1 = Offset(imageRect.left + g.x1 * imageRect.width, imageRect.top + g.y1 * imageRect.height)
            val p2 = Offset(imageRect.left + g.x2 * imageRect.width, imageRect.top + g.y2 * imageRect.height)
            val lineColor = if (g.orientation == GuideLineOrientation.VERTICAL) {
                Color(0xFF38BDF8)
            } else {
                Color(0xFFFBBF24)
            }
            drawLine(color = Color.Black.copy(alpha = 0.65f), start = p1, end = p2, strokeWidth = 6f)
            drawLine(color = lineColor, start = p1, end = p2, strokeWidth = 3f)
            for (pt in listOf(p1, p2)) {
                drawCircle(color = lineColor, radius = 14f, center = pt)
                drawCircle(color = Color.White, radius = 14f, center = pt, style = Stroke(width = 2.5f))
            }
        }
    }
}
