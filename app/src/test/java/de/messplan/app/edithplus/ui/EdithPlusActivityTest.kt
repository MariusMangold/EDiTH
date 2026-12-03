package de.messplan.app.edithplus.ui

import android.graphics.Bitmap
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.RadioButton
import android.widget.TextView
import de.messplan.app.edithplus.AppFiles
import de.messplan.app.edithplus.EdithPlusActivity
import de.messplan.app.edithplus.recognition.PhotoMatch
import de.messplan.app.edithplus.recognition.PhotoRecognizer
import de.messplan.app.edithplus.engine.HistoricalAssessment
import de.messplan.app.edithplus.engine.HistoricalEstimator
import de.messplan.app.edithplus.engine.SplitGas
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import kotlin.coroutines.Continuation

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h851dp-mdpi", instrumentedPackages = ["de.messplan.app.edithplus"])
@LooperMode(LooperMode.Mode.PAUSED)
class EdithPlusActivityTest {
    private lateinit var controller: ActivityController<EdithPlusActivity>
    private val activity get() = controller.get()
    private val catalog by lazy { AppFiles.loadCatalog(activity.applicationContext) }
    private val historical by lazy { HistoricalEstimator(catalog, AppFiles.loadTimingProfiles(activity.applicationContext)) }

    @Before
    fun launch() {
        // Drive frames with the test clock, including when a tracking test skips hours ahead.
        ShadowChoreographer.setPaused(true)
        controller = Robolectric.buildActivity(EdithPlusActivity::class.java).setup()
        awaitText("110 scripts on this device")
    }

    @After
    fun close() {
        if (::controller.isInitialized) controller.pause().stop().destroy()
    }

    @Test
    fun manualSearchRestoresLineFilterAndShowsHistoricalEstimate() {
        selectCalibrationLine()
        assertText("cryo_wait(2;140)")
        assertText("wait(100)")
        assertText("valve_close(11)")
        assertTrue(texts().any { it.startsWith("valve_open(7)") })

        activity.onBackPressedDispatcher.onBackPressed()
        assertText("Choose an instruction")
        assertEquals("336", onlyView<EditText>().text.toString())
        selectOnlyRow(336)
        click("Estimate from this line")

        awaitText("Until cal5small.s54 finishes")
        val expected = assessmentAt("cal5small.s54", 336)
        assertNotNull("The photographed calibration should have historical coverage", expected.estimate)
        assertDisplayedAssessment(expected)
        assertHistoricalOnly()
        assertText("Waiting for cryostat 2 (setpoint 140).")
    }

    @Test
    fun finishAndCancelTrackingFromHomeAndResult() {
        showCalibrationEstimate()
        assertNull(findText("Mark finished now"))
        click("Track this run")
        assertText("Mark finished now")
        assertNull(findText("Track this run"))
        click("Mark finished now")
        assertText("This finish time is too early to record. Mark the run finished once the script completes.")
        assertText("Mark finished now")
        assertNull(findText("Previous run from this line"))

        // The finish action stays available after leaving the result.
        click("New scan")
        assertText("110 scripts on this device")
        assertText("cal5small.s54 · line 336")
        ShadowSystemClock.advanceBy(Duration.ofHours(1))
        click("Mark finished now")
        assertText("Run time saved.")
        assertNull(findText("Mark finished now"))

        showCalibrationEstimate()
        assertText("Previous run from this line")
        assertText("1 hr")
        click("Track this run")
        ShadowSystemClock.advanceBy(Duration.ofMinutes(70))
        click("Mark finished now")
        assertText("Typical time from 2 past runs")
        assertText("1 hr 5 min")
        assertHistoricalOnly()
        assertText("Recorded elapsed times include any pauses.")

        click("New scan")
        showCalibrationEstimate()
        click("Track this run")
        click("Cancel tracking")
        assertText("Tracking canceled.")
        assertNull(findText("Mark finished now"))
        assertText("Typical time from 2 past runs")
    }

    @Test
    fun cal2UsesTheMeasuredRunTimingWithoutOfferingSplitControls() {
        for (calibration in listOf("cal2small.s54", "cal2big.s54")) {
            val expected = assessmentAt(calibration, 9)
            assertNotNull("The first valve check should have historical coverage for $calibration", expected.estimate)
            showEstimate(calibration, 9)
            assertDisplayedAssessment(expected)
            assertHistoricalOnly()
            assertNull(findText("Expect split in …"))
            click("New scan")
        }
    }

    @Test
    @Config(shadows = [ExampleRecognizer::class])
    fun exampleScanShowsCal5HistoryAndPhotoSource() {
        ExampleRecognizer.matches = listOf(PhotoMatch("cal5small.s54", 336, 1.0, true))
        click("Try example photo")
        awaitText("cal5small.s54 · line 336")
        assertHistoricalOnly()
        assertText("Example photo · capture time unavailable")
        val expected = assessmentAt("cal5small.s54", 336)
        assertNotNull("The photographed calibration should have historical coverage", expected.estimate)
        assertDisplayedAssessment(expected)
        assertNull(findText("Expect split in …"))
    }

    @Test
    fun sampleCanChangeAndResetBothGasCountsBeforeTheirSplitStages() {
        val script = "sample-water.s54"
        val overrides = mapOf(SplitGas.HELIUM to 2, SplitGas.NEON to 3)
        val defaults = assessmentAt(script, 9)
        showEstimate(script, 9)
        assertHistoricalOnly()
        assertDisplayedAssessment(defaults)
        val baseline = texts()
        assertTrue(baseline.any { it.startsWith("Helium ·") })
        assertTrue(baseline.any { it.startsWith("Neon ·") })
        click("Expect split in …")
        click("Helium · 2 splits")
        click("Neon · 3 splits")
        click("Apply split assumptions")

        awaitText("Helium · 2 splits")
        assertText("Neon · 3 splits")
        assertEquals(2, texts().count { it.startsWith("Potential delay for this gas ") })
        assertDisplayedAssessment(assessmentAt(script, 9, overrides))
        assertHistoricalOnly()

        val picker = onlyView<ListView>()
        val next = 9  // Adapter index of source line 10
        assertTrue(picker.performItemClick(picker.adapter.getView(next, null, picker), next, picker.getItemIdAtPosition(next)))
        awaitText("sample-water.s54 · line 10")
        assertText("Helium · 2 splits")
        assertText("Neon · 3 splits")
        assertDisplayedAssessment(assessmentAt(script, 10, overrides))
        click("Expect split in …")
        assertTrue(views().filterIsInstance<RadioButton>().single { it.text == "Helium · 2 splits" }.isChecked)
        assertTrue(views().filterIsInstance<RadioButton>().single { it.text == "Neon · 3 splits" }.isChecked)
        click("Reset to defaults")

        awaitText("Expect split in …")
        assertEquals(
            baseline.filter { it.startsWith("Helium ·") || it.startsWith("Neon ·") },
            texts().filter { it.startsWith("Helium ·") || it.startsWith("Neon ·") },
        )
        assertDisplayedAssessment(assessmentAt(script, 10))
        assertHistoricalOnly()
    }

    @Test
    fun sampleOnlyOffersGasesThatCanStillChangeCompletion() {
        showEstimate("sample-water.s54", 122)
        assertTrue(texts().any {
            it.contains("The current split branch is unknown. Its optional adjustment is shown separately from the ETA.")
        })
        click("Expect split in …")
        assertNull(findText("These counts apply after the current split stage."))
        click("Back")
        click("New scan")

        showEstimate("sample-water.s54", 241)
        click("Expect split in …")
        assertText("Neon")
        assertNull(findText("Helium"))
        click("Back")
        click("New scan")

        showEstimate("sample-water.s54", 352)
        assertNull(findText("Expect split in …"))
        click("New scan")

        showEstimate("blank-V2closed.s54", 9)
        assertNull(findText("Expect split in …"))
    }

    @Test
    @Config(shadows = [ExampleRecognizer::class])
    fun ambiguousChildScanAsksForConfirmationAndKeepsTheUnknownParentFallback() {
        ExampleRecognizer.matches = listOf(
            PhotoMatch("splitHe.s54", 6, 0.63, false),
            PhotoMatch("splitNe.s54", 13, 0.58, false),
        )
        click("Try example photo")
        awaitText("Check the highlighted line")
        click("Review line 6")
        click("Estimate from this line")

        awaitText("Until splitHe.s54 finishes")
        assertHistoricalOnly()
        assertText("No matching historical estimate for this instruction.")
        assertText("Choose calling script")
        assertNull(findText("Expect split in …"))
    }

    private fun showEstimate(file: String, line: Int) {
        selectLine(file, line)
        click("Estimate from this line")
        awaitText("Until $file finishes")
    }

    private fun showCalibrationEstimate() = showEstimate("cal5small.s54", 336)

    private fun assessmentAt(file: String, line: Int, splits: Map<SplitGas, Int> = emptyMap()): HistoricalAssessment =
        historical.estimate(file, line, minimumSeconds = catalog.estimate(file, line).minimumSeconds, splitOverrides = splits)

    private fun assertDisplayedAssessment(expected: HistoricalAssessment) {
        val estimate = expected.estimate
        if (estimate == null) {
            assertText("No matching historical estimate for this instruction.")
            return
        }
        val minutes = (estimate.typicalSeconds + 30) / 60
        assertText(if (minutes == 0L) "Under 1 min" else "About ${roundedTime(estimate.typicalSeconds)}")
        val lower = roundedTime(estimate.lowerSeconds)
        val upper = roundedTime(estimate.upperSeconds)
        val label = if (estimate.sampleCount == 1) "Estimated range" else "Historical range"
        assertText(if (lower == upper) "$label around $lower" else "$label $lower to $upper")
        val unit = if (estimate.sampleCount == 1) "run" else "runs"
        assertText("Based on ${estimate.sampleCount} historical $unit")
    }

    private fun roundedTime(seconds: Long): String {
        if (seconds == 0L) return "0 min"
        val (hours, minutes) = ((seconds + 30) / 60).let { it / 60 to it % 60 }
        return when {
            hours > 0 && minutes > 0 -> "$hours hr $minutes min"
            hours > 0 -> "$hours hr"
            minutes > 0 -> "$minutes min"
            else -> "under 1 min"
        }
    }

    private fun assertHistoricalOnly() {
        assertText("HISTORICAL ESTIMATE")
        assertNull(findText("TIMING DETAILS"))
        assertNull(findText("AT LEAST"))
        assertNull(findText("52 min 26 s"))
        assertTrue(texts().none { it.startsWith("Earliest ") || it.startsWith("Future fixed waits ") })
    }

    private fun selectCalibrationLine() = selectLine("cal5small.s54", 336)

    private fun selectLine(file: String, line: Int) {
        click("Select line")
        onlyView<EditText>().setText(file)
        selectOnlyRow(file)
        onlyView<EditText>().setText(line.toString())
        selectOnlyRow(line)
        assertText("$file · line $line")
    }

    private fun selectOnlyRow(value: Any) {
        val list = onlyView<ListView>()
        assertEquals(1, list.count)
        assertEquals(value, list.adapter.getItem(0))
        val root = activity.window.decorView
        root.measure(
            View.MeasureSpec.makeMeasureSpec(393, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(851, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, 393, 851)
        val row = requireNotNull(list.getChildAt(0)) { "The matching row was not laid out" }
        assertTrue(list.performItemClick(row, 0, list.adapter.getItemId(0)))
    }

    private fun click(label: String) {
        val button = views().filterIsInstance<Button>().firstOrNull { it.text.toString() == label }
        assertNotNull("Button '$label' was missing. Text on screen: ${texts()}", button)
        val clicked = requireNotNull(button).performClick()
        assertTrue("Could not activate '$label'", clicked || (button is RadioButton && button.isChecked))
    }

    private fun awaitText(value: String) {
        repeat(1_000) {
            shadowOf(Looper.getMainLooper()).idle()
            if (findText(value) != null) return
            Thread.sleep(10)
        }
        assertText(value)
    }

    private fun assertText(value: String) {
        assertNotNull("Text '$value' was missing. Text on screen: ${texts()}", findText(value))
    }

    private fun findText(value: String) =
        views().filterIsInstance<TextView>().firstOrNull { it.text.toString() == value }

    private fun texts() = views().filterIsInstance<TextView>().map { it.text.toString() }.toList()

    private inline fun <reified T : View> onlyView() = views().filterIsInstance<T>().single()

    private fun views() = descendants(activity.findViewById(android.R.id.content))

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
        }
    }

    @Implements(PhotoRecognizer::class)
    class ExampleRecognizer {
        @Implementation
        @Suppress("UNUSED_PARAMETER")
        protected fun recognize(
            bitmap: Bitmap,
            scripts: Map<String, List<String>>,
            continuation: Continuation<List<PhotoMatch>>,
        ): Any = matches

        companion object {
            lateinit var matches: List<PhotoMatch>
        }
    }
}
