package com.example.optics

import com.example.domain.model.GeometryGuideLine
import com.example.domain.model.GuideLineOrientation
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Projective perspective and guided geometry engine for PH Studio 1.6.
 *
 * All projective homographies operate in aspect-normalized image coordinates `[-ax, +ax] x [-ay, +ay]`
 * centered at the image center, where `ax = w / max(w, h)` and `ay = h / max(w, h)`.
 *
 * Conventions:
 * - [invH] maps **output (corrected) normalized point -> source (distorted/tilted) normalized point**
 *   for exact inverse sampling in the single-pass geometric warp.
 * - [fwdH] maps **source normalized point -> output normalized point** for coordinate transforms,
 *   auto-crop inscribed rectangle estimation, and stability validation.
 */
object PerspectiveCorrectionEngine {

    data class Homography3x3(
        val m: DoubleArray // 9 elements row-major: [m00, m01, m02, m10, m11, m12, m20, m21, m22]
    ) {
        init {
            require(m.size == 9) { "Homography3x3 requires 9 elements." }
        }

        fun transform(x: Double, y: Double): Pair<Double, Double>? {
            val w = m[6] * x + m[7] * y + m[8]
            if (abs(w) < 1e-7) return null
            val nx = (m[0] * x + m[1] * y + m[2]) / w
            val ny = (m[3] * x + m[4] * y + m[5]) / w
            if (!nx.isFinite() || !ny.isFinite()) return null
            return nx to ny
        }

        fun determinant(): Double =
            m[0] * (m[4] * m[8] - m[5] * m[7]) -
                m[1] * (m[3] * m[8] - m[5] * m[6]) +
                m[2] * (m[3] * m[7] - m[4] * m[6])

        fun invert(): Homography3x3? {
            val det = determinant()
            if (!det.isFinite() || abs(det) < 1e-9) return null
            val invDet = 1.0 / det
            val inv = doubleArrayOf(
                (m[4] * m[8] - m[5] * m[7]) * invDet,
                (m[2] * m[7] - m[1] * m[8]) * invDet,
                (m[1] * m[5] - m[2] * m[4]) * invDet,
                (m[5] * m[6] - m[3] * m[8]) * invDet,
                (m[0] * m[8] - m[2] * m[6]) * invDet,
                (m[2] * m[3] - m[0] * m[5]) * invDet,
                (m[3] * m[7] - m[4] * m[6]) * invDet,
                (m[1] * m[6] - m[0] * m[7]) * invDet,
                (m[0] * m[4] - m[1] * m[3]) * invDet
            )
            // Normalize so m[8] = 1 when safe
            val norm = if (abs(inv[8]) > 1e-6) inv[8] else 1.0
            for (i in 0 until 9) {
                inv[i] /= norm
                if (!inv[i].isFinite()) return null
            }
            return Homography3x3(inv)
        }

        operator fun times(o: Homography3x3): Homography3x3 {
            val a = m
            val b = o.m
            val r = DoubleArray(9)
            for (row in 0 until 3) {
                for (col in 0 until 3) {
                    r[row * 3 + col] =
                        a[row * 3 + 0] * b[0 * 3 + col] +
                        a[row * 3 + 1] * b[1 * 3 + col] +
                        a[row * 3 + 2] * b[2 * 3 + col]
                }
            }
            val norm = if (abs(r[8]) > 1e-6) r[8] else 1.0
            for (i in 0 until 9) r[i] /= norm
            return Homography3x3(r)
        }

        fun toFloatList(): List<Float> = m.map { it.toFloat() }

        companion object {
            val IDENTITY = Homography3x3(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0))

            fun fromFloatListOrNull(values: List<Float>?): Homography3x3? {
                if (values == null || values.size != 9) return null
                if (values.any { !it.isFinite() }) return null
                return Homography3x3(DoubleArray(9) { values[it].toDouble() })
            }
        }
    }

    data class GuidedHomographyResult(
        val success: Boolean,
        val forwardHomography: Homography3x3? = null,
        val inverseHomography: Homography3x3? = null,
        val conditionEstimate: Double = Double.POSITIVE_INFINITY,
        val messagePt: String
    )

    data class PreparedPerspectiveTransform(
        val width: Int,
        val height: Int,
        val isIdentity: Boolean,
        val forwardH: Homography3x3,
        val inverseH: Homography3x3,
        val autoCropZoom: Float
    ) {
        private val halfMax = max(width, height).coerceAtLeast(1) * 0.5
        private val cx = (width - 1) * 0.5
        private val cy = (height - 1) * 0.5

        /** Maps output pixel `(dx, dy)` to source pixel `(sx, sy)` in the same dimensions. */
        fun mapOutputToSource(dx: Float, dy: Float, outXY: FloatArray): Boolean {
            if (isIdentity) {
                outXY[0] = dx
                outXY[1] = dy
                return true
            }
            val nx = (dx - cx) / halfMax / autoCropZoom
            val ny = (dy - cy) / halfMax / autoCropZoom
            val m = inverseH.m
            val w = m[6] * nx + m[7] * ny + m[8]
            if (abs(w) < 1e-6) return false
            val sxNorm = (m[0] * nx + m[1] * ny + m[2]) / w
            val syNorm = (m[3] * nx + m[4] * ny + m[5]) / w
            outXY[0] = (cx + sxNorm * halfMax).toFloat()
            outXY[1] = (cy + syNorm * halfMax).toFloat()
            return outXY[0].isFinite() && outXY[1].isFinite()
        }

        /** Maps source pixel `(sx, sy)` to output pixel `(dx, dy)`. */
        fun mapSourceToOutput(sx: Float, sy: Float, outXY: FloatArray): Boolean {
            if (isIdentity) {
                outXY[0] = sx
                outXY[1] = sy
                return true
            }
            val nx = (sx - cx) / halfMax
            val ny = (sy - cy) / halfMax
            val m = forwardH.m
            val w = m[6] * nx + m[7] * ny + m[8]
            if (abs(w) < 1e-6) return false
            val dxNorm = (m[0] * nx + m[1] * ny + m[2]) / w
            val dyNorm = (m[3] * nx + m[4] * ny + m[5]) / w
            outXY[0] = (cx + dxNorm * autoCropZoom * halfMax).toFloat()
            outXY[1] = (cy + dyNorm * autoCropZoom * halfMax).toFloat()
            return outXY[0].isFinite() && outXY[1].isFinite()
        }
    }

    /**
     * Prepares the combined manual + optional guided projective transform for an image of size
     * `[width] x [height]`.
     */
    fun prepareTransform(
        width: Int,
        height: Int,
        straightenDegrees: Float = 0f,
        verticalPerspective: Float = 0f,     // -45..+45
        horizontalPerspective: Float = 0f,   // -45..+45
        aspectRatioCorrection: Float = 0f,   // -100..+100
        horizontalShift: Float = 0f,         // -100..+100
        verticalShift: Float = 0f,           // -100..+100
        scale: Float = 1.0f,                 // 0.7..1.6
        autoCrop: Boolean = true,
        guidedForwardHomography: List<Float>? = null
    ): PreparedPerspectiveTransform {
        val guidedH = Homography3x3.fromFloatListOrNull(guidedForwardHomography)
            ?.takeIf { validateHomographyStability(it, width, height).first }

        val isNeutralManual = abs(straightenDegrees) < 0.01f &&
            abs(verticalPerspective) < 0.01f &&
            abs(horizontalPerspective) < 0.01f &&
            abs(aspectRatioCorrection) < 0.05f &&
            abs(horizontalShift) < 0.05f &&
            abs(verticalShift) < 0.05f &&
            abs(scale - 1.0f) < 0.001f

        if (isNeutralManual && guidedH == null) {
            return PreparedPerspectiveTransform(
                width = width,
                height = height,
                isIdentity = true,
                forwardH = Homography3x3.IDENTITY,
                inverseH = Homography3x3.IDENTITY,
                autoCropZoom = 1.0f
            )
        }

        // 1) Start with guided homography (if valid)
        var fwd = guidedH ?: Homography3x3.IDENTITY

        // 2) Apply 3D virtual-camera pitch/yaw tilt homography (focal length f = 2.0 in normalized coords)
        if (abs(verticalPerspective) >= 0.01f || abs(horizontalPerspective) >= 0.01f) {
            val pitchRad = (verticalPerspective.coerceIn(-45f, 45f) * 0.55) * PI / 180.0
            val yawRad = (horizontalPerspective.coerceIn(-45f, 45f) * 0.55) * PI / 180.0
            val tiltH = buildCameraTiltHomography(pitchRad, yawRad, virtualFocal = 2.2)
            fwd = tiltH * fwd
        }

        // 3) Apply fine rotation (straighten)
        if (abs(straightenDegrees) >= 0.01f) {
            val rad = straightenDegrees.toDouble() * PI / 180.0
            val c = cos(rad)
            val s = sin(rad)
            val rotH = Homography3x3(
                doubleArrayOf(
                    c, -s, 0.0,
                    s, c, 0.0,
                    0.0, 0.0, 1.0
                )
            )
            fwd = rotH * fwd
        }

        // 4) Aspect ratio compensation (-100..+100 -> 0.72..1.38 stretch)
        if (abs(aspectRatioCorrection) >= 0.05f) {
            val factor = Math.pow(1.38, (aspectRatioCorrection.coerceIn(-100f, 100f) / 100.0))
            val ax = sqrt(factor)
            val ay = 1.0 / ax
            val aspectH = Homography3x3(
                doubleArrayOf(
                    ax, 0.0, 0.0,
                    0.0, ay, 0.0,
                    0.0, 0.0, 1.0
                )
            )
            fwd = aspectH * fwd
        }

        // 5) Manual scale & shift
        val clampedScale = scale.coerceIn(0.65f, 1.80f).toDouble()
        val tx = (horizontalShift.coerceIn(-100f, 100f) / 100.0) * 0.35
        val ty = (verticalShift.coerceIn(-100f, 100f) / 100.0) * 0.35
        if (abs(clampedScale - 1.0) >= 0.001 || abs(tx) >= 1e-4 || abs(ty) >= 1e-4) {
            val affineH = Homography3x3(
                doubleArrayOf(
                    clampedScale, 0.0, tx,
                    0.0, clampedScale, ty,
                    0.0, 0.0, 1.0
                )
            )
            fwd = affineH * fwd
        }

        val inv = fwd.invert() ?: return PreparedPerspectiveTransform(
            width = width,
            height = height,
            isIdentity = true,
            forwardH = Homography3x3.IDENTITY,
            inverseH = Homography3x3.IDENTITY,
            autoCropZoom = 1.0f
        )

        val autoZoom = if (autoCrop) {
            computeInscribedAutoCropZoom(inv, width, height)
        } else {
            1.0f
        }

        return PreparedPerspectiveTransform(
            width = width,
            height = height,
            isIdentity = false,
            forwardH = fwd,
            inverseH = inv,
            autoCropZoom = autoZoom
        )
    }

    /**
     * Solves a rectifying homography from user-drawn **Guided Geometry ("Geometria guiada")**
     * line segments:
     * - 2 vertical guides: corrects vertical keystoning & roll so both lines become strictly vertical.
     * - 2 horizontal guides: corrects horizontal convergence & horizon tilt so both lines become horizontal.
     * - 4 guides (2 vertical + 2 horizontal): full planar rectification mapping the quadrilateral
     *   defined by the 4 line intersections to an axis-aligned rectangle preserving image area & center.
     *
     * Strictly rejects degenerate, parallel-contradictory, self-intersecting, or ill-conditioned
     * configurations with an informative Brazilian Portuguese message.
     */
    fun solveGuidedHomography(
        guides: List<GeometryGuideLine>,
        width: Int,
        height: Int
    ): GuidedHomographyResult {
        val verticals = guides.filter { it.orientation == GuideLineOrientation.VERTICAL }
        val horizontals = guides.filter { it.orientation == GuideLineOrientation.HORIZONTAL }

        if (verticals.size < 2 && horizontals.size < 2) {
            return GuidedHomographyResult(
                success = false,
                messagePt = "Desenhe pelo menos 2 guias verticais ou 2 guias horizontais (ou 2 verticais + 2 horizontais) para retificar a perspectiva."
            )
        }

        val ax = width.toDouble() / max(width, height).coerceAtLeast(1)
        val ay = height.toDouble() / max(width, height).coerceAtLeast(1)

        fun toNorm(nx01: Float, ny01: Float): Pair<Double, Double> =
            ((nx01.toDouble() - 0.5) * 2.0 * ax) to ((ny01.toDouble() - 0.5) * 2.0 * ay)

        val srcPts = ArrayList<Pair<Double, Double>>(4)
        val dstPts = ArrayList<Pair<Double, Double>>(4)

        when {
            verticals.size >= 2 && horizontals.size >= 2 -> {
                // Sort 2 verticals left->right by midpoint X, 2 horizontals top->bottom by midpoint Y
                val vSorted = verticals.take(2).sortedBy { (it.x1 + it.x2) * 0.5f }
                val hSorted = horizontals.take(2).sortedBy { (it.y1 + it.y2) * 0.5f }

                val vL = lineFromPoints(toNorm(vSorted[0].x1, vSorted[0].y1), toNorm(vSorted[0].x2, vSorted[0].y2))
                val vR = lineFromPoints(toNorm(vSorted[1].x1, vSorted[1].y1), toNorm(vSorted[1].x2, vSorted[1].y2))
                val hT = lineFromPoints(toNorm(hSorted[0].x1, hSorted[0].y1), toNorm(hSorted[0].x2, hSorted[0].y2))
                val hB = lineFromPoints(toNorm(hSorted[1].x1, hSorted[1].y1), toNorm(hSorted[1].x2, hSorted[1].y2))

                val tl = intersectLines(vL, hT)
                val tr = intersectLines(vR, hT)
                val br = intersectLines(vR, hB)
                val bl = intersectLines(vL, hB)
                if (tl == null || tr == null || br == null || bl == null) {
                    return GuidedHomographyResult(
                        success = false,
                        messagePt = "As 4 guias não formam um quadrilátero válido. Ajuste as linhas para que verticais e horizontais se cruzem."
                    )
                }
                if (!isConvexQuad(tl, tr, br, bl)) {
                    return GuidedHomographyResult(
                        success = false,
                        messagePt = "As guias se cruzam de forma invertida ou degenerada. Reposicione as extremidades."
                    )
                }

                // Target axis-aligned rectangle preserves centroid and average side lengths
                val targetLeft = (tl.first + bl.first) * 0.5
                val targetRight = (tr.first + br.first) * 0.5
                val targetTop = (tl.second + tr.second) * 0.5
                val targetBottom = (bl.second + br.second) * 0.5
                if (targetRight - targetLeft < 0.08 * ax || targetBottom - targetTop < 0.08 * ay) {
                    return GuidedHomographyResult(
                        success = false,
                        messagePt = "As guias estão muito próximas entre si para uma retificação estável."
                    )
                }
                srcPts.addAll(listOf(tl, tr, br, bl))
                dstPts.addAll(
                    listOf(
                        targetLeft to targetTop,
                        targetRight to targetTop,
                        targetRight to targetBottom,
                        targetLeft to targetBottom
                    )
                )
            }

            verticals.size >= 2 -> {
                val vSorted = verticals.take(2).sortedBy { (it.x1 + it.x2) * 0.5f }
                val (lTop, lBot) = orderedVerticalEndpoints(toNorm(vSorted[0].x1, vSorted[0].y1), toNorm(vSorted[0].x2, vSorted[0].y2))
                val (rTop, rBot) = orderedVerticalEndpoints(toNorm(vSorted[1].x1, vSorted[1].y1), toNorm(vSorted[1].x2, vSorted[1].y2))

                // Extend/intersect both guides with a consistent top and bottom reference Y band
                val yTop = min(lTop.second, rTop.second).coerceIn(-ay * 0.9, ay * 0.4)
                val yBot = max(lBot.second, rBot.second).coerceIn(-ay * 0.4, ay * 0.9)
                if (yBot - yTop < 0.15 * ay) {
                    return GuidedHomographyResult(
                        success = false,
                        messagePt = "As guias verticais são curtas demais. Estenda as linhas ao longo da altura da estrutura."
                    )
                }
                val vL = lineFromPoints(lTop, lBot)
                val vR = lineFromPoints(rTop, rBot)
                val tl = intersectLines(vL, doubleArrayOf(0.0, 1.0, -yTop))
                val bl = intersectLines(vL, doubleArrayOf(0.0, 1.0, -yBot))
                val tr = intersectLines(vR, doubleArrayOf(0.0, 1.0, -yTop))
                val br = intersectLines(vR, doubleArrayOf(0.0, 1.0, -yBot))
                if (tl == null || tr == null || br == null || bl == null || !isConvexQuad(tl, tr, br, bl)) {
                    return GuidedHomographyResult(
                        success = false,
                        messagePt = "As guias verticais formam uma geometria inválida ou quase horizontal."
                    )
                }
                val xL = (tl.first + bl.first) * 0.5
                val xR = (tr.first + br.first) * 0.5
                if (xR - xL < 0.08 * ax) {
                    return GuidedHomographyResult(
                        success = false,
                        messagePt = "Afaste as duas guias verticais para lados opostos da cena."
                    )
                }
                srcPts.addAll(listOf(tl, tr, br, bl))
                dstPts.addAll(listOf(xL to yTop, xR to yTop, xR to yBot, xL to yBot))
            }

            else -> {
                val hSorted = horizontals.take(2).sortedBy { (it.y1 + it.y2) * 0.5f }
                val (tLeft, tRight) = orderedHorizontalEndpoints(toNorm(hSorted[0].x1, hSorted[0].y1), toNorm(hSorted[0].x2, hSorted[0].y2))
                val (bLeft, bRight) = orderedHorizontalEndpoints(toNorm(hSorted[1].x1, hSorted[1].y1), toNorm(hSorted[1].x2, hSorted[1].y2))

                val xLeft = min(tLeft.first, bLeft.first).coerceIn(-ax * 0.9, ax * 0.4)
                val xRight = max(tRight.first, bRight.first).coerceIn(-ax * 0.4, ax * 0.9)
                if (xRight - xLeft < 0.15 * ax) {
                    return GuidedHomographyResult(
                        success = false,
                        messagePt = "As guias horizontais são curtas demais. Estenda as linhas na largura da cena."
                    )
                }
                val hT = lineFromPoints(tLeft, tRight)
                val hB = lineFromPoints(bLeft, bRight)
                val tl = intersectLines(hT, doubleArrayOf(1.0, 0.0, -xLeft))
                val tr = intersectLines(hT, doubleArrayOf(1.0, 0.0, -xRight))
                val bl = intersectLines(hB, doubleArrayOf(1.0, 0.0, -xLeft))
                val br = intersectLines(hB, doubleArrayOf(1.0, 0.0, -xRight))
                if (tl == null || tr == null || br == null || bl == null || !isConvexQuad(tl, tr, br, bl)) {
                    return GuidedHomographyResult(
                        success = false,
                        messagePt = "As guias horizontais formam uma geometria inválida ou quase vertical."
                    )
                }
                val yT = (tl.second + tr.second) * 0.5
                val yB = (bl.second + br.second) * 0.5
                if (yB - yT < 0.08 * ay) {
                    return GuidedHomographyResult(
                        success = false,
                        messagePt = "Afaste as duas guias horizontais (topo e base da cena)."
                    )
                }
                srcPts.addAll(listOf(tl, tr, br, bl))
                dstPts.addAll(listOf(xLeft to yT, xRight to yT, xRight to yB, xLeft to yB))
            }
        }

        val fwd = solveFourPointHomography(srcPts, dstPts)
            ?: return GuidedHomographyResult(
                success = false,
                messagePt = "Não foi possível resolver uma homografia estável para essas guias."
            )

        val (stable, cond, reasonPt) = validateHomographyStability(fwd, width, height)
        if (!stable) {
            return GuidedHomographyResult(
                success = false,
                conditionEstimate = cond,
                messagePt = reasonPt ?: "Transformação rejeitada por distorção projetiva extrema."
            )
        }
        val inv = fwd.invert()
            ?: return GuidedHomographyResult(
                success = false,
                messagePt = "A homografia calculada não é invertível."
            )

        val modeLabel = when {
            verticals.size >= 2 && horizontals.size >= 2 -> "completa (4 guias)"
            verticals.size >= 2 -> "vertical (2 guias)"
            else -> "horizontal (2 guias)"
        }
        return GuidedHomographyResult(
            success = true,
            forwardHomography = fwd,
            inverseHomography = inv,
            conditionEstimate = cond,
            messagePt = "Geometria guiada $modeLabel aplicada com estabilidade validada."
        )
    }

    /**
     * Validates that a forward homography does not flip orientation, blow up perspective,
     * send any image corner near the vanishing line (`w <= 0.15`), or collapse/explode image area.
     */
    fun validateHomographyStability(
        fwd: Homography3x3,
        width: Int,
        height: Int
    ): Triple<Boolean, Double, String?> {
        val det = fwd.determinant()
        if (!det.isFinite() || abs(det) < 1e-5) {
            return Triple(false, Double.POSITIVE_INFINITY, "Matriz projetiva singular rejeitada.")
        }
        val ax = width.toDouble() / max(width, height).coerceAtLeast(1)
        val ay = height.toDouble() / max(width, height).coerceAtLeast(1)
        val corners = listOf(-ax to -ay, ax to -ay, ax to ay, -ax to ay)
        val mapped = ArrayList<Pair<Double, Double>>(4)
        for ((x, y) in corners) {
            val w = fwd.m[6] * x + fwd.m[7] * y + fwd.m[8]
            if (!w.isFinite() || w <= 0.18 || w > 6.5) {
                return Triple(false, 999.0, "Ponto de fuga muito próximo dos cantos da imagem — ajuste as guias.")
            }
            val pt = fwd.transform(x, y)
                ?: return Triple(false, 999.0, "Transformação projetiva inválida nos cantos.")
            if (abs(pt.first) > 4.5 || abs(pt.second) > 4.5) {
                return Triple(false, 999.0, "Estiramento extremo detectado — suavize o ângulo das guias.")
            }
            mapped.add(pt)
        }
        if (!isConvexQuad(mapped[0], mapped[1], mapped[2], mapped[3])) {
            return Triple(false, 999.0, "A transformação inverte ou dobra os cantos da imagem.")
        }
        val origArea = 4.0 * ax * ay
        val mappedArea = quadArea(mapped[0], mapped[1], mapped[2], mapped[3])
        val areaRatio = mappedArea / origArea.coerceAtLeast(1e-6)
        if (areaRatio < 0.20 || areaRatio > 5.0) {
            return Triple(false, areaRatio, "Alteração extrema de escala projetiva rejeitada para proteger a qualidade.")
        }
        // Estimate linear part condition proxy via Frobenius norm of H and H^-1
        val inv = fwd.invert() ?: return Triple(false, Double.POSITIVE_INFINITY, "Homografia não invertível.")
        val normF = sqrt(fwd.m.sumOf { it * it })
        val normInv = sqrt(inv.m.sumOf { it * it })
        val cond = normF * normInv
        if (!cond.isFinite() || cond > 45.0) {
            return Triple(false, cond, "Homografia mal-condicionada (cond=${"%.1f".format(cond)}). Tente linhas mais equilibradas.")
        }
        return Triple(true, cond, null)
    }

    /**
     * Computes the minimal isotropic zoom factor `>= 1.0` such that the entire output frame
     * boundary maps strictly inside the valid source frame `[0..width-1] x [0..height-1]`.
     */
    fun computeInscribedAutoCropZoom(
        inverseH: Homography3x3,
        width: Int,
        height: Int
    ): Float {
        val ax = width.toDouble() / max(width, height).coerceAtLeast(1)
        val ay = height.toDouble() / max(width, height).coerceAtLeast(1)

        fun allBorderInside(zoom: Double): Boolean {
            val samples = 24
            for (i in 0..samples) {
                val t = -1.0 + 2.0 * (i.toDouble() / samples)
                val pts = arrayOf(
                    (t * ax / zoom) to (-ay / zoom),
                    (t * ax / zoom) to (ay / zoom),
                    (-ax / zoom) to (t * ay / zoom),
                    (ax / zoom) to (t * ay / zoom)
                )
                for ((nx, ny) in pts) {
                    val w = inverseH.m[6] * nx + inverseH.m[7] * ny + inverseH.m[8]
                    if (!w.isFinite() || w <= 1e-4) return false
                    val sx = (inverseH.m[0] * nx + inverseH.m[1] * ny + inverseH.m[2]) / w
                    val sy = (inverseH.m[3] * nx + inverseH.m[4] * ny + inverseH.m[5]) / w
                    if (abs(sx) > ax * 0.999 || abs(sy) > ay * 0.999) return false
                }
            }
            return true
        }

        if (allBorderInside(1.0)) return 1.0f
        var lo = 1.0
        var hi = 2.6
        if (!allBorderInside(hi)) {
            hi = 3.5
            if (!allBorderInside(hi)) return 2.2f
        }
        repeat(18) {
            val mid = (lo + hi) * 0.5
            if (allBorderInside(mid)) hi = mid else lo = mid
        }
        return (hi * 1.003).toFloat().coerceIn(1.0f, 3.0f)
    }

    private fun buildCameraTiltHomography(pitchRad: Double, yawRad: Double, virtualFocal: Double): Homography3x3 {
        val cp = cos(pitchRad)
        val sp = sin(pitchRad)
        val cy = cos(yawRad)
        val sy = sin(yawRad)
        // R = Rx(pitch) * Ry(yaw)
        val r00 = cy
        val r01 = 0.0
        val r02 = sy
        val r10 = sp * sy
        val r11 = cp
        val r12 = -sp * cy
        val r20 = -cp * sy
        val r21 = sp
        val r22 = cp * cy

        // H = K * R * K^-1 with K = diag(f, f, 1)
        val f = virtualFocal
        val invF = 1.0 / f
        val m = doubleArrayOf(
            r00, r01, r02 * f,
            r10, r11, r12 * f,
            r20 * invF, r21 * invF, r22
        )
        // Re-center image center (0, 0) -> (0, 0) so keystone correction pivots around frame center
        val cxOff = m[2] / m[8]
        val cyOff = m[5] / m[8]
        val recenter = Homography3x3(
            doubleArrayOf(
                1.0, 0.0, -cxOff,
                0.0, 1.0, -cyOff,
                0.0, 0.0, 1.0
            )
        )
        return recenter * Homography3x3(m)
    }

    /**
     * Exact 4-point Direct Linear Transform (8x8 Gaussian elimination with partial pivoting)
     * mapping `srcPts[i] -> dstPts[i]` with `h22 = 1.0`.
     */
    private fun solveFourPointHomography(
        src: List<Pair<Double, Double>>,
        dst: List<Pair<Double, Double>>
    ): Homography3x3? {
        if (src.size != 4 || dst.size != 4) return null
        val a = Array(8) { DoubleArray(9) }
        for (i in 0 until 4) {
            val (x, y) = src[i]
            val (u, v) = dst[i]
            val r1 = 2 * i
            val r2 = r1 + 1
            a[r1][0] = x; a[r1][1] = y; a[r1][2] = 1.0
            a[r1][6] = -u * x; a[r1][7] = -u * y; a[r1][8] = u

            a[r2][3] = x; a[r2][4] = y; a[r2][5] = 1.0
            a[r2][6] = -v * x; a[r2][7] = -v * y; a[r2][8] = v
        }

        // Gaussian elimination with partial pivoting
        for (col in 0 until 8) {
            var pivot = col
            var maxVal = abs(a[col][col])
            for (row in col + 1 until 8) {
                val v = abs(a[row][col])
                if (v > maxVal) {
                    maxVal = v
                    pivot = row
                }
            }
            if (maxVal < 1e-10) return null
            if (pivot != col) {
                val tmp = a[col]
                a[col] = a[pivot]
                a[pivot] = tmp
            }
            val div = a[col][col]
            for (c in col..8) a[col][c] /= div
            for (row in 0 until 8) {
                if (row == col) continue
                val factor = a[row][col]
                if (abs(factor) < 1e-14) continue
                for (c in col..8) a[row][c] -= factor * a[col][c]
            }
        }

        val h = doubleArrayOf(
            a[0][8], a[1][8], a[2][8],
            a[3][8], a[4][8], a[5][8],
            a[6][8], a[7][8], 1.0
        )
        if (h.any { !it.isFinite() }) return null
        return Homography3x3(h)
    }

    private fun lineFromPoints(p1: Pair<Double, Double>, p2: Pair<Double, Double>): DoubleArray {
        val a = p1.second - p2.second
        val b = p2.first - p1.first
        val c = p1.first * p2.second - p2.first * p1.second
        val norm = hypot(a, b).coerceAtLeast(1e-9)
        return doubleArrayOf(a / norm, b / norm, c / norm)
    }

    private fun intersectLines(l1: DoubleArray, l2: DoubleArray): Pair<Double, Double>? {
        val det = l1[0] * l2[1] - l2[0] * l1[1]
        if (abs(det) < 1e-7) return null
        val x = (l1[1] * l2[2] - l2[1] * l1[2]) / det
        val y = (l2[0] * l1[2] - l1[0] * l2[2]) / det
        return if (x.isFinite() && y.isFinite()) x to y else null
    }

    private fun orderedVerticalEndpoints(
        p1: Pair<Double, Double>,
        p2: Pair<Double, Double>
    ): Pair<Pair<Double, Double>, Pair<Double, Double>> =
        if (p1.second <= p2.second) p1 to p2 else p2 to p1

    private fun orderedHorizontalEndpoints(
        p1: Pair<Double, Double>,
        p2: Pair<Double, Double>
    ): Pair<Pair<Double, Double>, Pair<Double, Double>> =
        if (p1.first <= p2.first) p1 to p2 else p2 to p1

    private fun isConvexQuad(
        p0: Pair<Double, Double>,
        p1: Pair<Double, Double>,
        p2: Pair<Double, Double>,
        p3: Pair<Double, Double>
    ): Boolean {
        val pts = arrayOf(p0, p1, p2, p3)
        var sign = 0.0
        for (i in 0 until 4) {
            val a = pts[i]
            val b = pts[(i + 1) % 4]
            val c = pts[(i + 2) % 4]
            val cross = (b.first - a.first) * (c.second - b.second) -
                (b.second - a.second) * (c.first - b.first)
            if (abs(cross) < 1e-6) return false
            if (sign == 0.0) sign = cross
            else if (sign * cross < 0.0) return false
        }
        return true
    }

    private fun quadArea(
        p0: Pair<Double, Double>,
        p1: Pair<Double, Double>,
        p2: Pair<Double, Double>,
        p3: Pair<Double, Double>
    ): Double {
        val pts = arrayOf(p0, p1, p2, p3)
        var sum = 0.0
        for (i in 0 until 4) {
            val a = pts[i]
            val b = pts[(i + 1) % 4]
            sum += a.first * b.second - b.first * a.second
        }
        return abs(sum) * 0.5
    }
}
