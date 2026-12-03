package de.messplan.app.edithplus.recognition

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Build
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import kotlin.math.abs

object PhotoRecognizer {
    /**
     * Reads an EXIF-oriented photo using the bundled Latin recognizer. An empty result means that
     * the screen supplied too little evidence. Only a leading candidate can be confident.
     */
    suspend fun recognize(bitmap: Bitmap, scripts: Map<String, List<String>>): List<PhotoMatch> =
        withContext(Dispatchers.Default) {
            if (scripts.isEmpty()) return@withContext emptyList()
            val resized = fitBitmap(bitmap, 2300)
            // Canvas and pixel access need a software bitmap even for imports decoded by ImageDecoder.
            val image = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                resized.config == Bitmap.Config.HARDWARE
            ) {
                requireNotNull(resized.copy(Bitmap.Config.ARGB_8888, false)).also {
                    if (resized !== bitmap) resized.recycle()
                }
            } else resized
            val reader = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            try {
                var best = scan(reader, image, scripts)
                // EXIF normally settles orientation. Retry sideways or upside-down files only when
                // the initial pass did not read an identifiable script.
                if (!best.isReadable) {
                    for (angle in listOf(90f, 270f, 180f)) {
                        currentCoroutineContext().ensureActive()
                        val rotated = rotate(image, angle)
                        val candidate = try {
                            scan(reader, rotated, scripts)
                        } finally {
                            rotated.recycle()
                        }
                        if (candidate.isReadable) {
                            best = candidate
                            break
                        }
                        if (candidate.evidence > best.evidence) best = candidate
                    }
                }
                best.matches
            } finally {
                reader.close()
                if (image !== bitmap) image.recycle()
            }
        }

    private suspend fun scan(
        reader: TextRecognizer,
        image: Bitmap,
        scripts: Map<String, List<String>>,
    ): Scan {
        val detected = ColoredBands.detect(image)
        val tilt = detected.tilt
        val straight = if (abs(tilt) >= 1.2f) rotate(image, -tilt) else image
        try {
            val bands = if (straight === image) detected.bars else ColoredBands.detect(straight).bars
            val rows = reader.read(straight)
            val readings = bands.map { band ->
                currentCoroutineContext().ensureActive()
                val crop = band.textCrop(straight)
                val cropped = try {
                    reader.read(crop).sortedBy { it.left }.map { it.text }
                } finally {
                    crop.recycle()
                }
                val joined = cropped.takeIf { it.size in 2..6 }?.joinToString(" ")
                BandReading(band, cropped + listOfNotNull(joined))
            }
            val direct = matchRows(rows, readings, straight.width, scripts)
            if (direct.matches.firstOrNull()?.confident == true) return direct
            val reference = readings.firstOrNull {
                it.text.any(ScriptPhotoMatcher::looksLikeCommand)
            }?.band ?: bands.firstOrNull { it.right - it.left > straight.width * 0.65f }
            if (reference == null) return direct
            val region = enhanceScriptRegion(straight, reference)
            val additional = try {
                reader.read(region.bitmap).map {
                    it.copy(left = it.left + region.left, center = it.center + region.top)
                }
            } finally {
                region.bitmap.recycle()
            }
            val refined = matchRows(additional + rows, readings, straight.width, scripts)
            return if (refined.evidence >= direct.evidence || refined.matches.firstOrNull()?.confident == true) {
                refined
            } else direct
        } finally {
            if (straight !== image) straight.recycle()
        }
    }

    private fun matchRows(
        rows: List<OcrRow>,
        readings: List<BandReading>,
        width: Int,
        scripts: Map<String, List<String>>,
    ): Scan {
        val commands = commandColumn(rows, width)
        val pitch = linePitch(commands)
        val first = commands.firstOrNull()
        val titles = rows.filter { row ->
            (first == null || row.center < first.center - first.height * 0.6) &&
                ScriptPhotoMatcher.looksLikeTitle(row.text)
        }.map { it.text }.toMutableList()
        val highlighted = mutableListOf<PhotoAnchor>()
        for ((band, cropTexts) in readings) {
            val onBand = rows.filter { nearBand(it, band) }
            val texts = (cropTexts + onBand.map { it.text }).distinct()
            val active = texts.filter(ScriptPhotoMatcher::looksLikeCommand)
            val center = band.yAt(first?.left ?: band.left)
            if (active.isEmpty() && (first == null || center < first.center - first.height)) {
                val title = texts.filter(ScriptPhotoMatcher::looksLikeTitle)
                // A colored title can still help rank scripts when the extension is clipped.
                titles += title.ifEmpty { texts.filterNot(ScriptPhotoMatcher::looksLikeCommand) }
                continue
            }

            val sourceRow = onBand.firstOrNull { it in commands }
            val anchor = collectContext(sourceRow?.center ?: center, active, commands, pitch, true)
            if (active.isNotEmpty() || (anchor.before.isNotEmpty() && anchor.after.isNotEmpty())) {
                highlighted += anchor
            }
        }
        val distinctTitles = titles.distinct()
        val direct = ScriptPhotoMatcher.match(scripts, distinctTitles, highlighted)
        val matches = direct.ifEmpty {
            val visibleRows = commands.take(16).map { row ->
                collectContext(row.center, listOf(row.text), commands, pitch, false)
            }
            ScriptPhotoMatcher.match(scripts, distinctTitles, visibleRows)
        }
        return Scan(matches, commands.size, distinctTitles.isNotEmpty())
    }

    private fun commandColumn(rows: List<OcrRow>, width: Int): List<OcrRow> {
        val commands = rows.filter {
            it.height >= 5 && ScriptPhotoMatcher.looksLikeCommand(it.text)
        }
        val columnTolerance = width * .085f
        val representative = commands.maxWithOrNull(
            compareBy<OcrRow> { row ->
                commands.count { abs(it.left - row.left) <= columnTolerance }
            }.thenByDescending { it.left },
        ) ?: return emptyList()
        val column = commands.filter { abs(it.left - representative.left) <= columnTolerance }
            .sortedBy { it.center }
        val distinctRows = mutableListOf<OcrRow>()
        column.forEach { row ->
            val previous = distinctRows.lastOrNull()
            if (previous == null || row.center - previous.center > minOf(row.height, previous.height) * 0.52f) {
                distinctRows += row
            } else if (row.left < previous.left) {
                distinctRows[distinctRows.lastIndex] = row
            }
        }
        return distinctRows
    }

    private fun linePitch(commands: List<OcrRow>): Float? {
        if (commands.size < 3) return null
        val heights = commands.map { it.height }.sorted()
        val typicalHeight = heights[heights.size / 2]
        val gaps = commands.zipWithNext { a, b -> b.center - a.center }
            .filter { it >= typicalHeight * 0.9f && it <= typicalHeight * 2.0f }
            .sorted()
        return gaps.getOrNull(gaps.size / 2)
    }

    private fun collectContext(
        center: Float,
        texts: List<String>,
        rows: List<OcrRow>,
        pitch: Float?,
        highlighted: Boolean,
    ): PhotoAnchor {
        val neighbors = rows.filter { row ->
            val distance = abs(row.center - center)
            distance > row.height * 0.68f && (pitch == null || distance / pitch <= 22)
        }
        fun visible(row: OcrRow) =
            VisibleCommand(row.text, pitch?.let { abs(row.center - center).toDouble() / it })
        return PhotoAnchor(
            texts,
            neighbors.asReversed().filter { it.center < center }.take(7).map(::visible),
            neighbors.filter { it.center > center }.take(7).map(::visible),
            highlighted,
        )
    }

    private fun nearBand(row: OcrRow, band: ColoredBand): Boolean =
        row.left >= band.left - 10 && row.left < band.right &&
            abs(row.center - band.yAt(row.left)) <= band.height * 0.64f

    private fun rotate(image: Bitmap, angle: Float): Bitmap = Bitmap.createBitmap(
        image, 0, 0, image.width, image.height, Matrix().apply { setRotate(angle) }, true,
    )

    private suspend fun TextRecognizer.read(image: Bitmap): List<OcrRow> {
        // Keep the bitmap alive until the ML Kit task completes, including when a retake cancels it.
        val result = suspendCoroutine<Text> { continuation ->
            process(InputImage.fromBitmap(image, 0)).addOnCompleteListener({ run -> run.run() }) { task ->
                if (task.isSuccessful) continuation.resume(task.result)
                else continuation.resumeWithException(task.exception ?: IllegalStateException("Text recognition stopped"))
            }
        }
        currentCoroutineContext().ensureActive()
        return result.textBlocks.flatMap { block ->
            block.lines.mapNotNull { line ->
                val rect = line.boundingBox ?: return@mapNotNull null
                val corners = line.cornerPoints
                val topLeft = corners?.getOrNull(0)
                val topRight = corners?.getOrNull(1)
                val bottomLeft = corners?.getOrNull(3)
                if (topLeft != null && topRight != null &&
                    topRight.x - topLeft.x <= abs(topRight.y - topLeft.y)
                ) return@mapNotNull null
                OcrRow(
                    line.text,
                    topLeft?.x?.toFloat() ?: rect.left.toFloat(),
                    if (topLeft != null && bottomLeft != null) (topLeft.y + bottomLeft.y) / 2f
                    else rect.exactCenterY(),
                    if (topLeft != null && bottomLeft != null) abs(bottomLeft.y - topLeft.y)
                    else rect.height(),
                )
            }
        }
    }

    private data class OcrRow(val text: String, val left: Float, val center: Float, val height: Int)
    private data class BandReading(val band: ColoredBand, val text: List<String>)

    private data class Scan(val matches: List<PhotoMatch>, val commands: Int, val hasTitle: Boolean) {
        val evidence get() = (matches.firstOrNull()?.score ?: 0.0) + commands * 0.015
        val isReadable get() = commands >= 3 || (commands > 0 && hasTitle && matches.isNotEmpty())
    }
}
