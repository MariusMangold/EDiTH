package de.messplan.app.edithplus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.AtomicFile
import androidx.exifinterface.media.ExifInterface
import de.messplan.app.edithplus.engine.HistoricalProfiles
import de.messplan.app.edithplus.engine.ScriptCatalog
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.text.SimpleDateFormat
import java.util.Locale

object AppFiles {
    private const val MAX_FILES = 1024
    private const val MAX_BYTES = 16 * 1024 * 1024
    private const val MAX_SIDE = 4096
    private const val CATALOG_VERSION = 1
    private var bundledProfiles: HistoricalProfiles? = null

    @Synchronized
    fun loadTimingProfiles(context: Context): HistoricalProfiles =
        bundledProfiles ?: context.assets.open("timing-profiles.tsv").bufferedReader(Charsets.UTF_8).use {
            HistoricalProfiles.read(it)
        }.also { bundledProfiles = it }

    private fun savedCatalog(context: Context) = AtomicFile(File(context.noBackupFilesDir, "edithplus-scripts-v1.dat"))

    @Synchronized
    fun loadCatalog(context: Context): ScriptCatalog {
        val saved = savedCatalog(context)
        val input = try { saved.openRead() } catch (_: java.io.FileNotFoundException) { null }
        if (input != null) {
            return DataInputStream(input.buffered()).use { data ->
                require(data.readInt() == CATALOG_VERSION) { "Unrecognized script catalog version." }
                val count = data.readInt()
                require(count in 1..MAX_FILES) { "The saved script catalog is damaged." }
                var budget = MAX_BYTES
                val sources = LinkedHashMap<String, String>(count)
                repeat(count) {
                    val name = data.readUTF()
                    val size = data.readInt()
                    require(size in 0..budget) { "The saved script catalog is damaged." }
                    budget -= size
                    sources[name] = decodeScript(ByteArray(size).also(data::readFully))
                }
                ScriptCatalog(sources)
            }
        }
        val names = context.assets.list("scripts").orEmpty().filter { it.endsWith(".s54", true) }
        check(names.isNotEmpty()) { "The bundled scripts are unavailable." }
        return ScriptCatalog(names.associateWith { name ->
            context.assets.open("scripts/$name").use { decodeScript(it.readBytes()) }
        })
    }

    @Synchronized
    fun importCatalog(context: Context, tree: Uri): ScriptCatalog {
        val resolver = context.contentResolver
        val parent = DocumentsContract.getTreeDocumentId(tree)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        val files = linkedMapOf<String, ByteArray>()
        val keys = mutableSetOf<String>()
        var budget = MAX_BYTES
        val cursor = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            resolver.query(children, columns, null, null)
        } else {
            resolver.query(children, columns, null, null, null)
        })
            ?: throw IOException("Could not read the selected folder.")
        cursor.use {
            while (it.moveToNext()) {
                val name = it.getString(1) ?: continue
                if (!name.endsWith(".s54", true) || it.getString(2) == Document.MIME_TYPE_DIR) continue
                require(files.size < MAX_FILES && name.length <= 255) { "The selected export is too large." }
                require(keys.add(name.lowercase(Locale.ROOT))) { "Duplicate script filename: $name" }
                val uri = DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0))
                val bytes = stream(context, uri).use { source ->
                    val out = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    while (true) {
                        val read = source.read(chunk)
                        if (read < 0) break
                        require(read <= budget) { "The selected scripts exceed 16 MB." }
                        budget -= read
                        out.write(chunk, 0, read)
                    }
                    out.toByteArray()
                }
                files[name] = bytes
            }
            if (it.extras.getBoolean(DocumentsContract.EXTRA_LOADING, false)) {
                throw IOException("The folder is still loading. Try the import again.")
            }
        }
        require(files.isNotEmpty()) { "Choose the folder containing the .s54 files." }
        val catalog = ScriptCatalog(files.mapValues { decodeScript(it.value) })
        val saved = savedCatalog(context)
        val output = saved.startWrite()
        try {
            val data = DataOutputStream(output.buffered())
            data.writeInt(CATALOG_VERSION)
            data.writeInt(files.size)
            for ((name, bytes) in files) {
                data.writeUTF(name)
                data.writeInt(bytes.size)
                data.write(bytes)
            }
            data.flush()
            saved.finishWrite(output)
        } catch (error: Throwable) {
            saved.failWrite(output)
            throw error
        }
        return catalog
    }

    private fun decodeScript(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        bytes.toString(charset("windows-1252"))
    }

    private fun stream(context: Context, uri: Uri): InputStream =
        context.contentResolver.openInputStream(uri) ?: throw IOException("Could not open this file.")

    fun loadPhoto(context: Context, uri: Uri): Bitmap = decodePhoto { stream(context, uri) }

    fun loadExample(context: Context): Bitmap = decodePhoto { context.assets.open("example.jpg") }

    // EXIF dates without an explicit UTC offset are treated as local instrument time.
    fun photoCaptureTime(context: Context, uri: Uri): Long? = runCatching {
        val exif = stream(context, uri).use { ExifInterface(it) }
        val time = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: return null
        val offset = exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL)
        val hasOffset = offset?.matches(Regex("[+-]\\d{2}:\\d{2}")) == true
        val pattern = if (hasOffset) "yyyy:MM:dd HH:mm:ssZ" else "yyyy:MM:dd HH:mm:ss"
        val text = if (hasOffset) time + offset!!.replace(":", "") else time
        SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }.parse(text)?.time
    }.getOrNull()

    private fun decodePhoto(open: () -> InputStream): Bitmap {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it, null, options) }
        require(options.outWidth > 0 && options.outHeight > 0) { "Could not decode this image." }
        options.inJustDecodeBounds = false
        var sample = 1
        while (maxOf(options.outWidth, options.outHeight) / sample > MAX_SIDE) sample *= 2
        options.inSampleSize = sample
        val orientation = open().use { input ->
            try { ExifInterface(input).let { it.isFlipped to it.rotationDegrees } }
            catch (_: IOException) { false to 0 }
        }
        val original = open().use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IOException("Could not decode this image.")
        if (!orientation.first && orientation.second == 0) return original
        val matrix = Matrix().apply {
            if (orientation.first) postScale(-1f, 1f)
            postRotate(orientation.second.toFloat())
        }
        val rotated = Bitmap.createBitmap(original, 0, 0, original.width, original.height, matrix, true)
        if (rotated !== original) original.recycle()
        return rotated
    }
}
