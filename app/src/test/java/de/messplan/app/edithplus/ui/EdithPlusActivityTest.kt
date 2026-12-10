package de.messplan.app.edithplus.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import android.provider.AlarmClock
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.RadioButton
import android.widget.TextView
import androidx.exifinterface.media.ExifInterface
import de.messplan.app.edithplus.AppFiles
import de.messplan.app.edithplus.EdithPlusActivity
import de.messplan.app.edithplus.recognition.PhotoMatch
import de.messplan.app.edithplus.recognition.PhotoRecognizer
import de.messplan.app.edithplus.engine.HistoricalAssessment
import de.messplan.app.edithplus.engine.HistoricalEstimator
import de.messplan.app.edithplus.engine.MilestoneState
import de.messplan.app.edithplus.engine.RunMilestone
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
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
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
        // Drive frames with the test clock, including when a test skips ahead.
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
        val observed = observationNow()
        click("Estimate from this line")

        awaitText("Until cal5small.s54 finishes")
        val expected = assessmentAt("cal5small.s54", 336)
        assertNotNull("The photographed calibration should have historical coverage", expected.estimate)
        assertDisplayedAssessment(expected)
        assertMilestones(expected, observed)
        assertText("Already reached")
        assertText("In 50 min")
        assertHistoricalOnly()
        assertText("Waiting for cryostat 2 (setpoint 140).")
    }

    @Test
    fun clockIconStartsATimerUntilTheUpcomingMilestone() {
        showCalibrationEstimate()
        val turbo = assessmentAt("cal5small.s54", 336).milestones.single { it.milestone == RunMilestone.TURBO_SWITCH }
        assertEquals(MilestoneState.UPCOMING, turbo.state)
        assertNull("A reached milestone offers no timer", findDescription("Set timer for Gas trapped to KF"))

        // The countdown runs to the milestone's clock time, so time spent on the result counts.
        ShadowSystemClock.advanceBy(Duration.ofMinutes(10))
        val icon = findDescription("Set timer for Turbo switch possible")
        assertNotNull("The upcoming milestone should offer a timer", icon)
        assertTrue(requireNotNull(icon).performClick())

        val timer = requireNotNull(shadowOf(activity).nextStartedActivity) { "No timer was requested" }
        assertEquals(AlarmClock.ACTION_SET_TIMER, timer.action)
        assertEquals(requireNotNull(turbo.seconds).toInt() - 600, timer.getIntExtra(AlarmClock.EXTRA_LENGTH, 0))
        assertEquals("EDiTH+ · Turbo switch possible", timer.getStringExtra(AlarmClock.EXTRA_MESSAGE))
        assertEquals(false, timer.getBooleanExtra(AlarmClock.EXTRA_SKIP_UI, true))
    }

    @Test
    fun setIntoEdithReturnsTheEstimatedEndToThePlanner() {
        val selectedAround = showCalibrationEstimate().toInstant().toEpochMilli()
        val estimate = requireNotNull(assessmentAt("cal5small.s54", 336).estimate)

        click("Set into EDiTH")
        assertTrue("EDiTH+ returns to the planner", activity.isFinishing)
        val planner = shadowOf(activity)
        assertEquals(Activity.RESULT_OK, planner.resultCode)
        val result = requireNotNull(planner.resultIntent)
        val observed = result.getLongExtra(EdithPlusActivity.EXTRA_OBSERVED_AT, 0)
        assertTrue("The line selection time is returned", observed in selectedAround..selectedAround + 1_000)
        // The end is the observation plus the typical remaining time, rounded to the minute.
        val end = (observed + estimate.typicalSeconds * 1_000 + 30_000) / 60_000 * 60_000
        assertEquals(end, result.getLongExtra(EdithPlusActivity.EXTRA_ESTIMATED_END, 0))
        assertEquals("cal5small.s54", result.getStringExtra(EdithPlusActivity.EXTRA_SCRIPT))

        val endTime = Instant.ofEpochMilli(end).atZone(ZoneId.systemDefault())
        val sameDay = endTime.toLocalDate() == Instant.ofEpochMilli(observed).atZone(ZoneId.systemDefault()).toLocalDate()
        val pattern = if (sameDay) "HH:mm" else "d MMM yyyy, HH:mm"
        assertText("Estimated end ${endTime.format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))}")
    }

    @Test
    fun resultAndHomeOfferNoRunTracking() {
        showCalibrationEstimate()
        assertNoRunTracking()
        click("New scan")
        assertText("110 scripts on this device")
        assertNoRunTracking()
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
        assertMilestones(expected, null)
        assertText("Already reached")
        assertText("In 50 min")
        assertText("Clock time unavailable")
        assertNull(findText("Expect split in …"))
    }

    @Test
    @Config(shadows = [ExampleRecognizer::class])
    fun photoMilestoneClockUsesOriginalCaptureTimeAcrossMidnightAndLineChanges() {
        val script = "cal5small.s54"
        val captured = ZonedDateTime.of(2026, 12, 3, 23, 45, 0, 0, ZoneId.systemDefault())
        val photo = File.createTempFile("edithplus-clock-", ".jpg", activity.cacheDir)
        try {
            activity.assets.open("example.jpg").use { input ->
                photo.outputStream().use { output -> input.copyTo(output) }
            }
            ExifInterface(photo).apply {
                setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL,
                    captured.format(DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.ROOT)))
                setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
                    captured.format(DateTimeFormatter.ofPattern("xxx", Locale.ROOT)))
                saveAttributes()
            }
            ExampleRecognizer.matches = listOf(PhotoMatch(script, 336, 1.0, true))
            click("Open photo")
            val shadow = shadowOf(activity)
            val picker = requireNotNull(shadow.nextStartedActivityForResult)
            shadow.receiveResult(picker.intent, Activity.RESULT_OK, Intent().setData(Uri.fromFile(photo)))

            awaitText("$script · line 336")
            val captureLabel = texts().single { it.startsWith("Photo taken ") }
            assertMilestones(assessmentAt(script, 336), captured)
            assertTrue(texts().any { it.startsWith(captured.plusDays(1).format(
                DateTimeFormatter.ofPattern("d MMM yyyy, ", Locale.getDefault()),
            )) })

            ShadowSystemClock.advanceBy(Duration.ofMinutes(30))
            pickResultLine(9)
            awaitText("$script · line 9")
            assertText(captureLabel)
            assertMilestones(assessmentAt(script, 9), captured)

            // Line 427 is the blank immediately before the turbo marker on line 428.
            pickResultLine(427)
            awaitText("$script · line 427")
            val labels = texts()
            val turbo = labels.indexOf("Turbo switch possible")
            assertTrue(turbo >= 0)
            assertEquals("Now", labels[turbo + 1])
            assertEquals("23:45", labels[turbo + 2])
            assertText(captureLabel)
        } finally {
            photo.delete()
        }
    }

    @Test
    fun sampleCanChangeAndResetBothGasCountsBeforeTheirSplitStages() {
        val script = "sample-water.s54"
        val overrides = mapOf(SplitGas.HELIUM to 2, SplitGas.NEON to 3)
        val defaults = assessmentAt(script, 9)
        val observed = showEstimate(script, 9)
        assertHistoricalOnly()
        assertDisplayedAssessment(defaults)
        assertMilestones(defaults, observed)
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
        val changed = assessmentAt(script, 9, overrides)
        assertDisplayedAssessment(changed)
        assertMilestones(changed, observed)
        assertHistoricalOnly()

        pickResultLine(10)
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

    private fun showEstimate(file: String, line: Int): ZonedDateTime {
        selectLine(file, line)
        val observed = observationNow()
        click("Estimate from this line")
        awaitText("Until $file finishes")
        return observed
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
        assertText("n = ${estimate.sampleCount}")
        assertNull(findText("Limited historical evidence"))
    }

    private fun assertMilestones(expected: HistoricalAssessment, observation: ZonedDateTime?) {
        val displayed = texts()
        for (milestone in expected.milestones) {
            val label = when (milestone.milestone) {
                RunMilestone.KF_TRAPPED -> "Gas trapped to KF"
                RunMilestone.TURBO_SWITCH -> "Turbo switch possible"
            }
            val index = displayed.indexOf(label)
            assertTrue("Missing milestone '$label' in $displayed", index >= 0)
            when (milestone.state) {
                MilestoneState.REACHED -> assertEquals("Already reached", displayed[index + 1])
                MilestoneState.LIKELY_REACHED -> assertEquals("Likely reached", displayed[index + 1])
                MilestoneState.UNAVAILABLE -> assertEquals("Timing unavailable", displayed[index + 1])
                MilestoneState.UPCOMING -> {
                    val seconds = requireNotNull(milestone.seconds)
                    assertEquals(if (seconds == 0L) "Now" else "In ${roundedTime(seconds)}", displayed[index + 1])
                    val clock = if (observation == null) {
                        "Clock time unavailable"
                    } else {
                        val target = observation.plusSeconds(seconds)
                        val pattern = if (target.toLocalDate() == observation.toLocalDate()) "HH:mm" else "d MMM yyyy, HH:mm"
                        target.format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
                    }
                    assertEquals("Clock time should immediately follow the milestone duration", clock, displayed[index + 2])
                }
            }
        }
    }

    private fun observationNow(): ZonedDateTime =
        Instant.ofEpochMilli(ShadowSystemClock.currentTimeMillis()).atZone(ZoneId.systemDefault())

    private fun pickResultLine(line: Int) {
        val picker = onlyView<ListView>()
        val index = line - 1
        assertTrue(picker.performItemClick(picker.adapter.getView(index, null, picker), index, picker.getItemIdAtPosition(index)))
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

    private fun findDescription(value: String) = views().firstOrNull { it.contentDescription?.toString() == value }

    private fun assertNoRunTracking() {
        for (label in listOf("RUN TRACKING", "Track this run", "Mark finished now", "YOUR RECORDED RUNS")) {
            assertNull("'$label' should not be shown", findText(label))
        }
    }

    private fun assertHistoricalOnly() {
        assertText("HISTORICAL ESTIMATE")
        assertNull(findText("TIMING DETAILS"))
        assertNull(findText("AT LEAST"))
        assertNull(findText("52 min 26 s"))
        assertTrue(texts().none {
            it.startsWith("Earliest ") || it.startsWith("Future fixed waits ") ||
                it.startsWith("Based on ") || it.startsWith("Typical completion around ")
        })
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
