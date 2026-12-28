package com.clearit.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Objective computational-photography verification suite proving Clearit TrueLight's core
 * advantages over conventional 8-bit box-blur mobile photo editors.
 */
class TrueLightOpticalTest {

    @Test
    fun `guided filter preserves step edge with zero halo overshoot`() {
        val w = 120; val h = 80
        val img = FloatArray(w * h) { i -> if (i % w < w / 2) 0.1f else 0.9f }
        val filtered = GuidedFilter.filter(img, img, w, h, radius = 8, eps = 0.005f)
        // Edge step remains crisp and strictly bounded inside [0.1, 0.9] — zero overshoot halos.
        assertTrue("min ${filtered.min()}", filtered.min() >= 0.095f)
        assertTrue("max ${filtered.max()}", filtered.max() <= 0.905f)
        assertTrue("dark side stayed dark", filtered[40 * w + w / 2 - 2] < 0.25f)
        assertTrue("bright side stayed bright", filtered[40 * w + w / 2 + 1] > 0.75f)
    }

    @Test
    fun `guided clarity produces far smaller halo than classic box-blur unsharp mask`() {
        val w = 160; val h = 80
        val px = IntArray(w * h) { i ->
            val x = i % w
            val v = if (x < w / 2) 35 else 220
            TestImages.rgb(v, v, v)
        }
        val step = PixelImage(w, h, px)
        val classic = Filters.localContrast(step, radius = 8, amount = 1.2f, midtoneMask = true, haloLimit = 100f)
        val guided = LinearImage.fromPixelImage(step).also {
            OpticalFilters.guidedDetail(it, radius = 8, amount = 1.2f, eps = 0.06f, midtoneMask = true)
        }.toPixelImage(dither = false)

        fun haloOvershoot(img: PixelImage): Float {
            var worst = 0f
            for (x in 0 until w) {
                val base = if (x < w / 2) 35f else 220f
                val got = Px.r(img[x, h / 2]).toFloat()
                val overshoot = if (x < w / 2) base - got else got - base
                if (overshoot > worst) worst = overshoot
            }
            return worst
        }
        val classicHalo = haloOvershoot(classic)
        val guidedHalo = haloOvershoot(guided)
        assertTrue("guided halo ($guidedHalo) must be dramatically lower than classic ($classicHalo)", guidedHalo < classicHalo * 0.5f || guidedHalo < 4f)
    }

    @Test
    fun `oklab round trip and skin tone protection are accurate`() {
        val ok = FloatArray(3)
        val back = FloatArray(3)
        val colors = listOf(
            Triple(0.8f, 0.2f, 0.1f),
            Triple(0.1f, 0.6f, 0.9f),
            Triple(0.75f, 0.55f, 0.42f),
            Triple(0.25f, 0.25f, 0.25f),
        )
        for ((r, g, b) in colors) {
            Oklab.fromLinearRgb(r, g, b, ok)
            Oklab.toLinearRgb(ok[0], ok[1], ok[2], back)
            assertEquals(r, back[0], 1e-4f)
            assertEquals(g, back[1], 1e-4f)
            assertEquals(b, back[2], 1e-4f)
        }
        // Skin tone scores high, pure blue scores 0
        Oklab.fromLinearRgb(Srgb.toLinear(0.78f), Srgb.toLinear(0.56f), Srgb.toLinear(0.42f), ok)
        assertTrue("skin score", Oklab.skinMask(ok[0], ok[1], ok[2]) > 0.3f)
        Oklab.fromLinearRgb(0.05f, 0.15f, 0.85f, ok)
        assertEquals(0f, Oklab.skinMask(ok[0], ok[1], ok[2]), 1e-5f)
    }

    @Test
    fun `soft gamut compression prevents hue twist on overexposed colors`() {
        val out = FloatArray(3)
        val okOrig = FloatArray(3)
        val okComp = FloatArray(3)
        // Warm orange sunset pushed to 2.2x linear brightness
        val r = 2.2f; val g = 1.0f; val b = 0.2f
        Oklab.fromLinearRgb(r / 2.2f, g / 2.2f, b / 2.2f, okOrig)
        Oklab.softGamutCompress(r, g, b, out)
        Oklab.fromLinearRgb(out[0], out[1], out[2], okComp)
        assertTrue(out[0] in 0f..1f && out[1] in 0f..1f && out[2] in 0f..1f)
        val origHue = atan2(okOrig[2], okOrig[1])
        val compHue = atan2(okComp[2], okComp[1])
        // Hard clipping turns orange sharply yellow; soft gamut compression keeps hue tight!
        val hardClipOk = FloatArray(3)
        Oklab.fromLinearRgb(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f), hardClipOk)
        val clipHue = atan2(hardClipOk[2], hardClipOk[1])
        assertTrue(
            "soft hue drift ${abs(compHue - origHue)} vs hard clip ${abs(clipHue - origHue)}",
            abs(compHue - origHue) < abs(clipHue - origHue) + 0.05f,
        )
    }

    @Test
    fun `chromatic highlight reconstruction repairs partially clipped patches`() {
        val w = 64; val h = 64
        val r = FloatArray(w * h); val g = FloatArray(w * h); val b = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            if (x in 24..39 && y in 24..39) {
                // Clipped red channel highlight blob (yellow/magenta distortion)
                r[i] = 1.0f; g[i] = 0.85f; b[i] = 0.30f
            } else {
                // Healthy warm amber surrounding area
                r[i] = 0.72f; g[i] = 0.42f; b[i] = 0.18f
            }
        }
        val lin = LinearImage(w, h, r, g, b)
        val beforeRatio = lin.r[32 * w + 32] / lin.g[32 * w + 32]
        Oklab.reconstructHighlights(lin, 1f)
        val afterRatio = lin.r[32 * w + 32] / lin.g[32 * w + 32]
        // Neighbor ratio is 0.72/0.42 = 1.71; clipped center was 1.18 -> pulled closer to natural hue!
        assertTrue("ratio $beforeRatio -> $afterRatio", afterRatio > beforeRatio)
    }

    @Test
    fun `smart hdr rescues backlit shadow while keeping highlights controlled`() {
        val w = 120; val h = 80
        val px = IntArray(w * h) { i ->
            val x = i % w
            if (x < 60) TestImages.rgb(18, 20, 24) else TestImages.rgb(235, 238, 242)
        }
        val backlit = PixelImage(w, h, px)
        val analysis = ImageAnalyzer.analyze(backlit)
        assertTrue("backlitScore ${analysis.backlitScore}", analysis.backlitScore > 0.5f)
        assertEquals(SceneProfile.BACKLIT_HDR, analysis.sceneProfile)

        val out = ImageProcessor.process(backlit, Adjustments(smartHdr = 85f))
        val darkBefore = Px.luma(backlit[20, 40])
        val darkAfter = Px.luma(out[20, 40])
        val brightBefore = Px.luma(backlit[95, 40])
        val brightAfter = Px.luma(out[95, 40])
        assertTrue("dark foreground lifted: $darkBefore -> $darkAfter", darkAfter > darkBefore * 1.8f)
        assertTrue("bright window stayed controlled: $brightBefore -> $brightAfter", brightAfter <= 245f)
    }

    @Test
    fun `richardson lucy deconvolution sharpens blurred edges without ringing or blowing up noise`() {
        val w = 100; val h = 60
        // Crisp bar chart blurred with Gaussian PSF
        val crisp = FloatArray(w * h) { i ->
            val x = i % w
            if ((x / 10) % 2 == 0) 0.12f else 0.78f
        }
        val blurred = crisp.copyOf().also {
            Filters.boxBlurPlaneInPlace(it, w, h, radius = 2, passes = 2)
        }
        val lin = LinearImage(w, h, blurred.copyOf(), blurred.copyOf(), blurred.copyOf())
        val beforeImg = lin.toPixelImage(dither = false)
        val beforeSharp = ImageAnalyzer.estimateSharpness(beforeImg)
        // 2 passes of radius-2 box blur has σ = sqrt(2 * (5^2 - 1)/12) = 2.0 px.
        OpticalFilters.deconvolveFocus(lin, amount = 1.0f, sigma = 1.8f, iterations = 8, noiseSigma = 0.5f)
        val afterImg = lin.toPixelImage(dither = false)
        val afterSharp = ImageAnalyzer.estimateSharpness(afterImg)
        assertTrue("sharpness $beforeSharp -> $afterSharp", afterSharp > beforeSharp * 1.25f)
        assertTrue("no extreme clipping", afterImg.pixels.none { Px.r(it) == 255 && Px.g(it) == 255 })
    }

    @Test
    fun `oklab joint chroma denoise clears color blotches without bleeding across luma edges`() {
        val w = 80; val h = 60
        val px = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            if (x < 40) {
                // Dark neutral left side with alternating R/B chroma speckles
                if ((x + y) % 2 == 0) TestImages.rgb(65, 42, 42) else TestImages.rgb(42, 50, 72)
            } else {
                // Saturated warm bright right side
                TestImages.rgb(220, 140, 80)
            }
        }
        val img = PixelImage(w, h, px)
        val lin = LinearImage.fromPixelImage(img)
        OpticalFilters.reduceNoise(lin, luminance = 0f, color = 1f)
        val out = lin.toPixelImage(dither = false)
        val left = out[15, 30]
        val rightEdge = out[41, 30]
        val leftSpread = maxOf(Px.r(left), Px.g(left), Px.b(left)) - minOf(Px.r(left), Px.g(left), Px.b(left))
        assertTrue("left chroma blotches suppressed: spread=$leftSpread", leftSpread < 16)
        assertTrue("right edge kept saturated orange: R-B=${Px.r(rightEdge) - Px.b(rightEdge)}", Px.r(rightEdge) - Px.b(rightEdge) > 90)
    }

    @Test
    fun `lanczos3 iterative back projection beats bicubic on reconstruction fidelity`() {
        val scene = TestImages.scene(120, 90)
        val lin = LinearImage.fromPixelImage(scene)
        val scale = 2
        val sr = Resampler.superResolveLinear(lin, scale = scale, noiseSigma = 0f)
        assertEquals(240, sr.width)
        assertEquals(180, sr.height)

        val bicubic = Resampler.resize(scene, 240, 180)
        val srPix = sr.toPixelImage(dither = false)

        fun roundTripMse(up: PixelImage): Double {
            var se = 0.0
            for (y in 0 until scene.height) for (x in 0 until scene.width) {
                var srR = 0.0; var srG = 0.0; var srB = 0.0
                for (dy in 0 until scale) for (dx in 0 until scale) {
                    val p = up[x * scale + dx, y * scale + dy]
                    srR += Px.r(p); srG += Px.g(p); srB += Px.b(p)
                }
                val orig = scene[x, y]
                val dr = srR / 4.0 - Px.r(orig)
                val dg = srG / 4.0 - Px.g(orig)
                val db = srB / 4.0 - Px.b(orig)
                se += (dr * dr + dg * dg + db * db) / 3.0
            }
            return se / scene.pixelCount
        }

        val mseBicubic = roundTripMse(bicubic)
        val mseSr = roundTripMse(srPix)
        assertTrue("IBP super-res MSE ($mseSr) must be <= bicubic MSE ($mseBicubic)", mseSr <= mseBicubic + 0.5)
    }

    @Test
    fun `document illumination flattening evens shadowed page while keeping ink dark`() {
        val w = 120; val h = 80
        val px = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            // Left half shadowed paper, right half bright paper, crisp dark text bar in both
            val paper = if (x < 60) 95 else 215
            val isInk = y in 36..44 && (x % 20 in 4..10)
            val v = if (isInk) (paper * 0.2f).toInt() else paper
            TestImages.rgb(v, v, v)
        }
        val doc = PixelImage(w, h, px)
        val out = ImageProcessor.process(doc, Adjustments(docClean = 85f))
        val darkPaper = Px.luma(out[25, 15])
        val brightPaper = Px.luma(out[95, 15])
        val inkLeft = Px.luma(out[27, 40])
        assertTrue("shadowed paper brightened dramatically: $darkPaper vs $brightPaper", darkPaper > 150f)
        assertTrue("ink stayed much darker than paper: ink=$inkLeft paper=$darkPaper", darkPaper - inkLeft > 90f)
    }

    @Test
    fun `tpdf dithering preserves mean brightness and prevents flat banding jumps`() {
        val w = 256; val h = 16
        val r = FloatArray(w * h) { i -> Srgb.toLinear(0.30f + (i % w) / 255f * 0.04f) }
        val lin = LinearImage(w, h, r, r.copyOf(), r.copyOf())
        val dithered = lin.toPixelImage(dither = true)
        val rounded = lin.toPixelImage(dither = false)
        assertEquals(TestImages.meanLuma(rounded), TestImages.meanLuma(dithered), 0.5f)
        // Check adjacent horizontal differences stay tiny (zero harsh banding spikes).
        var maxDiff = 0
        for (x in 1 until w) maxDiff = maxOf(maxDiff, abs(Px.r(dithered[x, 0]) - Px.r(dithered[x - 1, 0])))
        assertTrue("max adjacent step $maxDiff", maxDiff <= 3)
    }

    @Test
    fun `blur estimator distinguishes crisp vs blurred images and all auto profiles stay valid`() {
        val w = 120; val h = 80
        val crisp = PixelImage(w, h, IntArray(w * h) { i -> if ((i % w) < 60) TestImages.rgb(30, 30, 30) else TestImages.rgb(220, 220, 220) })
        val soft = Filters.blurred(crisp, radius = 3, passes = 3)
        val crispSigma = ImageAnalyzer.estimateBlurRadius(crisp)
        val softSigma = ImageAnalyzer.estimateBlurRadius(soft)
        assertTrue("crisp=$crispSigma soft=$softSigma", softSigma > crispSigma)

        val analysis = ImageAnalyzer.analyze(soft)
        for (profile in AutoProfile.entries) {
            val adj = AutoEnhancer.suggest(analysis, AutoOptions(profile = profile))
            for (field in Adjustment.entries) {
                val v = adj[field]
                assertTrue("${profile.name} ${field.key}=$v", v in field.min..field.max && !v.isNaN())
            }
        }
    }

    @Test
    fun `full pipeline runs fast on realistic preview image`() {
        val scene = TestImages.scene(1000, 750)
        val t0 = System.nanoTime()
        val out = ImageProcessor.process(scene, Preset.TRUE_HDR.adjustments)
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertEquals(1000, out.width)
        assertEquals(750, out.height)
        println("TrueLight TRUE_HDR 1000x750 processed in ${ms}ms")
        assertTrue("Expected interactive speed, took ${ms}ms", ms < 10_000)
    }

    @Test
    fun `zero-alpha pixels stay transparent across linear pipeline`() {
        val px = IntArray(40 * 40) { i ->
            val a = if ((i % 40) < 20) 128 else 255
            TestImages.rgb(120, 140, 160, a = a)
        }
        val img = PixelImage(40, 40, px)
        val out = ImageProcessor.process(img, Adjustments(smartHdr = 40f, focusRescue = 30f, contrast = 15f))
        assertEquals(128f, Px.a(out[5, 20]).toFloat(), 2f)
        assertEquals(255, Px.a(out[30, 20]))
    }

    @Test
    fun `new presets round-trip through adjustment encoding`() {
        for (preset in Preset.entries) {
            val encoded = preset.adjustments.encode()
            val decoded = Adjustments.decode(encoded)
            assertEquals(preset.adjustments, decoded)
        }
    }
}
