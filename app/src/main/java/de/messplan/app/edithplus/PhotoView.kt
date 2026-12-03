package de.messplan.app.edithplus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View

internal class PhotoView(context: Context, private val photo: Bitmap) : View(context) {
    private val transform = Matrix()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var fitScale = 1f
    private var scale = 1f
    private var left = 0f
    private var top = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var wasMultitouch = false
    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoom(detector.scaleFactor, detector.focusX, detector.focusY)
            return true
        }
    })

    init {
        contentDescription = "Instrument script window photo"
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawBitmap(photo, transform, paint)
    }

    override fun onSizeChanged(width: Int, height: Int, previousWidth: Int, previousHeight: Int) {
        super.onSizeChanged(width, height, previousWidth, previousHeight)
        if (width <= 0 || height <= 0) return
        fitScale = minOf(width.toFloat() / photo.width, height.toFloat() / photo.height)
        scale = fitScale
        positionImage()
    }

    fun zoomBy(factor: Float) = zoom(factor, width / 2f, height / 2f)

    private fun zoom(factor: Float, focusX: Float, focusY: Float) {
        val next = (scale * factor).coerceIn(fitScale, fitScale * 5)
        val ratio = next / scale
        left = focusX - (focusX - left) * ratio
        top = focusY - (focusY - top) * ratio
        scale = next
        positionImage()
    }

    private fun positionImage() {
        left = pinOffset(left, width, photo.width * scale)
        top = pinOffset(top, height, photo.height * scale)
        transform.setScale(scale, scale)
        transform.postTranslate(left, top)
        invalidate()
    }

    private fun pinOffset(offset: Float, viewport: Int, imageSize: Float): Float =
        if (imageSize <= viewport) (viewport - imageSize) / 2f else offset.coerceIn(viewport - imageSize, 0f)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        pinch.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_MOVE && event.pointerCount == 1 && !wasMultitouch) {
            left += event.x - lastX
            top += event.y - lastY
            positionImage()
        }
        if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
        wasMultitouch = event.pointerCount > 1
        lastX = event.x
        lastY = event.y
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
