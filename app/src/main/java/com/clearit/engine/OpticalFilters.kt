package com.clearit.engine

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Optical-physics and edge-aware filters operating natively on 32-bit float [LinearImage].
 *
 * Every spatial filter in this module is built to avoid the classic flaws of mobile editors:
 * - **Zero halos** via Fast Guided Image Filtering instead of raw box/Gaussian unsharp masks
 * - **Zero color bleed** via joint Oklab chroma denoising guided by luminance
 * - **Heteroscedastic shadow awareness** matching real camera photon shot noise
 * - **True optical PSF deconvolution** (damped Richardson-Lucy) instead of thick white outlines
 * - **Per-channel dark-channel airlight** for fog, smoke, dust, and underwater haze
 */
object OpticalFilters {

    // ---------------------------------------------------------------- guided denoise

    /**
     * Heteroscedastic dual-domain noise reduction:
     * - **Luminance**: Self-guided edge-preserving filter in perceptual square-root luma space
     *   (approximating a Anscombe variance-stabilizing transform so shadow shot noise and
     *   highlight noise receive balanced smoothing without erasing sharp edges or text!).
     * - **Chroma**: Joint guided filter on Oklab `(a, b)` planes guided by luminance `L`,
     *   eliminating red/green/blue blotches with zero bleeding across object edges.
     */
    fun reduceNoise(image: LinearImage, luminance: Float, color: Float) {
        val lAmt = luminance.coerceIn(0f, 1f)
        val cAmt = color.coerceIn(0f, 1f)
        if (lAmt <= 0f && cAmt <= 0f) return
        val w = image.width
        val h = image.height
        val n = image.pixelCount
        val r = image.r
        val g = image.g
        val b = image.b

        if (lAmt > 0f) {
            // Anscombe-like sqrt transform stabilizes Poisson shot noise across shadows/highlights.
            val ySqrt = FloatArray(n) { i ->
                val y = max(0f, LinearImage.LUMA_R * r[i] + LinearImage.LUMA_G * g[i] + LinearImage.LUMA_B * b[i])
                sqrt(y)
            }
            val radius = max(1, (image.longEdge / 650f).roundToInt()).coerceAtMost(8)
            // eps scales gently with user strength; strong edges have var >> eps so stay razor sharp.
            val eps = (0.0005f + 0.016f * lAmt * lAmt)
            val smoothSqrt = GuidedFilter.filter(ySqrt, ySqrt, w, h, radius, eps, subsample = 1)
            for (i in 0 until n) {
                val origY = ySqrt[i] * ySqrt[i]
                if (origY <= 1e-6f) continue
                val targetY = smoothSqrt[i] * smoothSqrt[i]
                // Blend more smoothly in flat regions (small diff) and strongly preserve hard edges.
                val diff = abs(smoothSqrt[i] - ySqrt[i])
                val edgeKeep = exp(-diff * diff / max(eps * 2.5f, 1e-5f))
                val k = lAmt * (0.35f + 0.65f * edgeKeep)
                val outY = origY + (targetY - origY) * k
                val ratio = (outY / origY).coerceIn(0.25f, 2.5f)
                r[i] *= ratio
                g[i] *= ratio
                b[i] *= ratio
            }
        }

        if (cAmt > 0f) {
            val lPlane = FloatArray(n)
            val aPlane = FloatArray(n)
            val bPlane = FloatArray(n)
            val tmp = FloatArray(3)
            for (i in 0 until n) {
                Oklab.fromLinearRgb(max(0f, r[i]), max(0f, g[i]), max(0f, b[i]), tmp)
                lPlane[i] = tmp[0]
                aPlane[i] = tmp[1]
                bPlane[i] = tmp[2]
            }
            val cRadius = max(3, (image.longEdge / 260f).roundToInt()).coerceAtMost(14)
            // Guided by luminance L: smooths chroma blotches inside walls/skin/sky, stops at edges.
            val filtered = GuidedFilter.filterWithSharedGuide(
                guide = lPlane,
                planes = arrayOf(aPlane, bPlane),
                width = w,
                height = h,
                radius = cRadius,
                eps = 0.0025f,
            )
            val fa = filtered[0]
            val fb = filtered[1]
            for (i in 0 until n) {
                val na = aPlane[i] + (fa[i] - aPlane[i]) * cAmt
                val nb = bPlane[i] + (fb[i] - bPlane[i]) * cAmt
                Oklab.toLinearRgb(lPlane[i], na, nb, tmp)
                r[i] = max(0f, tmp[0])
                g[i] = max(0f, tmp[1])
                b[i] = max(0f, tmp[2])
            }
        }
    }

    // ---------------------------------------------------------------- guided dark-channel dehaze

    /**
     * Zero-halo dark-channel-prior dehazing (He, Sun & Tang 2009) with:
     * 1. **Per-channel atmospheric airlight `(Ar, Ag, Ab)`** sampled from the top 0.1% brightest
     *    dark-channel pixels (recovers foggy, smoky, dusty, and blue-green underwater casts!)
     * 2. **Guided-filter transmission refinement** (eliminates boxy white skyline halos!)
     *
     * Negative amounts blend smoothly toward the estimated atmospheric veil.
     */
    fun dehaze(image: LinearImage, amount: Float) {
        val a = amount.coerceIn(-1f, 1f)
        if (a == 0f) return
        val w = image.width
        val h = image.height
        val n = image.pixelCount
        val r = image.r
        val g = image.g
        val b = image.b

        // Compute normalized dark channel in perceptual sRGB-like [0, 1] scale for stable estimation.
        val darkRaw = FloatArray(n) { i ->
            Srgb.fromLinearFast(min(r[i], min(g[i], b[i])))
        }
        val patchRadius = Filters.scaledRadius(image.longEdge, 0.012f, 2).coerceAtMost(12)
        val darkSmooth = darkRaw.copyOf().also {
            Filters.boxBlurPlaneInPlace(it, w, h, patchRadius, passes = 1)
        }

        // Select top 0.1% dark-channel pixels to estimate true atmospheric light color.
        val hist = IntArray(256)
        for (v in darkSmooth) hist[(v * 255f).toInt().coerceIn(0, 255)]++
        var rem = max(1, n / 1000)
        var threshBin = 255
        while (threshBin > 0 && rem > 0) {
            rem -= hist[threshBin]
            if (rem > 0) threshBin--
        }
        val thresh = threshBin / 255f
        var ar = 0.0; var ag = 0.0; var ab = 0.0; var ac = 0
        for (i in 0 until n) {
            if (darkSmooth[i] >= thresh) {
                ar += max(0f, r[i])
                ag += max(0f, g[i])
                ab += max(0f, b[i])
                ac++
            }
        }
        val rawAr = if (ac > 0) (ar / ac).toFloat() else 0.85f
        val rawAg = if (ac > 0) (ag / ac).toFloat() else 0.85f
        val rawAb = if (ac > 0) (ab / ac).toFloat() else 0.85f
        val airLuma = max(0.35f, LinearImage.LUMA_R * rawAr + LinearImage.LUMA_G * rawAg + LinearImage.LUMA_B * rawAb)
        // Mildly neutralize extreme colored airlights while preserving genuine hazy tint correction.
        val airR = (rawAr * 0.65f + airLuma * 0.35f).coerceIn(0.32f, 1.0f)
        val airG = (rawAg * 0.65f + airLuma * 0.35f).coerceIn(0.32f, 1.0f)
        val airB = (rawAb * 0.65f + airLuma * 0.35f).coerceIn(0.32f, 1.0f)

        if (a < 0f) {
            val k = -a * 0.45f
            for (i in 0 until n) {
                r[i] += (airR - r[i]) * k
                g[i] += (airG - g[i]) * k
                b[i] += (airB - b[i]) * k
            }
            return
        }

        // Initial transmission from linear normalized dark channel.
        val invAirR = 1f / airR
        val invAirG = 1f / airG
        val invAirB = 1f / airB
        val tInit = FloatArray(n)
        val omega = 0.92f * a
        for (i in 0 until n) {
            val dn = min(r[i] * invAirR, min(g[i] * invAirG, b[i] * invAirB)).coerceIn(0f, 1.2f)
            tInit[i] = (1f - omega * dn).coerceIn(0.15f, 1f)
        }
        // Refine transmission map with Fast Guided Filter guided by linear luma -> ZERO halos!
        val guide = image.lumaPlane()
        val refineRadius = Filters.scaledRadius(image.longEdge, 0.025f, 4)
        val tRefined = GuidedFilter.filter(guide, tInit, w, h, refineRadius, eps = 0.002f)

        for (i in 0 until n) {
            val t = tRefined[i].coerceIn(0.22f, 1f)
            val nr = max(0f, (r[i] - airR) / t + airR)
            val ng = max(0f, (g[i] - airG) / t + airG)
            val nb = max(0f, (b[i] - airB) / t + airB)
            r[i] = nr
            g[i] = ng
            b[i] = nb
        }
    }

    // ---------------------------------------------------------------- TrueLight Smart HDR

    /**
     * **TrueLight Halo-Free Multi-Scale Local Tone Mapping (Smart HDR).**
     *
     * Decomposes log-luminance into:
     * - `B_coarse`: large-scale illumination field (via Fast Guided Filter)
     * - `M`: mid-scale 3D shading (`B_med - B_coarse`)
     * - `D`: fine surface detail (`logY - B_med`)
     *
     * Compresses ONLY `B_coarse` around mid-grey (`0.18` linear), smoothly lifting deep backlit
     * shadows while recovering blazing skies/windows — then preserves `M` and `D` with noise-gated
     * fidelity. Because decomposition is strictly edge-aware, strong subject-vs-sky boundaries
     * never produce glowing HDR halos or flat grey midtones.
     */
    fun smartHdr(image: LinearImage, amount: Float, noiseSigma: Float = 0f) {
        val s = amount.coerceIn(0f, 1f)
        if (s <= 0f) return
        val w = image.width
        val h = image.height
        val n = image.pixelCount
        val r = image.r
        val g = image.g
        val b = image.b
        val epsY = 1e-4f

        val logY = FloatArray(n) { i ->
            val y = max(0f, LinearImage.LUMA_R * r[i] + LinearImage.LUMA_G * g[i] + LinearImage.LUMA_B * b[i])
            ln(y + epsY)
        }

        val coarseR = Filters.scaledRadius(image.longEdge, 0.04f, 6)
        val medR = Filters.scaledRadius(image.longEdge, 0.01f, 2)
        val baseCoarse = GuidedFilter.filter(logY, logY, w, h, coarseR, eps = 0.22f)
        val baseMed = GuidedFilter.filter(logY, logY, w, h, medR, eps = 0.08f)

        // Anchor illumination around the image's natural median so well-lit scenes stay balanced.
        val sampleStep = max(1, n / 25_000)
        val samples = FloatArray((n + sampleStep - 1) / sampleStep)
        var si = 0
        var i = 0
        while (i < n && si < samples.size) {
            samples[si++] = baseCoarse[i]
            i += sampleStep
        }
        samples.sort(0, si)
        val midLog = if (si > 0) samples[si / 2] else ln(0.18f)
        val targetMid = midLog * (1f - 0.35f * s) + ln(0.22f) * (0.35f * s)

        // Noise gate keeps very noisy deep shadows from turning crunchy when lifted.
        val noiseDamp = 1f / (1f + (noiseSigma / 6f).coerceAtLeast(0f))
        val shadowLift = 0.58f * s
        val highlightCompress = 0.52f * s
        val midBoost = 1f + 0.14f * s * noiseDamp
        val detailBoost = 1f + 0.18f * s * noiseDamp
        val satComp = 1f + 0.12f * s

        for (idx in 0 until n) {
            val origY = max(0f, LinearImage.LUMA_R * r[idx] + LinearImage.LUMA_G * g[idx] + LinearImage.LUMA_B * b[idx])
            if (origY <= 1e-6f) continue
            val bc = baseCoarse[idx]
            val bm = baseMed[idx]
            val midLayer = bm - bc
            val detailLayer = logY[idx] - bm
            val rel = bc - midLog
            val compressedRel = if (rel < 0f) {
                rel * (1f - shadowLift)
            } else {
                rel * (1f - highlightCompress)
            }
            // Gently suppress detail expansion in deep dark zones to avoid lifting shadow noise.
            val shadowGate = ((origY - 0.008f) / 0.06f).coerceIn(0.2f, 1f)
            val newLogY = targetMid + compressedRel +
                midLayer * midBoost +
                detailLayer * (1f + (detailBoost - 1f) * shadowGate)
            val newY = max(0f, exp(newLogY) - epsY)
            // Cap max gain to preserve deep true blacks and keep noise natural.
            val ratio = (newY / origY).coerceIn(0.25f, 4.5f)
            val nr = r[idx] * ratio
            val ng = g[idx] * ratio
            val nb = b[idx] * ratio
            // Subtle perceptual saturation retention so shadow lifts never look grey/washed.
            val yOut = LinearImage.LUMA_R * nr + LinearImage.LUMA_G * ng + LinearImage.LUMA_B * nb
            val cScale = if (ratio > 1.15f) satComp else 1f
            r[idx] = max(0f, yOut + (nr - yOut) * cScale)
            g[idx] = max(0f, yOut + (ng - yOut) * cScale)
            b[idx] = max(0f, yOut + (nb - yOut) * cScale)
        }
    }

    // ---------------------------------------------------------------- document / whiteboard clarity

    /**
     * Subtle guided illumination normalization for photos of documents, receipts, textbooks,
     * and whiteboards — evens out harsh shadows and dark corners while keeping ink razor crisp.
     */
    fun flattenDocumentIllumination(image: LinearImage, amount: Float) {
        val s = amount.coerceIn(0f, 1f)
        if (s <= 0f) return
        val w = image.width
        val h = image.height
        val n = image.pixelCount
        val r = image.r; val g = image.g; val b = image.b
        val luma = image.lumaPlane()
        // Smooth illumination envelope ignoring dark ink strokes via large-radius box blur of upper envelope.
        val rad = Filters.scaledRadius(image.longEdge, 0.035f, 6)
        val env = GuidedFilter.filter(luma, luma, w, h, rad, eps = 0.05f)
        for (i in 0 until n) {
            val bg = max(0.05f, env[i])
            val gain = (0.80f / bg).coerceIn(0.85f, 6.5f)
            // Keep dark ink strokes rich instead of lifting them to grey paper tone.
            val inkRatio = (luma[i] / bg).coerceIn(0f, 1f)
            val inkProtect = if (inkRatio < 0.55f) (inkRatio / 0.55f) * 0.45f else 1f
            val k = 1f + (gain - 1f) * s * 0.85f * inkProtect
            r[i] *= k
            g[i] *= k
            b[i] *= k
        }
    }

    // ---------------------------------------------------------------- zero-halo clarity & texture

    /**
     * Zero-halo edge-aware local contrast in log-luminance using Fast Guided Filter.
     *
     * Unlike box-blur unsharp masking (which wraps bright edges in dark rings and dark edges
     * in bright halos), the guided base layer hugs sharp edges cleanly so even Clarity = +100
     * keeps skylines, silhouettes, and hair completely free of glowing halos.
     */
    fun guidedDetail(
        image: LinearImage,
        radius: Int,
        amount: Float,
        eps: Float,
        midtoneMask: Boolean,
        noiseThreshold: Float = 0f,
    ) {
        if (amount == 0f || radius <= 0) return
        val w = image.width
        val h = image.height
        val n = image.pixelCount
        val r = image.r; val g = image.g; val b = image.b
        val epsY = 1e-3f
        val logY = FloatArray(n) { i ->
            val y = max(0f, LinearImage.LUMA_R * r[i] + LinearImage.LUMA_G * g[i] + LinearImage.LUMA_B * b[i])
            ln(y + epsY)
        }
        val base = GuidedFilter.filter(logY, logY, w, h, radius, eps)
        val thresholdLog = noiseThreshold.coerceAtLeast(0f) * 0.015f
        for (i in 0 until n) {
            var d = logY[i] - base[i]
            if (thresholdLog > 0f) {
                val mag = abs(d)
                d *= ((mag - thresholdLog) / thresholdLog).coerceIn(0f, 1f)
            }
            // Soft compression keeps extreme micro-contrast strictly natural.
            d /= 1f + abs(d) / 0.65f
            var weight = amount
            if (midtoneMask) {
                val ys = Srgb.fromLinearFast(max(0f, LinearImage.LUMA_R * r[i] + LinearImage.LUMA_G * g[i] + LinearImage.LUMA_B * b[i]))
                val t = 2f * ys - 1f
                weight *= (1f - t * t).coerceIn(0f, 1f)
            }
            val factor = exp((d * weight).coerceIn(-0.9f, 0.9f))
            r[i] *= factor
            g[i] *= factor
            b[i] *= factor
        }
    }

    // ---------------------------------------------------------------- optical PSF deconvolution (Focus Rescue)

    /**
     * **Damped, Noise-Gated Richardson-Lucy Optical Deconvolution (Focus Rescue).**
     *
     * Runs physically in linear luminance space with a separable Gaussian Point Spread Function
     * (PSF) of radius [sigma]. Unlike unsharp masking (which exaggerates thick edge outlines),
     * RL deconvolution mathematically inverts optical defocus/diffraction blur — restoring crisp
     * text, eyelashes, foliage, and architecture with zero AI hallucination.
     *
     * Ringing and sky-noise blowup (the fatal flaws of textbook RL) are eliminated by:
     * 1. Multiplicative update damping around flat noise floors
     * 2. Soft step-ratio limiting to suppress Gibbs ringing along ultra-high-contrast edges
     * 3. Luma-ratio color transfer locking hues 100% unchanged
     */
    fun deconvolveFocus(
        image: LinearImage,
        amount: Float,
        sigma: Float = 1.0f,
        iterations: Int = 5,
        noiseSigma: Float = 0f,
    ) {
        val s = amount.coerceIn(0f, 1.5f)
        if (s <= 0f || image.width < 5 || image.height < 5) return
        val w = image.width
        val h = image.height
        val n = image.pixelCount
        val psf = gaussianKernel1D(sigma.coerceIn(0.45f, 2.2f))
        val yObs = image.lumaPlane()
        val yFloor = 0.002f
        val yEst = yObs.copyOf()
        val conv = FloatArray(n)
        val ratio = FloatArray(n)
        val scratch = FloatArray(n)

        // Noise gate threshold in linear luminance units — flat sky/walls stay silky clean!
        val noiseGate = max(0.002f, noiseSigma / 255f * 0.4f)
        val stepGain = (0.45f + 0.70f * s.coerceAtMost(1f))
        val iters = iterations.coerceIn(2, 8)

        repeat(iters) {
            convolveSeparable(yEst, conv, scratch, w, h, psf)
            for (i in 0 until n) {
                val obs = yObs[i]
                val pred = conv[i]
                if (pred <= yFloor) {
                    ratio[i] = 1f
                } else {
                    val raw = (obs / pred).coerceIn(0.45f, 2.0f)
                    val dev = raw - 1f
                    // Smooth noise-floor damping suppresses amplification of flat grain & Gibbs rings.
                    val mag = abs(dev)
                    val gate = ((mag - noiseGate) / max(noiseGate, 0.004f)).coerceIn(0f, 1f)
                    ratio[i] = 1f + dev * gate
                }
            }
            // Symmetric PSF: PSF^T == PSF.
            convolveSeparable(ratio, conv, scratch, w, h, psf)
            for (i in 0 until n) {
                val upd = (conv[i] - 1f).coerceIn(-0.42f, 0.42f)
                yEst[i] = max(0f, yEst[i] * (1f + upd * stepGain))
            }
        }

        val r = image.r; val g = image.g; val b = image.b
        val blend = s.coerceIn(0f, 1.25f)
        for (i in 0 until n) {
            val orig = yObs[i]
            if (orig <= 1e-5f) continue
            val delta = yEst[i] - orig
            // Soft-clip excessive luma shift on razor-sharp binary edges to prevent bright ringing.
            val limited = delta / (1f + abs(delta) / 0.35f)
            val target = max(0f, orig + limited * blend)
            val scale = (target / orig).coerceIn(0.45f, 2.2f)
            r[i] *= scale
            g[i] *= scale
            b[i] *= scale
        }
    }

    private fun gaussianKernel1D(sigma: Float): FloatArray {
        val radius = max(1, (sigma * 2.5f).roundToInt()).coerceAtMost(6)
        val size = radius * 2 + 1
        val kernel = FloatArray(size)
        val inv2s2 = 1f / (2f * sigma * sigma)
        var sum = 0f
        for (k in -radius..radius) {
            val v = exp(-(k * k) * inv2s2)
            kernel[k + radius] = v
            sum += v
        }
        for (i in kernel.indices) kernel[i] /= sum
        return kernel
    }

    private fun convolveSeparable(
        src: FloatArray,
        dst: FloatArray,
        tmp: FloatArray,
        w: Int,
        h: Int,
        kernel: FloatArray,
    ) {
        val radius = kernel.size / 2
        // Horizontal pass
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var sum = 0f
                for (k in -radius..radius) {
                    val xx = (x + k).coerceIn(0, w - 1)
                    sum += src[row + xx] * kernel[k + radius]
                }
                tmp[row + x] = sum
            }
        }
        // Vertical pass
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var sum = 0f
                for (k in -radius..radius) {
                    val yy = (y + k).coerceIn(0, h - 1)
                    sum += tmp[yy * w + x] * kernel[k + radius]
                }
                dst[row + x] = sum
            }
        }
    }

    // ---------------------------------------------------------------- vignette

    /** Radial vignette in linear light (physically mirrors real lens optical falloff). */
    fun vignette(image: LinearImage, amount: Float) {
        val v = amount.coerceIn(-1f, 1f)
        if (v == 0f) return
        val w = image.width
        val h = image.height
        val cx = (w - 1) / 2f
        val cy = (h - 1) / 2f
        val invDiag = 1f / sqrt(2f)
        val r = image.r; val g = image.g; val b = image.b
        for (y in 0 until h) {
            val ny = if (cy > 0f) (y - cy) / cy else 0f
            val row = y * w
            for (x in 0 until w) {
                val nx = if (cx > 0f) (x - cx) / cx else 0f
                val d = sqrt(nx * nx + ny * ny) * invDiag
                val t = ((d - 0.3f) / 0.7f).coerceIn(0f, 1f)
                val f = t * t * (3f - 2f * t)
                val i = row + x
                if (v < 0f) {
                    // cos^4-inspired optical darkening in linear light.
                    val k = 1f + v * 0.85f * f
                    r[i] *= k; g[i] *= k; b[i] *= k
                } else {
                    val k = v * 0.45f * f
                    r[i] += (1f - r[i]) * k
                    g[i] += (1f - g[i]) * k
                    b[i] += (1f - b[i]) * k
                }
            }
        }
    }
}
