package de.messplan.app.edithplus

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.AlarmClock
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import de.messplan.app.R
import de.messplan.app.edithplus.recognition.PhotoMatch
import de.messplan.app.edithplus.recognition.PhotoRecognizer
import de.messplan.app.edithplus.engine.HistoricalAssessment
import de.messplan.app.edithplus.engine.HistoricalEstimator
import de.messplan.app.edithplus.engine.HistoricalProfiles
import de.messplan.app.edithplus.engine.MilestoneEstimate
import de.messplan.app.edithplus.engine.MilestoneState
import de.messplan.app.edithplus.engine.ParentLocation
import de.messplan.app.edithplus.engine.RunMilestone
import de.messplan.app.edithplus.engine.ScriptCatalog
import de.messplan.app.edithplus.engine.SplitGas
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

// The clock app accepts timers of up to 24 hours.
private const val MAX_TIMER_SECONDS = 86_400L

class EdithPlusActivity : ComponentActivity() {
    companion object {
        /** "Set into EDiTH" result: the estimated end, in epoch milliseconds rounded to the minute. */
        const val EXTRA_ESTIMATED_END = "de.messplan.app.edithplus.extra.ESTIMATED_END"

        /** "Set into EDiTH" result: when the photo was taken or the line selected, in epoch milliseconds. */
        const val EXTRA_OBSERVED_AT = "de.messplan.app.edithplus.extra.OBSERVED_AT"

        /** "Set into EDiTH" result: the script whose end was estimated. */
        const val EXTRA_SCRIPT = "de.messplan.app.edithplus.extra.SCRIPT"
    }

    private enum class Page {
        HOME, READING_PHOTO, MATCHES, SCRIPTS, LINES, CONFIRM, RESULT, CALLERS, SPLITS, PHOTO, IMPORTING, CATALOG_NOTES,
    }

    private enum class Origin { CAMERA, GALLERY, EXAMPLE }

    private data class Photo(
        val origin: Origin,
        val uri: Uri? = null,
        val cameraOpenedAt: Long = 0,
        val savedAt: Long = 0,
        val capturedAt: Long = 0,
        val retainedReadAccess: Boolean = false,
    )

    private data class Result(
        val selection: Selection,
        val notes: List<String>,
        val historical: HistoricalAssessment,
    )

    private data class Selection(
        val file: String,
        val line: Int,
        val caller: ParentLocation? = null,
        val splits: Map<SplitGas, Int> = emptyMap(),
    )

    private lateinit var ui: InstrumentUi
    private val scope = MainScope()
    private var work: Job? = null
    private var catalog: ScriptCatalog? = null
    private var historicalEstimator: HistoricalEstimator? = null
    private var page = Page.HOME
    private var scriptsBack = Page.HOME
    private var confirmBack = Page.LINES
    private var photoBack = Page.MATCHES
    private var photo: Photo? = null
    private var preview: Bitmap? = null
    private var cameraOpenedAt = 0L
    private var importUri: Uri? = null
    private var retainedImportAccess = false
    private var matches = emptyList<PhotoMatch>()
    private var file = ""
    private var line = 0
    private var selection: Selection? = null
    private var splitDraft: Map<SplitGas, Int> = emptyMap()
    private var selectionTime = 0L
    private var result: Result? = null
    private var resultScrollView: ScrollView? = null
    private var scriptQuery = ""
    private var lineQuery = ""
    private var notice: String? = null
    private var catalogError = false

    private val takePhoto = registerForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val openedAt = cameraOpenedAt
        cameraOpenedAt = 0
        if (saved && captureFile.isFile && captureFile.length() != 0L) {
            runCatching { FileProvider.getUriForFile(this, "$packageName.edithplus.photos", captureFile) }
                .onSuccess { uri ->
                    val savedAt = cameraTimeOrZero(captureFile.lastModified(), openedAt)
                    startPhoto(Photo(Origin.CAMERA, uri, cameraOpenedAt = openedAt, savedAt = savedAt))
                }
                .onFailure { showNotice("Could not open the camera photo. Try the camera again or open a saved photo.") }
        } else if (saved) {
            showNotice("The camera returned an empty photo. Try taking it again.")
        }
    }

    private val openPhoto = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            startPhoto(Photo(Origin.GALLERY, uri, retainedReadAccess = retainReadAccess(uri)))
        }
    }

    private val openExport = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            importUri = uri
            retainedImportAccess = retainReadAccess(uri)
            navigate(Page.IMPORTING)
            startWork { importScripts(uri) }
        }
    }

    private val captureFile: File
        get() = File(cacheDir, "photos/script-scan.jpg")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = InstrumentUi(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        // Like the planner: light icons over the dark header, dark icons over the light page.
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = true
        }
        savedInstanceState?.let(::restore)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (page == Page.HOME) {
                    finish()
                } else {
                    goBack()
                }
            }
        })
        render()
        startWork { resumePage() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("page", page.name)
        outState.putString("scriptsBack", scriptsBack.name)
        outState.putString("confirmBack", confirmBack.name)
        outState.putString("photoBack", photoBack.name)
        outState.putString("file", file)
        outState.putInt("line", line)
        selection?.let {
            outState.putString("selectedFile", it.file)
            outState.putInt("selectedLine", it.line)
            outState.putString("callerFile", it.caller?.file)
            outState.putInt("callerLine", it.caller?.line ?: 0)
            outState.putBundle("splits", splitState(it.splits))
        }
        outState.putBundle("splitDraft", splitState(splitDraft))
        outState.putLong("selectionTime", selectionTime)
        outState.putString("scriptQuery", scriptQuery)
        outState.putString("lineQuery", lineQuery)
        outState.putString("notice", notice)
        outState.putLong("cameraOpenedAt", cameraOpenedAt)
        outState.putString("importUri", importUri?.toString())
        outState.putBoolean("retainedImportAccess", retainedImportAccess)
        photo?.let {
            outState.putString("origin", it.origin.name)
            outState.putString("photoUri", it.uri?.toString())
            outState.putLong("photoCameraOpenedAt", it.cameraOpenedAt)
            outState.putLong("savedAt", it.savedAt)
            outState.putLong("capturedAt", it.capturedAt)
            outState.putBoolean("retainedPhotoAccess", it.retainedReadAccess)
        }
        outState.putParcelableArrayList("matches", ArrayList(matches.map {
            Bundle().apply {
                putString("file", it.file)
                putInt("line", it.line)
                putDouble("score", it.score)
                putBoolean("confident", it.confident)
            }
        }))
    }

    override fun onDestroy() {
        scope.cancel()
        if (isFinishing) {
            releasePhotoAccess()
            releaseImportAccess()
        }
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun restore(state: Bundle) {
        page = state.getString("page")?.let(Page::valueOf) ?: Page.HOME
        scriptsBack = state.getString("scriptsBack")?.let(Page::valueOf) ?: Page.HOME
        confirmBack = state.getString("confirmBack")?.let(Page::valueOf) ?: Page.LINES
        photoBack = state.getString("photoBack")?.let(Page::valueOf) ?: Page.MATCHES
        file = state.getString("file").orEmpty()
        line = state.getInt("line")
        selection = state.getString("selectedFile")?.let {
            val caller = state.getString("callerFile")?.let { name -> ParentLocation(name, state.getInt("callerLine")) }
            Selection(it, state.getInt("selectedLine"), caller, readSplitState(state.getBundle("splits")))
        }
        splitDraft = readSplitState(state.getBundle("splitDraft"))
        selectionTime = state.getLong("selectionTime")
        scriptQuery = state.getString("scriptQuery").orEmpty()
        lineQuery = state.getString("lineQuery").orEmpty()
        notice = state.getString("notice")
        cameraOpenedAt = state.getLong("cameraOpenedAt")
        importUri = state.getString("importUri")?.let(Uri::parse)
        retainedImportAccess = state.getBoolean("retainedImportAccess")
        photo = state.getString("origin")?.let {
            Photo(
                origin = Origin.valueOf(it),
                uri = state.getString("photoUri")?.let(Uri::parse),
                cameraOpenedAt = state.getLong("photoCameraOpenedAt"),
                savedAt = state.getLong("savedAt"),
                capturedAt = state.getLong("capturedAt"),
                retainedReadAccess = state.getBoolean("retainedPhotoAccess"),
            )
        }
        matches = state.getParcelableArrayList<Bundle>("matches").orEmpty().mapNotNull { item ->
            val name = item.getString("file") ?: return@mapNotNull null
            PhotoMatch(name, item.getInt("line"), item.getDouble("score"), item.getBoolean("confident"))
        }
    }

    private fun splitState(splits: Map<SplitGas, Int>) = Bundle().apply {
        splits.forEach { (gas, count) -> putInt(gas.name, count) }
    }

    private fun readSplitState(state: Bundle?): Map<SplitGas, Int> =
        SplitGas.entries.mapNotNull { gas ->
            if (state?.containsKey(gas.name) == true) gas to state.getInt(gas.name) else null
        }.toMap()

    private fun startWork(block: suspend () -> Unit) {
        work?.cancel()
        work = scope.launch { block() }
    }

    private suspend fun ensureCatalog(): Boolean {
        if (catalog != null) return true
        return try {
            catalog = withContext(Dispatchers.IO) { AppFiles.loadCatalog(applicationContext) }
            catalogError = false
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            catalogError = true
            page = Page.HOME
            showNotice("Could not load the script catalog. Try again.")
            false
        }
    }

    private suspend fun resumePage() {
        if (page == Page.IMPORTING) {
            importUri?.let { importScripts(it) } ?: navigate(Page.HOME)
            return
        }
        if (!ensureCatalog()) return
        when (page) {
            Page.READING_PHOTO -> analyzePhoto()
            Page.RESULT, Page.SPLITS -> computeEstimate()
            Page.PHOTO -> loadPreview()
            else -> render()
        }
    }

    private fun capture() {
        if (cameraOpenedAt > 0) return
        try {
            val destination = captureFile
            destination.parentFile?.mkdirs()
            if (destination.exists() && !destination.delete()) throw IOException("Camera cache is unavailable")
            val uri = FileProvider.getUriForFile(this, "$packageName.edithplus.photos", destination)
            cameraOpenedAt = System.currentTimeMillis()
            takePhoto.launch(uri)
        } catch (_: Exception) {
            cameraOpenedAt = 0
            showNotice("Could not open the camera. You can open a saved photo or select a line.")
        }
    }

    private fun cameraTimeOrZero(timestamp: Long, openedAt: Long): Long =
        timestamp.takeIf { openedAt > 0 && it in (openedAt - 1_000)..System.currentTimeMillis() } ?: 0

    private fun startPhoto(newPhoto: Photo) {
        releasePhotoAccess()
        photo = newPhoto
        preview = null
        matches = emptyList()
        notice = null
        navigate(Page.READING_PHOTO)
        startWork { analyzePhoto() }
    }

    private suspend fun analyzePhoto() {
        if (!ensureCatalog()) return
        val source = photo
        val scripts = catalog?.scripts.orEmpty()
        matches = try {
            val bitmap = readPhoto(source)
            preview = bitmap
            if (source?.uri != null && source.capturedAt == 0L) {
                val metadataTime = withContext(Dispatchers.IO) {
                    runCatching { AppFiles.photoCaptureTime(applicationContext, source.uri) }.getOrNull()
                } ?: 0L
                val capturedAt = if (source.origin == Origin.CAMERA) {
                    cameraTimeOrZero(metadataTime, source.cameraOpenedAt)
                } else {
                    metadataTime
                }
                photo = source.copy(capturedAt = capturedAt)
            }
            PhotoRecognizer.recognize(bitmap, scripts).filter { it.line in 1..(scripts[it.file]?.size ?: 0) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            notice = "Could not read the photo. Try another image or select the line manually."
            emptyList()
        }
        val best = matches.firstOrNull()
        if (best?.confident == true) {
            selection = Selection(best.file, best.line)
            selectionTime = 0
            result = null
            navigate(Page.RESULT)
            computeEstimate()
        } else {
            navigate(Page.MATCHES)
        }
    }

    private suspend fun readPhoto(source: Photo?) = withContext(Dispatchers.IO) {
        if (source?.origin == Origin.EXAMPLE) {
            AppFiles.loadExample(applicationContext)
        } else {
            AppFiles.loadPhoto(applicationContext, requireNotNull(source?.uri))
        }
    }

    private fun showPhoto() {
        photoBack = page
        navigate(Page.PHOTO)
        if (preview == null) startWork { loadPreview() }
    }

    private suspend fun loadPreview() {
        try {
            preview = readPhoto(photo)
            if (page == Page.PHOTO) render()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (page == Page.PHOTO) {
                notice = "Could not open the original photo."
                navigate(photoBack)
            }
        }
    }

    private suspend fun importScripts(uri: Uri) {
        try {
            val imported = withContext(Dispatchers.IO) { AppFiles.importCatalog(applicationContext, uri) }
            catalog = imported
            historicalEstimator = null
            catalogError = false
            notice = "Imported ${imported.scripts.size} scripts."
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            notice = "Could not import that folder. Choose an instrument export containing S54 files."
        }
        releaseImportAccess()
        importUri = null
        if (ensureCatalog()) navigate(Page.HOME)
    }

    private fun retainReadAccess(uri: Uri): Boolean = runCatching {
        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }.isSuccess

    private fun releasePhotoAccess() {
        val current = photo ?: return
        if (current.retainedReadAccess && current.uri != null) {
            releaseReadAccess(current.uri)
            photo = current.copy(retainedReadAccess = false)
        }
    }

    private fun releaseImportAccess() {
        if (retainedImportAccess) importUri?.let(::releaseReadAccess)
        retainedImportAccess = false
    }

    private fun releaseReadAccess(uri: Uri) {
        runCatching {
            contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun pickPhoto() {
        try {
            openPhoto.launch(arrayOf("image/*"))
        } catch (_: ActivityNotFoundException) {
            showNotice("The photo picker is unavailable. Use the camera or select a line.")
        }
    }

    private fun pickExport() {
        try {
            openExport.launch(null)
        } catch (_: ActivityNotFoundException) {
            showNotice("The folder picker is unavailable on this device.")
        }
    }

    private fun useLine() {
        selection = Selection(file, line)
        selectionTime = if (photo == null) System.currentTimeMillis() else 0
        evaluateSelection()
    }

    private fun evaluateSelection(restoreScrollY: Int = 0) {
        result = null
        navigate(Page.RESULT)
        startWork {
            computeEstimate()
            if (restoreScrollY > 0) resultScrollView?.let { view ->
                view.post { view.scrollTo(0, restoreScrollY) }
            }
        }
    }

    private fun jumpToLine(selected: Selection, number: Int) {
        if (number == selected.line) return
        val scrollY = resultScrollView?.scrollY ?: 0
        file = selected.file
        line = number
        selection = selected.copy(line = number)
        if (photo == null) selectionTime = System.currentTimeMillis()
        evaluateSelection(scrollY)
    }

    private suspend fun computeEstimate() {
        if (!ensureCatalog()) return
        val currentCatalog = requireNotNull(catalog)
        val selected = selection ?: return reset()
        try {
            val estimator = historicalEstimatorFor(currentCatalog)
            result = withContext(Dispatchers.Default) {
                val caller = selected.caller
                val estimate = if (caller == null) {
                    currentCatalog.estimate(selected.file, selected.line)
                } else {
                    currentCatalog.estimateFromChild(caller.file, caller.line, selected.file, selected.line)
                }
                val historical = estimator.estimate(
                    file = selected.file,
                    line = selected.line,
                    caller = caller,
                    minimumSeconds = estimate.minimumSeconds,
                    splitOverrides = selected.splits,
                )
                Result(selected, estimate.notes, historical)
            }
            render()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            notice = "Could not estimate completion from this line. Select another instruction."
            beginManual(if (photo == null) Page.HOME else Page.MATCHES, selected.file)
        }
    }

    private suspend fun historicalEstimatorFor(currentCatalog: ScriptCatalog): HistoricalEstimator {
        historicalEstimator?.let { return it }
        val profiles = withContext(Dispatchers.IO) {
            try {
                AppFiles.loadTimingProfiles(applicationContext)
            } catch (_: IOException) {
                HistoricalProfiles.EMPTY
            } catch (_: IllegalArgumentException) {
                HistoricalProfiles.EMPTY
            }
        }
        return withContext(Dispatchers.Default) { HistoricalEstimator(currentCatalog, profiles) }.also {
            historicalEstimator = it
        }
    }

    private fun editSplits() {
        splitDraft = selection?.splits.orEmpty()
        navigate(Page.SPLITS)
    }

    private fun applySplits(values: Map<SplitGas, Int>) {
        val selected = selection ?: return
        selection = selected.copy(splits = values)
        evaluateSelection()
    }

    private fun beginManual(returnTo: Page, preferredFile: String? = null) {
        scriptsBack = returnTo
        scriptQuery = ""
        if (preferredFile != null && catalog?.scripts?.containsKey(preferredFile) == true) {
            chooseScript(preferredFile)
        } else {
            navigate(Page.SCRIPTS)
        }
    }

    private fun chooseScript(name: String) {
        file = name
        lineQuery = ""
        navigate(Page.LINES)
    }

    private fun confirmLine(name: String, number: Int, returnTo: Page) {
        file = name
        line = number
        confirmBack = returnTo
        navigate(Page.CONFIRM)
    }

    private fun reset() {
        work?.cancel()
        releasePhotoAccess()
        photo = null
        preview = null
        matches = emptyList()
        selection = null
        splitDraft = emptyMap()
        result = null
        notice = null
        navigate(Page.HOME)
    }

    private fun goBack() {
        val previous = when (page) {
            Page.READING_PHOTO, Page.MATCHES, Page.CATALOG_NOTES -> Page.HOME
            Page.SCRIPTS -> scriptsBack
            Page.LINES -> Page.SCRIPTS
            Page.CONFIRM -> confirmBack
            Page.RESULT -> if (photo != null && matches.any { !it.confident }) Page.MATCHES else Page.HOME
            Page.CALLERS, Page.SPLITS -> Page.RESULT
            Page.PHOTO -> photoBack
            Page.IMPORTING, Page.HOME -> return
        }
        if (previous == Page.HOME) {
            reset()
        } else {
            navigate(previous)
            if (previous == Page.RESULT && result == null) startWork { computeEstimate() }
        }
    }

    private fun navigate(destination: Page) {
        currentFocus?.windowToken?.let {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(it, 0)
        }
        page = destination
        render()
    }

    private fun showNotice(message: String) {
        notice = message
        render()
    }

    private fun render() {
        resultScrollView = null
        val base = ui.column().apply {
            setBackgroundColor(ui.background)
            isFocusableInTouchMode = true
        }
        val header = toolbar()
        ui.add(base, header)
        val body = ui.column()
        base.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        // The dark header extends under the status bar, as the planner's status bar matches its header.
        ViewCompat.setOnApplyWindowInsetsListener(base) { _, windowInsets ->
            val bars = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            val keyboard = windowInsets.getInsets(WindowInsetsCompat.Type.ime())
            header.setPadding(
                bars.left + ui.dp(22), bars.top + ui.dp(10), bars.right + ui.dp(10), ui.dp(10),
            )
            (body.layoutParams as LinearLayout.LayoutParams)
                .setMargins(bars.left, 0, bars.right, maxOf(bars.bottom, keyboard.bottom))
            body.requestLayout()
            windowInsets
        }
        when {
            page == Page.IMPORTING -> busy(body, "Importing scripts…", "Reading the selected instrument export.")
            catalog == null && !catalogError -> busy(body, "Loading scripts…")
            else -> when (page) {
                Page.HOME -> staticPage(body, homePage())
                Page.READING_PHOTO -> busy(body, "Reading photo…", "Looking for the highlighted instruction.")
                Page.MATCHES -> staticPage(body, matchesPage())
                Page.SCRIPTS -> scriptsPage(body)
                Page.LINES -> linesPage(body)
                Page.CONFIRM -> staticPage(body, confirmationPage())
                Page.RESULT -> result?.let { resultScrollView = staticPage(body, resultPage(it)) } ?: busy(body, "Calculating time…")
                Page.CALLERS -> staticPage(body, callersPage())
                Page.SPLITS -> result?.let { staticPage(body, splitPage(it)) } ?: busy(body, "Loading split options…")
                Page.PHOTO -> preview?.let { photoPage(body, it) } ?: busy(body, "Opening photo…")
                Page.CATALOG_NOTES -> staticPage(body, catalogNotesPage())
                Page.IMPORTING -> Unit
            }
        }
        setContentView(base)
        base.requestFocus()
        ViewCompat.requestApplyInsets(base)
    }

    private fun toolbar() = ui.row().apply {
        setBackgroundColor(ui.ink)
        setPadding(ui.dp(22), ui.dp(10), ui.dp(10), ui.dp(10))
        minimumHeight = ui.dp(68)
        ui.weight(this, ui.text(getString(R.string.edith_plus), 24, ui.surface, bold = true))
        when (page) {
            Page.HOME -> addView(ui.headerButton("Back to planner", ::finish))
            Page.IMPORTING -> Unit
            Page.RESULT -> addView(ui.headerButton("New scan", ::reset))
            else -> addView(ui.headerButton("Back", ::goBack))
        }
    }

    private fun staticPage(body: LinearLayout, content: LinearLayout) = ui.scroll(content).also { scroll ->
        body.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun pageContent() = ui.column().apply { ui.padding(this, 16, 18) }

    private fun addNotice(target: LinearLayout) {
        notice?.let { message ->
            ui.add(target, ui.card().apply { ui.add(this, ui.text(message, 14, ui.amber)) }, 16)
        }
    }

    private fun busy(body: LinearLayout, title: String, subtitle: String? = null) {
        body.gravity = Gravity.CENTER
        ui.padding(body, 16, 20)
        body.addView(ProgressBar(this).apply {
            indeterminateTintList = ColorStateList.valueOf(ui.accent)
        }, LinearLayout.LayoutParams(ui.dp(36), ui.dp(36)))
        ui.add(body, ui.heading(title, 24).apply { gravity = Gravity.CENTER }, 18)
        subtitle?.let {
            ui.add(body, ui.text(it, 15, ui.muted).apply { gravity = Gravity.CENTER }, 8)
        }
    }

    private fun homePage() = pageContent().apply {
        ui.add(this, ui.heading("Time remaining"))
        ui.add(this, ui.text("Photograph the highlighted instruction in the instrument’s script window.", color = ui.muted), 10)
        addNotice(this)
        if (catalogError) {
            ui.add(this, ui.button("Retry loading", primary = true) {
                catalogError = false
                notice = null
                render()
                startWork { resumePage() }
            }, 20)
        } else {
            ui.add(this, ui.card().apply {
                ui.add(this, ui.button("Take photo", primary = true, action = ::capture))
                ui.add(this, ui.row().apply {
                    ui.weight(this, ui.button("Open photo", action = ::pickPhoto))
                    ui.weight(this, ui.button("Select line") { beginManual(Page.HOME) }, 8)
                }, 8)
                ui.add(this, ui.navigationButton("Try example photo") { startPhoto(Photo(Origin.EXAMPLE)) }, 8)
            }, 24)
        }
        ui.add(this, ui.card().apply {
            ui.add(this, ui.label("SCRIPT CATALOG"))
            catalog?.let { current ->
                ui.add(this, ui.text("${current.scripts.size} scripts on this device", 17, bold = true), 8)
                val notes = current.catalogNotes.size
                if (notes > 0) {
                    ui.add(this, ui.button("Catalog notes ($notes)") { navigate(Page.CATALOG_NOTES) }, 10)
                }
            }
            ui.add(this, ui.button("Import script export", action = ::pickExport), 10)
        }, 16)
    }

    private fun matchesPage() = pageContent().apply {
        ui.add(this, ui.heading(if (matches.isEmpty()) "Line not found" else "Check the highlighted line"))
        ui.add(this, ui.text(
            if (matches.isEmpty()) "Select the active instruction manually or take another photo."
            else "Compare these instructions with the highlighted row in the photo.",
            color = ui.muted,
        ), 10)
        addNotice(this)
        if (photo != null) ui.add(this, ui.button("View photo", action = ::showPhoto), 14)
        matches.forEach { match ->
            ui.add(this, ui.card().apply {
                ui.add(this, ui.text(match.file, 17, bold = true))
                ui.add(this, snippet(match.file, match.line, 1, 1), 8)
                ui.add(this, ui.button("Review line ${match.line}") {
                    confirmLine(match.file, match.line, Page.MATCHES)
                }, 10)
            }, 14)
        }
        ui.add(this, ui.button("Select line manually", primary = matches.isEmpty()) { beginManual(Page.MATCHES) }, 18)
        ui.add(this, ui.button("New scan", action = ::reset), 8)
    }

    private fun scriptsPage(body: LinearLayout) {
        val scripts = catalog?.scripts?.keys.orEmpty().sortedWith(String.CASE_INSENSITIVE_ORDER)
        listPage(
            body = body,
            title = "Choose a script",
            searchHint = "Search filenames",
            query = scriptQuery,
            emptyMessage = "No matching scripts",
            filter = { query ->
                scriptQuery = query
                scripts.filter { it.contains(query.trim(), ignoreCase = true) }
            },
            row = { script -> ui.text(script, 16, bold = true).apply { ui.padding(this, 12, 16) } },
            chosen = ::chooseScript,
        )
    }

    private fun linesPage(body: LinearLayout) {
        val lines = catalog?.scripts?.get(file).orEmpty()
        listPage(
            body = body,
            title = "Choose an instruction",
            subtitle = file,
            searchHint = "Search line number or text",
            query = lineQuery,
            emptyMessage = "No matching lines",
            filter = { query ->
                lineQuery = query
                val term = query.trim()
                val number = term.removePrefix("#").toIntOrNull()
                if (number != null) {
                    listOf(number).filter { it in 1..lines.size }
                } else {
                    lines.indices.filter { lines[it].contains(term, ignoreCase = true) }.map { it + 1 }
                }
            },
            row = { number -> ui.codeRow(number, lines[number - 1], active = false, singleLine = true) },
            chosen = { number -> confirmLine(file, number, Page.LINES) },
        )
    }

    private fun <T> listPage(
        body: LinearLayout,
        title: String,
        subtitle: String? = null,
        searchHint: String,
        query: String,
        emptyMessage: String,
        filter: (String) -> List<T>,
        row: (T) -> View,
        chosen: (T) -> Unit,
    ) {
        ui.padding(body, 16, 12)
        ui.add(body, ui.heading(title, 28))
        subtitle?.let { ui.add(body, ui.text(it, 15, ui.accent), 8) }
        addNotice(body)
        val search = ui.search(searchHint, query)
        ui.add(body, search, 16)
        val rows = object : BaseAdapter() {
            var items = filter(query)
            override fun getCount() = items.size
            override fun getItem(position: Int) = items[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, view: View?, parent: ViewGroup) = row(getItem(position))
        }
        val list = ListView(this).apply {
            adapter = rows
            divider = ColorDrawable(ui.outline)
            dividerHeight = ui.dp(1)
            background = ui.rounded(ui.surface, 18, ui.outline)
            clipToOutline = true
            setSelector(ColorDrawable(ui.highlight))
            setOnItemClickListener { _, _, position, _ -> chosen(rows.getItem(position)) }
        }
        body.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            .apply { topMargin = ui.dp(12) })
        val empty = ui.text(emptyMessage, 15, ui.muted)
        ui.add(body, empty, 16)
        list.emptyView = empty
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                rows.items = filter(s?.toString().orEmpty())
                rows.notifyDataSetChanged()
                list.setSelection(0)
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    private fun confirmationPage() = pageContent().apply {
        ui.add(this, ui.heading("Confirm active line", 28))
        val location = if (photo == null) "on the instrument" else "in the photo"
        ui.add(this, ui.text("Use the row that is highlighted $location.", color = ui.muted), 10)
        ui.add(this, ui.card().apply {
            ui.add(this, ui.text("$file · line $line", 17, bold = true))
            ui.add(this, snippet(file, line, 2, 3), 12)
        }, 20)
        ui.add(this, ui.button("Estimate from this line", primary = true, action = ::useLine), 16)
        if (photo != null) ui.add(this, ui.button("View photo", action = ::showPhoto), 8)
    }

    private fun resultPage(current: Result) = pageContent().apply {
        val selected = current.selection
        val caller = selected.caller
        val timestamp = observationTime()
        val observedRow = catalog?.scripts?.get(selected.file)?.getOrNull(selected.line - 1).orEmpty().trim()
        val cryoNote = current.notes.firstOrNull()
            ?.takeIf { observedRow.startsWith("cryo_wait", ignoreCase = true) && it.startsWith("Waiting for cryostat") }
        ui.add(this, ui.heading("Time remaining"))
        ui.add(this, historicalCard(current).apply {
            cryoNote?.let { ui.add(this, ui.text(it, 15, ui.amber), 8) }
            ui.add(this, ui.text(timeSource(), 14, ui.muted), 8)
        }, 18)
        addPlannerHandOff(this, current, timestamp)
        if (current.historical.milestones.isNotEmpty()) {
            ui.add(this, milestoneCard(current.historical.milestones, timestamp), 14)
        }
        ui.add(this, ui.card().apply {
            ui.add(this, ui.label("ACTIVE INSTRUCTION"))
            ui.add(this, ui.text("${selected.file} · line ${selected.line}", 16, bold = true), 8)
            ui.add(this, ui.text("Tap a line to update the estimate.", 14, ui.muted), 5)
            caller?.let {
                ui.add(this, ui.text("Called from ${it.file} · line ${it.line}", 14, ui.muted), 6)
            }
            val lines = requireNotNull(catalog).scripts.getValue(selected.file)
            val list = ui.instructionList(lines, selected.line) { number -> jumpToLine(selected, number) }
            addView(list, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(48 * minOf(lines.size, 5)),
            ).apply { topMargin = ui.dp(10) })
        }, 14)
        val splitOptions = current.historical.splits.filter { it.supportedCounts.isNotEmpty() }
        if (splitOptions.isNotEmpty()) {
            ui.add(this, ui.card().apply {
                ui.add(this, ui.label("ADDITIONAL SPLITS"))
                for (option in splitOptions) {
                    val count = option.selectedCount
                    val assumption = when {
                        count == null -> "usual pattern"
                        option.gas in selected.splits -> splitCount(count)
                        else -> "${splitCount(count)} by default"
                    }
                    ui.add(this, ui.text("${option.gas.label} · $assumption", 15), 8)
                    if (count != null && count > 0) {
                        val extra = option.extra
                        if (extra != null) {
                            val evidence = when (extra.sampleCount) {
                                0 -> "script model"
                                1 -> "1 past run"
                                else -> "${extra.sampleCount} past runs"
                            }
                            ui.add(this, ui.text(
                                "Potential delay for this gas ${roundedDuration(extra.typicalSeconds)} · $evidence",
                                13,
                                ui.muted,
                            ), 4)
                            val lower = roundedDuration(extra.lowerSeconds)
                            val upper = roundedDuration(extra.upperSeconds)
                            if (lower != upper) {
                                ui.add(this, ui.text("Delay range $lower to $upper", 13, ui.muted), 3)
                            }
                        } else {
                            ui.add(this, ui.text("Added time is unavailable for this count.", 13, ui.muted), 4)
                        }
                    }
                }
                ui.add(this, ui.button("Expect split in …", action = ::editSplits), 12)
            }, 14)
        }
        if (catalog?.parentLocations(selected.file).orEmpty().isNotEmpty()) {
            ui.add(this, ui.card().apply {
                ui.add(this, ui.label("CALLING SCRIPTS"))
                ui.add(this, ui.text(
                    "If you know which script launched this instruction, choose its launch site to estimate the caller’s completion.",
                    15,
                    ui.muted,
                ), 8)
                ui.add(this, ui.button("Choose calling script") { navigate(Page.CALLERS) }, 10)
            }, 14)
        }
        ui.add(this, ui.button("Select another line") { beginManual(Page.RESULT) }, 16)
        ui.add(this, ui.button("New scan", primary = true, action = ::reset), 8)
    }

    private fun historicalCard(current: Result) = ui.card().apply {
        ui.add(this, ui.label("HISTORICAL ESTIMATE"))
        val selected = current.selection
        ui.add(this, ui.text("Until ${selected.caller?.file ?: selected.file} finishes", 17, bold = true), 8)
        val historical = current.historical
        val estimate = historical.estimate
        if (estimate == null) {
            ui.add(this, ui.text("No matching historical estimate for this instruction.", 15, ui.muted), 8)
        } else {
            val typical = if (estimate.typicalSeconds < 30) "Under 1 min" else "About ${roundedDuration(estimate.typicalSeconds)}"
            ui.add(this, ui.text(typical, 36, ui.accent, bold = true), 8)
            val lower = roundedDuration(estimate.lowerSeconds)
            val upper = roundedDuration(estimate.upperSeconds)
            val label = if (estimate.sampleCount == 1) "Estimated range" else "Historical range"
            val range = if (lower == upper) "$label around $lower" else "$label $lower to $upper"
            ui.add(this, ui.text(range, 15), 7)
            // The number of past runs behind this estimate.
            ui.add(this, ui.text("n = ${estimate.sampleCount}", 13, ui.muted), 5)
        }
        historical.note?.let { ui.add(this, ui.text(it, 14, ui.muted), 8) }
    }

    /** Offers to set the estimated end as the End time of a planner entry. */
    private fun addPlannerHandOff(body: LinearLayout, current: Result, timestamp: Long) {
        val estimate = current.historical.estimate ?: return
        val script = current.selection.caller?.file ?: current.selection.file
        val end = plannerEnd(timestamp, estimate.typicalSeconds)
        ui.add(body, ui.card().apply {
            ui.add(this, ui.label("EDiTH PLANNER"))
            when {
                // A child script's end is not the end of the measurement in the queue.
                catalog?.parentLocations(script).orEmpty().isNotEmpty() -> ui.add(this, ui.text(
                    "This estimate covers $script only. Choose the calling script to set the run’s end into EDiTH.",
                    14,
                    ui.muted,
                ), 8)
                end == null -> ui.add(this, ui.text(
                    "The photo time is unknown, so there is no end time to set into EDiTH.",
                    14,
                    ui.muted,
                ), 8)
                else -> {
                    ui.add(this, ui.text("Estimated end ${clockTime(end, timestamp)}", 17, bold = true), 8)
                    ui.add(this, ui.text("Next, choose the calibration or sample in the queue.", 14, ui.muted), 5)
                    ui.add(this, ui.button("Set into EDiTH", primary = true) {
                        setResult(RESULT_OK, Intent()
                            .putExtra(EXTRA_ESTIMATED_END, end)
                            .putExtra(EXTRA_OBSERVED_AT, timestamp)
                            .putExtra(EXTRA_SCRIPT, script))
                        finish()
                    }, 12)
                }
            }
        }, 14)
    }

    /** The estimated end, rounded to the minute like planner times, or null without an observation time. */
    private fun plannerEnd(timestamp: Long, seconds: Long): Long? {
        if (timestamp <= 0 || seconds !in 0L..((Long.MAX_VALUE - timestamp) / 1_000 - 60)) return null
        return (timestamp + seconds * 1_000 + 30_000) / 60_000 * 60_000
    }

    private fun milestoneCard(milestones: List<MilestoneEstimate>, timestamp: Long) = ui.card().apply {
        milestones.forEachIndexed { index, milestone ->
            val label = when (milestone.milestone) {
                RunMilestone.KF_TRAPPED -> "Gas trapped to KF"
                RunMilestone.TURBO_SWITCH -> "Turbo switch possible"
            }
            val details = ui.column()
            ui.add(details, ui.heading(label, 16))
            when (milestone.state) {
                MilestoneState.REACHED -> ui.add(details, ui.text("Already reached", 15, ui.muted), 5)
                MilestoneState.LIKELY_REACHED -> ui.add(details, ui.text("Likely reached", 15, ui.muted), 5)
                MilestoneState.UNAVAILABLE -> ui.add(details, ui.text("Timing unavailable", 15, ui.muted), 5)
                MilestoneState.UPCOMING -> {
                    val seconds = milestone.seconds
                    if (seconds == null || seconds < 0) {
                        ui.add(details, ui.text("Timing unavailable", 15, ui.muted), 5)
                    } else {
                        val remaining = if (seconds == 0L) "Now" else "In ${roundedDuration(seconds)}"
                        ui.add(details, ui.text(remaining, 19, ui.accent, bold = true), 5)
                        val clock = milestoneClockTime(timestamp, seconds) ?: "Clock time unavailable"
                        ui.add(details, ui.text(clock, 14, ui.muted), 4)
                    }
                }
            }
            val entry = ui.row()
            ui.weight(entry, details)
            val seconds = milestone.seconds
            if (milestone.state == MilestoneState.UPCOMING && seconds != null && timerSeconds(timestamp, seconds) != null) {
                val timer = ui.iconButton(R.drawable.ic_set_timer, "Set timer for $label") {
                    startTimer(label, timestamp, seconds)
                }
                // Align the clock face, not its touch area, with the card's right edge.
                entry.addView(timer, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = -ui.dp(12) })
            }
            ui.add(this, entry, if (index == 0) 0 else 16)
        }
    }

    /** Whole seconds from now until a milestone seen at [timestamp], or null when unknown or past. */
    private fun timerSeconds(timestamp: Long, seconds: Long): Long? {
        if (timestamp <= 0 || seconds !in 1L..((Long.MAX_VALUE - timestamp) / 1_000 - 1)) return null
        val remainingMillis = timestamp + seconds * 1_000 - System.currentTimeMillis()
        return ((remainingMillis + 999) / 1_000).takeIf { it > 0 }
    }

    /** Starts a countdown in the device's clock app, which keeps running and rings outside EDiTH+. */
    private fun startTimer(label: String, timestamp: Long, seconds: Long) {
        val remaining = timerSeconds(timestamp, seconds)
        if (remaining == null) {
            Toast.makeText(this, "The estimated time for $label has passed.", Toast.LENGTH_LONG).show()
            return
        }
        val timer = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, remaining.coerceAtMost(MAX_TIMER_SECONDS).toInt())
            .putExtra(AlarmClock.EXTRA_MESSAGE, "EDiTH+ · $label")
            .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
        try {
            startActivity(timer)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "No clock app on this device can set a timer.", Toast.LENGTH_LONG).show()
        }
    }

    private fun splitPage(current: Result) = pageContent().apply {
        ui.add(this, ui.heading("Expected splits", 28))
        ui.add(this, ui.text("Choose the additional splits you expect from the active instruction onward.", color = ui.muted), 10)
        for (option in current.historical.splits.filter { it.supportedCounts.isNotEmpty() }) {
            ui.add(this, ui.card().apply {
                val gas = option.gas
                ui.add(this, ui.heading(gas.label, 20))
                val defaultLabel = option.defaultCount?.let(::splitCount) ?: "usual pattern"
                if (option.excludingInProgress) {
                    ui.add(this, ui.text("These counts apply after the current split stage.", 14, ui.muted), 8)
                }
                val options = RadioGroup(this@EdithPlusActivity)
                val counts = mutableMapOf<Int, Int?>()
                val defaultButton = ui.radio("${gas.label} · default ($defaultLabel)")
                counts[defaultButton.id] = null
                options.addView(defaultButton)
                var checked = defaultButton.id
                for (count in option.supportedCounts.distinct().sorted()) {
                    val button = ui.radio("${gas.label} · ${splitCount(count)}")
                    counts[button.id] = count
                    options.addView(button)
                    if (splitDraft[gas] == count) checked = button.id
                }
                options.check(checked)
                options.setOnCheckedChangeListener { _, checkedId ->
                    splitDraft = counts[checkedId]?.let { splitDraft + (gas to it) } ?: (splitDraft - gas)
                }
                ui.add(this, options, 6)
            }, 14)
        }
        ui.add(this, ui.button("Apply split assumptions", primary = true) { applySplits(splitDraft) }, 16)
        ui.add(this, ui.button("Reset to defaults") { applySplits(emptyMap()) }, 8)
    }

    private fun splitCount(count: Int) = if (count == 1) "1 split" else "$count splits"

    private fun callersPage() = pageContent().apply {
        val observed = requireNotNull(selection)
        ui.add(this, ui.heading("Choose calling script", 28))
        ui.add(this, ui.text(
            "Choose where this run of ${observed.file} was launched. If the launcher is uncertain, photograph the calling script’s current instruction.",
            color = ui.muted,
        ), 10)
        catalog?.parentLocations(observed.file).orEmpty().forEach { caller ->
            ui.add(this, ui.card().apply {
                ui.add(this, ui.text("${caller.file} · line ${caller.line}", 16, bold = true))
                ui.add(this, snippet(caller.file, caller.line, 1, 1), 8)
                ui.add(this, ui.button("Use this launch site") {
                    selection = observed.copy(caller = caller, splits = emptyMap())
                    evaluateSelection()
                }, 10)
            }, 12)
        }
        ui.add(this, ui.button("New scan", action = ::reset), 16)
    }

    private fun photoPage(body: LinearLayout, bitmap: Bitmap) {
        ui.padding(body, 16, 12)
        ui.add(body, ui.heading("Instrument photo", 28))
        val viewer = PhotoView(this, bitmap)
        body.addView(viewer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            .apply { topMargin = ui.dp(12) })
        ui.add(body, ui.row().apply {
            ui.weight(this, ui.button("Zoom out") { viewer.zoomBy(0.75f) })
            ui.weight(this, ui.button("Zoom in") { viewer.zoomBy(1.33f) }, 8)
        }, 12)
    }

    private fun snippet(name: String, number: Int, before: Int, after: Int) = ui.column().apply {
        val lines = catalog?.scripts?.get(name).orEmpty()
        for (position in (number - before).coerceAtLeast(1)..(number + after).coerceAtMost(lines.size)) {
            ui.add(this, ui.codeRow(position, lines[position - 1], active = position == number))
        }
    }

    private fun catalogNotesPage() = pageContent().apply {
        ui.add(this, ui.heading("Catalog notes"))
        catalog?.catalogNotes.orEmpty().forEach { note ->
            ui.add(this, ui.card().apply { ui.add(this, ui.text(note, 15)) }, 12)
        }
    }

    private fun observationTime(): Long {
        val source = photo ?: return selectionTime
        return source.capturedAt.takeIf { it > 0 } ?: source.savedAt
    }

    private fun milestoneClockTime(timestamp: Long, seconds: Long): String? {
        if (timestamp <= 0 || seconds !in 0L..((Long.MAX_VALUE - timestamp) / 1_000)) return null
        return clockTime(timestamp + seconds * 1_000, timestamp)
    }

    /** Local clock time of [epochMillis], with the date when it falls on another day than [reference]. */
    private fun clockTime(epochMillis: Long, reference: Long): String {
        val zone = ZoneId.systemDefault()
        val target = Instant.ofEpochMilli(epochMillis).atZone(zone)
        val sameDay = target.toLocalDate() == Instant.ofEpochMilli(reference).atZone(zone).toLocalDate()
        return DateTimeFormatter.ofPattern(if (sameDay) "HH:mm" else "d MMM yyyy, HH:mm", Locale.getDefault()).format(target)
    }

    private fun timeSource(): String {
        val source = photo
        if (source == null) return "Line selected ${time(Date(selectionTime))}"
        if (source.capturedAt > 0) return "Photo taken ${time(Date(source.capturedAt))}"
        return when (source.origin) {
            Origin.CAMERA -> if (source.savedAt > 0) "Camera file saved ${time(Date(source.savedAt))}" else "Camera photo time unavailable"
            Origin.GALLERY -> "Saved photo · capture time unavailable"
            Origin.EXAMPLE -> "Example photo · capture time unavailable"
        }
    }

    private fun time(date: Date) = SimpleDateFormat("d MMM yyyy, HH:mm:ss z", Locale.getDefault()).format(date)

    private fun roundedDuration(seconds: Long): String {
        val minutes = seconds / 60 + if (seconds % 60 >= 30) 1 else 0
        return when {
            minutes > 0 -> duration(minutes * 60)
            seconds == 0L -> "0 min"
            else -> "under 1 min"
        }
    }

    private fun duration(seconds: Long): String {
        val hours = seconds / 3_600
        val minutes = seconds % 3_600 / 60
        val remainder = seconds % 60
        return buildList {
            if (hours > 0) add("$hours hr")
            if (minutes > 0) add("$minutes min")
            if (remainder > 0 || isEmpty()) add("$remainder s")
        }.joinToString(" ")
    }
}
