package com.clearit.engine

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Fast Guided Image Filter (He, Sun & Tang 2013; accelerated per He & Sun 2015).
 *
 * Fits a local linear model `q = a * I + b` inside every window of radius [radius], regularized
 * by [eps]. Because `q` is locally affine in the guidance image `I`, sharp edges in `I` are
 * preserved *with zero gradient-reversal halos* — the fatal artifact of unsharp masking and
 * classic box-blur local contrast.
 *
 * Complexity is O(N) independent of radius; for larger radii the linear coefficients `(a, b)` are
 * solved on a box-downsampled grid and bilinearly upsampled to full resolution (10–15× faster
 * with virtually indistinguishable edge fidelity).
 */
object GuidedFilter {

    /**
     * Filters [src] guided by [guide] (both length `width * height`).
     * Passing `guide === src` performs fast self-guided edge-preserving smoothing.
     */
    fun filter(
        guide: FloatArray,
        src: FloatArray,
        width: Int,
        height: Int,
        radius: Int,
        eps: Float,
        subsample: Int = autoSubsample(radius),
    ): FloatArray {
        val n = width * height
        require(guide.size == n && src.size == n)
        if (radius <= 0 || width < 3 || height < 3) return src.copyOf()
        val s = subsample.coerceIn(1, 8)
        val selfGuided = guide === src
        if (s == 1 || min(width, height) < s * 6) {
            return filterFullRes(guide, src, width, height, radius, eps, selfGuided)
        }
        val sw = max(2, width / s)
        val sh = max(2, height / s)
        val sr = max(1, radius / s)
        val iSub = downsampleArea(guide, width, height, sw, sh)
        val pSub = if (selfGuided) iSub else downsampleArea(src, width, height, sw, sh)
        val ab = solveLinearCoeffs(iSub, pSub, sw, sh, sr, eps, selfGuided)
        val aFull = upsampleBilinear(ab.first, sw, sh, width, height)
        val bFull = upsampleBilinear(ab.second, sw, sh, width, height)
        val out = FloatArray(n)
        for (i in 0 until n) out[i] = aFull[i] * guide[i] + bFull[i]
        return out
    }

    /**
     * Precomputes the guided filter linear model `(a, b)` for a single guide when multiple
     * channels (e.g., R/G/B or Oklab `a/b`) share the same guide and radius — avoiding redundant
     * guide variance blurs.
     */
    fun filterWithSharedGuide(
        guide: FloatArray,
        planes: Array<FloatArray>,
        width: Int,
        height: Int,
        radius: Int,
        eps: Float,
        subsample: Int = autoSubsample(radius),
    ): Array<FloatArray> {
        val n = width * height
        if (radius <= 0 || width < 3 || height < 3) return Array(planes.size) { planes[it].copyOf() }
        val s = subsample.coerceIn(1, 8)
        val useSub = s > 1 && min(width, height) >= s * 6
        val sw = if (useSub) max(2, width / s) else width
        val sh = if (useSub) max(2, height / s) else height
        val sr = if (useSub) max(1, radius / s) else radius
        val iWork = if (useSub) downsampleArea(guide, width, height, sw, sh) else guide
        val sn = sw * sh
        val meanI = iWork.copyOf().also { Filters.boxBlurPlaneInPlace(it, sw, sh, sr, passes = 1) }
        val meanII = FloatArray(sn) { val v = iWork[it]; v * v }.also {
            Filters.boxBlurPlaneInPlace(it, sw, sh, sr, passes = 1)
        }
        val denom = FloatArray(sn) { i -> max(0f, meanII[i] - meanI[i] * meanI[i]) + eps }
        val meanP = FloatArray(sn)
        val meanIp = FloatArray(sn)
        val aBuf = FloatArray(sn)
        val bBuf = FloatArray(sn)

        return Array(planes.size) { idx ->
            val src = planes[idx]
            val pWork = if (useSub) downsampleArea(src, width, height, sw, sh) else src
            System.arraycopy(pWork, 0, meanP, 0, sn)
            Filters.boxBlurPlaneInPlace(meanP, sw, sh, sr, passes = 1)
            for (i in 0 until sn) meanIp[i] = iWork[i] * pWork[i]
            Filters.boxBlurPlaneInPlace(meanIp, sw, sh, sr, passes = 1)
            for (i in 0 until sn) {
                val aVal = (meanIp[i] - meanI[i] * meanP[i]) / denom[i]
                aBuf[i] = aVal
                bBuf[i] = meanP[i] - aVal * meanI[i]
            }
            Filters.boxBlurPlaneInPlace(aBuf, sw, sh, sr, passes = 1)
            Filters.boxBlurPlaneInPlace(bBuf, sw, sh, sr, passes = 1)
            val aOut = if (useSub) upsampleBilinear(aBuf, sw, sh, width, height) else aBuf
            val bOut = if (useSub) upsampleBilinear(bBuf, sw, sh, width, height) else bBuf
            FloatArray(n) { i -> aOut[i] * guide[i] + bOut[i] }
        }
    }

    private fun autoSubsample(radius: Int): Int = when {
        radius >= 16 -> 4
        radius >= 7 -> 2
        else -> 1
    }

    private fun filterFullRes(
        guide: FloatArray,
        src: FloatArray,
        width: Int,
        height: Int,
        radius: Int,
        eps: Float,
        selfGuided: Boolean,
    ): FloatArray {
        val (a, b) = solveLinearCoeffs(guide, src, width, height, radius, eps, selfGuided)
        val out = FloatArray(width * height)
        for (i in out.indices) out[i] = a[i] * guide[i] + b[i]
        return out
    }

    private fun solveLinearCoeffs(
        guide: FloatArray,
        src: FloatArray,
        width: Int,
        height: Int,
        radius: Int,
        eps: Float,
        selfGuided: Boolean,
    ): Pair<FloatArray, FloatArray> {
        val n = width * height
        val meanI = guide.copyOf().also { Filters.boxBlurPlaneInPlace(it, width, height, radius, passes = 1) }
        val meanP = if (selfGuided) meanI else src.copyOf().also {
            Filters.boxBlurPlaneInPlace(it, width, height, radius, passes = 1)
        }
        val meanII = FloatArray(n) { val v = guide[it]; v * v }.also {
            Filters.boxBlurPlaneInPlace(it, width, height, radius, passes = 1)
        }
        val meanIp = if (selfGuided) meanII else FloatArray(n) { guide[it] * src[it] }.also {
            Filters.boxBlurPlaneInPlace(it, width, height, radius, passes = 1)
        }
        val a = FloatArray(n)
        val b = FloatArray(n)
        for (i in 0 until n) {
            val varI = max(0f, meanII[i] - meanI[i] * meanI[i])
            val covIp = if (selfGuided) varI else meanIp[i] - meanI[i] * meanP[i]
            val ai = covIp / (varI + eps)
            a[i] = ai
            b[i] = meanP[i] - ai * meanI[i]
        }
        Filters.boxBlurPlaneInPlace(a, width, height, radius, passes = 1)
        Filters.boxBlurPlaneInPlace(b, width, height, radius, passes = 1)
        return a to b
    }

    internal fun downsampleArea(src: FloatArray, w: Int, h: Int, sw: Int, sh: Int): FloatArray {
        val out = FloatArray(sw * sh)
        val sx = w.toFloat() / sw
        val sy = h.toFloat() / sh
        for (y in 0 until sh) {
            val y0 = (y * sy).toInt().coerceIn(0, h - 1)
            val y1 = ((y + 1) * sy).toInt().coerceIn(y0 + 1, h)
            for (x in 0 until sw) {
                val x0 = (x * sx).toInt().coerceIn(0, w - 1)
                val x1 = ((x + 1) * sx).toInt().coerceIn(x0 + 1, w)
                var sum = 0f
                var cnt = 0
                for (yy in y0 until y1) {
                    val row = yy * w
                    for (xx in x0 until x1) {
                        sum += src[row + xx]
                        cnt++
                    }
                }
                out[y * sw + x] = sum / cnt
            }
        }
        return out
    }

    internal fun upsampleBilinear(src: FloatArray, sw: Int, sh: Int, w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h)
        val rx = sw.toFloat() / w
        val ry = sh.toFloat() / h
        for (y in 0 until h) {
            val fy = ((y + 0.5f) * ry - 0.5f).coerceIn(0f, (sh - 1).toFloat())
            val y0 = floor(fy).toInt()
            val y1 = min(y0 + 1, sh - 1)
            val wy = fy - y0
            val r0 = y0 * sw
            val r1 = y1 * sw
            val outRow = y * w
            for (x in 0 until w) {
                val fx = ((x + 0.5f) * rx - 0.5f).coerceIn(0f, (sw - 1).toFloat())
                val x0 = floor(fx).toInt()
                val x1 = min(x0 + 1, sw - 1)
                val wx = fx - x0
                val top = src[r0 + x0] * (1f - wx) + src[r0 + x1] * wx
                val bot = src[r1 + x0] * (1f - wx) + src[r1 + x1] * wx
                out[outRow + x] = top * (1f - wy) + bot * wy
            }
        }
        return out
    }
}
