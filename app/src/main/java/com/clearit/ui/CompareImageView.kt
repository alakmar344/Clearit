package com.clearit.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.clearit.R
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Live diagnostic overlays drawn over the preview image. */
enum class OverlayMode {
    NONE,
    /** Highlights crushed shadows (<= 2) in cyan-blue and blown highlights (>= 253) in crimson. */
    CLIPPING_ZEBRAS,
    /** Highlights crisp in-focus edges in emerald green so Focus Rescue locks visually onto detail. */
    FOCUS_PEAKING,
}

/**
 * Image viewer with before/after comparison and optical inspection overlays:
 * - **Split mode**: a draggable divider with sleek pill handle shows "before" (left) and "after" (right).
 * - **Press and hold** anywhere (when not in split mode) to temporarily show the original.
 * - **Pinch** to zoom (up to 8×), **drag** to pan, **double-tap** to toggle 1× / 3×.
 * - **Clipping Zebras** and **Focus Peaking** live overlays computed straight from the preview bitmap.
 */
class CompareImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var before: Bitmap? = null
        set(value) { field = value; invalidate() }

    var after: Bitmap? = null
        set(value) {
            val old = field
            val aspectChanged = old == null || value == null ||
                abs(old.width.toFloat() / old.height - value.width.toFloat() / value.height) > 0.02f
            field = value
            rebuildOverlay()
            if (aspectChanged) resetZoom()
            invalidate()
        }

    var splitMode: Boolean = false
        set(value) { field = value; invalidate() }

    var overlayMode: OverlayMode = OverlayMode.NONE
        set(value) {
            if (field == value) return
            field = value
            rebuildOverlay()
            invalidate()
        }

    /** Listener for "showing original" state changes (to update a label in the UI). */
    var onPeekChanged: ((Boolean) -> Unit)? = null

    private var overlayBitmap: Bitmap? = null
    private var peeking = false
    private var splitFraction = 0.5f
    private var draggingDivider = false
    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f

    private val density = resources.displayMetrics.density
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = 2f * density
        setShadowLayer(4f * density, 0f, 0f, Color.argb(190, 0, 0, 0))
    }
    private val handleBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 255, 255, 255)
        setShadowLayer(5f * density, 0f, 0f, Color.argb(190, 0, 0, 0))
    }
    private val handleGripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 24, 24, 28)
        strokeWidth = 1.6f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(175, 16, 18, 22)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 11.5f * density
        isFakeBoldText = true
    }
    private val dst = RectF()
    private val badgeRect = RectF()
    private val labelBefore = context.getString(R.string.label_before)
    private val labelAfter = context.getString(R.string.label_after)

    init {
        contentDescription = context.getString(R.string.cd_preview)
    }

    fun resetZoom() {
        zoom = 1f
        panX = 0f
        panY = 0f
        invalidate()
    }

    private fun rebuildOverlay() {
        overlayBitmap?.recycle()
        overlayBitmap = null
        val src = after ?: return
        if (overlayMode == OverlayMode.NONE || src.isRecycled) return
        // Build diagnostic overlay at capped size for crisp, instantaneous rendering.
        val maxEdge = 640
        val scale = min(1f, maxEdge.toFloat() / max(src.width, src.height))
        val w = max(3, (src.width * scale).toInt())
        val h = max(3, (src.height * scale).toInt())
        val scaled = if (scale < 0.99f) Bitmap.createScaledBitmap(src, w, h, true) else src
        val px = IntArray(w * h)
        scaled.getPixels(px, 0, w, 0, 0, w, h)
        if (scaled !== src) scaled.recycle()

        val out = IntArray(w * h)
        when (overlayMode) {
            OverlayMode.CLIPPING_ZEBRAS -> {
                val cyan = Color.argb(185, 0, 184, 255)
                val crimson = Color.argb(195, 255, 52, 92)
                for (y in 0 until h) {
                    val row = y * w
                    for (x in 0 until w) {
                        val i = row + x
                        val p = px[i]
                        val r = (p shr 16) and 0xFF
                        val g = (p shr 8) and 0xFF
                        val b = p and 0xFF
                        val stripe = ((x + y) / 4) and 1 == 0
                        if (!stripe) continue
                        if (r >= 253 && g >= 253 && b >= 253) {
                            out[i] = crimson
                        } else if (r <= 2 && g <= 2 && b <= 2) {
                            out[i] = cyan
                        }
                    }
                }
            }
            OverlayMode.FOCUS_PEAKING -> {
                val luma = IntArray(w * h) { i ->
                    val p = px[i]
                    (2126 * ((p shr 16) and 0xFF) + 7152 * ((p shr 8) and 0xFF) + 722 * (p and 0xFF)) / 10000
                }
                for (y in 1 until h - 1) {
                    val row = y * w
                    for (x in 1 until w - 1) {
                        val c = row + x
                        val lap = abs(4 * luma[c] - luma[c - 1] - luma[c + 1] - luma[c - w] - luma[c + w])
                        if (lap > 36) {
                            val alpha = ((lap - 36) * 4).coerceIn(110, 235)
                            out[c] = Color.argb(alpha, 0, 230, 118)
                        }
                    }
                }
            }
            OverlayMode.NONE -> return
        }
        overlayBitmap = Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun computeDestination(): Boolean {
        val bmp = after ?: before ?: return false
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw <= 0f || vh <= 0f) return false
        val fit = min(vw / bmp.width, vh / bmp.height)
        val w = bmp.width * fit * zoom
        val h = bmp.height * fit * zoom
        clampPan(w, h)
        val left = (vw - w) / 2f + panX
        val top = (vh - h) / 2f + panY
        dst.set(left, top, left + w, top + h)
        return true
    }

    private fun clampPan(w: Float, h: Float) {
        val maxX = max(0f, (w - width) / 2f)
        val maxY = max(0f, (h - height) / 2f)
        panX = panX.coerceIn(-maxX, maxX)
        panY = panY.coerceIn(-maxY, maxY)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!computeDestination()) return
        val afterBmp = after
        val beforeBmp = before
        val overlayBmp = overlayBitmap
        val showBefore = peeking && beforeBmp != null
        when {
            showBefore -> {
                canvas.drawBitmap(beforeBmp!!, null, dst, bitmapPaint)
                drawBadge(canvas, labelBefore, left = true)
            }
            splitMode && beforeBmp != null && afterBmp != null -> {
                canvas.drawBitmap(afterBmp, null, dst, bitmapPaint)
                val dividerX = width * splitFraction
                if (overlayBmp != null) {
                    canvas.save()
                    canvas.clipRect(dividerX, 0f, width.toFloat(), height.toFloat())
                    canvas.drawBitmap(overlayBmp, null, dst, bitmapPaint)
                    canvas.restore()
                }
                canvas.save()
                canvas.clipRect(0f, 0f, dividerX, height.toFloat())
                canvas.drawBitmap(beforeBmp, null, dst, bitmapPaint)
                canvas.restore()
                canvas.drawLine(dividerX, 0f, dividerX, height.toFloat(), dividerPaint)
                // Sleek vertical pill grip handle
                val cy = height / 2f
                val hw = 11f * density
                val hh = 22f * density
                badgeRect.set(dividerX - hw, cy - hh, dividerX + hw, cy + hh)
                canvas.drawRoundRect(badgeRect, hw, hw, handleBgPaint)
                canvas.drawLine(dividerX - 3f * density, cy - 6f * density, dividerX - 3f * density, cy + 6f * density, handleGripPaint)
                canvas.drawLine(dividerX + 3f * density, cy - 6f * density, dividerX + 3f * density, cy + 6f * density, handleGripPaint)
                drawBadge(canvas, labelBefore, left = true)
                drawBadge(canvas, labelAfter, left = false)
            }
            afterBmp != null -> {
                canvas.drawBitmap(afterBmp, null, dst, bitmapPaint)
                if (overlayBmp != null) canvas.drawBitmap(overlayBmp, null, dst, bitmapPaint)
            }
            beforeBmp != null -> canvas.drawBitmap(beforeBmp, null, dst, bitmapPaint)
        }
    }

    private fun drawBadge(canvas: Canvas, text: String, left: Boolean) {
        val margin = 12f * density
        val padH = 9f * density
        val padV = 4f * density
        val tw = labelPaint.measureText(text)
        val fm = labelPaint.fontMetrics
        val th = fm.descent - fm.ascent
        val x = if (left) margin else width - margin - tw - padH * 2f
        val y = height - margin - th - padV * 2f
        badgeRect.set(x, y, x + tw + padH * 2f, y + th + padV * 2f)
        canvas.drawRoundRect(badgeRect, 12f * density, 12f * density, badgeBgPaint)
        canvas.drawText(text, x + padH, y + padV - fm.ascent, labelPaint)
    }

    // ------------------------------------------------------------------ gestures

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val newZoom = (zoom * detector.scaleFactor).coerceIn(1f, MAX_ZOOM)
            val factor = newZoom / zoom
            val cx = width / 2f + panX
            val cy = height / 2f + panY
            panX += (detector.focusX - cx) * (1 - factor)
            panY += (detector.focusY - cy) * (1 - factor)
            zoom = newZoom
            invalidate()
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (draggingDivider || scaleDetector.isInProgress) return false
            panX -= distanceX
            panY -= distanceY
            invalidate()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (zoom > 1.01f) {
                resetZoom()
            } else {
                val target = 3f
                val cx = width / 2f
                val cy = height / 2f
                panX = (cx - e.x) * (target - 1)
                panY = (cy - e.y) * (target - 1)
                zoom = target
                invalidate()
            }
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (!splitMode && before != null) setPeeking(true)
        }
    })

    private fun setPeeking(value: Boolean) {
        if (peeking == value) return
        peeking = value
        onPeekChanged?.invoke(value)
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (after == null && before == null) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                draggingDivider = splitMode && abs(event.x - width * splitFraction) < 32f * density
            }
            MotionEvent.ACTION_MOVE -> if (draggingDivider && event.pointerCount == 1) {
                splitFraction = (event.x / width).coerceIn(0f, 1f)
                invalidate()
            }
            MotionEvent.ACTION_POINTER_DOWN -> draggingDivider = false
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                draggingDivider = false
                setPeeking(false)
            }
        }
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        return true
    }

    private companion object {
        const val MAX_ZOOM = 8f
    }
}
