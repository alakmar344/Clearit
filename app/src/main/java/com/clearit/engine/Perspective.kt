package com.clearit.engine

import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Four-corner quadrilateral in normalized `[0, 1]` oriented-image space (`TL, TR, BR, BL`).
 * Used for exact projective homography flattening of documents, whiteboards, cards, and buildings.
 */
data class DocQuad(
    val tl: NormPoint,
    val tr: NormPoint,
    val br: NormPoint,
    val bl: NormPoint,
) {
    fun points(): List<NormPoint> = listOf(tl, tr, br, bl)

    fun withCorner(index: Int, p: NormPoint): DocQuad {
        val c = p.clamped()
        return when (index) {
            0 -> copy(tl = c)
            1 -> copy(tr = c)
            2 -> copy(br = c)
            3 -> copy(bl = c)
            else -> this
        }
    }

    /** True when the four corners form a sensible non-degenerate convex-ish quad. */
    fun isValid(): Boolean {
        val pts = points()
        val area = abs(
            (tl.x * tr.y - tr.x * tl.y) +
                (tr.x * br.y - br.x * tr.y) +
                (br.x * bl.y - bl.x * br.y) +
                (bl.x * tl.y - tl.x * bl.y)
        ) * 0.5f
        if (area < 0.04f) return false
        for (i in 0 until 4) {
            val a = pts[i]
            val b = pts[(i + 1) % 4]
            val c = pts[(i + 2) % 4]
            val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            if (cross <= 1e-4f) return false
        }
        return true
    }

    fun encode(): String = points().joinToString(",") {
        String.format(Locale.US, "%.4f~%.4f", it.x.coerceIn(0f, 1f), it.y.coerceIn(0f, 1f))
    }

    companion object {
        val DEFAULT_INSET = DocQuad(
            NormPoint(0.08f, 0.08f),
            NormPoint(0.92f, 0.08f),
            NormPoint(0.92f, 0.92f),
            NormPoint(0.08f, 0.92f),
        )

        fun decode(raw: String?): DocQuad? {
            if (raw.isNullOrBlank()) return null
            val pts = raw.split(',').mapNotNull { token ->
                val xy = token.split('~')
                if (xy.size != 2) return@mapNotNull null
                val x = xy[0].toFloatOrNull() ?: return@mapNotNull null
                val y = xy[1].toFloatOrNull() ?: return@mapNotNull null
                NormPoint(x, y).clamped()
            }
            if (pts.size != 4) return null
            return DocQuad(pts[0], pts[1], pts[2], pts[3]).takeIf { it.isValid() }
        }
    }
}

/**
 * **Deterministic Perspective Homography, Document Quad Detector & Horizon Auto-Level.**
 *
 * Replaces ML/cloud scanner & auto-straighten apps with exact projective geometry:
 * - **Straighten (`-15°..+15°`)** with auto-computed inscribed zoom (zero black corner triangles!).
 * - **Auto-Level Horizon**: Sobel edge-angle histogram weighted by gradient magnitude near 0°/90°.
 * - **4-Corner Homography (`warpQuad`)**: Exact 8-DOF projective matrix solved via partial-pivot
 *   Gaussian elimination and sampled with bilinear interpolation.
 * - **Auto-Detect Document Quad**: Classical threshold + largest connected bright page extremal
 *   corners (works instantly offline with zero ML models).
 */
object Perspective {

    /**
     * Rotates [image] by [angleDeg] (`-15..+15`) and zooms cleanly to the largest inscribed
     * rectangle of the same aspect ratio so corners never show black borders.
     */
    fun straighten(image: PixelImage, angleDeg: Float): PixelImage {
        val deg = angleDeg.coerceIn(-15f, 15f)
        if (abs(deg) < 0.05f) return image
        val w = image.width
        val h = image.height
        val rad = deg * (PI / 180.0)
        val c = abs(cos(rad))
        val s = abs(sin(rad))
        // Inscribed same-aspect scale factor inside the rotated bounds.
        val scale = min(
            w / (w * c + h * s),
            h / (h * c + w * s),
        ).toFloat()
        val cosA = cos(-rad).toFloat() * scale
        val sinA = sin(-rad).toFloat() * scale
        val cx = (w - 1) * 0.5f
        val cy = (h - 1) * 0.5f
        val out = IntArray(w * h)
        val src = image.pixels
        for (y in 0 until h) {
            val dy = y - cy
            val row = y * w
            for (x in 0 until w) {
                val dx = x - cx
                val sx = cx + dx * cosA - dy * sinA
                val sy = cy + dx * sinA + dy * cosA
                out[row + x] = sampleBilinear(src, w, h, sx, sy)
            }
        }
        return PixelImage(w, h, out)
    }

    /** Computes output `(width, height)` for a perspective warp of [quad] on a `w × h` image. */
    fun quadOutputSize(width: Int, height: Int, quad: DocQuad): Pair<Int, Int> {
        val tlx = quad.tl.x * width; val tly = quad.tl.y * height
        val trx = quad.tr.x * width; val try_ = quad.tr.y * height
        val brx = quad.br.x * width; val bry = quad.br.y * height
        val blx = quad.bl.x * width; val bly = quad.bl.y * height
        val outW = max(32, max(hypot(trx - tlx, try_ - tly), hypot(brx - blx, bry - bly)).roundToInt())
        val outH = max(32, max(hypot(blx - tlx, bly - tly), hypot(brx - trx, bry - try_)).roundToInt())
        return outW to outH
    }

    /**
     * Applies an exact 8-DOF projective homography mapping [quad] corners `(TL, TR, BR, BL)`
     * onto a crisp upright rectangle.
     */
    fun warpQuad(image: PixelImage, quad: DocQuad): PixelImage {
        if (!quad.isValid()) return image
        val sw = image.width
        val sh = image.height
        val (dw, dh) = quadOutputSize(sw, sh, quad)
        // Compute inverse homography: destination rectangle (u, v) -> source image (x, y).
        val dstPts = arrayOf(
            0.0 to 0.0,
            (dw - 1).toDouble() to 0.0,
            (dw - 1).toDouble() to (dh - 1).toDouble(),
            0.0 to (dh - 1).toDouble(),
        )
        val srcPts = arrayOf(
            quad.tl.x * (sw - 1).toDouble() to quad.tl.y * (sh - 1).toDouble(),
            quad.tr.x * (sw - 1).toDouble() to quad.tr.y * (sh - 1).toDouble(),
            quad.br.x * (sw - 1).toDouble() to quad.br.y * (sh - 1).toDouble(),
            quad.bl.x * (sw - 1).toDouble() to quad.bl.y * (sh - 1).toDouble(),
        )
        val hMat = computeHomography(dstPts, srcPts) ?: return image
        val src = image.pixels
        val out = IntArray(dw * dh)
        for (y in 0 until dh) {
            val row = y * dw
            val h01y = hMat[1] * y + hMat[2]
            val h11y = hMat[4] * y + hMat[5]
            val h21y = hMat[7] * y + hMat[8]
            for (x in 0 until dw) {
                val denom = hMat[6] * x + h21y
                if (abs(denom) < 1e-9) continue
                val sx = ((hMat[0] * x + h01y) / denom).toFloat()
                val sy = ((hMat[3] * x + h11y) / denom).toFloat()
                out[row + x] = sampleBilinear(src, sw, sh, sx, sy)
            }
        }
        return PixelImage(dw, dh, out)
    }

    /**
     * Estimates horizon / structural tilt angle in degrees (`-12..+12`) using a Sobel edge-angle
     * histogram weighted by gradient magnitude near horizontal (`0°`) and vertical (`90°`) axes.
     */
    fun estimateHorizonAngle(image: PixelImage): Float {
        val work = Resampler.fitLongEdge(image, 360)
        val w = work.width
        val h = work.height
        if (w < 16 || h < 16) return 0f
        val px = work.pixels
        val luma = FloatArray(w * h) { Px.luma(px[it]) }
        // Smooth away 1-px discrete stair-stepping so tilted straight lines report their true angle.
        Filters.boxBlurPlaneInPlace(luma, w, h, radius = 3, passes = 2)

        // 0.25° resolution bins across [-12°, +12°] -> 97 bins.
        val halfRange = 12f
        val step = 0.25f
        val bins = FloatArray(((halfRange * 2f) / step).roundToInt() + 1)
        var totalWeight = 0f

        for (y in 2 until h - 2) {
            val row = y * w
            for (x in 2 until w - 2) {
                val c = row + x
                val gx = -luma[c - w - 1] + luma[c - w + 1] -
                    2f * luma[c - 1] + 2f * luma[c + 1] -
                    luma[c + w - 1] + luma[c + w + 1]
                val gy = -luma[c - w - 1] - 2f * luma[c - w] - luma[c - w + 1] +
                    luma[c + w - 1] + 2f * luma[c + w] + luma[c + w + 1]
                val mag = sqrt(gx * gx + gy * gy)
                if (mag < 12f) continue
                // Edge tangent angle is perpendicular to gradient vector.
                var deg = (atan2(gy.toDouble(), gx.toDouble()) * (180.0 / PI)).toFloat()
                // Wrap into (-45°, +45°] relative to nearest horizontal or vertical axis.
                while (deg > 45f) deg -= 90f
                while (deg <= -45f) deg += 90f
                if (abs(deg) <= halfRange) {
                    val b = ((deg + halfRange) / step).roundToInt().coerceIn(0, bins.lastIndex)
                    bins[b] += mag
                    totalWeight += mag
                }
            }
        }
        if (totalWeight <= 1f) return 0f
        // Smooth histogram over ~1.5° so periodic stair-step lobes coalesce onto the true angle.
        val smooth = bins.copyOf()
        val tmp = FloatArray(bins.size)
        val smoothR = 6
        repeat(2) {
            for (i in smooth.indices) {
                var s = 0f; var cnt = 0
                for (k in max(0, i - smoothR)..min(smooth.lastIndex, i + smoothR)) {
                    s += smooth[k]; cnt++
                }
                tmp[i] = s / cnt
            }
            System.arraycopy(tmp, 0, smooth, 0, smooth.size)
        }
        var bestBin = smooth.size / 2
        var bestVal = 0f
        for (i in smooth.indices) {
            if (smooth[i] > bestVal) {
                bestVal = smooth[i]
                bestBin = i
            }
        }
        // Require a clear structural peak above flat noise before suggesting a tilt.
        val avg = totalWeight / bins.size
        if (bestVal < avg * 1.6f) return 0f
        val detectedDeg = bestBin * step - halfRange
        // Return the corrective rotation angle (negated tilt) clamped cleanly.
        return (-detectedDeg).coerceIn(-12f, 12f).let { if (abs(it) < 0.4f) 0f else it }
    }

    /**
     * Classical offline document/whiteboard quadrilateral detector (zero ML models).
     * Thresholds bright neutral paper/board regions relative to the global percentile and returns
     * the four extremal corners `(x+y min/max, x-y min/max)` of the largest connected component.
     */
    fun detectDocumentQuad(image: PixelImage): DocQuad {
        val work = Resampler.fitLongEdge(image, 240)
        val w = work.width
        val h = work.height
        if (w < 16 || h < 16) return DocQuad.DEFAULT_INSET
        val px = work.pixels
        val n = w * h

        val hist = Histogram.of(work)
        val thresh = max(110, (hist.lumaPercentile(0.55f) * 0.92f).roundToInt())
        val isPaper = BooleanArray(n) { i ->
            val p = px[i]
            val r = Px.r(p); val g = Px.g(p); val b = Px.b(p)
            val mx = max(r, max(g, b))
            val mn = min(r, min(g, b))
            val sat = if (mx == 0) 0f else (mx - mn).toFloat() / mx
            Px.luma(p) >= thresh && sat < 0.32f
        }

        // BFS to find the largest connected bright neutral component (the page/whiteboard).
        val visited = BooleanArray(n)
        val queue = IntArray(n)
        var bestComp: IntArray? = null
        var bestSize = 0
        for (start in 0 until n) {
            if (!isPaper[start] || visited[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true
            while (head < tail) {
                val cur = queue[head++]
                val x = cur % w
                val y = cur / w
                if (x > 0 && isPaper[cur - 1] && !visited[cur - 1]) { visited[cur - 1] = true; queue[tail++] = cur - 1 }
                if (x < w - 1 && isPaper[cur + 1] && !visited[cur + 1]) { visited[cur + 1] = true; queue[tail++] = cur + 1 }
                if (y > 0 && isPaper[cur - w] && !visited[cur - w]) { visited[cur - w] = true; queue[tail++] = cur - w }
                if (y < h - 1 && isPaper[cur + w] && !visited[cur + w]) { visited[cur + w] = true; queue[tail++] = cur + w }
            }
            if (tail > bestSize) {
                bestSize = tail
                bestComp = queue.copyOf(tail)
            }
        }
        if (bestComp == null || bestSize < (n * 0.14f).roundToInt() || bestSize > (n * 0.96f).roundToInt()) {
            return DocQuad.DEFAULT_INSET
        }

        // Find the four extremal corners of the paper blob.
        var minSum = Int.MAX_VALUE; var maxSum = Int.MIN_VALUE
        var minDiff = Int.MAX_VALUE; var maxDiff = Int.MIN_VALUE
        var tl = NormPoint(0.08f, 0.08f)
        var tr = NormPoint(0.92f, 0.08f)
        var br = NormPoint(0.92f, 0.92f)
        var bl = NormPoint(0.08f, 0.92f)
        val invW = 1f / (w - 1)
        val invH = 1f / (h - 1)
        for (idx in bestComp) {
            val x = idx % w
            val y = idx / w
            val s = x + y
            val d = x - y
            if (s < minSum) { minSum = s; tl = NormPoint(x * invW, y * invH) }
            if (s > maxSum) { maxSum = s; br = NormPoint(x * invW, y * invH) }
            if (d > maxDiff) { maxDiff = d; tr = NormPoint(x * invW, y * invH) }
            if (d < minDiff) { minDiff = d; bl = NormPoint(x * invW, y * invH) }
        }
        val detected = DocQuad(tl, tr, br, bl)
        return if (detected.isValid()) detected else DocQuad.DEFAULT_INSET
    }

    /** Solves the 8×8 projective homography matrix mapping [src] -> [dst] (row-major 9 floats, h22=1). */
    private fun computeHomography(
        src: Array<Pair<Double, Double>>,
        dst: Array<Pair<Double, Double>>,
    ): DoubleArray? {
        val a = Array(8) { DoubleArray(9) }
        for (i in 0 until 4) {
            val (x, y) = src[i]
            val (u, v) = dst[i]
            val r0 = a[i * 2]
            r0[0] = x; r0[1] = y; r0[2] = 1.0
            r0[6] = -u * x; r0[7] = -u * y; r0[8] = u
            val r1 = a[i * 2 + 1]
            r1[3] = x; r1[4] = y; r1[5] = 1.0
            r1[6] = -v * x; r1[7] = -v * y; r1[8] = v
        }
        // Gaussian elimination with partial pivoting.
        for (col in 0 until 8) {
            var pivot = col
            var maxAbs = abs(a[col][col])
            for (row in col + 1 until 8) {
                val av = abs(a[row][col])
                if (av > maxAbs) { maxAbs = av; pivot = row }
            }
            if (maxAbs < 1e-11) return null
            if (pivot != col) {
                val tmp = a[col]; a[col] = a[pivot]; a[pivot] = tmp
            }
            val div = a[col][col]
            for (j in col until 9) a[col][j] /= div
            for (row in 0 until 8) {
                if (row == col) continue
                val f = a[row][col]
                if (f == 0.0) continue
                for (j in col until 9) a[row][j] -= f * a[col][j]
            }
        }
        return doubleArrayOf(
            a[0][8], a[1][8], a[2][8],
            a[3][8], a[4][8], a[5][8],
            a[6][8], a[7][8], 1.0,
        )
    }

    private fun sampleBilinear(src: IntArray, w: Int, h: Int, sx: Float, sy: Float): Int {
        val x = sx.coerceIn(0f, (w - 1).toFloat())
        val y = sy.coerceIn(0f, (h - 1).toFloat())
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val x1 = min(x0 + 1, w - 1)
        val y1 = min(y0 + 1, h - 1)
        val wx = x - x0
        val wy = y - y0
        val p00 = src[y0 * w + x0]
        val p10 = src[y0 * w + x1]
        val p01 = src[y1 * w + x0]
        val p11 = src[y1 * w + x1]
        val w00 = (1f - wx) * (1f - wy)
        val w10 = wx * (1f - wy)
        val w01 = (1f - wx) * wy
        val w11 = wx * wy
        val a = Px.a(p00) * w00 + Px.a(p10) * w10 + Px.a(p01) * w01 + Px.a(p11) * w11
        val r = Px.r(p00) * w00 + Px.r(p10) * w10 + Px.r(p01) * w01 + Px.r(p11) * w11
        val g = Px.g(p00) * w00 + Px.g(p10) * w10 + Px.g(p01) * w01 + Px.g(p11) * w11
        val b = Px.b(p00) * w00 + Px.b(p10) * w10 + Px.b(p01) * w01 + Px.b(p11) * w11
        return Px.pack(Px.clamp8(a), Px.clamp8(r), Px.clamp8(g), Px.clamp8(b))
    }
}
