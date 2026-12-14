package com.example.optics

import com.example.domain.model.OpticalCorrectionStatus
import com.example.domain.model.OpticalDistortionModel
import kotlin.math.abs

/**
 * Deterministic camera & lens profile matcher with focal-length, aperture, and focus-distance
 * interpolation and strict confidence gating (PH Studio 1.6).
 *
 * Never silently selects an unrelated lens profile when confidence is below threshold (`0.60`).
 */
object LensProfileMatcher {

    const val MIN_AUTO_MATCH_CONFIDENCE = 0.62f

    fun matchProfile(
        metadata: OpticalMetadataSummary,
        cameras: List<CameraProfile>,
        lenses: List<LensProfile>
    ): LensProfileMatchResult {
        if (lenses.isEmpty()) {
            return LensProfileMatchResult(
                profile = null,
                confidence = 0f,
                matchReasonPt = "Nenhum perfil de lente disponível na base local.",
                interpolated = null,
                recommendedStatus = metadata.initialCorrectionStatus
            )
        }

        val normCamMake = normalizeName(metadata.cameraMake)
        val normCamModel = normalizeName(metadata.cameraModel)
        val normLensMake = normalizeName(metadata.lensMake)
        val normLensModel = normalizeName(metadata.lensModel)

        if (normLensModel.isEmpty() && normCamModel.isEmpty()) {
            return LensProfileMatchResult(
                profile = null,
                confidence = 0f,
                matchReasonPt = "Metadados de câmera/lente ausentes na fotografia. Use os controles manuais ou selecione um perfil.",
                interpolated = null,
                recommendedStatus = OpticalCorrectionStatus.STATUS_UNKNOWN
            )
        }

        // Resolve camera mount from CameraProfile database if available
        val matchedCamera = cameras.firstOrNull { cam ->
            normalizeName(cam.model) == normCamModel ||
                (normCamModel.isNotEmpty() && normalizeName("${cam.maker} ${cam.model}") == normCamModel)
        }
        val detectedMount = matchedCamera?.mount?.lowercase()

        data class ScoredCandidate(val profile: LensProfile, val score: Float, val reason: String)

        val scored = ArrayList<ScoredCandidate>()
        for (lens in lenses) {
            val pLens = normalizeName(lens.lensModel)
            val pFull = normalizeName(lens.name)
            val pMaker = normalizeName(lens.maker)
            val pCamModel = normalizeName(lens.cameraModel)

            var score = 0f
            var reason = ""

            if (normLensModel.isNotEmpty()) {
                when {
                    pLens == normLensModel || pFull == normLensModel -> {
                        score = 0.94f
                        reason = "Correspondência exata do modelo da lente"
                    }
                    normLensModel.contains(pLens) && pLens.length >= 6 -> {
                        score = 0.80f
                        reason = "Modelo da lente identificado por nome normalizado"
                    }
                    pLens.contains(normLensModel) && normLensModel.length >= 6 -> {
                        score = 0.74f
                        reason = "Correspondência parcial normalizada do modelo"
                    }
                    else -> {
                        // Token Jaccard similarity on lens descriptors (focal + aperture tokens)
                        val sim = tokenOverlapScore(normLensModel, pFull)
                        if (sim >= 0.55f) {
                            score = 0.50f + sim * 0.35f
                            reason = "Correspondência por especificações ópticas da lente"
                        }
                    }
                }
            } else if (pCamModel.isNotEmpty() && normCamModel.isNotEmpty() &&
                (pCamModel == normCamModel || normCamModel.contains(pCamModel))
            ) {
                score = 0.72f
                reason = "Correspondência por modelo de câmera fixa"
            }

            if (score <= 0f) continue

            // Maker alignment bonus / mismatch penalty
            val effectiveMake = normLensMake.ifEmpty { normCamMake }
            if (effectiveMake.isNotEmpty() && pMaker.isNotEmpty()) {
                if (effectiveMake.contains(pMaker) || pMaker.contains(effectiveMake)) {
                    score += 0.04f
                } else if (!isThirdPartyLensMaker(pMaker)) {
                    score -= 0.18f
                }
            }

            // Mount compatibility bonus / mismatch penalty
            if (detectedMount != null && lens.mount.isNotBlank() && lens.mount != "Generic") {
                if (lens.mount.lowercase() == detectedMount) {
                    score += 0.04f
                } else {
                    score -= 0.15f
                }
            }

            // Focal length range sanity check
            val focal = metadata.focalLengthMm
            if (focal != null && focal > 0f && lens.minFocalMm > 0f && lens.maxFocalMm > 0f) {
                val lo = lens.minFocalMm * 0.92f
                val hi = lens.maxFocalMm * 1.08f
                if (focal in lo..hi) {
                    score += 0.03f
                } else {
                    score -= 0.25f
                }
            }

            val clamped = score.coerceIn(0f, 1f)
            if (clamped >= 0.40f) {
                scored.add(ScoredCandidate(lens, clamped, reason))
            }
        }

        scored.sortByDescending { it.score }
        val best = scored.firstOrNull()
        if (best == null || best.score < MIN_AUTO_MATCH_CONFIDENCE) {
            return LensProfileMatchResult(
                profile = null,
                confidence = best?.score ?: 0f,
                matchReasonPt = "Nenhum perfil compatível confiável encontrado para '${metadata.displayLensLabelPt}'. Controles manuais preservados.",
                interpolated = null,
                recommendedStatus = metadata.initialCorrectionStatus,
                candidateCount = scored.size
            )
        }

        val second = scored.getOrNull(1)
        val isAmbiguous = second != null && (best.score - second.score) < 0.06f && second.score >= MIN_AUTO_MATCH_CONFIDENCE

        val interpolated = interpolateCalibration(
            profile = best.profile,
            focalMm = metadata.focalLengthMm ?: best.profile.minFocalMm.takeIf { it > 0f } ?: 35f,
            aperture = metadata.apertureFNumber ?: 4.0f,
            focusDistanceMeters = metadata.focusDistanceMeters ?: 1000f
        )

        val recommendedStatus = when {
            metadata.initialCorrectionStatus == OpticalCorrectionStatus.LIKELY_ALREADY_CORRECTED ->
                OpticalCorrectionStatus.LIKELY_ALREADY_CORRECTED
            metadata.initialCorrectionStatus == OpticalCorrectionStatus.EXPLICITLY_CORRECTED ->
                OpticalCorrectionStatus.EXPLICITLY_CORRECTED
            else -> OpticalCorrectionStatus.PROFILE_AVAILABLE
        }

        val reasonText = if (isAmbiguous) {
            "${best.reason} (${scored.size} candidatos próximos — verifique o perfil selecionado)"
        } else {
            best.reason
        }

        return LensProfileMatchResult(
            profile = best.profile,
            confidence = best.score,
            matchReasonPt = reasonText,
            interpolated = interpolated,
            recommendedStatus = recommendedStatus,
            isAmbiguous = isAmbiguous,
            candidateCount = scored.size
        )
    }

    /**
     * Interpolates distortion, TCA, and vignetting coefficients across calibration points for the
     * photograph's exact [focalMm], [aperture], and [focusDistanceMeters].
     */
    fun interpolateCalibration(
        profile: LensProfile,
        focalMm: Float,
        aperture: Float = 4.0f,
        focusDistanceMeters: Float = 1000f
    ): InterpolatedOpticalCalibration {
        val f = focalMm.coerceIn(1f, 2000f)

        // 1. Distortion interpolation by focal length
        val distPts = profile.distortionPoints.sortedBy { it.focalMm }
        val distModel: OpticalDistortionModel
        val k1: Float; val k2: Float; val k3: Float; val p1: Float; val p2: Float
        val hasDist: Boolean
        if (distPts.isEmpty()) {
            distModel = OpticalDistortionModel.BROWN_CONRADY
            k1 = 0f; k2 = 0f; k3 = 0f; p1 = 0f; p2 = 0f; hasDist = false
        } else if (distPts.size == 1 || f <= distPts.first().focalMm) {
            val pt = distPts.first()
            distModel = pt.model; k1 = pt.k1; k2 = pt.k2; k3 = pt.k3; p1 = pt.p1; p2 = pt.p2; hasDist = true
        } else if (f >= distPts.last().focalMm) {
            val pt = distPts.last()
            distModel = pt.model; k1 = pt.k1; k2 = pt.k2; k3 = pt.k3; p1 = pt.p1; p2 = pt.p2; hasDist = true
        } else {
            val hiIdx = distPts.indexOfFirst { it.focalMm >= f }.coerceAtLeast(1)
            val a = distPts[hiIdx - 1]
            val b = distPts[hiIdx]
            val t = ((f - a.focalMm) / (b.focalMm - a.focalMm).coerceAtLeast(1e-4f)).coerceIn(0f, 1f)
            if (a.model == b.model) {
                distModel = a.model
                k1 = lerp(a.k1, b.k1, t)
                k2 = lerp(a.k2, b.k2, t)
                k3 = lerp(a.k3, b.k3, t)
                p1 = lerp(a.p1, b.p1, t)
                p2 = lerp(a.p2, b.p2, t)
            } else {
                val nearest = if (t < 0.5f) a else b
                distModel = nearest.model; k1 = nearest.k1; k2 = nearest.k2; k3 = nearest.k3; p1 = nearest.p1; p2 = nearest.p2
            }
            hasDist = true
        }

        // 2. TCA interpolation by focal length
        val tcaPts = profile.tcaPoints.sortedBy { it.focalMm }
        val vr0: Float; val vr1: Float; val vr2: Float
        val vb0: Float; val vb1: Float; val vb2: Float
        val hasTca: Boolean
        if (tcaPts.isEmpty()) {
            vr0 = 1f; vr1 = 0f; vr2 = 0f; vb0 = 1f; vb1 = 0f; vb2 = 0f; hasTca = false
        } else if (tcaPts.size == 1 || f <= tcaPts.first().focalMm) {
            val pt = tcaPts.first()
            vr0 = pt.vr0; vr1 = pt.vr1; vr2 = pt.vr2; vb0 = pt.vb0; vb1 = pt.vb1; vb2 = pt.vb2; hasTca = true
        } else if (f >= tcaPts.last().focalMm) {
            val pt = tcaPts.last()
            vr0 = pt.vr0; vr1 = pt.vr1; vr2 = pt.vr2; vb0 = pt.vb0; vb1 = pt.vb1; vb2 = pt.vb2; hasTca = true
        } else {
            val hiIdx = tcaPts.indexOfFirst { it.focalMm >= f }.coerceAtLeast(1)
            val a = tcaPts[hiIdx - 1]
            val b = tcaPts[hiIdx]
            val t = ((f - a.focalMm) / (b.focalMm - a.focalMm).coerceAtLeast(1e-4f)).coerceIn(0f, 1f)
            vr0 = lerp(a.vr0, b.vr0, t); vr1 = lerp(a.vr1, b.vr1, t); vr2 = lerp(a.vr2, b.vr2, t)
            vb0 = lerp(a.vb0, b.vb0, t); vb1 = lerp(a.vb1, b.vb1, t); vb2 = lerp(a.vb2, b.vb2, t)
            hasTca = true
        }

        // 3. Vignette inverse-distance weighted interpolation across (focal, aperture, log(distance))
        val vigPts = profile.vignettePoints
        val vigK1: Float; val vigK2: Float; val vigK3: Float; val hasVig: Boolean
        if (vigPts.isEmpty()) {
            vigK1 = 0f; vigK2 = 0f; vigK3 = 0f; hasVig = false
        } else {
            var wSum = 0.0
            var sk1 = 0.0; var sk2 = 0.0; var sk3 = 0.0
            val safeAp = aperture.coerceIn(0.7f, 32f)
            val safeDist = focusDistanceMeters.coerceIn(0.1f, 1000f)
            for (pt in vigPts) {
                val df = abs(pt.focalMm - f) / f.coerceAtLeast(10f)
                val da = abs(pt.aperture - safeAp) / safeAp.coerceAtLeast(1f)
                val dd = abs(kotlin.math.ln(pt.distanceMeters.coerceAtLeast(0.1f).toDouble()) - kotlin.math.ln(safeDist.toDouble())) * 0.15
                val dist2 = df * df * 4.0 + da * da * 2.5 + dd * dd
                val w = 1.0 / (dist2 + 1e-4)
                wSum += w
                sk1 += pt.k1 * w; sk2 += pt.k2 * w; sk3 += pt.k3 * w
            }
            vigK1 = (sk1 / wSum).toFloat()
            vigK2 = (sk2 / wSum).toFloat()
            vigK3 = (sk3 / wSum).toFloat()
            hasVig = true
        }

        return InterpolatedOpticalCalibration(
            distortionModel = distModel,
            k1 = k1, k2 = k2, k3 = k3, p1 = p1, p2 = p2, hasDistortion = hasDist,
            vr0 = vr0, vr1 = vr1, vr2 = vr2, vb0 = vb0, vb1 = vb1, vb2 = vb2, hasTca = hasTca,
            vigK1 = vigK1, vigK2 = vigK2, vigK3 = vigK3, hasVignette = hasVig
        )
    }

    internal fun normalizeName(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.lowercase()
            .replace("corporation", "")
            .replace("inc.", "")
            .replace("co., ltd.", "")
            .replace("imaging", "")
            .replace("electronics", "")
            .replace(Regex("[^a-z0-9./]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun tokenOverlapScore(a: String, b: String): Float {
        val ta = a.split(" ").filter { it.length >= 2 }.toSet()
        val tb = b.split(" ").filter { it.length >= 2 }.toSet()
        if (ta.isEmpty() || tb.isEmpty()) return 0f
        val inter = ta.intersect(tb).size
        val union = ta.union(tb).size
        return inter.toFloat() / union.toFloat()
    }

    private fun isThirdPartyLensMaker(normMaker: String): Boolean =
        normMaker.contains("sigma") || normMaker.contains("tamron") ||
            normMaker.contains("samyang") || normMaker.contains("tokina") ||
            normMaker.contains("zeiss") || normMaker.contains("viltrox")

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}
