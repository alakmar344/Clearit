package com.clearit.engine

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow

/**
 * Specialized physical restoration profiles available in Auto mode.
 *
 * Every profile emits standard, transparent slider values so the user sees and controls every
 * single adjustment — never a mysterious cloud black box.
 */
enum class AutoProfile {
    /** Automatically detects the scene and picks the optimal physical restoration strategy. */
    SMART_AUTO,
    /** TrueLight zero-halo multi-scale HDR rescue for backlit portraits and harsh sky/ground scenes. */
    BACKLIT_HDR,
    /** Heteroscedastic shadow-aware denoising with clean night color preservation. */
    NIGHT_CLEAN,
    /** Guided dark-channel dehaze + contrast + natural vibrance for fog, smog, dust & haze. */
    HAZE_CUT,
    /** Damped Richardson-Lucy optical deconvolution tuned to the measured edge-spread blur radius. */
    FOCUS_RESCUE,
    /** Local guided illumination flattening + crisp ink deconvolution for notes, receipts & boards. */
    DOCUMENT,
    /** Skin-tone-protected light, frequency-separation pore-preserving smooth & natural warmth. */
    PORTRAIT,
    /** Adaptive 8×8 JPEG deblocking + 4:2:0 chroma clean + optical defringe for compressed photos. */
    ARTIFACT_CLEAN,
}

/** Which slider groups the auto-enhancer is allowed to change, how strongly, and which profile. */
data class AutoOptions(
    val light: Boolean = true,
    val color: Boolean = true,
    val detail: Boolean = true,
    /** 0 = no change, 1 = full suggestion. Values above 1 exaggerate (capped at 1.5). */
    val strength: Float = 1f,
    val profile: AutoProfile = AutoProfile.SMART_AUTO,
)

/**
 * Derives slider values from an [ImageAnalysis]. The result is a normal [Adjustments], so the
 * user can inspect and fine-tune every suggestion manually afterwards.
 */
object AutoEnhancer {
    private const val TARGET_MEDIAN = 0.46f
    private const val TEMPERATURE_LOG_RANGE = 0.6f // ln(R/B) change at temperature=100
    private const val TINT_LOG_RANGE = 0.375f // ln(sqrt(RB)/G) change at tint=100

    /** Resolves [AutoProfile.SMART_AUTO] to the concrete physical profile detected in [analysis]. */
    fun resolvedProfile(analysis: ImageAnalysis, profile: AutoProfile = AutoProfile.SMART_AUTO): AutoProfile =
        if (profile != AutoProfile.SMART_AUTO) profile else when (analysis.sceneProfile) {
            SceneProfile.BACKLIT_HDR -> AutoProfile.BACKLIT_HDR
            SceneProfile.LOW_LIGHT_NIGHT -> AutoProfile.NIGHT_CLEAN
            SceneProfile.HAZY_FOG -> AutoProfile.HAZE_CUT
            SceneProfile.SOFT_FOCUS -> AutoProfile.FOCUS_RESCUE
            SceneProfile.DOCUMENT_TEXT -> AutoProfile.DOCUMENT
            SceneProfile.PORTRAIT -> AutoProfile.PORTRAIT
            SceneProfile.COMPRESSED_JPEG -> AutoProfile.ARTIFACT_CLEAN
            SceneProfile.BALANCED -> AutoProfile.SMART_AUTO
        }

    fun suggest(analysis: ImageAnalysis, options: AutoOptions = AutoOptions()): Adjustments {
        val active = resolvedProfile(analysis, options.profile)
        var adj = Adjustments()
        if (options.light) adj = suggestLight(analysis, adj, active)
        if (options.color) adj = suggestColor(analysis, adj, active)
        if (options.detail) adj = suggestDetail(analysis, adj, active)
        val strength = options.strength.coerceIn(0f, 1.5f)
        return Adjustments.NEUTRAL.blend(adj, strength)
    }

    private fun log2(v: Float): Float = (ln(v.toDouble()) / ln(2.0)).toFloat()

    private fun suggestLight(a: ImageAnalysis, base: Adjustments, profile: AutoProfile): Adjustments {
        val targetMedian = when (profile) {
            AutoProfile.DOCUMENT -> 0.56f
            AutoProfile.NIGHT_CLEAN -> 0.42f
            AutoProfile.BACKLIT_HDR -> 0.48f
            else -> TARGET_MEDIAN
        }
        val median = max(a.median, 0.01f)
        var ev = log2(Srgb.toLinear(targetMedian) / Srgb.toLinear(median)) * 0.72f
        if (ev > 0f) ev *= 1f - (a.highlightFraction * 2f).coerceIn(0f, 0.7f)
        ev = ev.coerceIn(-1.5f, 1.5f)
        if (abs(ev) < 0.08f) ev = 0f

        val gain = 2f.pow(ev)
        fun predict(v: Float) = Srgb.fromLinear(Srgb.toLinear(v) * gain)
        val p01 = predict(a.p01)
        val p05 = predict(a.p05)
        val p95 = predict(a.p95)
        val p99 = predict(a.p99)

        var blacks = 0f
        if (p01 > 0.04f) blacks = -((p01 - 0.03f) / 0.2f * 50f).coerceIn(0f, 30f)
        if (a.clippedShadows > 0.03f) blacks += ((a.clippedShadows - 0.03f) * 400f).coerceIn(0f, 30f)

        var whites = 0f
        if (p99 < 0.92f) whites = ((0.96f - p99) / 0.3f * 50f).coerceIn(0f, 40f)
        if (a.clippedHighlights > 0.02f) whites -= ((a.clippedHighlights - 0.02f) * 300f).coerceIn(0f, 30f)

        var highlights = 0f
        if (a.highlightFraction > 0.08f) highlights -= (a.highlightFraction * 120f).coerceIn(0f, 60f)
        if (ev > 0f) highlights -= ev * 15f

        var shadows = 0f
        if (a.shadowFraction > 0.1f) shadows += (a.shadowFraction * 90f).coerceIn(0f, 50f)

        val range = p95 - p05
        var contrast = when {
            range < 0.65f -> ((0.7f - range) * 70f).coerceIn(0f, 30f)
            range > 0.92f -> -10f
            else -> 0f
        }

        // TrueLight Smart HDR: engage gracefully for backlit scenes and wide dynamic range.
        var smartHdr = (a.backlitScore * 85f).coerceIn(0f, 70f)
        if (a.shadowFraction > 0.18f && a.highlightFraction > 0.12f) smartHdr = max(smartHdr, 50f)
        if (a.dynamicRangeStops > 7.2f) smartHdr = max(smartHdr, 30f)

        when (profile) {
            AutoProfile.BACKLIT_HDR -> {
                smartHdr = max(smartHdr, 68f)
                highlights = minOf(highlights, -28f)
                shadows = max(shadows, 22f)
                contrast = max(contrast, 8f)
            }
            AutoProfile.NIGHT_CLEAN -> {
                smartHdr = max(smartHdr, 36f)
                ev = max(ev, 0.35f).coerceAtMost(1.35f)
                shadows = max(shadows, 25f)
                blacks = max(blacks, 0f)
            }
            AutoProfile.DOCUMENT -> {
                smartHdr = 15f
                contrast = max(contrast, 26f)
                blacks = minOf(blacks, -18f)
                whites = max(whites, 20f)
            }
            AutoProfile.PORTRAIT -> {
                smartHdr = max(smartHdr, 25f)
                highlights = minOf(highlights, -16f)
                shadows = max(shadows, 14f)
                contrast = contrast.coerceAtMost(10f)
            }
            AutoProfile.HAZE_CUT -> {
                smartHdr = max(smartHdr, 28f)
                blacks = minOf(blacks, -14f)
                contrast = max(contrast, 12f)
            }
            AutoProfile.ARTIFACT_CLEAN -> {
                smartHdr = max(smartHdr, 16f)
                contrast = max(contrast, 6f)
            }
            else -> Unit
        }

        return base.copy(
            smartHdr = Adjustment.SMART_HDR.clamp(smartHdr),
            exposure = Adjustment.EXPOSURE.clamp(ev),
            contrast = Adjustment.CONTRAST.clamp(contrast),
            highlights = Adjustment.HIGHLIGHTS.clamp(highlights),
            shadows = Adjustment.SHADOWS.clamp(shadows),
            whites = Adjustment.WHITES.clamp(whites),
            blacks = Adjustment.BLACKS.clamp(blacks),
        )
    }

    private fun suggestColor(a: ImageAnalysis, base: Adjustments, profile: AutoProfile): Adjustments {
        val confidence = (a.neutralFraction * 4f).coerceIn(0.25f, 1f)
        var temperature = (-a.warmCast / TEMPERATURE_LOG_RANGE * 100f * 0.7f * confidence).coerceIn(-40f, 40f)
        var tint = (-a.magentaCast / TINT_LOG_RANGE * 100f * 0.6f * confidence).coerceIn(-30f, 30f)
        if (abs(temperature) < 3f) temperature = 0f
        if (abs(tint) < 3f) tint = 0f
        var vibrance = if (a.meanSaturation < 0.35f) ((0.4f - a.meanSaturation) * 80f).coerceIn(0f, 30f) else 5f
        var saturation = if (a.meanSaturation > 0.55f) -5f else 0f

        when (profile) {
            AutoProfile.DOCUMENT -> {
                vibrance = 0f
                saturation = -72f
            }
            AutoProfile.PORTRAIT -> {
                // Keep natural portrait warmth; never over-cool healthy skin tones.
                temperature = temperature.coerceIn(-18f, 22f)
                vibrance = vibrance.coerceAtMost(14f)
            }
            AutoProfile.HAZE_CUT -> {
                vibrance = max(vibrance, 18f)
            }
            else -> Unit
        }

        return base.copy(
            temperature = Adjustment.TEMPERATURE.clamp(temperature),
            tint = Adjustment.TINT.clamp(tint),
            vibrance = Adjustment.VIBRANCE.clamp(vibrance),
            saturation = Adjustment.SATURATION.clamp(saturation),
        )
    }

    private fun suggestDetail(a: ImageAnalysis, base: Adjustments, profile: AutoProfile): Adjustments {
        val sigma = max(a.noiseSigma, a.shadowNoiseSigma * 0.85f)
        var noise = ((sigma - 1.2f) * 14f).coerceIn(0f, 65f)
        var colorNoise = if (sigma > 0.9f) (noise * 0.85f + 12f).coerceIn(0f, 70f) else 0f
        var sharpening = if (a.sharpness < 4f) 38f else 22f
        sharpening = (sharpening - noise * 0.3f).coerceIn(8f, 48f)
        var clarity = if (a.tonalRange < 0.7f) 14f else 6f
        var texture = (8f - noise * 0.1f).coerceIn(0f, 14f)
        var dehaze = 0f
        if (a.p01 > 0.12f && a.meanSaturation < 0.3f) {
            dehaze = ((a.p01 - 0.08f) * 150f).coerceIn(0f, 38f)
        } else if (a.hazeScore > 0.52f) {
            dehaze = ((a.hazeScore - 0.35f) * 75f).coerceIn(0f, 40f)
        }

        // Optical deconvolution (Focus Rescue) scaled from measured edge-spread blur radius.
        var focusRescue = if (a.blurSigma > 1.0f && sigma < 6f) {
            ((a.blurSigma - 0.85f) * 55f).coerceIn(0f, 65f)
        } else if (a.sharpness < 4.5f && sigma < 4f) {
            28f
        } else 0f

        // v3 deterministic restoration auto-triggers (strictly gated by measured artifacts!).
        var deblock = if (a.jpegBlockiness > 0.18f) ((a.jpegBlockiness - 0.12f) * 115f).coerceIn(0f, 80f) else 0f
        var defringe = if (a.fringeScore > 0.06f) ((a.fringeScore - 0.03f) * 350f).coerceIn(0f, 75f) else 0f
        var skinSmooth = 0f
        var motionDeblur = if (a.motionAnisotropy > 0.38f && a.blurSigma > 1.15f && sigma < 6f) {
            ((a.motionAnisotropy - 0.30f) * 110f).coerceIn(0f, 65f)
        } else 0f
        val motionAngle = a.motionAngleDeg.coerceIn(0f, 179f)
        var docClean = 0f

        when (profile) {
            AutoProfile.NIGHT_CLEAN -> {
                noise = max(noise, 48f)
                colorNoise = max(colorNoise, 62f)
                deblock = max(deblock, 20f)
                focusRescue = focusRescue.coerceAtMost(20f)
                motionDeblur = motionDeblur.coerceAtMost(18f)
                sharpening = sharpening.coerceAtMost(14f)
            }
            AutoProfile.HAZE_CUT -> {
                dehaze = max(dehaze, 42f)
                clarity = max(clarity, 18f)
                focusRescue = max(focusRescue, 20f)
            }
            AutoProfile.FOCUS_RESCUE -> {
                focusRescue = max(focusRescue, ((a.blurSigma - 0.6f) * 75f).coerceIn(45f, 82f))
                if (a.motionAnisotropy > 0.38f) motionDeblur = max(motionDeblur, 42f)
                texture = max(texture, 14f)
                clarity = max(clarity, 12f)
                sharpening = max(sharpening, 20f)
            }
            AutoProfile.DOCUMENT -> {
                docClean = 78f
                deblock = max(deblock, 28f)
                focusRescue = max(focusRescue, 58f)
                clarity = max(clarity, 24f)
                sharpening = max(sharpening, 26f)
                noise = max(noise, 18f)
            }
            AutoProfile.PORTRAIT -> {
                clarity = clarity.coerceAtMost(0f)
                texture = (-6f).coerceAtMost(texture - 10f)
                skinSmooth = 36f
                focusRescue = focusRescue.coerceAtMost(28f)
                noise = max(noise, 14f)
                colorNoise = max(colorNoise, 20f)
            }
            AutoProfile.ARTIFACT_CLEAN -> {
                deblock = max(deblock, 72f)
                defringe = max(defringe, 40f)
                colorNoise = max(colorNoise, 38f)
                noise = max(noise, 18f)
                focusRescue = max(focusRescue, 24f)
                sharpening = max(sharpening, 18f)
            }
            else -> Unit
        }

        return base.copy(
            focusRescue = Adjustment.FOCUS_RESCUE.clamp(focusRescue),
            motionDeblur = Adjustment.MOTION_DEBLUR.clamp(motionDeblur),
            motionAngle = Adjustment.MOTION_ANGLE.clamp(motionAngle),
            docClean = Adjustment.DOC_CLEAN.clamp(docClean),
            deblock = Adjustment.DEBLOCK.clamp(deblock),
            defringe = Adjustment.DEFRINGE.clamp(defringe),
            skinSmooth = Adjustment.SKIN_SMOOTH.clamp(skinSmooth),
            dehaze = Adjustment.DEHAZE.clamp(dehaze),
            noiseReduction = Adjustment.NOISE_REDUCTION.clamp(noise),
            colorNoiseReduction = Adjustment.COLOR_NOISE_REDUCTION.clamp(colorNoise),
            sharpening = Adjustment.SHARPENING.clamp(sharpening),
            clarity = Adjustment.CLARITY.clamp(clarity),
            texture = Adjustment.TEXTURE.clamp(texture),
        )
    }
}
