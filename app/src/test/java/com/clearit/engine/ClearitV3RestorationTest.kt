package com.clearit.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Objective computational-photography verification suite for Clearit v3.0.0's zero-AI
 * restoration modules: JPEG deblocking, lateral CA defringe, frequency-separation skin smooth,
 * directional motion deconvolution, WB neutral picker, harmonic+exemplar Smart Heal, red-eye fix,
 * perspective homography, horizon auto-level, and recipe serialization.
 */
class ClearitV3RestorationTest {

    @Test
    fun `jpeg blockiness detector spots 8x8 blocks and deblock measurably reduces them`() {
        val w = 128; val h = 96
        val blocky = PixelImage(w, h, IntArray(w * h) { i ->
            val bx = (i % w) / 8
            val by = (i / w) / 8
            val v = (70 + bx * 7 + by * 6 + if ((bx + by) % 2 == 0) 10 else 0).coerceIn(0, 255)
            TestImages.rgb(v, v, v)
        })
        val smooth = PixelImage(w, h, IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val v = (70 + x * 0.8f + y * 0.7f).toInt().coerceIn(0, 255)
            TestImages.rgb(v, v, v)
        })
        val blockScoreBefore = ImageAnalyzer.estimateBlockiness(blocky)
        val smoothScore = ImageAnalyzer.estimateBlockiness(smooth)
        assertTrue("blocky=$blockScoreBefore should dwarf smooth=$smoothScore", blockScoreBefore > 0.35f && blockScoreBefore > smoothScore + 0.3f)

        val analysis = ImageAnalyzer.analyze(blocky)
        assertEquals(SceneProfile.COMPRESSED_JPEG, analysis.sceneProfile)
        assertEquals(AutoProfile.ARTIFACT_CLEAN, AutoEnhancer.resolvedProfile(analysis))

        val lin = LinearImage.fromPixelImage(blocky)
        OpticalRestore.deblockJpeg(lin, 0.9f)
        val restored = lin.toPixelImage(dither = false)

        fun meanBoundaryStep(im: PixelImage): Double {
            var sum = 0.0; var cnt = 0
            for (y in 8 until h - 8) {
                var x = 8
                while (x < w - 8) {
                    sum += abs(Px.luma(im[x, y]) - Px.luma(im[x - 1, y]))
                    cnt++
                    x += 8
                }
            }
            return sum / cnt
        }
        val stepBefore = meanBoundaryStep(blocky)
        val stepAfter = meanBoundaryStep(restored)
        assertTrue("8px block boundary step reduced dramatically: $stepBefore -> $stepAfter", stepAfter < stepBefore * 0.45)
    }

    @Test
    fun `defringe suppresses purple edge halos without desaturating flat purple interiors`() {
        val w = 80; val h = 60
        val px = IntArray(w * h) { i ->
            val x = i % w
            when {
                // High-contrast backlit edge with a 2-px purple chromatic aberration fringe
                x < 38 -> TestImages.rgb(25, 25, 30)
                x in 38..39 -> TestImages.rgb(215, 70, 225)
                x < 60 -> TestImages.rgb(240, 240, 245)
                // Flat solid purple flower patch far from edge
                else -> TestImages.rgb(160, 50, 175)
            }
        }
        val img = PixelImage(w, h, px)
        val lin = LinearImage.fromPixelImage(img)
        OpticalRestore.defringe(lin, 1f)
        val out = lin.toPixelImage(dither = false)

        val fringeBefore = Px.r(img[38, 30]) - Px.g(img[38, 30])
        val fringeAfter = Px.r(out[38, 30]) - Px.g(out[38, 30])
        val flowerBefore = Px.r(img[72, 30]) - Px.g(img[72, 30])
        val flowerAfter = Px.r(out[72, 30]) - Px.g(out[72, 30])

        assertTrue("edge purple halo suppressed: $fringeBefore -> $fringeAfter", fringeAfter < fringeBefore * 0.5f)
        assertTrue("flat purple flower stayed vivid: $flowerBefore -> $flowerAfter", flowerAfter > flowerBefore * 0.9f)
    }

    @Test
    fun `frequency separation skin smooth calms blotches while preserving micro-texture and blue sky`() {
        val w = 100; val h = 80
        val px = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            if (x < 65) {
                // Warm skin base + low-mid blotch wave + fine 1-px pore texture
                val blotch = (18.0 * sin(x * 0.22) * cos(y * 0.22)).toInt()
                val pore = if ((x + y) % 2 == 0) 3 else -3
                TestImages.rgb(
                    (202 + blotch + pore).coerceIn(0, 255),
                    (150 + blotch + pore).coerceIn(0, 255),
                    (120 + blotch + pore).coerceIn(0, 255),
                )
            } else {
                // Blue sky — must stay untouched
                TestImages.rgb(60, 120, 215)
            }
        }
        val img = PixelImage(w, h, px)
        val lin = LinearImage.fromPixelImage(img)
        OpticalRestore.skinSmooth(lin, 1f)
        val out = lin.toPixelImage(dither = false)

        // Compare macro blotch variance inside skin region before vs after
        fun skinVar(im: PixelImage): Double {
            var sum = 0.0; var sum2 = 0.0; var n = 0
            for (y in 12 until h - 12) for (x in 12 until 52) {
                val l = Px.luma(im[x, y]).toDouble()
                sum += l; sum2 += l * l; n++
            }
            val mean = sum / n
            return sum2 / n - mean * mean
        }
        val varBefore = skinVar(img)
        val varAfter = skinVar(out)
        assertTrue("skin blotch variance lowered: $varBefore -> $varAfter", varAfter < varBefore * 0.72)

        // Check micro-pore alternating difference is still alive (not plastic wax!)
        var poreSum = 0.0; var poreN = 0
        for (y in 20 until 60) for (x in 20 until 50) {
            poreSum += abs(Px.luma(out[x + 1, y]) - Px.luma(out[x, y]))
            poreN++
        }
        assertTrue("authentic micro-texture preserved: meanStep=${poreSum / poreN}", poreSum / poreN > 1.5)

        // Blue sky untouched
        val skyOrig = img[85, 40]
        val skyOut = out[85, 40]
        assertEquals(Px.r(skyOrig), Px.r(skyOut))
        assertEquals(Px.b(skyOrig), Px.b(skyOut))
    }

    @Test
    fun `structure tensor detects horizontal motion blur and directional RL recovers crispness`() {
        val w = 120; val h = 80
        // 2D checkerboard has equal horizontal & vertical edges; horizontal shake selectively blurs vertical edges!
        val sharp = FloatArray(w * h) { i ->
            val x = i % w; val y = i / w
            if (((x / 14) + (y / 14)) % 2 == 0) 0.14f else 0.80f
        }
        val blurred = sharp.copyOf()
        val half = 3
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var s = 0f
                for (k in -half..half) s += sharp[row + (x + k).coerceIn(0, w - 1)]
                blurred[row + x] = s / (half * 2 + 1)
            }
        }
        val lin = LinearImage(w, h, blurred.copyOf(), blurred.copyOf(), blurred.copyOf())
        val beforeImg = lin.toPixelImage(dither = false)
        val (aniso, angle) = ImageAnalyzer.estimateMotionBlur(beforeImg)
        assertTrue("high horizontal anisotropy=$aniso", aniso > 0.35f)
        assertTrue("motion angle near 0°/180°: $angle", angle < 15f || angle > 165f)

        val sharpBefore = ImageAnalyzer.estimateSharpness(beforeImg)
        OpticalRestore.deconvolveMotion(lin, amount = 1f, angleDeg = angle, lengthPx = 6f, iterations = 8, noiseSigma = 0.5f)
        val sharpAfter = ImageAnalyzer.estimateSharpness(lin.toPixelImage(dither = false))
        assertTrue("directional RL sharpens image: $sharpBefore -> $sharpAfter", sharpAfter > sharpBefore * 1.25f)
    }

    @Test
    fun `white balance neutral picker algebraically cancels color casts`() {
        // Warm yellow-greenish cast within Clearit's ±100 WB slider envelope
        val r = 200; val g = 185; val b = 158
        val (temp, tint) = OpticalRestore.computeWbFromSample(r, g, b)
        val gains = ToneMapping.gains(Adjustments(temperature = temp, tint = tint))
        val nr = Srgb.LINEAR_LUT[r] * gains.red
        val ng = Srgb.LINEAR_LUT[g] * gains.green
        val nb = Srgb.LINEAR_LUT[b] * gains.blue
        assertEquals("R balanced to G", ng, nr, 0.01f)
        assertEquals("B balanced to G", ng, nb, 0.01f)
        // Extreme cast clamps cleanly instead of overflowing
        val (extT, _) = OpticalRestore.computeWbFromSample(250, 180, 90)
        assertEquals(-100f, extT, 0f)
    }

    @Test
    fun `smart heal erases unwanted blemish spot and red eye keeps white catchlight`() {
        val w = 80; val h = 80
        // Smooth skin-ish backdrop with a dark black dust speck in the center (40,40)
        val spotImg = PixelImage(w, h, IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val dx = x - 40; val dy = y - 40
            if (dx * dx + dy * dy <= 16) TestImages.rgb(12, 12, 12)
            else TestImages.rgb(185, 165, 150)
        })
        val lin = LinearImage.fromPixelImage(spotImg)
        Inpainter.apply(lin, listOf(HealStroke(HealMode.REMOVE, radius = 0.08f, points = listOf(NormPoint(0.5f, 0.5f)))))
        val healed = lin.toPixelImage(dither = false)
        assertTrue("spot center healed to backdrop luma: ${Px.luma(healed[40, 40])}", Px.luma(healed[40, 40]) > 140f)

        // Red-eye test: red flash pupil with a crisp white catchlight at (41, 39)
        val eyeImg = PixelImage(w, h, IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                x == 41 && y == 39 -> TestImages.rgb(252, 252, 252) // catchlight
                (x - 40) * (x - 40) + (y - 40) * (y - 40) <= 25 -> TestImages.rgb(210, 35, 32)
                else -> TestImages.rgb(40, 35, 35)
            }
        })
        val eyeLin = LinearImage.fromPixelImage(eyeImg)
        Inpainter.apply(eyeLin, listOf(HealStroke(HealMode.RED_EYE, radius = 0.1f, points = listOf(NormPoint(0.5f, 0.5f)))))
        val eyeOut = eyeLin.toPixelImage(dither = false)
        val pupil = eyeOut[39, 40]
        val catch = eyeOut[41, 39]
        assertTrue("pupil red excess neutralized: R=${Px.r(pupil)} G=${Px.g(pupil)}", Px.r(pupil) < 90)
        assertTrue("white catchlight preserved: luma=${Px.luma(catch)}", Px.luma(catch) > 240f)
    }

    @Test
    fun `source to oriented coordinate mapping is exact across all rotations and flips`() {
        val sample = NormPoint(0.23f, 0.67f)
        for (rot in Adjustments.VALID_ROTATIONS) for (fh in listOf(false, true)) for (fv in listOf(false, true)) {
            val oriented = Inpainter.mapSourceToOriented(sample, rot, fh, fv)
            val back = Inpainter.mapOrientedToSource(oriented, rot, fh, fv)
            assertEquals(sample.x, back.x, 1e-4f)
            assertEquals(sample.y, back.y, 1e-4f)
        }
        val quad = DocQuad(
            NormPoint(0.15f, 0.12f), NormPoint(0.88f, 0.18f),
            NormPoint(0.92f, 0.85f), NormPoint(0.10f, 0.90f),
        )
        assertTrue(quad.isValid())
        assertTrue(Adjustments(quad = quad).rotatedClockwise().quad!!.isValid())
        assertTrue(Adjustments(quad = quad).rotatedCounterClockwise().quad!!.isValid())
        assertTrue(Adjustments(quad = quad).flippedHorizontal().quad!!.isValid())
        assertTrue(Adjustments(quad = quad).flippedVertical().quad!!.isValid())
    }

    @Test
    fun `perspective auto doc quad, homography warp, straighten, and horizon estimator work cleanly`() {
        val w = 160; val h = 120
        // Bright skewed page centered on a dark wooden table
        val docScene = PixelImage(w, h, IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val inPage = y in 20..100 && x in (25 + (y - 20) / 8)..(135 - (y - 20) / 8)
            if (inPage) TestImages.rgb(235, 235, 232) else TestImages.rgb(38, 30, 24)
        })
        val quad = Perspective.detectDocumentQuad(docScene)
        assertTrue("detected quad valid: $quad", quad.isValid())
        val warped = Perspective.warpQuad(docScene, quad)
        assertTrue("warped interior is white paper", Px.luma(warped[warped.width / 2, warped.height / 2]) > 210f)
        assertTrue("warped corners are paper too", Px.luma(warped[4, 4]) > 180f)

        // Straighten produces zero black corner triangles
        val straightened = Perspective.straighten(PixelImage.filled(100, 80, TestImages.rgb(120, 140, 160)), 8f)
        assertEquals(120, Px.r(straightened[0, 0]))
        assertEquals(160, Px.b(straightened[99, 79]))

        // Horizon tilt estimator detects a +6° rotated stripe grid and recommends ~-6° correction
        val tilted = PixelImage(160, 120, IntArray(160 * 120) { i ->
            val x = i % 160 - 80.0
            val y = i / 160 - 60.0
            val rotY = -x * sin(Math.toRadians(6.0)) + y * cos(Math.toRadians(6.0))
            if (((rotY.toInt() + 200) / 14) % 2 == 0) TestImages.rgb(35, 35, 35) else TestImages.rgb(220, 220, 220)
        })
        val corr = Perspective.estimateHorizonAngle(tilted)
        assertTrue("expected ~+6° or ~-6° tilt correction, got $corr", abs(corr) in 3f..9f)
    }

    @Test
    fun `v3 adjustments, heal strokes, quad, and slider-only recipes round-trip cleanly`() {
        val quad = DocQuad(
            NormPoint(0.10f, 0.12f), NormPoint(0.90f, 0.10f),
            NormPoint(0.88f, 0.90f), NormPoint(0.12f, 0.88f),
        )
        val strokes = listOf(
            HealStroke(HealMode.REMOVE, 0.03f, listOf(NormPoint(0.25f, 0.30f), NormPoint(0.40f, 0.35f))),
            HealStroke(HealMode.RED_EYE, 0.02f, listOf(NormPoint(0.60f, 0.45f))),
        )
        val adj = Adjustments(
            smartHdr = 35f,
            deblock = 70f,
            defringe = 40f,
            skinSmooth = 50f,
            motionDeblur = 60f,
            motionAngle = 35f,
            straighten = -3.5f,
            quad = quad,
            healStrokes = strokes,
            rotation = 90,
            upscale = 2,
        )
        val decoded = Adjustments.decode(adj.encode())
        assertEquals(adj.deblock, decoded.deblock, 1e-4f)
        assertEquals(adj.defringe, decoded.defringe, 1e-4f)
        assertEquals(adj.skinSmooth, decoded.skinSmooth, 1e-4f)
        assertEquals(adj.motionDeblur, decoded.motionDeblur, 1e-4f)
        assertEquals(adj.motionAngle, decoded.motionAngle, 1e-4f)
        assertEquals(adj.straighten, decoded.straighten, 1e-4f)
        assertNotNull(decoded.quad)
        assertEquals(2, decoded.healStrokes.size)

        // Slider-only recipe omits geometry & heal strokes
        val recipe = Adjustments.decode(adj.encodeSliders())
        assertEquals(70f, recipe.deblock, 1e-4f)
        assertFalse(recipe.hasGeometry)
        assertFalse(recipe.hasHeal)

        // MOTION_ANGLE alone keeps tone neutral when motionDeblur == 0
        assertTrue(Adjustments(motionAngle = 45f).isToneNeutral)
        assertTrue(Adjustments(motionAngle = 45f).isIdentity)
    }

    @Test
    fun `v3 presets round-trip and ARTIFACT_CLEAN runs fast on preview size`() {
        for (preset in Preset.entries) {
            assertEquals(preset.adjustments, Adjustments.decode(preset.adjustments.encode()))
        }
        val scene = TestImages.scene(1000, 750)
        val t0 = System.nanoTime()
        val out = ImageProcessor.process(scene, Preset.ARTIFACT_CLEAN.adjustments)
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertEquals(1000, out.width)
        assertEquals(750, out.height)
        println("TrueLight v3 ARTIFACT_CLEAN 1000x750 processed in ${ms}ms")
        assertTrue("Expected interactive speed, took ${ms}ms", ms < 10_000)
    }
}
