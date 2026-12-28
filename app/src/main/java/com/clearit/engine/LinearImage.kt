package com.clearit.engine

import kotlin.math.floor

/**
 * 32-bit floating-point linear-light RGB image stored as planar arrays.
 *
 * Processing in linear light with float precision eliminates:
 * - Cumulative 8-bit quantization & posterization banding in skies and smooth gradients
 * - Gamma-error dark fringes during blurring, deconvolution, and resizing
 * - Hard intermediate clipping of highlights pushed above 1.0 before tone mapping
 *
 * Alpha is only allocated when the source contains non-opaque pixels, saving 25% RAM on
 * typical camera photos.
 */
class LinearImage(
    val width: Int,
    val height: Int,
    val r: FloatArray,
    val g: FloatArray,
    val b: FloatArray,
    val a: FloatArray? = null,
) {
    init {
        val n = width * height
        require(width > 0 && height > 0) { "Image dimensions must be positive: ${width}x$height" }
        require(r.size == n && g.size == n && b.size == n) {
            "Channel buffer sizes do not match ${width}x$height"
        }
        require(a == null || a.size == n) {
            "Alpha buffer size does not match ${width}x$height"
        }
    }

    val pixelCount: Int get() = width * height
    val longEdge: Int get() = maxOf(width, height)

    fun copy(): LinearImage = LinearImage(
        width,
        height,
        r.copyOf(),
        g.copyOf(),
        b.copyOf(),
        a?.copyOf(),
    )

    /** Rec.709 linear luminance plane. */
    fun lumaPlane(): FloatArray {
        val n = pixelCount
        val out = FloatArray(n)
        for (i in 0 until n) {
            out[i] = maxOf(0f, LUMA_R * r[i] + LUMA_G * g[i] + LUMA_B * b[i])
        }
        return out
    }

    /**
     * Encodes linear-light RGB back to 8-bit sRGB [PixelImage].
     *
     * When [dither] is true, adds deterministic triangular-PDF (TPDF) noise of amplitude ±0.5 LSB
     * derived from Interleaved Gradient Noise so smooth gradients (skies, studio backdrops) show
     * zero staircase banding while remaining fully reproducible between preview and export.
     */
    fun toPixelImage(dither: Boolean = true): PixelImage {
        val w = width
        val h = height
        val out = IntArray(w * h)
        val alpha = a
        if (!dither) {
            for (i in out.indices) {
                val av = if (alpha != null) Px.clamp8(alpha[i] * 255f) else 255
                val rv = Px.clamp8(Srgb.fromLinearFast(r[i]) * 255f)
                val gv = Px.clamp8(Srgb.fromLinearFast(g[i]) * 255f)
                val bv = Px.clamp8(Srgb.fromLinearFast(b[i]) * 255f)
                out[i] = Px.pack(av, rv, gv, bv)
            }
            return PixelImage(w, h, out)
        }
        var idx = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                // Deterministic zero-mean triangular PDF dither in (-1, 1), scaled to ±0.5 LSB.
                val noise = (ign(x, y) - ign(x + 17, y + 31)) * 0.5f
                val av = if (alpha != null) Px.clamp8(alpha[idx] * 255f) else 255
                val rv = Px.clamp8(Srgb.fromLinearFast(r[idx]) * 255f + noise)
                val gv = Px.clamp8(Srgb.fromLinearFast(g[idx]) * 255f + noise)
                val bv = Px.clamp8(Srgb.fromLinearFast(b[idx]) * 255f + noise)
                out[idx] = Px.pack(av, rv, gv, bv)
                idx++
            }
        }
        return PixelImage(w, h, out)
    }

    companion object {
        const val LUMA_R = 0.2126f
        const val LUMA_G = 0.7152f
        const val LUMA_B = 0.0722f

        fun fromPixelImage(image: PixelImage): LinearImage {
            val px = image.pixels
            val n = px.size
            val r = FloatArray(n)
            val g = FloatArray(n)
            val b = FloatArray(n)
            var hasAlpha = false
            val lut = Srgb.LINEAR_LUT
            for (i in 0 until n) {
                val p = px[i]
                if ((p ushr 24) != 255) hasAlpha = true
                r[i] = lut[(p shr 16) and 0xFF]
                g[i] = lut[(p shr 8) and 0xFF]
                b[i] = lut[p and 0xFF]
            }
            val alpha = if (hasAlpha) {
                FloatArray(n) { i -> (px[i] ushr 24) / 255f }
            } else null
            return LinearImage(image.width, image.height, r, g, b, alpha)
        }

        /** Interleaved Gradient Noise (Jorge Jimenez) — high-frequency blue-noise-like dither. */
        internal fun ign(x: Int, y: Int): Float {
            val inner = 0.06711056f * x + 0.00583715f * y
            val f1 = inner - floor(inner)
            val outer = 52.9829189f * f1
            return outer - floor(outer)
        }
    }
}
