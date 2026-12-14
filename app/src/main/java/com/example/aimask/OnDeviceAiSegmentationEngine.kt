package com.example.aimask

import android.content.Context
import android.graphics.Bitmap
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.Segmenter
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenter
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Individual foreground object candidate detected by an on-device multi-subject ML model.
 */
data class DetectedSubjectCandidate(
    val startX: Int,
    val startY: Int,
    val width: Int,
    val height: Int,
    val fullFrameMask: FloatMaskBuffer
)

/**
 * Outcome of an on-device AI segmentation request, always carrying honest provenance metadata.
 */
data class AiSegmentationResult(
    val mask: FloatMaskBuffer,
    val sourceLabelPt: String,
    val usedNeuralModel: Boolean,
    val coveragePercent: Int = mask.coveragePercent(0.5f),
    val warningMessagePt: String? = null
)

/**
 * Granular on-device ML model lifecycle & availability state (PH Studio 1.5 audit resolution).
 * Explicitly distinguishes API dependency presence, actual model provisioning, runtime errors,
 * verified session inference, and offline fallback.
 */
enum class AiModelAvailabilityState(val labelPt: String) {
    BUNDLED_OFFLINE("Embutido no APK (100% Offline)"),
    MODEL_AVAILABLE("Modelo provisionado no dispositivo"),
    API_INSTALLED_NOT_PROVISIONED("API instalada — modelo ainda não baixado"),
    INITIALIZATION_FAILED("Falha na inicialização do modelo"),
    INFERENCE_VERIFIED("Inferência executada com sucesso"),
    OFFLINE_FALLBACK_ACTIVE("Fallback offline ativo"),
    UNAVAILABLE("Indisponível neste dispositivo")
}

data class AiModelCapabilityStatus(
    val featureNamePt: String,
    val backendNamePt: String,
    val availabilitySummaryPt: String,
    val isBundledOffline: Boolean,
    val state: AiModelAvailabilityState = if (isBundledOffline) {
        AiModelAvailabilityState.BUNDLED_OFFLINE
    } else {
        AiModelAvailabilityState.API_INSTALLED_NOT_PROVISIONED
    }
)

/**
 * Abstract backend interface so production executes genuine on-device ML Kit models while
 * Robolectric/JVM unit tests can inject deterministic neural mask outputs without Play Services.
 */
interface AiSegmentationBackend {
    suspend fun runPersonSegmentation(inputBitmap: Bitmap): Result<FloatMaskBuffer>
    suspend fun runSubjectSegmentation(inputBitmap: Bitmap): Result<Pair<FloatMaskBuffer, List<DetectedSubjectCandidate>>>
    fun isSelfieModelBundled(): Boolean
    fun isSubjectApiPresent(): Boolean

    /**
     * Performs genuine runtime availability probing for dynamically provisioned Play Services models
     * (never assuming that having the API dependency means the model weights are downloaded).
     */
    suspend fun probeSubjectModelState(): AiModelAvailabilityState =
        if (isSubjectApiPresent()) {
            AiModelAvailabilityState.API_INSTALLED_NOT_PROVISIONED
        } else {
            AiModelAvailabilityState.UNAVAILABLE
        }

    fun close() {}
}

/**
 * Production on-device backend powered by:
 * 1. Google ML Kit Selfie Segmentation (`com.google.mlkit:segmentation-selfie`) — bundled offline TFLite model.
 * 2. Google ML Kit Subject Segmentation (`play-services-mlkit-subject-segmentation`) — Play Services on-device model.
 *
 * Uses official [ModuleInstall] API to detect whether Play Services has actually provisioned the
 * Subject Segmentation model weights rather than blindly reporting availability.
 */
class MlKitOnDeviceBackend(
    private val appContext: Context? = null
) : AiSegmentationBackend {

    @Volatile
    private var selfieInitError: String? = null

    @Volatile
    private var subjectInitError: String? = null

    private val selfieSegmenter: Segmenter by lazy {
        val options = SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
            .build()
        Segmentation.getClient(options)
    }

    private val subjectSegmenter: SubjectSegmenter by lazy {
        val subjectOptions = SubjectSegmenterOptions.SubjectResultOptions.Builder()
            .enableConfidenceMask()
            .build()
        val options = SubjectSegmenterOptions.Builder()
            .enableForegroundConfidenceMask()
            .enableMultipleSubjects(subjectOptions)
            .build()
        SubjectSegmentation.getClient(options)
    }

    override fun isSelfieModelBundled(): Boolean = runCatching {
        Class.forName("com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions")
        true
    }.getOrDefault(false)

    override fun isSubjectApiPresent(): Boolean = runCatching {
        Class.forName("com.google.mlkit.vision.segmentation.subject.SubjectSegmentation")
        true
    }.getOrDefault(false)

    override suspend fun probeSubjectModelState(): AiModelAvailabilityState {
        if (!isSubjectApiPresent()) return AiModelAvailabilityState.UNAVAILABLE
        val ctx = appContext ?: return AiModelAvailabilityState.API_INSTALLED_NOT_PROVISIONED

        val gmsStatus = runCatching {
            GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(ctx)
        }.getOrDefault(ConnectionResult.SERVICE_MISSING)

        if (gmsStatus != ConnectionResult.SUCCESS) {
            return AiModelAvailabilityState.UNAVAILABLE
        }

        return runCatching {
            val moduleInstallClient = ModuleInstall.getClient(ctx)
            val response = moduleInstallClient.areModulesAvailable(subjectSegmenter).awaitCancellable()
            if (response.areModulesAvailable()) {
                AiModelAvailabilityState.MODEL_AVAILABLE
            } else {
                AiModelAvailabilityState.API_INSTALLED_NOT_PROVISIONED
            }
        }.getOrElse { err ->
            subjectInitError = err.localizedMessage
            AiModelAvailabilityState.INITIALIZATION_FAILED
        }
    }

    override suspend fun runPersonSegmentation(inputBitmap: Bitmap): Result<FloatMaskBuffer> = runCatching {
        val segmenter = try {
            selfieSegmenter
        } catch (t: Throwable) {
            selfieInitError = t.localizedMessage
            throw t
        }
        val inputImage = InputImage.fromBitmap(inputBitmap, 0)
        val mask = segmenter.process(inputImage).awaitCancellable()
        val w = mask.width
        val h = mask.height
        val buffer = mask.buffer
        buffer.rewind()
        val alpha = FloatArray(w * h)
        for (i in alpha.indices) {
            alpha[i] = buffer.float.coerceIn(0f, 1f)
        }
        FloatMaskBuffer(w, h, alpha)
    }

    override suspend fun runSubjectSegmentation(
        inputBitmap: Bitmap
    ): Result<Pair<FloatMaskBuffer, List<DetectedSubjectCandidate>>> = runCatching {
        val segmenter = try {
            subjectSegmenter
        } catch (t: Throwable) {
            subjectInitError = t.localizedMessage
            throw t
        }
        val inputImage = InputImage.fromBitmap(inputBitmap, 0)
        val result = segmenter.process(inputImage).awaitCancellable()
        val w = inputBitmap.width
        val h = inputBitmap.height
        val fgBuf = result.foregroundConfidenceMask
            ?: throw IllegalStateException("Máscara de confiança de assunto não retornada pelo ML Kit.")
        fgBuf.rewind()
        val fgAlpha = FloatArray(w * h)
        val limit = min(fgAlpha.size, fgBuf.remaining())
        for (i in 0 until limit) {
            fgAlpha[i] = fgBuf.get().coerceIn(0f, 1f)
        }
        val fullForeground = FloatMaskBuffer(w, h, fgAlpha)

        val candidates = result.subjects.mapNotNull { subject ->
            val sBuf = subject.confidenceMask ?: return@mapNotNull null
            sBuf.rewind()
            val sw = subject.width
            val sh = subject.height
            val sx = subject.startX
            val sy = subject.startY
            if (sw <= 0 || sh <= 0) return@mapNotNull null

            val fullSubjectAlpha = FloatArray(w * h)
            val totalSub = sw * sh
            val subRemaining = sBuf.remaining()
            for (y in 0 until sh) {
                val dstY = sy + y
                if (dstY !in 0 until h) continue
                val dstRow = dstY * w
                val srcRow = y * sw
                for (x in 0 until sw) {
                    val srcIdx = srcRow + x
                    if (srcIdx >= subRemaining || srcIdx >= totalSub) continue
                    val dstX = sx + x
                    if (dstX in 0 until w) {
                        fullSubjectAlpha[dstRow + dstX] = sBuf.get(srcIdx).coerceIn(0f, 1f)
                    }
                }
            }
            DetectedSubjectCandidate(
                startX = sx,
                startY = sy,
                width = sw,
                height = sh,
                fullFrameMask = FloatMaskBuffer(w, h, fullSubjectAlpha)
            )
        }

        fullForeground to candidates
    }

    override fun close() {
        runCatching { selfieSegmenter.close() }
        runCatching { subjectSegmenter.close() }
    }
}

private suspend fun <T> Task<T>.awaitCancellable(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { result ->
        if (cont.isActive) cont.resume(result)
    }
    addOnFailureListener { ex ->
        if (cont.isActive) cont.resumeWithException(ex)
    }
    addOnCanceledListener {
        cont.cancel()
    }
}

/**
 * Memory-safe, coroutine-cancellable on-device AI segmentation coordinator for PH Studio 1.5.
 *
 * Tracks genuine runtime model availability and inference outcomes so Settings and the editor
 * always report truthful provenance (never claiming a Play Services module is bundled in APK).
 */
class OnDeviceAiSegmentationEngine(
    private val backend: AiSegmentationBackend = MlKitOnDeviceBackend(),
    private val maxInferenceEdge: Int = 768
) {

    @Volatile
    private var lastProbedSubjectState: AiModelAvailabilityState? = null

    @Volatile
    private var selfieInferenceVerified: Boolean = false

    @Volatile
    private var subjectInferenceVerified: Boolean = false

    @Volatile
    private var offlineFallbackUsedForSubject: Boolean = false

    @Volatile
    private var lastSubjectFailureReason: String? = null

    @Volatile
    private var lastSelfieFailureReason: String? = null

    /**
     * Queries genuine on-device model availability via [AiSegmentationBackend.probeSubjectModelState]
     * and returns up-to-date status entries for Settings UI and diagnostics.
     */
    suspend fun refreshModelCapabilitiesStatus(): List<AiModelCapabilityStatus> = withContext(Dispatchers.IO) {
        lastProbedSubjectState = backend.probeSubjectModelState()
        getModelCapabilitiesStatus()
    }

    suspend fun segmentPerson(sourceBitmap: Bitmap): Result<AiSegmentationResult> = withContext(Dispatchers.Default) {
        runCatching {
            coroutineContext.ensureActive()
            val workBmp = prepareInferenceBitmap(sourceBitmap)
            try {
                val rawMask = backend.runPersonSegmentation(workBmp).getOrElse { err ->
                    lastSelfieFailureReason = err.localizedMessage
                    throw IllegalStateException(
                        "Falha na segmentação de pessoa (ML Kit Selfie): ${err.localizedMessage ?: "modelo indisponível"}",
                        err
                    )
                }
                selfieInferenceVerified = true
                lastSelfieFailureReason = null
                coroutineContext.ensureActive()
                val coverage = rawMask.coveragePercent(0.5f)
                if (coverage < 1) {
                    throw IllegalStateException("Nenhuma pessoa detectada com confiança suficiente na fotografia.")
                }
                AiSegmentationResult(
                    mask = rawMask,
                    sourceLabelPt = "ML Kit Selfie (Offline)",
                    usedNeuralModel = true,
                    coveragePercent = coverage
                )
            } finally {
                if (workBmp !== sourceBitmap) workBmp.recycle()
            }
        }
    }

    suspend fun segmentSubject(sourceBitmap: Bitmap): Result<AiSegmentationResult> = withContext(Dispatchers.Default) {
        runCatching {
            coroutineContext.ensureActive()
            val workBmp = prepareInferenceBitmap(sourceBitmap)
            try {
                val subjectAttempt = backend.runSubjectSegmentation(workBmp)
                if (subjectAttempt.isSuccess) {
                    subjectInferenceVerified = true
                    offlineFallbackUsedForSubject = false
                    lastSubjectFailureReason = null
                    val (fgMask, _) = subjectAttempt.getOrThrow()
                    val cov = fgMask.coveragePercent(0.5f)
                    if (cov >= 1) {
                        return@runCatching AiSegmentationResult(
                            mask = fgMask,
                            sourceLabelPt = "ML Kit Subject (IA)",
                            usedNeuralModel = true,
                            coveragePercent = cov
                        )
                    }
                } else {
                    lastSubjectFailureReason = subjectAttempt.exceptionOrNull()?.localizedMessage
                }
                coroutineContext.ensureActive()
                // Truthful fallback: try bundled offline ML Kit Selfie Segmentation if Subject model isn't ready
                val personFallback = backend.runPersonSegmentation(workBmp)
                if (personFallback.isSuccess) {
                    selfieInferenceVerified = true
                    offlineFallbackUsedForSubject = true
                    val pMask = personFallback.getOrThrow()
                    val cov = pMask.coveragePercent(0.5f)
                    if (cov >= 1) {
                        return@runCatching AiSegmentationResult(
                            mask = pMask,
                            sourceLabelPt = "ML Kit Selfie (Fallback Offline — Pessoa)",
                            usedNeuralModel = true,
                            coveragePercent = cov,
                            warningMessagePt = "Modelo Subject do Play Services indisponível; usada segmentação offline somente de pessoa."
                        )
                    }
                }
                val cause = subjectAttempt.exceptionOrNull()
                throw IllegalStateException(
                    "Não foi possível detectar um assunto principal (${cause?.localizedMessage ?: "verifique o modelo ML Kit no dispositivo"}).",
                    cause
                )
            } finally {
                if (workBmp !== sourceBitmap) workBmp.recycle()
            }
        }
    }

    suspend fun segmentBackground(sourceBitmap: Bitmap): Result<AiSegmentationResult> = withContext(Dispatchers.Default) {
        runCatching {
            val subjectResult = segmentSubject(sourceBitmap).getOrThrow()
            val bgMask = subjectResult.mask.inverted()
            AiSegmentationResult(
                mask = bgMask,
                sourceLabelPt = "Fundo (${subjectResult.sourceLabelPt})",
                usedNeuralModel = subjectResult.usedNeuralModel,
                coveragePercent = bgMask.coveragePercent(0.5f),
                warningMessagePt = subjectResult.warningMessagePt
            )
        }
    }

    /**
     * Computational sky segmentation combined with automatic ML foreground exclusion.
     * Honestly reports that no dedicated neural sky model is bundled in APK.
     */
    suspend fun segmentSky(sourceBitmap: Bitmap): Result<AiSegmentationResult> = withContext(Dispatchers.Default) {
        runCatching {
            coroutineContext.ensureActive()
            val workBmp = prepareInferenceBitmap(sourceBitmap)
            try {
                val fgMask = backend.runSubjectSegmentation(workBmp).getOrNull()?.first
                    ?: backend.runPersonSegmentation(workBmp).getOrNull()

                coroutineContext.ensureActive()
                val skyMask = SkyMaskAnalyzer.estimateSkyMask(workBmp, foregroundExclusionMask = fgMask)
                val cov = skyMask.coveragePercent(0.45f)
                if (cov < 1) {
                    throw IllegalStateException("Nenhuma região de céu detectada na metade superior da foto.")
                }
                val label = if (fgMask != null) {
                    "Céu (Heurística + Exclusão IA)"
                } else {
                    "Céu (Análise Computacional)"
                }
                AiSegmentationResult(
                    mask = skyMask,
                    sourceLabelPt = label,
                    usedNeuralModel = fgMask != null,
                    coveragePercent = cov
                )
            } finally {
                if (workBmp !== sourceBitmap) workBmp.recycle()
            }
        }
    }

    suspend fun segmentInteractiveObject(
        sourceBitmap: Bitmap,
        normalizedX: Float,
        normalizedY: Float
    ): Result<AiSegmentationResult> = withContext(Dispatchers.Default) {
        runCatching {
            coroutineContext.ensureActive()
            val nx = normalizedX.coerceIn(0f, 1f)
            val ny = normalizedY.coerceIn(0f, 1f)
            val workBmp = prepareInferenceBitmap(sourceBitmap)
            try {
                val subjectAttempt = backend.runSubjectSegmentation(workBmp).getOrNull()
                if (subjectAttempt != null) {
                    subjectInferenceVerified = true
                    val (fgMask, candidates) = subjectAttempt
                    val tx = (nx * (workBmp.width - 1)).roundToInt()
                    val ty = (ny * (workBmp.height - 1)).roundToInt()

                    val bestCandidate = candidates
                        .map { it to it.fullFrameMask.sampleBilinear(nx, ny) }
                        .filter { (cand, conf) ->
                            conf >= 0.30f || (tx in cand.startX until (cand.startX + cand.width) &&
                                ty in cand.startY until (cand.startY + cand.height) && conf >= 0.12f)
                        }
                        .maxByOrNull { it.second }
                        ?.first

                    if (bestCandidate != null) {
                        return@runCatching AiSegmentationResult(
                            mask = bestCandidate.fullFrameMask,
                            sourceLabelPt = "Objeto (ML Kit Multi-Subject)",
                            usedNeuralModel = true,
                            coveragePercent = bestCandidate.fullFrameMask.coveragePercent(0.5f)
                        )
                    }

                    if (fgMask.sampleBilinear(nx, ny) >= 0.55f && candidates.size <= 1) {
                        return@runCatching AiSegmentationResult(
                            mask = fgMask,
                            sourceLabelPt = "Objeto (ML Kit Subject)",
                            usedNeuralModel = true,
                            coveragePercent = fgMask.coveragePercent(0.5f)
                        )
                    }
                }

                coroutineContext.ensureActive()
                val regionMask = InteractiveRegionSegmenter.segmentAroundPoint(workBmp, nx, ny)
                val cov = regionMask.coveragePercent(0.45f)
                if (cov < 1) {
                    throw IllegalStateException("Não foi possível isolar um objeto nessa posição. Tente tocar em uma área mais definida.")
                }
                AiSegmentationResult(
                    mask = regionMask,
                    sourceLabelPt = "Objeto (Seleção Interativa por Região)",
                    usedNeuralModel = false,
                    coveragePercent = cov
                )
            } finally {
                if (workBmp !== sourceBitmap) workBmp.recycle()
            }
        }
    }

    fun getModelCapabilitiesStatus(): List<AiModelCapabilityStatus> {
        val selfieState = when {
            selfieInferenceVerified -> AiModelAvailabilityState.INFERENCE_VERIFIED
            lastSelfieFailureReason != null -> AiModelAvailabilityState.INITIALIZATION_FAILED
            backend.isSelfieModelBundled() -> AiModelAvailabilityState.BUNDLED_OFFLINE
            else -> AiModelAvailabilityState.UNAVAILABLE
        }
        val selfieSummary = when (selfieState) {
            AiModelAvailabilityState.INFERENCE_VERIFIED ->
                "Modelo TFLite embutido no APK — inferência executada com sucesso nesta sessão"
            AiModelAvailabilityState.INITIALIZATION_FAILED ->
                "Falha na inicialização: ${lastSelfieFailureReason ?: "erro interno"}"
            AiModelAvailabilityState.BUNDLED_OFFLINE ->
                "Modelo TFLite embutido no APK — 100% offline (pronto imediatamente após instalação)"
            else -> "Indisponível neste dispositivo"
        }

        val subjectState = when {
            subjectInferenceVerified -> AiModelAvailabilityState.INFERENCE_VERIFIED
            offlineFallbackUsedForSubject -> AiModelAvailabilityState.OFFLINE_FALLBACK_ACTIVE
            lastSubjectFailureReason != null -> AiModelAvailabilityState.INITIALIZATION_FAILED
            lastProbedSubjectState != null -> lastProbedSubjectState!!
            backend.isSubjectApiPresent() -> AiModelAvailabilityState.API_INSTALLED_NOT_PROVISIONED
            else -> AiModelAvailabilityState.UNAVAILABLE
        }
        val subjectSummary = when (subjectState) {
            AiModelAvailabilityState.INFERENCE_VERIFIED ->
                "Modelo Play Services provisionado — inferência local executada com sucesso"
            AiModelAvailabilityState.MODEL_AVAILABLE ->
                "Modelo Play Services baixado e disponível localmente (não embutido no APK)"
            AiModelAvailabilityState.API_INSTALLED_NOT_PROVISIONED ->
                "Dependência API instalada; pesos do modelo ainda não provisionados pelo Play Services (fallback offline somente para pessoa)"
            AiModelAvailabilityState.OFFLINE_FALLBACK_ACTIVE ->
                "Fallback offline ativo (ML Kit Selfie — somente pessoa). Modelo geral Subject indisponível"
            AiModelAvailabilityState.INITIALIZATION_FAILED ->
                "Falha ao inicializar Subject Segmentation (${lastSubjectFailureReason ?: "Play Services indisponível"}); fallback offline para pessoa"
            AiModelAvailabilityState.UNAVAILABLE ->
                "Google Play Services ausente ou API indisponível; apenas fallback offline de pessoa"
            AiModelAvailabilityState.BUNDLED_OFFLINE ->
                "Disponível offline"
        }

        return listOf(
            AiModelCapabilityStatus(
                featureNamePt = "Seleção de Pessoa / Retrato",
                backendNamePt = "Google ML Kit Selfie Segmentation (16.0.0-beta6)",
                availabilitySummaryPt = selfieSummary,
                isBundledOffline = backend.isSelfieModelBundled(),
                state = selfieState
            ),
            AiModelCapabilityStatus(
                featureNamePt = "Assunto Geral, Fundo e Múltiplos Objetos",
                backendNamePt = "Google ML Kit Subject Segmentation (Play Services)",
                availabilitySummaryPt = subjectSummary,
                isBundledOffline = false,
                state = subjectState
            ),
            AiModelCapabilityStatus(
                featureNamePt = "Seleção de Céu",
                backendNamePt = "Análise Computacional de Horizonte + Exclusão de Assunto IA",
                availabilitySummaryPt = "100% offline (sem modelo neural dedicado de céu embutido — consulte docs/ON_DEVICE_ML_MODELS_SETUP.md)",
                isBundledOffline = true,
                state = AiModelAvailabilityState.BUNDLED_OFFLINE
            ),
            AiModelCapabilityStatus(
                featureNamePt = "Seleção Interativa por Toque",
                backendNamePt = "ML Kit Multi-Subject + Segmentação Interativa Sensível a Bordas",
                availabilitySummaryPt = "100% local com refinamento guiado por bordas",
                isBundledOffline = true,
                state = AiModelAvailabilityState.BUNDLED_OFFLINE
            )
        )
    }

    fun close() = backend.close()

    private fun prepareInferenceBitmap(source: Bitmap): Bitmap {
        val longEdge = max(source.width, source.height)
        if (longEdge <= maxInferenceEdge && source.config == Bitmap.Config.ARGB_8888) {
            return source
        }
        val scale = if (longEdge > maxInferenceEdge) {
            maxInferenceEdge.toFloat() / longEdge.toFloat()
        } else 1f
        val dstW = max(2, (source.width * scale).roundToInt())
        val dstH = max(2, (source.height * scale).roundToInt())
        return Bitmap.createScaledBitmap(source, dstW, dstH, true)
    }
}
