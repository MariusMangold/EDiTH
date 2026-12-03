package de.messplan.app.edithplus.recognition

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import kotlin.math.atan
import kotlin.math.roundToInt

internal data class ColoredBand(
    val left: Float,
    val right: Float,
    val center: Float,
    val slope: Float,
    val height: Float,
) {
    fun yAt(x: Float): Float = center + slope * (x - (left + right) / 2)

    fun textCrop(image: Bitmap): Bitmap {
        val padding = (height * 0.3f).roundToInt().coerceAtLeast(5)
        val width = (right - left).roundToInt().coerceAtLeast(1)
        val innerHeight = height.roundToInt().coerceAtLeast(1)
        val crop = Bitmap.createBitmap(width + 2 * padding, innerHeight + 2 * padding, Bitmap.Config.ARGB_8888)
        val positioning = Matrix().apply {
            setTranslate(-left, -yAt(left))
            postSkew(0f, -slope)
            postTranslate(padding.toFloat(), padding + innerHeight / 2f)
        }
        // Convert the light lettering on a dark bar to dark lettering on a light background.
        val contrast = floatArrayOf(
            -.50f, -.98f, -.17f, 0f, 315f,
            -.50f, -.98f, -.17f, 0f, 315f,
            -.50f, -.98f, -.17f, 0f, 315f,
            0f, 0f, 0f, 1f, 0f,
        )
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(contrast)
        }
        Canvas(crop).apply {
            drawColor(Color.WHITE)
            clipRect(padding, padding, padding + width, padding + innerHeight)
            drawBitmap(image, positioning, paint)
        }
        return crop
    }
}

internal data class DetectedBands(val bars: List<ColoredBand>) {
    val tilt: Float
        get() {
            val band = bars.maxByOrNull { (it.right - it.left) / it.height } ?: return 0f
            return Math.toDegrees(atan(band.slope).toDouble()).toFloat()
        }
}

internal object ColoredBands {
    private const val DETECTION_SIZE = 420

    fun detect(image: Bitmap): DetectedBands {
        val sample = fitBitmap(image, DETECTION_SIZE)
        try {
            val width = sample.width
            val height = sample.height
            val pixels = IntArray(width * height)
            sample.getPixels(pixels, 0, width, 0, 0, width, height)
            val saturated = BooleanArray(pixels.size) { isDarkColor(pixels[it]) }
            val points = saturated.indices.filter { saturated[it] }
            if (points.size < width) return DetectedBands(emptyList())

            val offset = width / 4
            // Project color onto horizontal lines at several angles, so an oblique bar stays together.
            val best = (-16..16).map { angle ->
                val slope = (angle * 0.018f)
                val projection = IntArray(height + 2 * offset)
                points.forEach { point ->
                    val x = point % width
                    val y = point / width
                    val projected = (y - slope * (x - width / 2f)).roundToInt() + offset
                    projection[projected]++
                }
                Projection(slope, projection)
            }.maxByOrNull { candidate ->
                candidate.rows.sumOf { count -> if (count > width * 0.27) count.toLong() * count else 0L }
            } ?: return DetectedBands(emptyList())

            val bands = mutableListOf<ColoredBand>()
            var start = -1
            for (row in 0..best.rows.size) {
                if (best.rows.getOrElse(row) { 0 } >= width * 0.27) {
                    if (start < 0) start = row
                } else if (start >= 0) {
                    val thickness = row - start
                    if (thickness >= 2 && thickness < height * 0.085 && thickness < width * 0.14) {
                        refine(saturated, width, height, start - offset, row - offset, best.slope)?.let { band ->
                            val sx = image.width.toFloat() / width
                            val sy = image.height.toFloat() / height
                            bands += ColoredBand(band.left * sx, band.right * sx, band.center * sy,
                                band.slope * sy / sx, band.height * sy)
                        }
                    }
                    start = -1
                }
            }
            return DetectedBands(bands.sortedByDescending { (it.right - it.left) / it.height }.take(5))
        } finally {
            if (sample !== image) sample.recycle()
        }
    }

    private fun refine(
        saturated: BooleanArray,
        width: Int,
        height: Int,
        start: Int,
        end: Int,
        slope: Float,
    ): ColoredBand? {
        val columns = (0 until width).mapNotNull { x ->
            val shift = (slope * (x - width / 2f)).roundToInt()
            val top = (start + shift - 2).coerceIn(0, height - 1)
            val bottom = (end + shift + 2).coerceIn(top, height - 1)
            var first = -1
            var last = -1
            var count = 0
            for (y in top..bottom) {
                if (saturated[y * width + x]) {
                    if (first < 0) first = y
                    last = y
                    count++
                }
            }
            if (count < ((end - start) * 0.55).coerceAtLeast(1.0)) null
            else Column(x, (first + last) / 2.0, last - first + 1)
        }
        if (columns.size < width * 0.28) return null
        val left = columns[(columns.size * 0.02).toInt()].x
        val right = columns[(columns.size * 0.98).toInt()].x + 1
        if (columns.size < (right - left) * 0.72) return null
        val meanX = columns.map { it.x }.average()
        val meanY = columns.map { it.center }.average()
        val sumX = columns.sumOf { (it.x - meanX) * (it.x - meanX) }
        val corrected = columns.sumOf { (it.x - meanX) * (it.center - meanY) } / sumX
        val center = meanY + corrected * ((left + right) / 2.0 - meanX)
        val thickness = columns.map { it.height }.sorted()[columns.size / 2]
        // Recover a small left margin for glyphs whose pixels interrupt the colored background.
        val margin = (width * 0.02).roundToInt()
        return ColoredBand(
            (left - margin).coerceAtLeast(0).toFloat(),
            (right + margin).coerceAtMost(width).toFloat(),
            center.toFloat(),
            corrected.toFloat(),
            thickness.toFloat(),
        )
    }

    private fun isDarkColor(pixel: Int): Boolean {
        val red = Color.red(pixel)
        val green = Color.green(pixel)
        val blue = Color.blue(pixel)
        val high = maxOf(red, green, blue)
        val low = minOf(red, green, blue)
        return high - low >= 27 && green < 143 && high >= 32 && high < 220
    }

    private data class Projection(val slope: Float, val rows: IntArray)
    private data class Column(val x: Int, val center: Double, val height: Int)
}

internal fun fitBitmap(bitmap: Bitmap, maxSide: Int): Bitmap {
    val largest = maxOf(bitmap.width, bitmap.height)
    if (largest <= maxSide) return bitmap
    val scale = maxSide.toFloat() / largest
    return Bitmap.createScaledBitmap(
        bitmap,
        (bitmap.width * scale).roundToInt().coerceAtLeast(1),
        (bitmap.height * scale).roundToInt().coerceAtLeast(1),
        true,
    )
}

internal data class ScriptRegion(val bitmap: Bitmap, val left: Int, val top: Int)

internal fun enhanceScriptRegion(image: Bitmap, band: ColoredBand): ScriptRegion {
    val left = (band.left - band.height * 0.45f).roundToInt().coerceIn(0, image.width - 1)
    val right = (band.left + (band.right - band.left) * 0.59f).roundToInt().coerceIn(left + 1, image.width)
    val top = (band.center - 13 * band.height).roundToInt().coerceIn(0, image.height - 1)
    val bottom = (band.center + 21 * band.height).roundToInt().coerceIn(top + 1, image.height)
    val width = right - left
    val height = bottom - top
    val pixels = IntArray(width * height)
    image.getPixels(pixels, 0, width, left, top, width, height)
    val grayscale = IntArray(pixels.size) { index ->
        val color = pixels[index]
        (77 * Color.red(color) + 150 * Color.green(color) + 29 * Color.blue(color)) / 256
    }
    val background = grayscale.filterIndexed { index, _ ->
        index % (width + 1) == 0
    }.sorted().let { it[it.size / 2] }
    val midpoint = (background - 35).coerceIn(100, 158)
    // Smooth the monitor pixel grid before increasing contrast on the dark script text.
    for (y in 1 until height - 1) {
        for (x in 1 until width - 1) {
            val index = y * width + x
            var sum = 0
            for (row in -1..1) {
                val neighbor = index + row * width
                sum += grayscale[neighbor - 1] + grayscale[neighbor] + grayscale[neighbor + 1]
            }
            val shade = (128 + (sum / 9 - midpoint) * 4).coerceIn(0, 255)
            pixels[index] = Color.rgb(shade, shade, shade)
        }
    }
    return ScriptRegion(Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888), left, top)
}
