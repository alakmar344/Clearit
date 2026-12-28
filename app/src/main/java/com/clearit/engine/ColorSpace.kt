package com.clearit.engine

import kotlin.math.cbrt
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Perceptual color science in Björn Ottosson's Oklab / OkLCh space, plus chromatic highlight
 * reconstruction and hue-preserving highlight gamut compression.
 *
 * Unlike raw RGB operations (which twist blues toward purple, reds toward salmon, and yellows
 * toward neon orange under contrast or exposure pushes), Oklab separates perceived lightness `L`
 * from opponent chroma `(a, b)` cleanly with near-constant hue lines across the entire gamut.
 */
object Oklab {
    /** Converts linear sRGB `(r, g, b)` to Oklab `(L, a, b)`. Writes into [out] (size >= 3). */
    fun fromLinearRgb(r: Float, g: Float, b: Float, out: FloatArray) {
        val l = 0.4122214708f * r + 0.5363325363f * g + 0.0514459929f * b
        val m = 0.2119034982f * r + 0.6806995451f * g + 0.1073969566f * b
        val s = 0.0883024619f * r + 0.2817188376f * g + 0.6299787005f * b
        val l_ = cbrt(l)
        val m_ = cbrt(m)
        val s_ = cbrt(s)
        out[0] = 0.2104542553f * l_ + 0.7936177850f * m_ - 0.0040720468f * s_
        out[1] = 1.9779984951f * l_ - 2.4285922050f * m_ + 0.4505937099f * s_
        out[2] = 0.0259040371f * l_ + 0.7827717662f * m_ - 0.8086757660f * s_
    }

    /** Converts Oklab `(L, a, b)` to linear sRGB `(r, g, b)`. Writes into [out] (size >= 3). */
    fun toLinearRgb(l: Float, a: Float, b: Float, out: FloatArray) {
        val l_ = l + 0.3963377774f * a + 0.2158037573f * b
        val m_ = l - 0.1055613458f * a - 0.0638541728f * b
        val s_ = l - 0.0894841775f * a - 1.2914855480f * b
        val l3 = l_ * l_ * l_
        val m3 = m_ * m_ * m_
        val s3 = s_ * s_ * s_
        out[0] = +4.0767416621f * l3 - 3.3077115913f * m3 + 0.2309699292f * s3
        out[1] = -1.2684380046f * l3 + 2.6097574011f * m3 - 0.3413193965f * s3
        out[2] = -0.0041960863f * l3 - 0.7034186147f * m3 + 1.7076147010f * s3
    }

    /**
     * Smoothly maps an out-of-gamut linear RGB triplet back into `[0, 1]` while preserving
     * perceptual hue (inspired by AgX / OkLCh soft gamut mapping):
     * excess brightness desaturates gracefully toward white instead of hard-clipping individual
     * channels into neon yellow/cyan/magenta blobs.
     */
    fun softGamutCompress(r: Float, g: Float, b: Float, out: FloatArray) {
        val rr = max(0f, r)
        val gg = max(0f, g)
        val bb = max(0f, b)
        val mx = max(rr, max(gg, bb))
        if (mx <= 1f) {
            out[0] = rr; out[1] = gg; out[2] = bb
            return
        }
        val y = (LinearImage.LUMA_R * rr + LinearImage.LUMA_G * gg + LinearImage.LUMA_B * bb).coerceAtMost(1f)
        // Gently compress chroma toward luminance as peak shoots above 1.0 (filmic path to white).
        val over = mx - 1f
        val desat = over / (over + 0.65f)
        val sr = rr + (y - rr) * desat
        val sg = gg + (y - gg) * desat
        val sb = bb + (y - bb) * desat
        val newMax = max(sr, max(sg, sb))
        val scale = if (newMax > 1f) 1f / newMax else 1f
        out[0] = (sr * scale).coerceIn(0f, 1f)
        out[1] = (sg * scale).coerceIn(0f, 1f)
        out[2] = (sb * scale).coerceIn(0f, 1f)
    }

    /**
     * Skin-tone likelihood in `[0, 1]` based on Oklab hue angle (approx 32°–70° in `(a, b)`)
     * and moderate chroma, avoiding hard binary switches at `R > G > B`.
     */
    fun skinMask(l: Float, a: Float, b: Float): Float {
        if (l < 0.18f || l > 0.92f) return 0f
        val chroma = sqrt(a * a + b * b)
        if (chroma < 0.015f || chroma > 0.22f) return 0f
        // Warm skin hues occupy positive a and positive b with b ≈ 0.5–1.8 * a (unit vector ~ (0.64, 0.77)).
        val cosAngle = (a * 0.64f + b * 0.77f) / chroma
        val hueWeight = ((cosAngle - 0.72f) / 0.23f).coerceIn(0f, 1f)
        val chromaWeight = min(((chroma - 0.015f) / 0.03f).coerceIn(0f, 1f), ((0.22f - chroma) / 0.08f).coerceIn(0f, 1f))
        return hueWeight * hueWeight * (3f - 2f * hueWeight) * chromaWeight
    }

    /**
     * Reconstructs natural color ratios in partially clipped highlights using masked normalized
     * convolution of nearby unclipped pixels. Fixes pink/cyan/yellow highlight blobs common in
     * smartphone JPEGs when one or two channels saturate at 255.
     */
    fun reconstructHighlights(image: LinearImage, strength: Float = 1f) {
        val s = strength.coerceIn(0f, 1f)
        if (s <= 0f) return
        val w = image.width
        val h = image.height
        val n = image.pixelCount
        val r = image.r
        val g = image.g
        val b = image.b
        val clipThresh = 0.92f // in linear light (~246 sRGB)
        var clippedCount = 0
        for (i in 0 until n) {
            val mx = max(r[i], max(g[i], b[i]))
            val mn = min(r[i], min(g[i], b[i]))
            if (mx >= clipThresh && mn < clipThresh * 0.98f) clippedCount++
        }
        // Skip entirely if virtually no pixels are partially channel-clipped.
        if (clippedCount < max(4, n / 2000)) return

        val weight = FloatArray(n)
        val wr = FloatArray(n)
        val wg = FloatArray(n)
        val wb = FloatArray(n)
        for (i in 0 until n) {
            val rr = r[i]; val gg = g[i]; val bb = b[i]
            val mx = max(rr, max(gg, bb))
            val l = LinearImage.LUMA_R * rr + LinearImage.LUMA_G * gg + LinearImage.LUMA_B * bb
            if (mx < clipThresh && l > 0.08f) {
                // High weight for bright, unclipped pixels near the clipped highlight edge.
                val wt = ((mx - 0.08f) / (clipThresh - 0.08f)).coerceIn(0f, 1f)
                weight[i] = wt
                wr[i] = rr * wt
                wg[i] = gg * wt
                wb[i] = bb * wt
            }
        }
        val radius = Filters.scaledRadius(image.longEdge, 0.03f, 5)
        Filters.boxBlurPlaneInPlace(weight, w, h, radius, 3)
        Filters.boxBlurPlaneInPlace(wr, w, h, radius, 3)
        Filters.boxBlurPlaneInPlace(wg, w, h, radius, 3)
        Filters.boxBlurPlaneInPlace(wb, w, h, radius, 3)

        for (i in 0 until n) {
            val rr = r[i]; val gg = g[i]; val bb = b[i]
            val mx = max(rr, max(gg, bb))
            if (mx < clipThresh) continue
            val wSum = weight[i]
            if (wSum < 1e-4f) continue
            val nr = wr[i] / wSum
            val ng = wg[i] / wSum
            val nb = wb[i] / wSum
            val ny = LinearImage.LUMA_R * nr + LinearImage.LUMA_G * ng + LinearImage.LUMA_B * nb
            if (ny < 1e-4f) continue
            // Match the local pixel's luminance while replacing the distorted clipped hue ratio.
            val curY = LinearImage.LUMA_R * rr + LinearImage.LUMA_G * gg + LinearImage.LUMA_B * bb
            val targetR = nr / ny * curY
            val targetG = ng / ny * curY
            val targetB = nb / ny * curY
            val blend = ((mx - clipThresh) / (1f - clipThresh)).coerceIn(0f, 1f) * s
            // Only blend where channels actually diverged due to clipping (leave pure neutral white neutral).
            val curSpread = mx - min(rr, min(gg, bb))
            val chromaGate = (curSpread * 4f).coerceIn(0f, 1f)
            val k = blend * chromaGate * 0.75f
            r[i] = rr + (targetR - rr) * k
            g[i] = gg + (targetG - gg) * k
            b[i] = bb + (targetB - bb) * k
        }
    }
}
