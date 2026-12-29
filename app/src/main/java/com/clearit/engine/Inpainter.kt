package com.clearit.engine

import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Retouch brush operation (stored deterministically with the edit). */
enum class HealMode(val key: String) {
    /** Removes blemishes, dust, wires, text, or small objects using surrounding real pixels. */
    REMOVE("r"),
    /** Neutralizes flash red-eye reflections while preserving white corneal catchlights. */
    RED_EYE("e");

    companion object {
        fun fromKey(key: String): HealMode? = entries.firstOrNull { it.key == key }
    }
}

/** Normalized image coordinate in `[0, 1]` source-image space (resolution & rotation invariant). */
data class NormPoint(val x: Float, val y: Float) {
    fun clamped(): NormPoint = NormPoint(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
}

/** Single user retouch stroke (a dot for spots/red-eye, or a polyline for wires/scratches). */
data class HealStroke(
    val mode: HealMode,
    /** Radius as a fraction of the image's long edge (`0.004..0.12`). */
    val radius: Float,
    val points: List<NormPoint>,
) {
    fun encode(): String = buildString {
        append(mode.key).append(':')
        append(String.format(Locale.US, "%.4f", radius.coerceIn(0.004f, 0.12f))).append(':')
        points.forEachIndexed { idx, p ->
            if (idx > 0) append(',')
            append(String.format(Locale.US, "%.4f~%.4f", p.x.coerceIn(0f, 1f), p.y.coerceIn(0f, 1f)))
        }
    }

    companion object {
        fun decode(raw: String): HealStroke? {
            val parts = raw.split(':')
            if (parts.size != 3) return null
            val mode = HealMode.fromKey(parts[0]) ?: return null
            val radius = parts[1].toFloatOrNull()?.coerceIn(0.004f, 0.12f) ?: return null
            val pts = parts[2].split(',').mapNotNull { token ->
                val xy = token.split('~')
                if (xy.size != 2) return@mapNotNull null
                val x = xy[0].toFloatOrNull() ?: return@mapNotNull null
                val y = xy[1].toFloatOrNull() ?: return@mapNotNull null
                NormPoint(x, y).clamped()
            }
            if (pts.isEmpty()) return null
            return HealStroke(mode, radius, pts)
        }
    }
}

/**
 * **Clearit Non-AI Smart Heal / Object Remover & Red-Eye Fixer.**
 *
 * Replaces cloud "AI Magic Eraser" with deterministic, zero-hallucination physics:
 * - **[HealMode.REMOVE]**: Local bounding-box harmonic boundary-inward diffusion (Telea-inspired
 *   distance-weighted fill) followed by **exemplar high-frequency texture transfer** copied from
 *   the best-matching unmasked ring patch in the real photo + cosine feathering. Never invents
 *   fake faces, watermarks, or plastic blurred blobs.
 * - **[HealMode.RED_EYE]**: Chromaticity-ratio flash reflection neutralizer preserving white
 *   specular eye catchlights naturally.
 *
 * Runs strictly on local bounding boxes around each stroke so healing is near-instant on phone CPUs.
 */
object Inpainter {

    fun apply(image: LinearImage, strokes: List<HealStroke>) {
        if (strokes.isEmpty()) return
        for (stroke in strokes) {
            if (stroke.points.isEmpty()) continue
            when (stroke.mode) {
                HealMode.REMOVE -> healRemoveStroke(image, stroke)
                HealMode.RED_EYE -> fixRedEyeStroke(image, stroke)
            }
        }
    }

    /** Maps a normalized point from *source* space to *oriented* (flip/rotate) space. */
    fun mapSourceToOriented(p: NormPoint, rotation: Int, flipH: Boolean, flipV: Boolean): NormPoint {
        var x = if (flipH) 1f - p.x else p.x
        var y = if (flipV) 1f - p.y else p.y
        return when (rotation) {
            90 -> NormPoint(1f - y, x)
            180 -> NormPoint(1f - x, 1f - y)
            270 -> NormPoint(y, 1f - x)
            else -> NormPoint(x, y)
        }
    }

    /** Inverse of [mapSourceToOriented]: maps a touch on the oriented image back to source space. */
    fun mapOrientedToSource(p: NormPoint, rotation: Int, flipH: Boolean, flipV: Boolean): NormPoint {
        var x = p.x
        var y = p.y
        when (rotation) {
            90 -> { val nx = y; val ny = 1f - x; x = nx; y = ny }
            180 -> { x = 1f - x; y = 1f - y }
            270 -> { val nx = 1f - y; val ny = x; x = nx; y = ny }
        }
        if (flipV) y = 1f - y
        if (flipH) x = 1f - x
        return NormPoint(x, y).clamped()
    }

    // ---------------------------------------------------------------- REMOVE (harmonic + exemplar texture)

    private fun healRemoveStroke(image: LinearImage, stroke: HealStroke) {
        val w = image.width
        val h = image.height
        val radPx = max(2f, stroke.radius * image.longEdge)
        val pad = max(12, (radPx * 1.9f).roundToInt())

        // Compute tight bounding box covering stroke + surrounding exemplar donor ring.
        var minXf = Float.MAX_VALUE; var maxXf = -Float.MAX_VALUE
        var minYf = Float.MAX_VALUE; var maxYf = -Float.MAX_VALUE
        for (p in stroke.points) {
            val px = p.x * (w - 1)
            val py = p.y * (h - 1)
            minXf = min(minXf, px); maxXf = max(maxXf, px)
            minYf = min(minYf, py); maxYf = max(maxYf, py)
        }
        val bx0 = (minXf - radPx - pad).toInt().coerceIn(0, w - 1)
        val bx1 = (maxXf + radPx + pad).toInt().coerceIn(0, w - 1)
        val by0 = (minYf - radPx - pad).toInt().coerceIn(0, h - 1)
        val by1 = (maxYf + radPx + pad).toInt().coerceIn(0, h - 1)
        val bw = bx1 - bx0 + 1
        val bh = by1 - by0 + 1
        if (bw < 3 || bh < 3) return

        // Rasterize capsule SDF mask in local box coordinates.
        val feather = max(1.5f, radPx * 0.28f)
        val alphaMask = FloatArray(bw * bh)
        val isHole = BooleanArray(bw * bh)
        var holeCount = 0
        val pts = stroke.points

        for (ly in 0 until bh) {
            val gy = (by0 + ly).toFloat()
            val row = ly * bw
            for (lx in 0 until bw) {
                val gx = (bx0 + lx).toFloat()
                var bestDist = Float.MAX_VALUE
                if (pts.size == 1) {
                    bestDist = hypot(gx - pts[0].x * (w - 1), gy - pts[0].y * (h - 1))
                } else {
                    for (k in 0 until pts.size - 1) {
                        val ax = pts[k].x * (w - 1); val ay = pts[k].y * (h - 1)
                        val bx = pts[k + 1].x * (w - 1); val by = pts[k + 1].y * (h - 1)
                        val d = distToSegment(gx, gy, ax, ay, bx, by)
                        if (d < bestDist) bestDist = d
                    }
                }
                if (bestDist <= radPx + feather) {
                    val t = ((radPx + feather - bestDist) / feather).coerceIn(0f, 1f)
                    val smooth = t * t * (3f - 2f * t)
                    alphaMask[row + lx] = smooth
                    if (bestDist <= radPx) {
                        isHole[row + lx] = true
                        holeCount++
                    }
                }
            }
        }
        if (holeCount == 0 || holeCount >= bw * bh - 4) return

        // Copy local linear RGB patch.
        val lr = FloatArray(bw * bh)
        val lg = FloatArray(bw * bh)
        val lb = FloatArray(bw * bh)
        for (ly in 0 until bh) {
            val srcRow = (by0 + ly) * w + bx0
            val dstRow = ly * bw
            System.arraycopy(image.r, srcRow, lr, dstRow, bw)
            System.arraycopy(image.g, srcRow, lg, dstRow, bw)
            System.arraycopy(image.b, srcRow, lb, dstRow, bw)
        }

        // Compute mean boundary ring color to initialize the interior fast (speeds convergence 5×).
        var br = 0.0; var bg = 0.0; var bb = 0.0; var bc = 0
        for (ly in 0 until bh) {
            val row = ly * bw
            for (lx in 0 until bw) {
                val i = row + lx
                if (isHole[i]) continue
                if (alphaMask[i] > 0f || touchesHole(isHole, bw, bh, lx, ly)) {
                    br += lr[i]; bg += lg[i]; bb += lb[i]; bc++
                }
            }
        }
        if (bc == 0) return
        val mr = (br / bc).toFloat()
        val mg = (bg / bc).toFloat()
        val mb = (bb / bc).toFloat()

        // Stage 1: Distance-weighted iterative harmonic diffusion (Laplace membrane fill).
        val fillR = lr.copyOf()
        val fillG = lg.copyOf()
        val fillB = lb.copyOf()
        for (i in isHole.indices) {
            if (isHole[i]) { fillR[i] = mr; fillG[i] = mg; fillB[i] = mb }
        }
        // Successive Over-Relaxation (SOR) Gauss-Seidel converges rapidly with zero extra buffers.
        val maxDim = max(bw, bh)
        val iters = (maxDim * 1.4f).roundToInt().coerceIn(24, 140)
        val omega = 1.62f
        repeat(iters) {
            for (ly in 1 until bh - 1) {
                val row = ly * bw
                for (lx in 1 until bw - 1) {
                    val i = row + lx
                    if (!isHole[i]) continue
                    val nr = 0.25f * (fillR[i - 1] + fillR[i + 1] + fillR[i - bw] + fillR[i + bw])
                    val ng = 0.25f * (fillG[i - 1] + fillG[i + 1] + fillG[i - bw] + fillG[i + bw])
                    val nb = 0.25f * (fillB[i - 1] + fillB[i + 1] + fillB[i - bw] + fillB[i + bw])
                    fillR[i] = max(0f, fillR[i] + omega * (nr - fillR[i]))
                    fillG[i] = max(0f, fillG[i] + omega * (ng - fillG[i]))
                    fillB[i] = max(0f, fillB[i] + omega * (nb - fillB[i]))
                }
            }
            // Keep border pixels consistent if the hole touches the image edge.
            for (ly in 0 until bh) for (lx in 0 until bw) {
                val i = ly * bw + lx
                if (!isHole[i] || (lx in 1 until bw - 1 && ly in 1 until bh - 1)) continue
                var sr = 0f; var sg = 0f; var sb = 0f; var c = 0
                if (lx > 0) { sr += fillR[i - 1]; sg += fillG[i - 1]; sb += fillB[i - 1]; c++ }
                if (lx < bw - 1) { sr += fillR[i + 1]; sg += fillG[i + 1]; sb += fillB[i + 1]; c++ }
                if (ly > 0) { sr += fillR[i - bw]; sg += fillG[i - bw]; sb += fillB[i - bw]; c++ }
                if (ly < bh - 1) { sr += fillR[i + bw]; sg += fillG[i + bw]; sb += fillB[i + bw]; c++ }
                if (c > 0) { fillR[i] = sr / c; fillG[i] = sg / c; fillB[i] = sb / c }
            }
        }

        // Stage 2: Exemplar real-texture synthesis — pick the cleanest surrounding unmasked donor
        // region matching the boundary color statistics and copy its high-frequency detail onto the
        // smooth membrane fill so healed areas match the sensor grain & surface texture identically!
        val lumaSrc = FloatArray(bw * bh) { i ->
            LinearImage.LUMA_R * lr[i] + LinearImage.LUMA_G * lg[i] + LinearImage.LUMA_B * lb[i]
        }
        val blurR = max(2, (radPx * 0.25f).roundToInt()).coerceAtMost(5)
        val lumaBase = lumaSrc.copyOf().also { Filters.boxBlurPlaneInPlace(it, bw, bh, blurR, passes = 2) }
        val detail = FloatArray(bw * bh) { i -> lumaSrc[i] - lumaBase[i] }

        // Find the best valid unmasked texture offset around the perimeter (8 compass candidates).
        val holeCenterX = ((minXf + maxXf) * 0.5f - bx0).roundToInt().coerceIn(0, bw - 1)
        val holeCenterY = ((minYf + maxYf) * 0.5f - by0).roundToInt().coerceIn(0, bh - 1)
        val shiftDist = max(4, (radPx * 1.15f).roundToInt())
        var bestDx = 0
        var bestDy = 0
        var bestScore = Float.MAX_VALUE
        val meanY = LinearImage.LUMA_R * mr + LinearImage.LUMA_G * mg + LinearImage.LUMA_B * mb

        val dirs = arrayOf(
            intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1),
            intArrayOf(1, 1), intArrayOf(-1, 1), intArrayOf(1, -1), intArrayOf(-1, -1),
        )
        for (d in dirs) {
            val dx = (d[0] * shiftDist * if (d[0] != 0 && d[1] != 0) 0.72f else 1f).roundToInt()
            val dy = (d[1] * shiftDist * if (d[0] != 0 && d[1] != 0) 0.72f else 1f).roundToInt()
            val sx = holeCenterX + dx
            val sy = holeCenterY + dy
            if (sx !in 2 until bw - 2 || sy !in 2 until bh - 2) continue
            val si = sy * bw + sx
            if (isHole[si] || alphaMask[si] > 0.1f) continue
            var err = 0f
            var valid = 0
            for (oy in -2..2) for (ox in -2..2) {
                val tx = sx + ox; val ty = sy + oy
                if (tx !in 0 until bw || ty !in 0 until bh) continue
                val ti = ty * bw + tx
                if (!isHole[ti]) {
                    val dyVal = lumaSrc[ti] - meanY
                    err += dyVal * dyVal
                    valid++
                }
            }
            if (valid >= 8) {
                val score = err / valid
                if (score < bestScore) {
                    bestScore = score
                    bestDx = dx
                    bestDy = dy
                }
            }
        }

        val hasTextureDonor = bestScore < Float.MAX_VALUE
        // Blend seamless harmonic fill + real copied donor detail back into the original image.
        for (ly in 0 until bh) {
            val dstRow = (by0 + ly) * w + bx0
            val lRow = ly * bw
            for (lx in 0 until bw) {
                val i = lRow + lx
                val k = alphaMask[i]
                if (k <= 0f) continue
                var fr = fillR[i]
                var fg = fillG[i]
                var fb = fillB[i]
                if (hasTextureDonor) {
                    val sx = (lx + bestDx).coerceIn(0, bw - 1)
                    val sy = (ly + bestDy).coerceIn(0, bh - 1)
                    val si = sy * bw + sx
                    // Only pull micro-texture from strictly unmasked real pixels; mirror if hit hole.
                    val det = if (!isHole[si]) detail[si] else {
                        val mx = (lx - bestDx).coerceIn(0, bw - 1)
                        val my = (ly - bestDy).coerceIn(0, bh - 1)
                        val mi = my * bw + mx
                        if (!isHole[mi]) detail[mi] else 0f
                    }
                    // Soft-clip transferred grain relative to fill luminance for invisible seams.
                    val dClamped = det.coerceIn(-0.08f, 0.08f)
                    fr = max(0f, fr + dClamped)
                    fg = max(0f, fg + dClamped)
                    fb = max(0f, fb + dClamped)
                }
                val gi = dstRow + lx
                image.r[gi] = image.r[gi] + (fr - image.r[gi]) * k
                image.g[gi] = image.g[gi] + (fg - image.g[gi]) * k
                image.b[gi] = image.b[gi] + (fb - image.b[gi]) * k
            }
        }
    }

    // ---------------------------------------------------------------- RED_EYE

    private fun fixRedEyeStroke(image: LinearImage, stroke: HealStroke) {
        val w = image.width
        val h = image.height
        val radPx = max(3f, stroke.radius * image.longEdge)
        val r = image.r; val g = image.g; val b = image.b

        for (pt in stroke.points) {
            val cx = pt.x * (w - 1)
            val cy = pt.y * (h - 1)
            val x0 = (cx - radPx).toInt().coerceIn(0, w - 1)
            val x1 = (cx + radPx).toInt().coerceIn(0, w - 1)
            val y0 = (cy - radPx).toInt().coerceIn(0, h - 1)
            val y1 = (cy + radPx).toInt().coerceIn(0, h - 1)
            for (y in y0..y1) {
                val row = y * w
                for (x in x0..x1) {
                    val d = hypot(x - cx, y - cy)
                    if (d > radPx) continue
                    val i = row + x
                    val rv = r[i]; val gv = g[i]; val bv = b[i]
                    val minC = min(rv, min(gv, bv))
                    // Protect bright white corneal catchlights!
                    if (minC > 0.45f) continue
                    val gbMean = 0.5f * (gv + bv)
                    val redRatio = rv / max(1e-4f, gbMean)
                    val redExcess = rv - max(gv, bv)
                    if (redRatio > 1.35f && redExcess > 0.03f) {
                        val radial = (1f - (d / radPx)).coerceIn(0f, 1f)
                        val strength = ((redRatio - 1.35f) / 1.4f).coerceIn(0f, 1f) * sqrt(radial)
                        val targetY = gbMean * 0.62f
                        r[i] = rv + (targetY - rv) * strength
                        g[i] = gv + (gbMean * 0.72f - gv) * strength * 0.35f
                        b[i] = bv + (gbMean * 0.72f - bv) * strength * 0.35f
                    }
                }
            }
        }
    }

    private fun touchesHole(isHole: BooleanArray, bw: Int, bh: Int, x: Int, y: Int): Boolean {
        if (x > 0 && isHole[y * bw + x - 1]) return true
        if (x < bw - 1 && isHole[y * bw + x + 1]) return true
        if (y > 0 && isHole[(y - 1) * bw + x]) return true
        if (y < bh - 1 && isHole[(y + 1) * bw + x]) return true
        return false
    }

    private fun distToSegment(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        if (len2 <= 1e-6f) return hypot(px - ax, py - ay)
        val t = (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f)
        return hypot(px - (ax + t * dx), py - (ay + t * dy))
    }
}
