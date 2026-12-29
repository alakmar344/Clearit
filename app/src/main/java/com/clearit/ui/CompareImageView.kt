package com.clearit.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.clearit.R
import com.clearit.engine.DocQuad
import com.clearit.engine.HealMode
import com.clearit.engine.NormPoint
import kotlin.math.abs
import kotlin.math.hypot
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

/** Interactive non-AI canvas tool active on [CompareImageView]. */
enum class CanvasTool {
    VIEW,
    HEAL_REMOVE,
    HEAL_RED_EYE,
    WB_PICK,
    PERSPECTIVE,
}

/**
 * Image viewer with before/after comparison, optical inspection overlays, and interactive
 * deterministic retouch tools:
 * - **Split mode**: draggable divider with pill handle showing "before" (left) and "after" (right).
 * - **Press and hold** (in [CanvasTool.VIEW] when not in split mode) to peek at original.
 * - **Pinch** to zoom (up to 8×), **drag** to pan, **double-tap** to toggle 1× / 3×.
 * - **Clipping Zebras** and **Focus Peaking** live diagnostic overlays.
 * - **Heal / Erase**, **Red-Eye**, **WB Neutral Picker**, and **4-Corner Perspective Quad** tools.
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
            if (aspectChanged && activeTool != CanvasTool.PERSPECTIVE) resetZoom()
            invalidate()
        }

    /** Un-warped oriented image shown when adjusting the 4-corner perspective quad. */
    var orientedSource: Bitmap? = null
        set(value) { field = value; if (activeTool == CanvasTool.PERSPECTIVE) invalidate() }

    var splitMode: Boolean = false
        set(value) { field = value; invalidate() }

    var overlayMode: OverlayMode = OverlayMode.NONE
        set(value) {
            if (field == value) return
            field = value
            rebuildOverlay()
            invalidate()
        }

    var activeTool: CanvasTool = CanvasTool.VIEW
        set(value) {
            if (field == value) return
            field = value
            activeStroke.clear()
            activeCorner = -1
            if (value == CanvasTool.PERSPECTIVE) resetZoom()
            invalidate()
        }

    /** Brush radius as a fraction of the image long edge (`0.004..0.12`). */
    var brushRadiusFraction: Float = 0.03f

    /** Editable perspective corners in normalized oriented-image space (`TL, TR, BR, BL`). */
    var draftQuad: DocQuad? = null
        set(value) { field = value; invalidate() }

    var onPeekChanged: ((Boolean) -> Unit)? = null
    var onHealStroke: ((mode: HealMode, radius: Float, orientedPoints: List<NormPoint>) -> Unit)? = null
    var onPickWhiteBalance: ((orientedPoint: NormPoint) -> Unit)? = null
    var onQuadChanged: ((DocQuad) -> Unit)? = null

    private var overlayBitmap: Bitmap? = null
    private var peeking = false
    private var splitFraction = 0.5f
    private var draggingDivider = false
    private var activeCorner = -1
    private val activeStroke = ArrayList<NormPoint>()
    private var strokePath = Path()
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
    private val healStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.argb(150, 255, 100, 120)
    }
    private val redEyePreviewPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = Color.argb(220, 0, 210, 255)
    }
    private val quadFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(38, 0, 230, 160)
    }
    private val quadLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
        color = Color.rgb(0, 230, 160)
    }
    private val cornerFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val cornerStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        color = Color.rgb(0, 200, 140)
    }
    private val quadPath = Path()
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

    private fun displayBitmap(): Bitmap? =
        if (activeTool == CanvasTool.PERSPECTIVE && orientedSource != null) orientedSource
        else after ?: before

    private fun rebuildOverlay() {
        overlayBitmap?.recycle()
        overlayBitmap = null
        val src = after ?: return
        if (overlayMode == OverlayMode.NONE || src.isRecycled) return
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
                        if (((x + y) / 4) and 1 != 0) continue
                        if (r >= 253 && g >= 253 && b >= 253) out[i] = crimson
                        else if (r <= 2 && g <= 2 && b <= 2) out[i] = cyan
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
        val bmp = displayBitmap() ?: return false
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

    private fun screenToNorm(x: Float, y: Float): NormPoint? {
        if (dst.width() <= 1f || dst.height() <= 1f) return null
        if (x < dst.left - 8f || x > dst.right + 8f || y < dst.top - 8f || y > dst.bottom + 8f) return null
        return NormPoint(
            ((x - dst.left) / dst.width()).coerceIn(0f, 1f),
            ((y - dst.top) / dst.height()).coerceIn(0f, 1f),
        )
    }

    private fun normToScreenX(p: NormPoint): Float = dst.left + p.x * dst.width()
    private fun normToScreenY(p: NormPoint): Float = dst.top + p.y * dst.height()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!computeDestination()) return
        val afterBmp = after
        val beforeBmp = before
        val overlayBmp = overlayBitmap

        if (activeTool == CanvasTool.PERSPECTIVE) {
            val bmp = displayBitmap() ?: return
            canvas.drawBitmap(bmp, null, dst, bitmapPaint)
            draftQuad?.let { drawQuad(canvas, it) }
            return
        }

        val showBefore = peeking && beforeBmp != null && activeTool == CanvasTool.VIEW
        when {
            showBefore -> {
                canvas.drawBitmap(beforeBmp!!, null, dst, bitmapPaint)
                drawBadge(canvas, labelBefore, left = true)
            }
            splitMode && beforeBmp != null && afterBmp != null && activeTool == CanvasTool.VIEW -> {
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

        // Live preview of active Heal / Red-Eye stroke.
        if (activeStroke.isNotEmpty()) {
            val brushPx = max(6f * density, brushRadiusFraction * max(dst.width(), dst.height()) * 2f)
            if (activeTool == CanvasTool.HEAL_REMOVE) {
                healStrokePaint.strokeWidth = brushPx
                if (activeStroke.size == 1) {
                    val sx = normToScreenX(activeStroke[0])
                    val sy = normToScreenY(activeStroke[0])
                    canvas.drawCircle(sx, sy, brushPx * 0.5f, healStrokePaint.apply { style = Paint.Style.FILL })
                    healStrokePaint.style = Paint.Style.STROKE
                } else {
                    strokePath.reset()
                    strokePath.moveTo(normToScreenX(activeStroke[0]), normToScreenY(activeStroke[0]))
                    for (i in 1 until activeStroke.size) {
                        strokePath.lineTo(normToScreenX(activeStroke[i]), normToScreenY(activeStroke[i]))
                    }
                    canvas.drawPath(strokePath, healStrokePaint)
                }
            } else if (activeTool == CanvasTool.HEAL_RED_EYE) {
                val p = activeStroke.last()
                canvas.drawCircle(normToScreenX(p), normToScreenY(p), brushPx * 0.5f, redEyePreviewPaint)
            }
        }
    }

    private fun drawQuad(canvas: Canvas, q: DocQuad) {
        val pts = q.points()
        quadPath.reset()
        quadPath.moveTo(normToScreenX(pts[0]), normToScreenY(pts[0]))
        for (i in 1 until 4) quadPath.lineTo(normToScreenX(pts[i]), normToScreenY(pts[i]))
        quadPath.close()
        canvas.drawPath(quadPath, quadFillPaint)
        canvas.drawPath(quadPath, quadLinePaint)
        val r = 11f * density
        for (p in pts) {
            val sx = normToScreenX(p)
            val sy = normToScreenY(p)
            canvas.drawCircle(sx, sy, r, cornerFillPaint)
            canvas.drawCircle(sx, sy, r, cornerStrokePaint)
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
            if (activeTool != CanvasTool.VIEW || draggingDivider || scaleDetector.isInProgress) return false
            panX -= distanceX
            panY -= distanceY
            invalidate()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (activeTool != CanvasTool.VIEW) return false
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
            if (activeTool == CanvasTool.VIEW && !splitMode && before != null) setPeeking(true)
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
        if (displayBitmap() == null) return false

        when (activeTool) {
            CanvasTool.HEAL_REMOVE, CanvasTool.HEAL_RED_EYE -> {
                if (event.pointerCount > 1) {
                    activeStroke.clear()
                    scaleDetector.onTouchEvent(event)
                    invalidate()
                    return true
                }
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        parent?.requestDisallowInterceptTouchEvent(true)
                        activeStroke.clear()
                        screenToNorm(event.x, event.y)?.let { activeStroke += it }
                        invalidate()
                    }
                    MotionEvent.ACTION_MOVE -> {
                        screenToNorm(event.x, event.y)?.let { p ->
                            if (activeTool == CanvasTool.HEAL_RED_EYE) {
                                activeStroke.clear()
                                activeStroke += p
                            } else {
                                val last = activeStroke.lastOrNull()
                                if (last == null || hypot(p.x - last.x, p.y - last.y) > 0.006f) {
                                    activeStroke += p
                                }
                            }
                            invalidate()
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        if (activeStroke.isNotEmpty()) {
                            val mode = if (activeTool == CanvasTool.HEAL_RED_EYE) HealMode.RED_EYE else HealMode.REMOVE
                            onHealStroke?.invoke(mode, brushRadiusFraction, activeStroke.toList())
                            activeStroke.clear()
                            invalidate()
                        }
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        activeStroke.clear()
                        invalidate()
                    }
                }
                return true
            }
            CanvasTool.WB_PICK -> {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> parent?.requestDisallowInterceptTouchEvent(true)
                    MotionEvent.ACTION_UP -> {
                        screenToNorm(event.x, event.y)?.let { onPickWhiteBalance?.invoke(it) }
                    }
                }
                return true
            }
            CanvasTool.PERSPECTIVE -> {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        parent?.requestDisallowInterceptTouchEvent(true)
                        activeCorner = -1
                        val q = draftQuad ?: return true
                        val pts = q.points()
                        var best = 36f * density
                        for (i in 0 until 4) {
                            val d = hypot(event.x - normToScreenX(pts[i]), event.y - normToScreenY(pts[i]))
                            if (d < best) { best = d; activeCorner = i }
                        }
                    }
                    MotionEvent.ACTION_MOVE -> if (activeCorner in 0..3) {
                        val q = draftQuad ?: return true
                        val p = screenToNorm(event.x, event.y) ?: return true
                        val next = q.withCorner(activeCorner, p)
                        if (next.isValid()) {
                            draftQuad = next
                            onQuadChanged?.invoke(next)
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> activeCorner = -1
                }
                return true
            }
            CanvasTool.VIEW -> Unit
        }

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
