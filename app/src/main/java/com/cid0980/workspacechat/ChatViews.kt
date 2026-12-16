package com.cid0980.workspacechat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.text.style.BackgroundColorSpan
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView

// Small drawn pieces of the chat screen. Every icon is a shape, so nothing depends on a font glyph.

internal class IconDrawable(private val kind: Kind, color: Int, private val stroke: Float) : Drawable() {
    enum class Kind { SEND, PLUS, CLOSE, MENU, UP, DOWN, SEARCH, REPLY }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = stroke; this.color = color
    }

    private fun lines(canvas: Canvas, vararg points: Float) {
        val path = Path().apply {
            moveTo(points[0], points[1])
            for (i in 2 until points.size step 2) lineTo(points[i], points[i + 1])
        }
        canvas.drawPath(path, paint)
    }

    override fun draw(canvas: Canvas) {
        val x = bounds.exactCenterX(); val y = bounds.exactCenterY()
        val u = minOf(bounds.width(), bounds.height()) * .2f
        paint.style = Paint.Style.STROKE
        when (kind) {
            Kind.SEND -> { lines(canvas, x, y + u, x, y - u); lines(canvas, x - u, y, x, y - u, x + u, y) }
            Kind.PLUS -> { lines(canvas, x - u, y, x + u, y); lines(canvas, x, y - u, x, y + u) }
            Kind.CLOSE -> { val d = u * .75f; lines(canvas, x - d, y - d, x + d, y + d); lines(canvas, x - d, y + d, x + d, y - d) }
            Kind.UP -> lines(canvas, x - u, y + u * .5f, x, y - u * .5f, x + u, y + u * .5f)
            Kind.DOWN -> lines(canvas, x - u, y - u * .5f, x, y + u * .5f, x + u, y - u * .5f)
            Kind.SEARCH -> {
                canvas.drawCircle(x - u * .2f, y - u * .2f, u * .75f, paint)
                lines(canvas, x + u * .38f, y + u * .38f, x + u, y + u)
            }
            Kind.REPLY -> {
                // An arrow that turns back toward the message it answers.
                canvas.drawPath(Path().apply {
                    moveTo(x + u, y + u * .8f)
                    quadTo(x + u, y - u * .15f, x - u * .1f, y - u * .15f)
                    lineTo(x - u, y - u * .15f)
                }, paint)
                lines(canvas, x - u * .35f, y - u * .8f, x - u, y - u * .15f, x - u * .35f, y + u * .5f)
            }
            Kind.MENU -> {
                paint.style = Paint.Style.FILL
                for (i in -1..1) canvas.drawCircle(x + i * u * 1.15f, y, stroke * 1.05f, paint)
            }
        }
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
    @Deprecated("Required by Drawable") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** A picture cropped to a circle with a thin ring around it. Drawn with a shader, so it needs no view clipping. */
internal class PortraitDrawable(private val picture: Bitmap, ring: Int, private val ringPx: Float) : Drawable() {
    private val shader = BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { shader = this@PortraitDrawable.shader }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ring }
    private val matrix = Matrix()

    override fun onBoundsChange(bounds: Rect) {
        val size = minOf(bounds.width(), bounds.height()) - 2 * ringPx
        val scale = maxOf(size / picture.width, size / picture.height)
        matrix.setScale(scale, scale)
        matrix.postTranslate(bounds.exactCenterX() - picture.width * scale / 2, bounds.exactCenterY() - picture.height * scale / 2)
        shader.setLocalMatrix(matrix)
    }
    override fun draw(canvas: Canvas) {
        val radius = minOf(bounds.width(), bounds.height()) / 2f
        canvas.drawCircle(bounds.exactCenterX(), bounds.exactCenterY(), radius, ringPaint)
        canvas.drawCircle(bounds.exactCenterX(), bounds.exactCenterY(), radius - ringPx, paint)
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; ringPaint.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
    @Deprecated("Required by Drawable") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Step marker: hollow ring to do, ring with a dot in progress, ticked disc when done. */
internal class StepDrawable(
    private val state: String, private val done: Int, private val active: Int,
    private val idle: Int, private val tick: Int, private val stroke: Float,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = stroke }
    override fun draw(canvas: Canvas) {
        val x = bounds.exactCenterX(); val y = bounds.exactCenterY()
        val r = minOf(bounds.width(), bounds.height()) / 2f - stroke
        when (state) {
            "done" -> {
                paint.style = Paint.Style.FILL; paint.color = done
                canvas.drawCircle(x, y, r + stroke / 2, paint)
                paint.style = Paint.Style.STROKE; paint.color = tick
                canvas.drawPath(Path().apply { moveTo(x - r * .45f, y + r * .04f); lineTo(x - r * .1f, y + r * .38f); lineTo(x + r * .48f, y - r * .3f) }, paint)
            }
            "active" -> {
                paint.style = Paint.Style.STROKE; paint.color = active
                canvas.drawCircle(x, y, r, paint)
                paint.style = Paint.Style.FILL
                canvas.drawCircle(x, y, r * .45f, paint)
            }
            else -> {
                paint.style = Paint.Style.STROKE; paint.color = idle
                canvas.drawCircle(x, y, r, paint)
            }
        }
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
    @Deprecated("Required by Drawable") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Progress ring with the count in the middle; it glides from the previous share to the new one. */
internal class ProgressRing(context: Context, private val track: Int, private val fill: Int, private val ink: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val arc = RectF()
    private var shown = 0f
    private var label = ""
    private var animator: android.animation.ValueAnimator? = null

    fun show(from: Float, to: Float, text: String) {
        label = text
        shown = from
        animator?.cancel()
        if (from == to) { invalidate(); return }
        animator = android.animation.ValueAnimator.ofFloat(from, to).apply {
            duration = 450
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            start()
        }
    }
    override fun onDetachedFromWindow() { animator?.end(); super.onDetachedFromWindow() }
    override fun onDraw(canvas: Canvas) {
        val stroke = width * .11f
        arc.set(stroke / 2, stroke / 2, width - stroke / 2, height - stroke / 2)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = stroke
        paint.color = track
        canvas.drawOval(arc, paint)
        paint.color = fill
        if (shown > 0f) canvas.drawArc(arc, -90f, 360f * shown.coerceAtMost(1f), false, paint)
        paint.style = Paint.Style.FILL; paint.color = ink
        paint.typeface = Typeface.DEFAULT_BOLD; paint.textAlign = Paint.Align.CENTER
        paint.textSize = width * (if (label.length > 3) .25f else .3f)
        canvas.drawText(label, width / 2f, height / 2f - (paint.descent() + paint.ascent()) / 2, paint)
    }
}

/** Three dots that take turns lifting while a reply is on the way. */
internal class TypingDots(context: Context, color: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    override fun onDraw(canvas: Canvas) {
        val r = height * .22f
        val gap = (width - 6 * r) / 2 + 2 * r
        val phase = (SystemClock.uptimeMillis() % 1100L) / 1100f
        for (i in 0..2) {
            // Each dot rises during its own third of the cycle.
            val local = ((phase - i * .16f + 1f) % 1f)
            val lift = if (local < .4f) kotlin.math.sin(local / .4f * Math.PI).toFloat() else 0f
            paint.alpha = (95 + 160 * lift).toInt()
            canvas.drawCircle(r + i * gap, height / 2f - lift * r * .9f, r, paint)
        }
        if (isShown) postInvalidateDelayed(48)
    }
}

/** Keeps a long step list from pushing the chat off screen. */
internal class CappedScroll(context: Context, private val maxPx: Int) : ScrollView(context) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) =
        super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(maxPx, MeasureSpec.AT_MOST))
}

/** A bubble that hugs short text and never grows wider than its share of the screen. */
internal class BoundedColumn(context: Context, private val maxPx: Int) : LinearLayout(context) {
    init { orientation = VERTICAL }
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val limited = when (MeasureSpec.getMode(widthSpec)) {
            MeasureSpec.EXACTLY -> widthSpec
            MeasureSpec.UNSPECIFIED -> MeasureSpec.makeMeasureSpec(maxPx, MeasureSpec.AT_MOST)
            else -> MeasureSpec.makeMeasureSpec(minOf(maxPx, MeasureSpec.getSize(widthSpec)), MeasureSpec.AT_MOST)
        }
        super.onMeasure(limited, heightSpec)
    }
}

/** Shows only the first part of a long reply until it is opened. */
internal class FoldLayout(context: Context, private val maxPx: Int) : FrameLayout(context) {
    var folded = true
        set(value) { field = value; requestLayout() }
    override fun onMeasure(widthSpec: Int, heightSpec: Int) =
        super.onMeasure(widthSpec, if (folded) MeasureSpec.makeMeasureSpec(maxPx, MeasureSpec.AT_MOST) else heightSpec)
}

/** Centre-crop that keeps a chosen point of the picture in view, so a wide banner never cuts off the face. */
internal class FocusCropImage(context: Context, private val focusX: Float, private val focusY: Float) : ImageView(context) {
    init { scaleType = ScaleType.MATRIX }
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val picture = drawable ?: return
        val w = picture.intrinsicWidth.toFloat(); val h = picture.intrinsicHeight.toFloat()
        if (w <= 0f || h <= 0f || width == 0 || height == 0) return
        val scale = maxOf(width / w, height / h)
        imageMatrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate((width - w * scale) * focusX, (height - h * scale) * focusY)
        }
    }
}

/** Lays children out left to right and wraps to a new line when the row is full. Used for answer buttons. */
internal class FlowLayout(context: Context, private val gapPx: Int) : ViewGroup(context) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val limit = if (MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else MeasureSpec.getSize(widthSpec)
        val room = limit - paddingLeft - paddingRight
        var x = 0; var y = 0; var lineHeight = 0; var widest = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            child.measure(MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            if (x > 0 && x + child.measuredWidth > room) { x = 0; y += lineHeight + gapPx; lineHeight = 0 }
            x += child.measuredWidth + gapPx
            lineHeight = maxOf(lineHeight, child.measuredHeight)
            widest = maxOf(widest, x - gapPx)
        }
        setMeasuredDimension(
            resolveSize(widest + paddingLeft + paddingRight, widthSpec),
            resolveSize(y + lineHeight + paddingTop + paddingBottom, heightSpec),
        )
    }
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val room = right - left - paddingLeft - paddingRight
        var x = 0; var y = 0; var lineHeight = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            if (x > 0 && x + child.measuredWidth > room) { x = 0; y += lineHeight + gapPx; lineHeight = 0 }
            child.layout(paddingLeft + x, paddingTop + y, paddingLeft + x + child.measuredWidth, paddingTop + y + child.measuredHeight)
            x += child.measuredWidth + gapPx
            lineHeight = maxOf(lineHeight, child.measuredHeight)
        }
    }
}

/**
 * A message line that can be dragged to the right to answer that message. Only a clearly sideways drag
 * is taken over, so scrolling the chat, tapping links and scrolling a code box keep working.
 */
internal class SwipeRow(context: Context, color: Int, strokePx: Float) : LinearLayout(context) {
    var onSwipe: (() -> Unit)? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val density = resources.displayMetrics.density
    private val limit = 72 * density
    private val trigger = 46 * density
    private val arrow = IconDrawable(IconDrawable.Kind.REPLY, color, strokePx)
    private var downX = 0f; private var downY = 0f
    private var dragging = false
    private var armed = false
    private var shift = 0f

    init { orientation = HORIZONTAL; setWillNotDraw(false) }

    private fun moveTo(value: Float) {
        shift = value
        for (i in 0 until childCount) getChildAt(i).translationX = value
        invalidate()
    }

    private fun startsDrag(event: MotionEvent): Boolean {
        val dx = event.x - downX; val dy = event.y - downY
        if (onSwipe == null || dragging || dx <= slop * 1.5f || dx <= 2 * kotlin.math.abs(dy)) return false
        dragging = true
        parent?.requestDisallowInterceptTouchEvent(true)
        return true
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = event.x; downY = event.y; dragging = false; armed = false }
            MotionEvent.ACTION_MOVE -> startsDrag(event)
        }
        return dragging
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!dragging) {
            // A touch that no child wanted (the empty part of the line) can still start a swipe.
            return when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> onSwipe != null
                MotionEvent.ACTION_MOVE -> { startsDrag(event); true }
                else -> true
            }
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                moveTo(((event.x - downX - slop) * .7f).coerceIn(0f, limit))
                val ready = shift >= trigger
                if (ready && !armed) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                armed = ready
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val fire = armed && event.actionMasked == MotionEvent.ACTION_UP
                dragging = false; armed = false
                parent?.requestDisallowInterceptTouchEvent(false)
                android.animation.ValueAnimator.ofFloat(shift, 0f).apply {
                    duration = 160
                    addUpdateListener { moveTo(it.animatedValue as Float) }
                    start()
                }
                if (fire) onSwipe?.invoke()
            }
        }
        return true
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (shift <= 0f) return
        // The arrow appears in the gap the bubble leaves behind and is fully drawn once letting go will answer.
        val size = (26 * density).toInt()
        val centre = (shift / 2).toInt().coerceAtLeast(size / 2)
        arrow.alpha = (255 * (shift / trigger).coerceAtMost(1f)).toInt()
        arrow.setBounds(centre - size / 2, height / 2 - size / 2, centre + size / 2, height / 2 + size / 2)
        arrow.draw(canvas)
    }
}

/** Marks a search hit inside a message, so old marks can be found and removed again. */
internal class SearchSpan(color: Int, private val ink: Int) : BackgroundColorSpan(color) {
    override fun updateDrawState(paint: android.text.TextPaint) { super.updateDrawState(paint); paint.color = ink }
}

/** A picture that can be pinched to zoom, dragged while zoomed, and double-tapped to zoom in or back out. */
internal class ZoomImage(context: Context) : ImageView(context) {
    private var zoom = 1f
    private var panX = 0f; private var panY = 0f
    var onTap: (() -> Unit)? = null

    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoomAround(detector.focusX, detector.focusY, (zoom * detector.scaleFactor).coerceIn(1f, MAX_ZOOM))
            return true
        }
    })
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent) = true
        override fun onScroll(first: MotionEvent?, event: MotionEvent, dx: Float, dy: Float): Boolean {
            if (zoom <= 1f) return false
            panX -= dx; panY -= dy; place()
            return true
        }
        override fun onDoubleTap(event: MotionEvent): Boolean {
            zoomAround(event.x, event.y, if (zoom > 1f) 1f else DOUBLE_TAP_ZOOM)
            return true
        }
        override fun onSingleTapConfirmed(event: MotionEvent): Boolean { onTap?.invoke(); return true }
    })

    init { scaleType = ScaleType.MATRIX }

    /** Changes the zoom while the point under the fingers stays where it is. */
    private fun zoomAround(x: Float, y: Float, target: Float) {
        val factor = target / zoom
        val fromCentreX = x - width / 2f; val fromCentreY = y - height / 2f
        panX = fromCentreX * (1 - factor) + panX * factor
        panY = fromCentreY * (1 - factor) + panY * factor
        zoom = target
        place()
    }

    private fun place() {
        val picture = drawable ?: return
        val w = picture.intrinsicWidth.toFloat(); val h = picture.intrinsicHeight.toFloat()
        if (w <= 0f || h <= 0f || width == 0 || height == 0) return
        val scale = minOf(width / w, height / h) * zoom
        // The picture can be dragged only as far as its edges; a side that fits the screen stays centred.
        val maxX = maxOf(0f, (w * scale - width) / 2); val maxY = maxOf(0f, (h * scale - height) / 2)
        panX = panX.coerceIn(-maxX, maxX); panY = panY.coerceIn(-maxY, maxY)
        imageMatrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate((width - w * scale) / 2 + panX, (height - h * scale) / 2 + panY)
        }
    }

    override fun setImageBitmap(bitmap: Bitmap?) { super.setImageBitmap(bitmap); zoom = 1f; panX = 0f; panY = 0f; place() }
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        place()
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        pinch.onTouchEvent(event)
        if (!pinch.isInProgress) gestures.onTouchEvent(event)
        return true
    }

    private companion object {
        const val MAX_ZOOM = 5f
        const val DOUBLE_TAP_ZOOM = 2.5f
    }
}
