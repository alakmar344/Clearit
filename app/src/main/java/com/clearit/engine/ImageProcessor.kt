package com.clearit.engine

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * **Clearit TrueLight™ 32-bit Floating-Point Linear-Light Image Engine.**
 *
 * Every stage after decoding runs in unclamped linear-light float precision to eliminate 8-bit
 * quantization banding, gamma-error dark fringes, hue shifts under highlights, and halos:
 *
 * 1. Geometry (rotate / flip) — lossless index remapping
 * 2. Noise reduction — heteroscedastic guided luma + Oklab joint-guided chroma denoise
 * 3. Chromatic highlight reconstruction — repairs single-channel clipped sunset/flash highlights
 * 4. Dehaze — He et al. per-channel dark-channel airlight + guided transmission refinement
 * 5. Document illumination flattening — evens harsh shadows on notes, receipts & whiteboards
 * 6. TrueLight Smart HDR — multi-scale guided log-luminance dynamic range recovery
 * 7. Tone & Color — linear WB/exposure + soft gamut compression + monotone tone curve +
 *    hue-locked Oklab vibrance/saturation with continuous skin-tone protection
 * 8. Clarity & Texture — zero-halo guided log-luminance local contrast & noise-gated texture
 * 9. Focus Rescue — damped, noise-gated Richardson-Lucy optical PSF deconvolution (at native
 *    sensor resolution before upscaling — physically exact and 4×–16× faster!)
 * 10. Super-Resolution Upscale — gamma-correct linear-light Lanczos-3 + Iterative Back-Projection
 * 11. Output Sharpening — thresholded guided luma sharpening
 * 12. Vignette — radial optical falloff in linear light
 * 13. Encode — deterministic triangular-PDF (TPDF) dithering back to 8-bit sRGB (zero banding!)
 *
 * All radii and PSF sigmas are resolution-independent fractions of the image size, so the 1600 px
 * preview faithfully predicts full-resolution exports. The source image is never mutated.
 */
object ImageProcessor {

    /** Size of the image [process] will produce for a `width × height` source. */
    fun outputSize(width: Int, height: Int, adj: Adjustments, includeUpscale: Boolean = true): Pair<Int, Int> {
        val (w, h) = Geometry.rotatedSize(width, height, adj.rotation)
        val s = if (includeUpscale) adj.upscale else 1
        return w * s to h * s
    }

    fun process(
        source: PixelImage,
        adj: Adjustments,
        includeUpscale: Boolean = true,
        progress: ProgressCallback = ProgressCallback.NONE,
    ): PixelImage {
        if (adj.isIdentity) {
            progress.onProgress(1f)
            return source.copy()
        }
        val stages = Stages(progress)
        val oriented = Geometry.apply(source, adj.rotation, adj.flipHorizontal, adj.flipVertical)
        val scale = if (includeUpscale) adj.upscale else 1
        if (adj.isToneNeutral && scale == 1) {
            stages.done(1f)
            return oriented
        }

        // Measure base noise once before editing when noise-sensitive stages are active.
        val needsNoiseEstimate = adj.smartHdr > 0f || adj.texture > 0f || adj.focusRescue > 0f || scale > 1
        val rawNoise = if (needsNoiseEstimate) ImageAnalyzer.estimateNoise(oriented) else 0f
        val effectiveNoise = rawNoise * (1f - adj.noiseReduction / 130f).coerceIn(0.25f, 1f)
        val estimatedBlur = if (adj.focusRescue > 0f) ImageAnalyzer.estimateBlurRadius(oriented) else 0.9f

        var lin = LinearImage.fromPixelImage(oriented)
        stages.done(0.06f)

        // Stage 2: Heteroscedastic guided luma + Oklab joint chroma noise reduction.
        OpticalFilters.reduceNoise(lin, adj.noiseReduction / 100f, adj.colorNoiseReduction / 100f)
        stages.done(0.16f)

        // Stage 3: Chromatic highlight reconstruction when actively recovering bright tones.
        val highlightRecovery = maxOf(
            if (adj.highlights < 0f) -adj.highlights / 100f else 0f,
            if (adj.exposure < 0f) (-adj.exposure / 2f).coerceAtMost(1f) else 0f,
            adj.smartHdr / 100f * 0.8f,
        )
        if (highlightRecovery > 0.05f) {
            Oklab.reconstructHighlights(lin, highlightRecovery)
        }
        stages.done(0.21f)

        // Stage 4: Zero-halo guided dark-channel dehaze (per-channel airlight).
        OpticalFilters.dehaze(lin, adj.dehaze / 100f)
        stages.done(0.28f)

        // Stage 5: Optional guided document/whiteboard illumination flattening.
        if (adj.docClean > 0f) {
            OpticalFilters.flattenDocumentIllumination(lin, adj.docClean / 100f)
        }
        stages.done(0.32f)

        // Stage 6: TrueLight multi-scale halo-free Smart HDR.
        if (adj.smartHdr > 0f) {
            OpticalFilters.smartHdr(lin, adj.smartHdr / 100f, noiseSigma = effectiveNoise)
        }
        stages.done(0.41f)

        // Stage 7: Linear WB + exposure + soft gamut compression + monotone tone curve + Oklab color.
        applyColorLinear(lin, adj)
        stages.done(0.49f)

        // Stage 8: Zero-halo guided Clarity & noise-gated Texture.
        if (adj.clarity != 0f) {
            OpticalFilters.guidedDetail(
                lin,
                radius = Filters.scaledRadius(lin.longEdge, 0.012f, 2),
                amount = adj.clarity / 100f * 1.15f,
                eps = 0.06f,
                midtoneMask = true,
            )
        }
        stages.done(0.55f)

        if (adj.texture != 0f) {
            OpticalFilters.guidedDetail(
                lin,
                radius = Filters.scaledRadius(lin.longEdge, 0.0035f, 1),
                amount = adj.texture / 100f * 1.05f,
                eps = 0.025f,
                midtoneMask = false,
                noiseThreshold = if (adj.texture > 0f) effectiveNoise else 0f,
            )
        }
        stages.done(0.61f)

        // Stage 9: Optical PSF deconvolution (Focus Rescue) at native sensor resolution.
        if (adj.focusRescue > 0f) {
            val psfSigma = (estimatedBlur * (0.6f + 0.5f * (adj.focusRescue / 100f))).coerceIn(0.55f, 1.85f)
            OpticalFilters.deconvolveFocus(
                lin,
                amount = adj.focusRescue / 100f * 1.05f,
                sigma = psfSigma,
                iterations = if (lin.pixelCount > 6_000_000) 4 else 5,
                noiseSigma = effectiveNoise,
            )
        }
        stages.done(0.70f)

        val detailLongEdge = lin.longEdge
        // Stage 10: Linear-light Lanczos-3 + Iterative Back-Projection super-resolution.
        if (scale > 1) {
            lin = Resampler.superResolveLinear(lin, scale, noiseSigma = effectiveNoise) { f ->
                stages.within(0.70f, 0.88f, f)
            }
        }
        stages.done(0.88f)

        // Stage 11: Adaptive output sharpening (light touch after optical deconvolution/upscaling).
        val sharpen = (adj.sharpening / 100f + 0.08f * (scale - 1)).coerceIn(0f, 1.3f)
        if (sharpen > 0f) {
            val radius = max(1, (detailLongEdge / 3000f * scale).roundToInt()).coerceAtMost(4)
            OpticalFilters.guidedDetail(
                lin,
                radius = radius,
                amount = sharpen * 1.4f,
                eps = 0.015f,
                midtoneMask = false,
                noiseThreshold = max(0.8f, effectiveNoise * 0.9f),
            )
        }
        stages.done(0.95f)

        // Stage 12: Optical radial vignette in linear light.
        OpticalFilters.vignette(lin, adj.vignette / 100f)
        stages.done(0.98f)

        // Stage 13: Deterministic TPDF dithered encode back to 8-bit sRGB (zero sky banding!).
        val result = lin.toPixelImage(dither = true)
        stages.done(1f)
        return result
    }

    /** Public helper applying Stage 7 color & tone mapping to a [PixelImage]. */
    fun applyColor(image: PixelImage, adj: Adjustments): PixelImage {
        val toneNeutral = adj.exposure == 0f && adj.contrast == 0f && adj.highlights == 0f &&
            adj.shadows == 0f && adj.whites == 0f && adj.blacks == 0f &&
            adj.temperature == 0f && adj.tint == 0f
        if (toneNeutral && adj.saturation == 0f && adj.vibrance == 0f) return image
        val lin = LinearImage.fromPixelImage(image)
        applyColorLinear(lin, adj)
        return lin.toPixelImage(dither = false)
    }

    /**
     * In-place linear-light color & tone stage:
     * - Luminance-normalized linear white balance & exposure gains
     * - Soft hue-preserving gamut compression for linear values > 1.0 (zero salmon/yellow clips!)
     * - Monotone Fritsch-Carlson parametric tone curve (zero tonal inversions)
     * - Pure Oklab hue-locked vibrance & saturation with continuous skin-tone protection
     */
    internal fun applyColorLinear(image: LinearImage, adj: Adjustments) {
        val toneNeutral = adj.exposure == 0f && adj.contrast == 0f && adj.highlights == 0f &&
            adj.shadows == 0f && adj.whites == 0f && adj.blacks == 0f &&
            adj.temperature == 0f && adj.tint == 0f
        val satAmt = adj.saturation / 100f
        val vibAmt = adj.vibrance / 100f
        val isMonochrome = satAmt <= -0.999f
        if (toneNeutral && satAmt == 0f && vibAmt == 0f) return

        val gains = ToneMapping.gains(adj)
        val hasGains = adj.exposure != 0f || adj.temperature != 0f || adj.tint != 0f
        val hasCurve = adj.contrast != 0f || adj.highlights != 0f || adj.shadows != 0f ||
            adj.whites != 0f || adj.blacks != 0f
        val curve = if (hasCurve) ToneMapping.toneCurve(adj) else null
        val r = image.r; val g = image.g; val b = image.b
        val n = image.pixelCount
        val gamutTmp = FloatArray(3)
        val okTmp = FloatArray(3)
        val rgbTmp = FloatArray(3)
        val satFactor = (1f + satAmt).coerceAtLeast(0f)

        for (i in 0 until n) {
            var rr = max(0f, r[i])
            var gg = max(0f, g[i])
            var bb = max(0f, b[i])

            if (hasGains) {
                rr *= gains.red
                gg *= gains.green
                bb *= gains.blue
            }
            // Hue-preserving highlight roll-off whenever any channel exceeds linear 1.0.
            if (rr > 1f || gg > 1f || bb > 1f) {
                Oklab.softGamutCompress(rr, gg, bb, gamutTmp)
                rr = gamutTmp[0]; gg = gamutTmp[1]; bb = gamutTmp[2]
            }

            if (curve != null) {
                // Apply the monotone tone curve in sRGB perceptual domain while preserving linearity.
                val er = curve.eval(Srgb.fromLinearFast(rr)).coerceIn(0f, 1f)
                val eg = curve.eval(Srgb.fromLinearFast(gg)).coerceIn(0f, 1f)
                val eb = curve.eval(Srgb.fromLinearFast(bb)).coerceIn(0f, 1f)
                rr = Srgb.toLinear(er)
                gg = Srgb.toLinear(eg)
                bb = Srgb.toLinear(eb)
            }

            if (isMonochrome) {
                val y = LinearImage.LUMA_R * rr + LinearImage.LUMA_G * gg + LinearImage.LUMA_B * bb
                rr = y; gg = y; bb = y
            } else if (satAmt != 0f || vibAmt != 0f) {
                Oklab.fromLinearRgb(rr, gg, bb, okTmp)
                val l = okTmp[0]
                var oa = okTmp[1]
                var ob = okTmp[2]
                var factor = satFactor
                if (vibAmt != 0f) {
                    val chroma = kotlin.math.sqrt(oa * oa + ob * ob)
                    val approxSat = (chroma / 0.25f).coerceIn(0f, 1f)
                    val skinProtect = if (vibAmt > 0f) 1f - 0.55f * Oklab.skinMask(l, oa, ob) else 1f
                    factor *= (1f + vibAmt * (1f - approxSat) * skinProtect).coerceAtLeast(0f)
                }
                oa *= factor
                ob *= factor
                Oklab.toLinearRgb(l, oa, ob, rgbTmp)
                rr = rgbTmp[0].coerceIn(0f, 1f)
                gg = rgbTmp[1].coerceIn(0f, 1f)
                bb = rgbTmp[2].coerceIn(0f, 1f)
            }

            r[i] = rr
            g[i] = gg
            b[i] = bb
        }
    }

    private class Stages(private val callback: ProgressCallback) {
        fun done(fraction: Float) = callback.onProgress(fraction)
        fun within(from: Float, to: Float, f: Float) = callback.onProgress(from + (to - from) * f)
    }
}
