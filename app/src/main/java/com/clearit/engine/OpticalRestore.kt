package com.clearit.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * **Clearit v3 Deterministic Optical Restoration Engine.**
 *
 * Replaces popular "cloud AI photo rescue" workflows with fast, zero-hallucination,
 * mathematically verifiable physics & perceptual algorithms in 32-bit float linear light:
 *
 * - **JPEG Deblock & Artifact Rescue**: H.264/HEVC-inspired adaptive 8×8 grid boundary loop
 *   filter + luminance-guided Oklab 4:2:0 chroma deblocking (rescues WhatsApp/web/screenshot JPEGs).
 * - **Lateral Chromatic Aberration Defringe**: Edge-localized purple/magenta & green/cyan fringe
 *   suppression in Oklab space without desaturating real flowers, foliage, or clothing.
 * - **Frequency-Separation Skin Smooth**: Smooths uneven mid-frequency blotches inside the
 *   continuous Oklab skin mask while preserving micro-pores, eyelashes, brows, and facial structure.
 * - **Directional Motion Deblur**: Sparse oriented 1D line-PSF Richardson-Lucy deconvolution
 *   with noise-floor gating and Gibbs damping (recovers handheld shutter shake with zero AI guesses).
 * - **Exact White-Balance Neutral Picker**: Analytic von Kries inverse matching [ToneMapping.gains].
 */
object OpticalRestore {

    // ---------------------------------------------------------------- JPEG deblock & de-ring

    /**
     * Adaptive 8×8 JPEG block-boundary loop filter + 4:2:0 Oklab chroma deblocking.
     *
     * Only smooths step discontinuities aligned with the 8-pixel JPEG DCT macroblock grid when the
     * contrast step sits below the real-edge threshold and both sides are locally flat — so real
     * object outlines, text, and fine textures remain razor-sharp.
     */
    fun deblockJpeg(image: LinearImage, amount: Float) {
        val s = amount.coerceIn(0f, 1f)
        if (s <= 0f || image.width < 12 || image.height < 12) return
        val w = image.width
        val h = image.height
        val n = image.pixelCount
        val r = image.r
        val g = image.g
        val b = image.b

        // Work on perceptual sRGB luma so thresholds track visual block visibility.
        val yOrig = FloatArray(n) { i ->
            val y = max(0f, LinearImage.LUMA_R * r[i] + LinearImage.LUMA_G * g[i] + LinearImage.LUMA_B * b[i])
            Srgb.fromLinearFast(y)
        }
        val yOut = yOrig.copyOf()

        // Thresholds inspired by adaptive video/JPEG loop filters.
        val alpha = 0.022f + 0.135f * s
        val beta = 0.015f + 0.070f * s
        val tc = 0.008f + 0.048f * s
        val gain = 0.42f * s

        // Vertical 8-px block boundaries (x = 8, 16, 24, ...) with 6-tap strong flat-block ramp.
        for (y in 0 until h) {
            val row = y * w
            var x = 8
            while (x < w - 3) {
                val p2 = yOrig[row + x - 3]
                val p1 = yOrig[row + x - 2]
                val p0 = yOrig[row + x - 1]
                val q0 = yOrig[row + x]
                val q1 = yOrig[row + x + 1]
                val q2 = yOrig[row + x + 2]
                val d = q0 - p0
                val ad = abs(d)
                if (ad in 0.002f..alpha && abs(p1 - p0) < beta && abs(q1 - q0) < beta) {
                    val delta = (d * gain).coerceIn(-tc, tc)
                    yOut[row + x - 1] = (yOut[row + x - 1] + delta).coerceIn(0f, 1f)
                    yOut[row + x] = (yOut[row + x] - delta).coerceIn(0f, 1f)
                    val m1 = delta * 0.55f
                    yOut[row + x - 2] = (yOut[row + x - 2] + m1).coerceIn(0f, 1f)
                    yOut[row + x + 1] = (yOut[row + x + 1] - m1).coerceIn(0f, 1f)
                    if (abs(p2 - p1) < beta && abs(q2 - q1) < beta) {
                        val m2 = delta * 0.25f
                        yOut[row + x - 3] = (yOut[row + x - 3] + m2).coerceIn(0f, 1f)
                        yOut[row + x + 2] = (yOut[row + x + 2] - m2).coerceIn(0f, 1f)
                    }
                }
                x += 8
            }
        }

        // Horizontal 8-px block boundaries (y = 8, 16, 24, ...) with 6-tap strong flat-block ramp.
        var y = 8
        while (y < h - 3) {
            val rowP2 = (y - 3) * w
            val rowP1 = (y - 2) * w
            val rowP0 = (y - 1) * w
            val rowQ0 = y * w
            val rowQ1 = (y + 1) * w
            val rowQ2 = (y + 2) * w
            for (x in 0 until w) {
                val p2 = yOut[rowP2 + x]
                val p1 = yOut[rowP1 + x]
                val p0 = yOut[rowP0 + x]
                val q0 = yOut[rowQ0 + x]
                val q1 = yOut[rowQ1 + x]
                val q2 = yOut[rowQ2 + x]
                val d = q0 - p0
                val ad = abs(d)
                if (ad in 0.002f..alpha && abs(p1 - p0) < beta && abs(q1 - q0) < beta) {
                    val delta = (d * gain).coerceIn(-tc, tc)
                    yOut[rowP0 + x] = (yOut[rowP0 + x] + delta).coerceIn(0f, 1f)
                    yOut[rowQ0 + x] = (yOut[rowQ0 + x] - delta).coerceIn(0f, 1f)
                    val m1 = delta * 0.55f
                    yOut[rowP1 + x] = (yOut[rowP1 + x] + m1).coerceIn(0f, 1f)
                    yOut[rowQ1 + x] = (yOut[rowQ1 + x] - m1).coerceIn(0f, 1f)
                    if (abs(p2 - p1) < beta && abs(q2 - q1) < beta) {
                        val m2 = delta * 0.25f
                        yOut[rowP2 + x] = (yOut[rowP2 + x] + m2).coerceIn(0f, 1f)
                        yOut[rowQ2 + x] = (yOut[rowQ2 + x] - m2).coerceIn(0f, 1f)
                    }
                }
            }
            y += 8
        }

        // Gentle self-guided ringing cleanup only in flat regions (high variance edges stay crisp).
        val finalY = if (s > 0.15f) {
            val eps = 0.0004f + 0.0038f * s * s
            val smooth = GuidedFilter.filter(yOut, yOut, w, h, radius = 2, eps = eps, subsample = 1)
            FloatArray(n) { i ->
                val diff = abs(smooth[i] - yOut[i])
                val k = (0.35f * s) * exp(-diff * diff / max(eps * 2.2f, 1e-5f))
                yOut[i] + (smooth[i] - yOut[i]) * k
            }
        } else yOut

        // Transfer luminance correction back to linear RGB via clamped ratio (locks hues).
        for (i in 0 until n) {
            val oldLin = Srgb.toLinear(yOrig[i])
            if (oldLin <= 1e-6f) continue
            val newLin = Srgb.toLinear(finalY[i].coerceIn(0f, 1f))
            val ratio = (newLin / oldLin).coerceIn(0.4f, 2.5f)
            r[i] *= ratio
            g[i] *= ratio
            b[i] *= ratio
        }

        // Also clean 4:2:0 subsampled chroma blocks with luminance-guided Oklab smoothing.
        if (s > 0.1f) {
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
            val filtered = GuidedFilter.filterWithSharedGuide(
                guide = lPlane,
                planes = arrayOf(aPlane, bPlane),
                width = w,
                height = h,
                radius = 5,
                eps = 0.0022f,
            )
            val fa = filtered[0]
            val fb = filtered[1]
            val ck = (0.65f * s).coerceIn(0f, 0.75f)
            for (i in 0 until n) {
                val na = aPlane[i] + (fa[i] - aPlane[i]) * ck
                val nb = bPlane[i] + (fb[i] - bPlane[i]) * ck
                Oklab.toLinearRgb(lPlane[i], na, nb, tmp)
                r[i] = max(0f, tmp[0])
                g[i] = max(0f, tmp[1])
                b[i] = max(0f, tmp[2])
            }
        }
    }

    // ---------------------------------------------------------------- lateral CA defringe

    /**
     * Suppresses purple/magenta and green/cyan optical chromatic aberration fringes along
     * high-contrast edges while preserving real colored objects in low-gradient interiors.
     */
    fun defringe(image: LinearImage, amount: Float) {
        val s = amount.coerceIn(0f, 1f)
        if (s <= 0f || image.width < 5 || image.height < 5) return
        val w = image.width
        val h = image.height
        val n = image.pixelCount
        val r = image.r; val g = image.g; val b = image.b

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

        // Local contrast variance spots high-contrast backlit transitions (rooflines, twigs, frames).
        val winR = max(2, (image.longEdge / 420f).roundToInt()).coerceAtMost(8)
        val meanL = lPlane.copyOf().also { Filters.boxBlurPlaneInPlace(it, w, h, winR, passes = 1) }
        val meanLL = FloatArray(n) { lPlane[it] * lPlane[it] }.also {
            Filters.boxBlurPlaneInPlace(it, w, h, winR, passes = 1)
        }

        for (i in 0 until n) {
            val a = aPlane[i]
            val bb = bPlane[i]
            val chroma = sqrt(a * a + bb * bb)
            if (chroma < 0.018f) continue

            // Check typical lateral CA hues: purple/magenta (a>0, b<=0.025) and green/cyan (a<0, b>=-0.03).
            val purpleW = if (a > 0.012f && bb < 0.035f) {
                smoothstep(0.012f, 0.045f, a) * smoothstep(0.035f, -0.015f, bb)
            } else 0f
            val greenW = if (a < -0.012f && bb > -0.035f) {
                smoothstep(-0.012f, -0.045f, a) * smoothstep(-0.035f, 0.02f, bb)
            } else 0f
            val hueW = max(purpleW, greenW)
            if (hueW <= 0.01f) continue

            val localStd = sqrt(max(0f, meanLL[i] - meanL[i] * meanL[i]))
            val x = i % w
            val y = i / w
            val grad = if (x in 1 until w - 1 && y in 1 until h - 1) {
                val gx = lPlane[i + 1] - lPlane[i - 1]
                val gy = lPlane[i + w] - lPlane[i - w]
                sqrt(gx * gx + gy * gy)
            } else localStd

            val edgeW = smoothstep(0.045f, 0.14f, localStd) * (0.45f + 0.55f * smoothstep(0.02f, 0.11f, grad))
            if (edgeW <= 0.01f) continue

            val suppress = (s * hueW * edgeW * 0.92f).coerceIn(0f, 0.95f)
            val keep = 1f - suppress
            Oklab.toLinearRgb(lPlane[i], a * keep, bb * keep, tmp)
            r[i] = max(0f, tmp[0])
            g[i] = max(0f, tmp[1])
            b[i] = max(0f, tmp[2])
        }
    }

    // ---------------------------------------------------------------- frequency-separation skin smooth

    /**
     * **Pore-Preserving Frequency-Separation Skin Retouch.**
     *
     * Splits Oklab lightness `L` into three physical bands inside a feathered [Oklab.skinMask]:
     * 1. `midBase` (low-frequency lighting shape — 100% preserved so faces keep full 3D depth)
     * 2. `midBlotch = fineBase - midBase` (uneven patches/redness/shine — smoothly evened out)
     * 3. `microPores = L - fineBase` (real pores, peach fuzz, hair — ~88% preserved!)
     *
     * Strong high-contrast edges (eyelashes, eyebrows, lips, nostrils, glasses) are explicitly
     * protected via a local gradient gate. Zero AI wax skin or identity shift.
     */
    fun skinSmooth(image: LinearImage, amount: Float) {
        val s = amount.coerceIn(0f, 1f)
        if (s <= 0f || image.width < 8 || image.height < 8) return
        val w = image.width
        val h = image.height
        val n = image.pixelCount
        val r = image.r; val g = image.g; val b = image.b

        val lPlane = FloatArray(n)
        val aPlane = FloatArray(n)
        val bPlane = FloatArray(n)
        val mask = FloatArray(n)
        val tmp = FloatArray(3)
        var skinHits = 0
        for (i in 0 until n) {
            Oklab.fromLinearRgb(max(0f, r[i]), max(0f, g[i]), max(0f, b[i]), tmp)
            lPlane[i] = tmp[0]
            aPlane[i] = tmp[1]
            bPlane[i] = tmp[2]
            val m = Oklab.skinMask(tmp[0], tmp[1], tmp[2])
            mask[i] = m
            if (m > 0.25f) skinHits++
        }
        // Short-circuit immediately when no meaningful skin tone is present (e.g. landscapes/docs).
        if (skinHits < max(12, n / 400)) return

        val maskR = Filters.scaledRadius(image.longEdge, 0.008f, 2).coerceAtMost(12)
        Filters.boxBlurPlaneInPlace(mask, w, h, maskR, passes = 2)

        val midR = Filters.scaledRadius(image.longEdge, 0.013f, 3).coerceAtMost(18)
        val fineR = max(1, Filters.scaledRadius(image.longEdge, 0.0022f, 1)).coerceAtMost(4)
        val midBase = GuidedFilter.filter(lPlane, lPlane, w, h, radius = midR, eps = 0.016f)
        val fineBase = GuidedFilter.filter(lPlane, lPlane, w, h, radius = fineR, eps = 0.0028f, subsample = 1)

        // Subtle chroma evening inside skin removes patchy redness without bleeding past edges.
        val chromaR = Filters.scaledRadius(image.longEdge, 0.009f, 2).coerceAtMost(12)
        val smoothChroma = GuidedFilter.filterWithSharedGuide(
            guide = lPlane,
            planes = arrayOf(aPlane, bPlane),
            width = w,
            height = h,
            radius = chromaR,
            eps = 0.003f,
        )
        val fa = smoothChroma[0]
        val fb = smoothChroma[1]

        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val i = row + x
                val mk = mask[i]
                if (mk < 0.02f) continue

                // Guard crisp facial landmarks (eyes, lashes, brows, nostrils, lips, glasses).
                val grad = if (x in 1 until w - 1 && y in 1 until h - 1) {
                    val gx = lPlane[i + 1] - lPlane[i - 1]
                    val gy = lPlane[i + w] - lPlane[i - w]
                    sqrt(gx * gx + gy * gy)
                } else 0f
                val featureKeep = 1f - smoothstep(0.055f, 0.145f, grad)
                val eff = s * mk * featureKeep
                if (eff < 0.01f) continue

                val origL = lPlane[i]
                val base = midBase[i]
                val midBlotch = fineBase[i] - base
                val microPores = origL - fineBase[i]
                // Smooth blotches strongly (74%) while keeping 88% of authentic micro-pore texture!
                val outL = (base + midBlotch * (1f - 0.74f * eff) + microPores * (1f - 0.12f * eff))
                    .coerceIn(0f, 1.2f)
                val chromaBlend = 0.45f * eff
                val outA = aPlane[i] + (fa[i] - aPlane[i]) * chromaBlend
                val outB = bPlane[i] + (fb[i] - bPlane[i]) * chromaBlend
                Oklab.toLinearRgb(outL, outA, outB, tmp)
                r[i] = max(0f, tmp[0])
                g[i] = max(0f, tmp[1])
                b[i] = max(0f, tmp[2])
            }
        }
    }

    // ---------------------------------------------------------------- directional motion deblur

    private class SparseKernel(val dx: IntArray, val dy: IntArray, val w: FloatArray)

    private fun buildLinePsf(angleDeg: Float, lengthPx: Float): SparseKernel {
        val len = lengthPx.coerceIn(2f, 11f)
        val half = len * 0.5f
        val rad = angleDeg * (PI / 180.0)
        val ux = cos(rad).toFloat()
        val uy = sin(rad).toFloat()
        val maxR = ceil(half + 1.5f).toInt().coerceAtMost(7)
        val side = maxR * 2 + 1
        val grid = FloatArray(side * side)

        // Sub-pixel bilinear splatting along the oriented line segment + slight perpendicular width.
        val samples = max(16, (len * 6f).roundToInt())
        for (k in 0..samples) {
            val t = -half + len * (k.toFloat() / samples)
            val px = t * ux + maxR
            val py = t * uy + maxR
            val x0 = floor(px).toInt()
            val y0 = floor(py).toInt()
            val fx = px - x0
            val fy = py - y0
            for (dy in 0..1) {
                val yy = y0 + dy
                if (yy !in 0 until side) continue
                val wy = if (dy == 0) 1f - fy else fy
                for (dx in 0..1) {
                    val xx = x0 + dx
                    if (xx !in 0 until side) continue
                    val wx = if (dx == 0) 1f - fx else fx
                    grid[yy * side + xx] += wx * wy
                }
            }
        }

        // Enforce exact symmetry PSF(dx, dy) == PSF(-dx, -dy) and extract sparse non-zero taps.
        var sum = 0f
        var count = 0
        for (j in 0 until side) {
            for (i in 0 until side) {
                val sym = 0.5f * (grid[j * side + i] + grid[(side - 1 - j) * side + (side - 1 - i)])
                grid[j * side + i] = sym
                if (sym > 1e-4f) {
                    sum += sym
                    count++
                }
            }
        }
        val dxs = IntArray(count)
        val dys = IntArray(count)
        val ws = FloatArray(count)
        var p = 0
        val invSum = if (sum > 0f) 1f / sum else 1f
        for (j in 0 until side) {
            for (i in 0 until side) {
                val v = grid[j * side + i]
                if (v > 1e-4f) {
                    dxs[p] = i - maxR
                    dys[p] = j - maxR
                    ws[p] = v * invSum
                    p++
                }
            }
        }
        return SparseKernel(dxs, dys, ws)
    }

    private fun convolveSparse(src: FloatArray, dst: FloatArray, w: Int, h: Int, kernel: SparseKernel) {
        val dxs = kernel.dx
        val dys = kernel.dy
        val ws = kernel.w
        val kCount = ws.size
        val wMax = w - 1
        val hMax = h - 1
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var sum = 0f
                for (k in 0 until kCount) {
                    val xx = (x + dxs[k]).coerceIn(0, wMax)
                    val yy = (y + dys[k]).coerceIn(0, hMax)
                    sum += src[yy * w + xx] * ws[k]
                }
                dst[row + x] = sum
            }
        }
    }

    /**
     * **Damped, Noise-Gated Directional Richardson-Lucy Motion Deconvolution.**
     *
     * Inverts handheld camera shake along [angleDeg] (0° = horizontal, 90° = vertical) using a
     * sparse sub-pixel line PSF of [lengthPx]. Operates strictly in linear luminance with luma-ratio
     * color transfer so hues never shift and zero AI content is hallucinated.
     */
    fun deconvolveMotion(
        image: LinearImage,
        amount: Float,
        angleDeg: Float,
        lengthPx: Float,
        iterations: Int = 6,
        noiseSigma: Float = 0f,
    ) {
        val s = amount.coerceIn(0f, 1.5f)
        if (s <= 0f || image.width < 9 || image.height < 9) return
        val w = image.width
        val h = image.height
        val n = image.pixelCount
        val psf = buildLinePsf(angleDeg, lengthPx)
        val yObs = image.lumaPlane()
        val yFloor = 0.002f
        val yEst = yObs.copyOf()
        val conv = FloatArray(n)
        val ratio = FloatArray(n)
        val noiseGate = max(0.0025f, noiseSigma / 255f * 0.45f)
        val stepGain = 0.45f + 0.65f * s.coerceAtMost(1f)
        val iters = iterations.coerceIn(2, 10)

        repeat(iters) {
            convolveSparse(yEst, conv, w, h, psf)
            for (i in 0 until n) {
                val pred = conv[i]
                if (pred <= yFloor) {
                    ratio[i] = 1f
                } else {
                    val raw = (yObs[i] / pred).coerceIn(0.45f, 2.0f)
                    val dev = raw - 1f
                    val mag = abs(dev)
                    val gate = ((mag - noiseGate) / max(noiseGate, 0.004f)).coerceIn(0f, 1f)
                    ratio[i] = 1f + dev * gate
                }
            }
            convolveSparse(ratio, conv, w, h, psf)
            for (i in 0 until n) {
                val upd = (conv[i] - 1f).coerceIn(-0.40f, 0.40f)
                yEst[i] = max(0f, yEst[i] * (1f + upd * stepGain))
            }
        }

        val r = image.r; val g = image.g; val b = image.b
        val blend = s.coerceIn(0f, 1.25f)
        for (i in 0 until n) {
            val orig = yObs[i]
            if (orig <= 1e-5f) continue
            val delta = yEst[i] - orig
            val limited = delta / (1f + abs(delta) / 0.35f)
            val target = max(0f, orig + limited * blend)
            val scale = (target / orig).coerceIn(0.45f, 2.2f)
            r[i] *= scale
            g[i] *= scale
            b[i] *= scale
        }
    }

    // ---------------------------------------------------------------- exact neutral WB eyedropper

    /**
     * Exact analytic inverse of [ToneMapping.gains] for a tapped neutral grey/white surface.
     * Returns `(temperature, tint)` slider values clamped into `-100..+100`.
     */
    fun computeWbFromSample(r: Int, g: Int, b: Int): Pair<Float, Float> {
        val lr = max(1e-4f, Srgb.LINEAR_LUT[r.coerceIn(0, 255)])
        val lg = max(1e-4f, Srgb.LINEAR_LUT[g.coerceIn(0, 255)])
        val lb = max(1e-4f, Srgb.LINEAR_LUT[b.coerceIn(0, 255)])
        val warmLog = ln(lr / lb)
        val magLog = ln(sqrt(lr * lb) / lg)
        val temp = Adjustment.TEMPERATURE.clamp(-warmLog / 0.60f * 100f)
        val tint = Adjustment.TINT.clamp(-magLog / 0.375f * 100f)
        return temp to tint
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge0 == edge1) return if (x >= edge1) 1f else 0f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
