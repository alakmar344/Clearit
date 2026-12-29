package com.clearit.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** RGB + luma histograms, 256 bins each. */
class Histogram(val red: IntArray, val green: IntArray, val blue: IntArray, val luma: IntArray) {
    val total: Long = luma.fold(0L) { acc, v -> acc + v }

    /** Luma code (0..255) below which [fraction] of pixels fall. */
    fun lumaPercentile(fraction: Float): Int {
        if (total == 0L) return 0
        val target = (total * fraction.coerceIn(0f, 1f)).toLong()
        var acc = 0L
        for (i in 0 until 256) {
            acc += luma[i]
            if (acc > target) return i
        }
        return 255
    }

    fun lumaFractionBelow(code: Int): Float {
        if (total == 0L) return 0f
        var acc = 0L
        for (i in 0 until code.coerceIn(0, 256)) acc += luma[i]
        return acc.toFloat() / total
    }

    fun lumaFractionAtOrAbove(code: Int): Float = 1f - lumaFractionBelow(code)

    companion object {
        fun of(image: PixelImage, maxSamples: Int = 1_000_000): Histogram {
            val r = IntArray(256)
            val g = IntArray(256)
            val b = IntArray(256)
            val l = IntArray(256)
            val stride = max(1, image.pixelCount / maxSamples)
            var i = 0
            val px = image.pixels
            while (i < px.size) {
                val p = px[i]
                r[Px.r(p)]++
                g[Px.g(p)]++
                b[Px.b(p)]++
                l[Px.clamp8(Px.luma(p))]++
                i += stride
            }
            return Histogram(r, g, b, l)
        }
    }
}

/** Physical scene classification derived directly from measured image statistics. */
enum class SceneProfile {
    BALANCED,
    BACKLIT_HDR,
    LOW_LIGHT_NIGHT,
    HAZY_FOG,
    SOFT_FOCUS,
    PORTRAIT,
    DOCUMENT_TEXT,
    COMPRESSED_JPEG,
}

/** Compact measurable image-quality snapshot used for Before → After proof cards. */
data class QualityMetrics(
    val sharpness: Float,
    val noiseSigma: Float,
    val clippedShadowPercent: Float,
    val clippedHighlightPercent: Float,
    val dynamicRangeStops: Float,
    val hazeScore: Float,
    val jpegBlockiness: Float = 0f,
) {
    val totalClippedPercent: Float get() = clippedShadowPercent + clippedHighlightPercent
}

/** Measurements the auto-enhancer bases its decisions on. All tonal values are 0..1 (sRGB). */
data class ImageAnalysis(
    val width: Int,
    val height: Int,
    val histogram: Histogram,
    /** Luma percentiles. */
    val p01: Float,
    val p05: Float,
    val median: Float,
    val p95: Float,
    val p99: Float,
    val meanLuma: Float,
    /** Fraction of pixels that are crushed (≤ 2) or blown (≥ 253). */
    val clippedShadows: Float,
    val clippedHighlights: Float,
    /** Fraction of pixels in deep shadow (< 0.15) and bright highlight (> 0.85). */
    val shadowFraction: Float,
    val highlightFraction: Float,
    /**
     * Estimated colour of a neutral surface in linear light, normalised to green = 1
     * (blend of grey-world, shades-of-grey, and white-patch over low-chroma pixels).
     */
    val neutralRed: Float,
    val neutralGreen: Float,
    val neutralBlue: Float,
    /** Share of pixels that were usable neutral candidates; low values mean an unreliable WB estimate. */
    val neutralFraction: Float,
    /** Mean HSV-style saturation 0..1. */
    val meanSaturation: Float,
    /** Estimated Gaussian noise sigma, in 8-bit code values (Immerkær 1996). */
    val noiseSigma: Float,
    /** Mean absolute Laplacian of luma — higher means more fine detail/sharper. */
    val sharpness: Float,
    /** Estimated optical edge-spread blur radius σ in pixels (0.45..2.8). */
    val blurSigma: Float = 0.85f,
    /** Effective tonal span between p01 and p99 in linear photographic EV stops. */
    val dynamicRangeStops: Float = 6f,
    /** Dark-channel atmospheric haze density estimate (0..1). */
    val hazeScore: Float = 0f,
    /** Bimodal shadow+highlight contrast score indicating backlighting (0..1). */
    val backlitScore: Float = 0f,
    /** Noise sigma measured specifically in darker image blocks (< 0.35 sRGB luma). */
    val shadowNoiseSigma: Float = noiseSigma,
    /** Fraction of pixels matching perceptual Oklab skin tones (0..1). */
    val skinFraction: Float = 0f,
    /** Detected 8×8 JPEG macroblock boundary discontinuity score (0..1). */
    val jpegBlockiness: Float = 0f,
    /** Fraction of high-contrast edges carrying purple/green chromatic aberration (0..1). */
    val fringeScore: Float = 0f,
    /** Directional motion-blur anisotropy from the 2×2 gradient structure tensor (0..1). */
    val motionAnisotropy: Float = 0f,
    /** Dominant motion-blur angle in degrees (0..179, 0 = horizontal shake, 90 = vertical shake). */
    val motionAngleDeg: Float = 0f,
    /** Suggested corrective horizon-leveling rotation in degrees (-12..+12). */
    val horizonAngleDeg: Float = 0f,
    /** Automatically inferred physical scene profile. */
    val sceneProfile: SceneProfile = SceneProfile.BALANCED,
) {
    val tonalRange: Float get() = p95 - p05

    /** Colour cast as (warmth, magenta) — positive warmth = too yellow/red, positive magenta = too pink. */
    val warmCast: Float
        get() = if (neutralBlue > 0f && neutralRed > 0f) ln(neutralRed / neutralBlue) else 0f
    val magentaCast: Float
        get() = if (neutralGreen > 0f && neutralRed > 0f && neutralBlue > 0f) {
            ln(sqrt(neutralRed * neutralBlue) / neutralGreen)
        } else 0f

    fun toMetrics(): QualityMetrics = QualityMetrics(
        sharpness = sharpness,
        noiseSigma = noiseSigma,
        clippedShadowPercent = clippedShadows * 100f,
        clippedHighlightPercent = clippedHighlights * 100f,
        dynamicRangeStops = dynamicRangeStops,
        hazeScore = hazeScore,
        jpegBlockiness = jpegBlockiness,
    )
}

object ImageAnalyzer {
    /**
     * Analyses [image]. For speed the caller should pass a preview-sized image (~1–2 MP);
     * statistics are resolution independent except noise and optical blur radius, which are
     * measured in pixels of the analysed image.
     */
    fun analyze(image: PixelImage): ImageAnalysis {
        val hist = Histogram.of(image)
        val px = image.pixels
        val stride = max(1, image.pixelCount / 500_000)
        var sumLuma = 0.0
        var sumSat = 0.0
        var sumDarkMin = 0.0
        var skinHits = 0
        var count = 0
        val okBuf = FloatArray(3)
        // Pass 1: global stats + luma histogram of neutral candidates (mid/bright, unclipped, low chroma).
        val candidateHist = IntArray(256)
        var candidates = 0
        var i = 0
        while (i < px.size) {
            val p = px[i]
            val r = Px.r(p)
            val g = Px.g(p)
            val b = Px.b(p)
            val mx = max(r, max(g, b))
            val mn = min(r, min(g, b))
            val y = Px.luma(p) / 255f
            sumLuma += y
            sumDarkMin += mn / 255f
            val sat = if (mx == 0) 0f else (mx - mn).toFloat() / mx
            sumSat += sat
            if (isNeutralCandidate(y, mx, sat)) {
                candidateHist[(y * 255f).toInt().coerceIn(0, 255)]++
                candidates++
            }
            if (count % 4 == 0 && r > g && g > b && sat in 0.10f..0.68f && y in 0.18f..0.88f) {
                Oklab.fromLinearRgb(Srgb.LINEAR_LUT[r], Srgb.LINEAR_LUT[g], Srgb.LINEAR_LUT[b], okBuf)
                if (Oklab.skinMask(okBuf[0], okBuf[1], okBuf[2]) > 0.45f) skinHits++
            }
            count++
            i += stride
        }
        // Pass 2: grey-world + white-patch over low-chroma neutral candidates.
        var brightCut = 255
        run {
            var acc = 0
            val target = candidates / 10
            while (brightCut > 0 && acc + candidateHist[brightCut] <= target) {
                acc += candidateHist[brightCut]
                brightCut--
            }
        }
        var gr = 0.0; var gg = 0.0; var gb = 0.0
        var wr = 0.0; var wg = 0.0; var wb = 0.0
        var whiteCount = 0
        i = 0
        while (candidates > 0 && i < px.size) {
            val p = px[i]
            val r = Px.r(p)
            val g = Px.g(p)
            val b = Px.b(p)
            val mx = max(r, max(g, b))
            val mn = min(r, min(g, b))
            val y = Px.luma(p) / 255f
            val sat = if (mx == 0) 0f else (mx - mn).toFloat() / mx
            if (isNeutralCandidate(y, mx, sat)) {
                gr += Srgb.LINEAR_LUT[r]; gg += Srgb.LINEAR_LUT[g]; gb += Srgb.LINEAR_LUT[b]
                if ((y * 255f).toInt() >= brightCut) {
                    wr += Srgb.LINEAR_LUT[r]; wg += Srgb.LINEAR_LUT[g]; wb += Srgb.LINEAR_LUT[b]
                    whiteCount++
                }
            }
            i += stride
        }
        val gn = max(1, candidates).toDouble()
        val wn = max(1, whiteCount).toDouble()
        fun norm(r: Double, g: Double, b: Double): DoubleArray =
            if (g <= 0.0) doubleArrayOf(1.0, 1.0, 1.0) else doubleArrayOf(r / g, 1.0, b / g)
        val grey = norm(gr / gn, gg / gn, gb / gn)
        val white = if (whiteCount > 0) norm(wr / wn, wg / wn, wb / wn) else grey
        val nr = sqrt(grey[0] * white[0]).toFloat()
        val ng = 1f
        val nb = sqrt(grey[2] * white[2]).toFloat()

        val p01 = hist.lumaPercentile(0.01f) / 255f
        val p05 = hist.lumaPercentile(0.05f) / 255f
        val median = hist.lumaPercentile(0.5f) / 255f
        val p95 = hist.lumaPercentile(0.95f) / 255f
        val p99 = hist.lumaPercentile(0.99f) / 255f
        val meanSat = (sumSat / max(1, count)).toFloat()
        val meanDark = (sumDarkMin / max(1, count)).toFloat()
        val shadowFraction = hist.lumaFractionBelow((0.15f * 255).toInt())
        val highlightFraction = hist.lumaFractionAtOrAbove((0.85f * 255).toInt())
        val clippedShadows = hist.lumaFractionBelow(3)
        val clippedHighlights = hist.lumaFractionAtOrAbove(253)
        val (noiseSigma, shadowNoiseSigma) = estimateNoisePair(image)
        val sharpness = estimateSharpness(image)
        val blurSigma = estimateBlurRadius(image)
        val jpegBlockiness = estimateBlockiness(image)
        val fringeScore = estimateFringeScore(image)
        val (motionAnisotropy, motionAngleDeg) = estimateMotionBlur(image)
        val horizonAngleDeg = Perspective.estimateHorizonAngle(image)
        val skinFraction = (skinHits.toFloat() / max(1, (count + 3) / 4)).coerceIn(0f, 1f)

        val drStops = (ln(max(Srgb.toLinear(p99), 0.002f) / max(Srgb.toLinear(p01), 0.0005f)) / ln(2.0))
            .toFloat().coerceIn(0f, 12f)
        val hazeScore = (
            ((p01 - 0.06f) / 0.25f).coerceIn(0f, 1f) * 0.45f +
                ((meanDark - 0.16f) / 0.35f).coerceIn(0f, 1f) * 0.30f +
                ((0.35f - meanSat) / 0.28f).coerceIn(0f, 1f) * 0.25f
            ).coerceIn(0f, 1f)
        val backlitScore = (sqrt(shadowFraction * highlightFraction) * 4.5f).coerceIn(0f, 1f)

        val sceneProfile = classifyScene(
            median = median,
            p95 = p95,
            p01 = p01,
            meanSat = meanSat,
            tonalRange = p95 - p05,
            noiseSigma = noiseSigma,
            sharpness = sharpness,
            blurSigma = blurSigma,
            hazeScore = hazeScore,
            backlitScore = backlitScore,
            skinFraction = skinFraction,
            neutralFraction = if (count == 0) 0f else candidates.toFloat() / count,
            jpegBlockiness = jpegBlockiness,
        )

        return ImageAnalysis(
            width = image.width,
            height = image.height,
            histogram = hist,
            p01 = p01,
            p05 = p05,
            median = median,
            p95 = p95,
            p99 = p99,
            meanLuma = (sumLuma / max(1, count)).toFloat(),
            clippedShadows = clippedShadows,
            clippedHighlights = clippedHighlights,
            shadowFraction = shadowFraction,
            highlightFraction = highlightFraction,
            neutralRed = nr,
            neutralGreen = ng,
            neutralBlue = nb,
            neutralFraction = if (count == 0) 0f else candidates.toFloat() / count,
            meanSaturation = meanSat,
            noiseSigma = noiseSigma,
            sharpness = sharpness,
            blurSigma = blurSigma,
            dynamicRangeStops = drStops,
            hazeScore = hazeScore,
            backlitScore = backlitScore,
            shadowNoiseSigma = shadowNoiseSigma,
            skinFraction = skinFraction,
            jpegBlockiness = jpegBlockiness,
            fringeScore = fringeScore,
            motionAnisotropy = motionAnisotropy,
            motionAngleDeg = motionAngleDeg,
            horizonAngleDeg = horizonAngleDeg,
            sceneProfile = sceneProfile,
        )
    }

    /** Fast lightweight quality snapshot for comparing rendered before/after previews. */
    fun measureMetrics(image: PixelImage): QualityMetrics {
        val hist = Histogram.of(image, maxSamples = 250_000)
        val p01 = hist.lumaPercentile(0.01f) / 255f
        val p99 = hist.lumaPercentile(0.99f) / 255f
        val drStops = (ln(max(Srgb.toLinear(p99), 0.002f) / max(Srgb.toLinear(p01), 0.0005f)) / ln(2.0))
            .toFloat().coerceIn(0f, 12f)
        val px = image.pixels
        val stride = max(1, px.size / 100_000)
        var sumDark = 0.0; var sumSat = 0.0; var cnt = 0
        var i = 0
        while (i < px.size) {
            val p = px[i]
            val r = Px.r(p); val g = Px.g(p); val b = Px.b(p)
            val mx = max(r, max(g, b))
            val mn = min(r, min(g, b))
            sumDark += mn / 255f
            sumSat += if (mx == 0) 0f else (mx - mn).toFloat() / mx
            cnt++
            i += stride
        }
        val meanDark = (sumDark / max(1, cnt)).toFloat()
        val meanSat = (sumSat / max(1, cnt)).toFloat()
        val haze = (
            ((p01 - 0.06f) / 0.25f).coerceIn(0f, 1f) * 0.45f +
                ((meanDark - 0.16f) / 0.35f).coerceIn(0f, 1f) * 0.30f +
                ((0.35f - meanSat) / 0.28f).coerceIn(0f, 1f) * 0.25f
            ).coerceIn(0f, 1f)
        return QualityMetrics(
            sharpness = estimateSharpness(image),
            noiseSigma = estimateNoise(image),
            clippedShadowPercent = hist.lumaFractionBelow(3) * 100f,
            clippedHighlightPercent = hist.lumaFractionAtOrAbove(253) * 100f,
            dynamicRangeStops = drStops,
            hazeScore = haze,
            jpegBlockiness = estimateBlockiness(image),
        )
    }

    private fun classifyScene(
        median: Float,
        p95: Float,
        p01: Float,
        meanSat: Float,
        tonalRange: Float,
        noiseSigma: Float,
        sharpness: Float,
        blurSigma: Float,
        hazeScore: Float,
        backlitScore: Float,
        skinFraction: Float,
        neutralFraction: Float,
        jpegBlockiness: Float,
    ): SceneProfile = when {
        // Heavily quantized 8×8 JPEG blocks take precedence so compressed screenshots/photos get deblocked.
        jpegBlockiness > 0.35f -> SceneProfile.COMPRESSED_JPEG
        // High-contrast light paper/board with mostly low-chroma neutral area.
        neutralFraction > 0.55f && meanSat < 0.18f && p95 > 0.62f && sharpness > 3.5f -> SceneProfile.DOCUMENT_TEXT
        backlitScore > 0.45f -> SceneProfile.BACKLIT_HDR
        median < 0.28f && noiseSigma > 2.2f -> SceneProfile.LOW_LIGHT_NIGHT
        hazeScore > 0.55f && p01 > 0.10f -> SceneProfile.HAZY_FOG
        blurSigma > 1.35f && sharpness < 5.5f && noiseSigma < 6f -> SceneProfile.SOFT_FOCUS
        skinFraction > 0.12f -> SceneProfile.PORTRAIT
        tonalRange < 0.45f && hazeScore > 0.4f -> SceneProfile.HAZY_FOG
        else -> SceneProfile.BALANCED
    }

    /**
     * Immerkær's fast noise variance estimation: convolve luma with the difference-of-Laplacians
     * mask [1 -2 1; -2 4 -2; 1 -2 1], which cancels image structure up to second order, and
     * scale the mean absolute response. Strong edges are excluded so texture isn't read as noise.
     */
    fun estimateNoise(image: PixelImage): Float = estimateNoisePair(image).first

    private fun estimateNoisePair(image: PixelImage): Pair<Float, Float> {
        val w = image.width
        val h = image.height
        if (w < 3 || h < 3) return 0f to 0f
        val px = image.pixels
        val block = max(8, min(32, min(w, h) / 8))
        val allValues = ArrayList<Double>()
        val darkValues = ArrayList<Double>()
        var by = 1
        while (by + block <= h - 1) {
            var bx = 1
            while (bx + block <= w - 1) {
                var sum = 0.0
                var lumaSum = 0.0
                for (y in by until by + block) {
                    for (x in bx until bx + block) {
                        val c = y * w + x
                        val yc = Px.luma(px[c])
                        lumaSum += yc
                        val v = Px.luma(px[c - w - 1]) - 2 * Px.luma(px[c - w]) + Px.luma(px[c - w + 1]) -
                            2 * Px.luma(px[c - 1]) + 4 * yc - 2 * Px.luma(px[c + 1]) +
                            Px.luma(px[c + w - 1]) - 2 * Px.luma(px[c + w]) + Px.luma(px[c + w + 1])
                        sum += abs(v)
                    }
                }
                val avg = sum / (block * block)
                allValues += avg
                if (lumaSum / (block * block) < 90.0) darkValues += avg
                bx += block
            }
            by += block
        }
        if (allValues.isEmpty()) return 0f to 0f
        allValues.sort()
        val robust = allValues[(allValues.size * 0.2).toInt().coerceAtMost(allValues.size - 1)]
        val globalSigma = (sqrt(PI / 2) * robust / 6.0).toFloat()
        val shadowSigma = if (darkValues.size >= 4) {
            darkValues.sort()
            val dRobust = darkValues[(darkValues.size * 0.25).toInt().coerceAtMost(darkValues.size - 1)]
            (sqrt(PI / 2) * dRobust / 6.0).toFloat()
        } else globalSigma
        return globalSigma to shadowSigma
    }

    /**
     * Estimates the optical Gaussian blur PSF standard deviation σ (in pixels) by measuring the
     * edge-spread function (ESF) ratio `stepContrast / peakGradient` along strong horizontal and
     * vertical edges. For an ideal Gaussian-blurred step edge, `step / maxGrad = sqrt(2π) * σ`.
     */
    fun estimateBlurRadius(image: PixelImage): Float {
        val w = image.width
        val h = image.height
        if (w < 12 || h < 12) return 0.85f
        val px = image.pixels
        val rowStep = max(2, h / 120)
        val colStep = max(2, w / 120)
        val sigmas = ArrayList<Float>()
        val invSqrt2Pi = 1f / sqrt(2f * PI.toFloat())
        var y = 4
        while (y < h - 4) {
            var x = 4
            val row = y * w
            while (x < w - 4) {
                val gx = abs(Px.luma(px[row + x + 1]) - Px.luma(px[row + x - 1])) * 0.5f
                if (gx > 18f) {
                    val leftAvg = (Px.luma(px[row + x - 4]) + Px.luma(px[row + x - 3])) * 0.5f
                    val rightAvg = (Px.luma(px[row + x + 3]) + Px.luma(px[row + x + 4])) * 0.5f
                    val step = abs(rightAvg - leftAvg)
                    if (step > 45f && gx > 0f) {
                        val s = (step / gx) * invSqrt2Pi
                        if (s in 0.35f..3.5f) sigmas += s
                    }
                }
                x += colStep
            }
            y += rowStep
        }
        if (sigmas.size < 8) return 0.85f
        sigmas.sort()
        // Use the 30th percentile so naturally soft shadows/gradients don't inflate focus blur.
        return sigmas[(sigmas.size * 0.3).toInt()].coerceIn(0.45f, 2.4f)
    }

    private fun isNeutralCandidate(y: Float, max: Int, sat: Float): Boolean =
        y in 0.15f..0.95f && max < 250 && sat < 0.3f

    /** Mean absolute 4-neighbour Laplacian of luma. */
    fun estimateSharpness(image: PixelImage): Float {
        val w = image.width
        val h = image.height
        if (w < 3 || h < 3) return 0f
        val px = image.pixels
        val rowStep = max(1, h / 600)
        var sum = 0.0
        var count = 0L
        var y = 1
        while (y < h - 1) {
            for (x in 1 until w - 1) {
                val c = y * w + x
                val v = 4 * Px.luma(px[c]) - Px.luma(px[c - 1]) - Px.luma(px[c + 1]) -
                    Px.luma(px[c - w]) - Px.luma(px[c + w])
                sum += abs(v)
                count++
            }
            y += rowStep
        }
        return if (count == 0L) 0f else (sum / count).toFloat()
    }

    /**
     * Measures 8×8 JPEG macroblock grid discontinuity energy by comparing absolute luma steps
     * across 8-pixel boundaries against interior pixel steps (capped below real hard object edges).
     * Returns `0` for clean photos and approaches `1` for heavily compressed WhatsApp/web JPEGs.
     */
    fun estimateBlockiness(image: PixelImage): Float {
        val w = image.width
        val h = image.height
        if (w < 24 || h < 24) return 0f
        val px = image.pixels
        var boundarySum = 0.0; var boundaryCnt = 0L
        var interiorSum = 0.0; var interiorCnt = 0L
        val rowStep = max(1, h / 120)
        val colStep = max(1, w / 120)

        // Horizontal differences along sampled full rows (never misses x % 8 == 0).
        // Include flat interior steps (dx == 0) because heavily quantized JPEG blocks are flat inside!
        var y = 1
        while (y < h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val c = row + x
                val dx = abs(Px.luma(px[c]) - Px.luma(px[c - 1]))
                if (dx <= 28f) {
                    if (x % 8 == 0) { boundarySum += dx; boundaryCnt++ }
                    else { interiorSum += dx; interiorCnt++ }
                }
            }
            y += rowStep
        }

        // Vertical differences along sampled full columns (never misses y % 8 == 0).
        var x = 1
        while (x < w - 1) {
            for (yy in 1 until h - 1) {
                val c = yy * w + x
                val dy = abs(Px.luma(px[c]) - Px.luma(px[c - w]))
                if (dy <= 28f) {
                    if (yy % 8 == 0) { boundarySum += dy; boundaryCnt++ }
                    else { interiorSum += dy; interiorCnt++ }
                }
            }
            x += colStep
        }

        if (boundaryCnt < 20 || interiorCnt < 40) return 0f
        val bMean = boundarySum / boundaryCnt
        val iMean = interiorSum / interiorCnt
        if (bMean < 1.0) return 0f
        val ratio = (bMean / max(iMean, 0.25)).toFloat()
        return ((ratio - 1.08f) / 0.85f).coerceIn(0f, 1f)
    }

    /**
     * Estimates the fraction of strong high-contrast edges contaminated by purple/magenta or
     * green/cyan lateral chromatic aberration fringes.
     */
    fun estimateFringeScore(image: PixelImage): Float {
        val w = image.width
        val h = image.height
        if (w < 12 || h < 12) return 0f
        val px = image.pixels
        val rowStep = max(2, h / 160)
        val colStep = max(2, w / 160)
        val ok = FloatArray(3)
        var edgeCount = 0
        var fringeHits = 0
        var y = 2
        while (y < h - 2) {
            val row = y * w
            var x = 2
            while (x < w - 2) {
                val c = row + x
                val gx = abs(Px.luma(px[c + 1]) - Px.luma(px[c - 1]))
                val gy = abs(Px.luma(px[c + w]) - Px.luma(px[c - w]))
                if (gx + gy > 34f) {
                    edgeCount++
                    val p = px[c]
                    Oklab.fromLinearRgb(
                        Srgb.LINEAR_LUT[Px.r(p)],
                        Srgb.LINEAR_LUT[Px.g(p)],
                        Srgb.LINEAR_LUT[Px.b(p)],
                        ok,
                    )
                    val a = ok[1]; val b = ok[2]
                    val isPurple = a > 0.025f && b < 0.02f
                    val isGreen = a < -0.025f && b > -0.02f
                    if (isPurple || isGreen) fringeHits++
                }
                x += colStep
            }
            y += rowStep
        }
        return if (edgeCount < 30) 0f else (fringeHits.toFloat() / edgeCount).coerceIn(0f, 1f)
    }

    /**
     * Estimates directional motion-blur anisotropy (`0..1`) and dominant camera-shake angle
     * (`0..179°`, `0°` = horizontal shake, `90°` = vertical shake) from the 2×2 gradient
     * structure tensor. Motion blur suppresses gradients *along* the shake vector, so the minor
     * eigenvector points directly along the true motion trajectory.
     */
    fun estimateMotionBlur(image: PixelImage): Pair<Float, Float> {
        val w = image.width
        val h = image.height
        if (w < 16 || h < 16) return 0f to 0f
        val px = image.pixels
        val rowStep = max(2, h / 180)
        val colStep = max(2, w / 180)
        var jxx = 0.0; var jxy = 0.0; var jyy = 0.0
        var count = 0
        var y = 2
        while (y < h - 2) {
            val row = y * w
            var x = 2
            while (x < w - 2) {
                val c = row + x
                val gx = (Px.luma(px[c + 1]) - Px.luma(px[c - 1])).toDouble()
                val gy = (Px.luma(px[c + w]) - Px.luma(px[c - w])).toDouble()
                if (gx * gx + gy * gy > 100.0) {
                    jxx += gx * gx
                    jxy += gx * gy
                    jyy += gy * gy
                    count++
                }
                x += colStep
            }
            y += rowStep
        }
        if (count < 40) return 0f to 0f
        val trace = jxx + jyy
        if (trace <= 1e-6) return 0f to 0f
        val diff = jxx - jyy
        val rad = sqrt(diff * diff + 4.0 * jxy * jxy)
        val l1 = 0.5 * (trace + rad)
        val l2 = 0.5 * (trace - rad)
        val anisotropy = ((l1 - l2) / max(trace, 1e-6)).toFloat().coerceIn(0f, 1f)
        // Major gradient orientation in radians; add 90° to get the motion-blur trajectory angle.
        val majorGradDeg = 0.5 * kotlin.math.atan2(2.0 * jxy, diff) * (180.0 / PI)
        var motionDeg = (majorGradDeg + 90.0) % 180.0
        if (motionDeg < 0.0) motionDeg += 180.0
        return anisotropy to motionDeg.toFloat().coerceIn(0f, 179f)
    }
}
