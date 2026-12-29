package com.clearit.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * **Clearit TrueLight™ v3 — 32-bit Floating-Point Linear-Light Optical Engine.**
 *
 * Every stage runs deterministically on-device with zero AI hallucinations, zero watermarks,
 * and zero cloud uploads:
 *
 * 1. Geometry (rotate / flip / perspective quad homography / inscribed straighten)
 * 2. Local retouch heal (harmonic diffusion + exemplar real-texture transfer & red-eye fix)
 * 3. JPEG 8×8 deblocking & 4:2:0 Oklab chroma artifact rescue
 * 4. Heteroscedastic guided luma + Oklab joint-guided chroma denoise
 * 5. Chromatic highlight reconstruction & lateral CA defringe
 * 6. Guided dark-channel dehaze (per-channel airlight)
 * 7. Document illumination flattening
 * 8. TrueLight Smart HDR (multi-scale halo-free log-luminance decomposition)
 * 9. Tone & Color (linear WB/exposure, soft gamut compression, monotone curve, Oklab vibrance/sat)
 * 10. Frequency-separation pore-preserving skin smooth (Oklab continuous mask + edge gate)
 * 11. Zero-halo guided Clarity & noise-gated Texture
 * 12. Focus Rescue (isotropic RL PSF deconvolution) & Motion Deblur (directional line-PSF RL)
 * 13. Super-Resolution Upscale (linear-light Lanczos-3 + Irani–Peleg IBP)
 * 14. Output sharpening, linear-light vignette & deterministic TPDF anti-banding encode
 */
object ImageProcessor {

    /** Size of the image [process] will produce for a `width × height` source. */
    fun outputSize(width: Int, height: Int, adj: Adjustments, includeUpscale: Boolean = true): Pair<Int, Int> {
        val (rw, rh) = Geometry.rotatedSize(width, height, adj.rotation)
        val (pw, ph) = adj.quad?.takeIf { it.isValid() }?.let { Perspective.quadOutputSize(rw, rh, it) } ?: (rw to rh)
        val s = if (includeUpscale) adj.upscale else 1
        return pw * s to ph * s
    }

    /**
     * Applies orientation, perspective quad flattening, and straighten (without tone filters).
     * Used by the UI for accurate un-edited before comparison and white-balance picking.
     */
    fun applyGeometry(source: PixelImage, adj: Adjustments): PixelImage {
        var result = Geometry.apply(source, adj.rotation, adj.flipHorizontal, adj.flipVertical)
        adj.quad?.takeIf { it.isValid() }?.let { result = Perspective.warpQuad(result, it) }
        if (abs(adj.straighten) >= 0.05f) result = Perspective.straighten(result, adj.straighten)
        return result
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

        // Stage 1a: Lossless rotate/flip first so heal strokes map deterministically before warping.
        var oriented = Geometry.apply(source, adj.rotation, adj.flipHorizontal, adj.flipVertical)
        val scale = if (includeUpscale) adj.upscale else 1
        val needsHeal = adj.healStrokes.isNotEmpty()
        val hasWarp = adj.quad?.isValid() == true || abs(adj.straighten) >= 0.05f
        if (adj.isToneNeutral && !needsHeal && scale == 1) {
            adj.quad?.takeIf { it.isValid() }?.let { oriented = Perspective.warpQuad(oriented, it) }
            if (abs(adj.straighten) >= 0.05f) oriented = Perspective.straighten(oriented, adj.straighten)
            stages.done(1f)
            return oriented
        }

        // Measure base noise/blur once when noise-sensitive stages are active.
        val needsNoiseEstimate = adj.smartHdr > 0f || adj.texture > 0f ||
            adj.focusRescue > 0f || adj.motionDeblur > 0f || scale > 1
        val rawNoise = if (needsNoiseEstimate) ImageAnalyzer.estimateNoise(oriented) else 0f
        val effectiveNoise = rawNoise * (1f - adj.noiseReduction / 130f).coerceIn(0.25f, 1f)
        val estimatedBlur = if (adj.focusRescue > 0f) ImageAnalyzer.estimateBlurRadius(oriented) else 0.9f

        var lin = LinearImage.fromPixelImage(oriented)
        stages.done(0.05f)

        // Stage 2: Non-AI Heal / Object Remover & Red-Eye fix (in oriented space before any warp).
        if (needsHeal) {
            val mappedStrokes = adj.healStrokes.map { stroke ->
                stroke.copy(
                    points = stroke.points.map {
                        Inpainter.mapSourceToOriented(it, adj.rotation, adj.flipHorizontal, adj.flipVertical)
                    }
                )
            }
            Inpainter.apply(lin, mappedStrokes)
        }
        stages.done(0.11f)

        // Stage 1b: Optional 4-corner perspective warp & horizon straighten (after healing!).
        if (hasWarp) {
            var tmpPix = lin.toPixelImage(dither = false)
            adj.quad?.takeIf { it.isValid() }?.let { tmpPix = Perspective.warpQuad(tmpPix, it) }
            if (abs(adj.straighten) >= 0.05f) tmpPix = Perspective.straighten(tmpPix, adj.straighten)
            lin = LinearImage.fromPixelImage(tmpPix)
            if (adj.isToneNeutral && scale == 1) {
                val out = lin.toPixelImage(dither = false)
                stages.done(1f)
                return out
            }
        }
        stages.done(0.16f)

        // Stage 3: Adaptive 8×8 JPEG deblocking & 4:2:0 chroma cleanup.
        if (adj.deblock > 0f) {
            OpticalRestore.deblockJpeg(lin, adj.deblock / 100f)
        }
        stages.done(0.22f)

        // Stage 4: Heteroscedastic guided luma + Oklab joint chroma noise reduction.
        OpticalFilters.reduceNoise(lin, adj.noiseReduction / 100f, adj.colorNoiseReduction / 100f)
        stages.done(0.29f)

        // Stage 5: Chromatic highlight reconstruction & optical lateral CA defringe.
        val highlightRecovery = maxOf(
            if (adj.highlights < 0f) -adj.highlights / 100f else 0f,
            if (adj.exposure < 0f) (-adj.exposure / 2f).coerceAtMost(1f) else 0f,
            adj.smartHdr / 100f * 0.8f,
        )
        if (highlightRecovery > 0.05f) {
            Oklab.reconstructHighlights(lin, highlightRecovery)
        }
        if (adj.defringe > 0f) {
            OpticalRestore.defringe(lin, adj.defringe / 100f)
        }
        stages.done(0.35f)

        // Stage 6: Zero-halo guided dark-channel dehaze (per-channel airlight).
        OpticalFilters.dehaze(lin, adj.dehaze / 100f)
        stages.done(0.41f)

        // Stage 7: Optional guided document/whiteboard illumination flattening.
        if (adj.docClean > 0f) {
            OpticalFilters.flattenDocumentIllumination(lin, adj.docClean / 100f)
        }
        stages.done(0.45f)

        // Stage 8: TrueLight multi-scale halo-free Smart HDR.
        if (adj.smartHdr > 0f) {
            OpticalFilters.smartHdr(lin, adj.smartHdr / 100f, noiseSigma = effectiveNoise)
        }
        stages.done(0.52f)

        // Stage 9: Linear WB + exposure + soft gamut compression + monotone tone curve + Oklab color.
        applyColorLinear(lin, adj)
        stages.done(0.59f)

        // Stage 10: Pore-preserving frequency-separation skin smooth.
        if (adj.skinSmooth > 0f) {
            OpticalRestore.skinSmooth(lin, adj.skinSmooth / 100f)
        }
        stages.done(0.64f)

        // Stage 11: Zero-halo guided Clarity & noise-gated Texture.
        if (adj.clarity != 0f) {
            OpticalFilters.guidedDetail(
                lin,
                radius = Filters.scaledRadius(lin.longEdge, 0.012f, 2),
                amount = adj.clarity / 100f * 1.15f,
                eps = 0.06f,
                midtoneMask = true,
            )
        }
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
        stages.done(0.70f)

        // Stage 12: Optical PSF deconvolution (Focus Rescue + Directional Motion Deblur) at native res.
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
        if (adj.motionDeblur > 0f) {
            val shakeLen = (2.2f + 5.8f * (adj.motionDeblur / 100f)).coerceIn(2f, 9f)
            OpticalRestore.deconvolveMotion(
                lin,
                amount = adj.motionDeblur / 100f * 1.05f,
                angleDeg = adj.motionAngle,
                lengthPx = shakeLen,
                iterations = if (lin.pixelCount > 6_000_000) 4 else 6,
                noiseSigma = effectiveNoise,
            )
        }
        stages.done(0.78f)

        val detailLongEdge = lin.longEdge
        // Stage 13: Linear-light Lanczos-3 + Iterative Back-Projection super-resolution.
        if (scale > 1) {
            lin = Resampler.superResolveLinear(lin, scale, noiseSigma = effectiveNoise) { f ->
                stages.within(0.78f, 0.90f, f)
            }
        }
        stages.done(0.90f)

        // Stage 14: Adaptive output sharpening + radial vignette + deterministic TPDF dithering.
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
        OpticalFilters.vignette(lin, adj.vignette / 100f)
        val result = lin.toPixelImage(dither = true)
        stages.done(1f)
        return result
    }

    /** Public helper applying Stage 9 color & tone mapping to a [PixelImage]. */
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
            if (rr > 1f || gg > 1f || bb > 1f) {
                Oklab.softGamutCompress(rr, gg, bb, gamutTmp)
                rr = gamutTmp[0]; gg = gamutTmp[1]; bb = gamutTmp[2]
            }

            if (curve != null) {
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
