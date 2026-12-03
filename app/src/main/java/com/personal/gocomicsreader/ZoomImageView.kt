package com.personal.gocomicsreader

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.OverScroller
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * ImageView with pinch-zoom, pan, fling, and double-tap zoom.
 * At its base zoom the image fills the view's width and is centred vertically.
 * When not zoomed in, a horizontal swipe calls [onSwipe] (+1 = next, -1 = previous),
 * and a single tap calls [onTap].
 */
class ZoomImageView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : ImageView(context, attrs) {

    var onSwipe: ((direction: Int) -> Unit)? = null
    var onTap: (() -> Unit)? = null

    private val drawMatrix = Matrix()
    private val values = FloatArray(9)
    private var baseScale = 1f            // scale that fits the width (or whole image if taller than view)
    private val maxZoom = 6f              // relative to baseScale
    private val scroller = OverScroller(context)
    private var animator: ValueAnimator? = null

    init {
        scaleType = ScaleType.MATRIX
    }

    fun setComic(bitmap: Bitmap?) {
        animator?.cancel()
        scroller.forceFinished(true)
        setImageBitmap(bitmap)
        post { resetZoom() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        resetZoom()
    }

    private fun imageWidth() = drawable?.intrinsicWidth?.toFloat() ?: 0f
    private fun imageHeight() = drawable?.intrinsicHeight?.toFloat() ?: 0f

    fun resetZoom() {
        val iw = imageWidth(); val ih = imageHeight()
        if (iw <= 0 || ih <= 0 || width == 0 || height == 0) return
        val fitWidth = width / iw
        val fitAll = min(width / iw, height / ih)
        // Fill the width (strips are wide); only shrink further if the image would be taller than the screen.
        baseScale = if (ih * fitWidth > height) fitAll else fitWidth
        drawMatrix.reset()
        drawMatrix.setScale(baseScale, baseScale)
        drawMatrix.postTranslate((width - iw * baseScale) / 2f, (height - ih * baseScale) / 2f)
        imageMatrix = drawMatrix
    }

    private fun currentScale(): Float {
        drawMatrix.getValues(values); return values[Matrix.MSCALE_X]
    }

    fun isZoomed() = currentScale() > baseScale * 1.02f

    private fun displayRect(m: Matrix = drawMatrix): RectF {
        val r = RectF(0f, 0f, imageWidth(), imageHeight()); m.mapRect(r); return r
    }

    /** Keep the image inside the view: centred when smaller than the view, edges clamped otherwise. */
    private fun fixTranslation() {
        val r = displayRect()
        var dx = 0f; var dy = 0f
        dx = when {
            r.width() <= width -> (width - r.width()) / 2f - r.left
            r.left > 0 -> -r.left
            r.right < width -> width - r.right
            else -> 0f
        }
        dy = when {
            r.height() <= height -> (height - r.height()) / 2f - r.top
            r.top > 0 -> -r.top
            r.bottom < height -> height - r.bottom
            else -> 0f
        }
        drawMatrix.postTranslate(dx, dy)
    }

    private fun zoomTo(target: Float, fx: Float, fy: Float) {
        animator?.cancel()
        val start = currentScale()
        animator = ValueAnimator.ofFloat(start, target).apply {
            duration = 220
            interpolator = DecelerateInterpolator()
            var last = start
            addUpdateListener {
                val s = it.animatedValue as Float
                drawMatrix.postScale(s / last, s / last, fx, fy)
                last = s
                fixTranslation()
                imageMatrix = drawMatrix
            }
            start()
        }
    }

    private val scaleDetector = ScaleGestureDetector(context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val s = currentScale()
                val f = (s * d.scaleFactor).coerceIn(baseScale * 0.8f, baseScale * maxZoom) / s
                drawMatrix.postScale(f, f, d.focusX, d.focusY)
                fixTranslation()
                imageMatrix = drawMatrix
                return true
            }

            override fun onScaleEnd(d: ScaleGestureDetector) {
                if (currentScale() < baseScale) zoomTo(baseScale, width / 2f, height / 2f)
            }
        })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            scroller.forceFinished(true); return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            onTap?.invoke(); return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (isZoomed()) {
                zoomTo(baseScale, e.x, e.y)
            } else {
                // Zoom so the strip fills the screen height (good for reading panels), at least 2.5x.
                val fillHeight = height / imageHeight()
                zoomTo(max(baseScale * 2.5f, min(fillHeight, baseScale * maxZoom)), e.x, e.y)
            }
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (scaleDetector.isInProgress) return false
            drawMatrix.postTranslate(-dx, -dy)
            fixTranslation()
            imageMatrix = drawMatrix
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (e1 == null) return false
            if (!isZoomed()) {
                val dx = e2.x - e1.x; val dy = e2.y - e1.y
                if (abs(dx) > 120 && abs(dx) > abs(dy) * 1.5f && abs(vx) > 600) {
                    onSwipe?.invoke(if (dx < 0) +1 else -1)
                    return true
                }
                return false
            }
            val r = displayRect()
            scroller.fling(
                0, 0, vx.toInt(), vy.toInt(),
                min(0, (width - r.right).toInt()), max(0, -r.left.toInt()),
                min(0, (height - r.bottom).toInt()), max(0, -r.top.toInt())
            )
            lastFlingX = 0; lastFlingY = 0
            postOnAnimation(flingRunnable)
            return true
        }
    })

    private var lastFlingX = 0
    private var lastFlingY = 0
    private val flingRunnable = object : Runnable {
        override fun run() {
            if (!scroller.computeScrollOffset()) return
            val x = scroller.currX; val y = scroller.currY
            drawMatrix.postTranslate((x - lastFlingX).toFloat(), (y - lastFlingY).toFloat())
            lastFlingX = x; lastFlingY = y
            fixTranslation()
            imageMatrix = drawMatrix
            postOnAnimation(this)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (drawable == null) return super.onTouchEvent(event)
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN || isZoomed()) {
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        return true
    }
}
