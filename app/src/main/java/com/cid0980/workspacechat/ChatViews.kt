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
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView

// Small drawn pieces of the chat screen. Every icon is a shape, so nothing depends on a font glyph.

internal class IconDrawable(private val kind: Kind, color: Int, private val stroke: Float) : Drawable() {
    enum class Kind { SEND, PLUS, CLOSE, MENU, UP, DOWN, SEARCH }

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
