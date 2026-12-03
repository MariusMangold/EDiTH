package de.messplan.app.edithplus

import android.graphics.Point
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.ListView
import android.widget.RadioButton
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.messplan.app.edithplus.engine.HistoricalAssessment
import de.messplan.app.edithplus.engine.HistoricalEstimator
import de.messplan.app.edithplus.engine.SplitGas
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class SampleSplitTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val catalog by lazy { AppFiles.loadCatalog(context) }
    private val historical by lazy { HistoricalEstimator(catalog, AppFiles.loadTimingProfiles(context)) }

    @Test
    fun resultPickerCentersTheActiveLineAndChangesTheHistoricalEstimate() {
        val script = "cal5small.s54"
        val scannedHistory = expectedHistoryLabels(assessmentAt(script, 336))
        val earlierHistory = expectedHistoryLabels(assessmentAt(script, 9))
        assertTrue("The distant line should change the ETA", scannedHistory.first() != earlierHistory.first())
        ActivityScenario.launch(EdithPlusActivity::class.java).use { screen ->
            screen.awaitLabels("110 scripts on this device")
            screen.click("Select line")
            screen.choose(script)
            screen.choose("336")
            screen.click("Estimate from this line")
            val initial = screen.awaitLabels(scannedHistory.first())
            assertTrue("The result identifies the active instruction", "$script · line 336" in initial)
            assertContainsHistory(initial, scannedHistory)
            assertHistoricalOnly(initial)

            var firstBeforeSwipe = -1
            var swipeStart = Point()
            var swipeEnd = Point()
            screen.withInstructionRow(336) { list, row ->
                val distanceFromCenter = abs((row.top + row.bottom) / 2 - list.height / 2)
                assertTrue("The active line should be centered in the picker", distanceFromCenter <= row.height)
                assertTrue(row.contentDescription?.startsWith("Active line 336,") == true)
                firstBeforeSwipe = list.firstVisiblePosition
                list.requestRectangleOnScreen(Rect(0, 0, list.width, list.height), true)
                val visible = Rect()
                assertTrue("The instruction picker should be visible", list.getLocalVisibleRect(visible))
                val position = IntArray(2)
                list.getLocationOnScreen(position)
                val x = position[0] + visible.centerX()
                val top = position[1] + visible.top
                swipeStart = Point(x, top + visible.height() / 5)
                swipeEnd = Point(x, top + visible.height() * 4 / 5)
            }
            swipeScreen(swipeStart, swipeEnd)
            screen.awaitEarlierInstruction(firstBeforeSwipe)
            val afterSwipe = screen.awaitLabels("$script · line 336")
            assertContainsHistory(afterSwipe, scannedHistory)

            screen.onActivity { activity ->
                val list = requireNotNull(activity.instructionPicker())
                val target = Bundle().apply { putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_ROW_INT, 8) }
                assertTrue(list.performAccessibilityAction(
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_TO_POSITION.id,
                    target,
                ))
            }

            var tap = Point()
            screen.withInstructionRow(9) { _, row ->
                row.requestRectangleOnScreen(Rect(0, 0, row.width, row.height), true)
                val position = IntArray(2)
                row.getLocationOnScreen(position)
                val visible = Rect()
                assertTrue("Line 9 should be visible before tapping", row.getLocalVisibleRect(visible))
                tap = Point(position[0] + visible.centerX(), position[1] + visible.centerY())
            }
            tapScreen(tap)

            val adjusted = screen.awaitLabels(earlierHistory.first())
            assertTrue("The tapped line is the new active instruction", "$script · line 9" in adjusted)
            assertContainsHistory(adjusted, earlierHistory)
            assertTrue("Timing details are absent from the estimate", "TIMING DETAILS" !in adjusted)
            assertHistoricalOnly(adjusted)
            screen.withInstructionRow(9) { _, row ->
                assertTrue(row.contentDescription?.startsWith("Active line 9,") == true)
            }
        }
    }

    @Test
    fun changeAndResetExpectedSplitsInWaterSample() {
        val script = "sample-water-evening.s54"
        val baselineAssessment = assessmentAt(script, 9)
        val expectedBaseline = expectedHistoryLabels(baselineAssessment)
        val overrides = baselineAssessment.splits.associate { option ->
            val count = option.supportedCounts.last { it in 1..5 && it != option.defaultCount }
            option.gas to count
        }
        assertEquals(setOf(SplitGas.HELIUM, SplitGas.NEON), overrides.keys)
        val overrideLabels = overrides.map { (gas, count) ->
            "${gas.label} · $count ${if (count == 1) "split" else "splits"}"
        }
        val expectedAdjusted = expectedHistoryLabels(assessmentAt(script, 9, overrides))
        assertTrue("The supported overrides should change the historical ETA", expectedBaseline.first() != expectedAdjusted.first())
        ActivityScenario.launch(EdithPlusActivity::class.java).use { screen ->
            screen.awaitLabels("110 scripts on this device")
            screen.click("Select line")
            screen.choose(script)
            screen.choose("9")
            screen.click("Estimate from this line")
            val splitButton = "Expect split in …"
            val baseline = screen.awaitLabels(splitButton)
            assertContainsHistory(baseline, expectedBaseline)
            assertHistoricalOnly(baseline)

            screen.click(splitButton)
            overrideLabels.forEach { screen.click(it) }
            screen.click("Apply split assumptions")
            val adjusted = screen.awaitLabels(splitButton)
            assertContainsHistory(adjusted, expectedAdjusted)
            assertHistoricalOnly(adjusted)
            assertTrue("Expected both split counts after applying: $adjusted", adjusted.containsAll(overrideLabels))

            screen.click(splitButton)
            screen.click("Reset to defaults")
            val restored = screen.awaitLabels(splitButton)
            assertHistoricalOnly(restored)
            assertContainsHistory(restored, expectedBaseline)
            assertEquals(baseline.filter { it.endsWith("by default") }, restored.filter { it.endsWith("by default") })
        }
    }

    private fun assessmentAt(file: String, line: Int, splits: Map<SplitGas, Int> = emptyMap()): HistoricalAssessment =
        historical.estimate(file, line, minimumSeconds = catalog.estimate(file, line).minimumSeconds, splitOverrides = splits)

    private fun expectedHistoryLabels(assessment: HistoricalAssessment): List<String> {
        val estimate = requireNotNull(assessment.estimate) { "Expected a bundled historical estimate: $assessment" }
        val lower = roundedTime(estimate.lowerSeconds)
        val upper = roundedTime(estimate.upperSeconds)
        val label = if (estimate.sampleCount == 1) "Estimated range" else "Historical range"
        val unit = if (estimate.sampleCount == 1) "run" else "runs"
        return listOf(
            if (estimate.typicalSeconds < 30) "Under 1 min" else "About ${roundedTime(estimate.typicalSeconds)}",
            if (lower == upper) "$label around $lower" else "$label $lower to $upper",
            "Based on ${estimate.sampleCount} historical $unit",
        )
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

    private fun assertContainsHistory(displayed: List<String>, expected: List<String>) {
        assertTrue("Expected $expected in result: $displayed", displayed.containsAll(expected))
    }

    private fun assertHistoricalOnly(labels: List<String>) {
        assertTrue("The historical estimate should be shown: $labels", "HISTORICAL ESTIMATE" in labels)
        assertTrue("The result should show one estimate: $labels", labels.none {
            it == "AT LEAST" || it.startsWith("Earliest ") || it.startsWith("Future fixed waits ")
        })
    }

    private fun ActivityScenario<EdithPlusActivity>.choose(query: String) {
        onActivity { activity ->
            val root = activity.findViewById<View>(android.R.id.content)
            root.tree().filterIsInstance<EditText>().single().setText(query)
            val list = root.tree().filterIsInstance<ListView>().single()
            assertEquals("Expected a single match for $query", 1, list.count)
            val row = list.adapter.getView(0, null, list)
            assertTrue(list.performItemClick(row, 0, list.getItemIdAtPosition(0)))
        }
    }

    private fun ActivityScenario<EdithPlusActivity>.click(label: String) {
        awaitLabels(label)
        onActivity { activity ->
            val root = activity.findViewById<View>(android.R.id.content)
            val control = root.tree().filterIsInstance<TextView>().single { it.text.toString() == label }
            val clicked = control.performClick()
            assertTrue("Could not activate '$label'", clicked || (control is RadioButton && control.isChecked))
        }
    }

    private fun ActivityScenario<EdithPlusActivity>.awaitLabels(label: String): List<String> {
        val deadline = SystemClock.elapsedRealtime() + 120_000L
        var labels = emptyList<String>()
        do {
            onActivity { activity ->
                labels = activity.findViewById<View>(android.R.id.content).tree()
                    .filterIsInstance<TextView>().map { it.text.toString() }.toList()
            }
            if (label in labels) return labels
            SystemClock.sleep(150)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError("Missing '$label' on the device. Found $labels")
    }

    private fun ActivityScenario<EdithPlusActivity>.withInstructionRow(
        line: Int,
        action: (ListView, View) -> Unit,
    ) {
        val deadline = SystemClock.elapsedRealtime() + 30_000L
        do {
            var found = false
            onActivity { activity ->
                val list = activity.instructionPicker() ?: return@onActivity
                val row = list.getChildAt(line - 1 - list.firstVisiblePosition) ?: return@onActivity
                if (row.height == 0 || row.top < list.paddingTop || row.bottom > list.height - list.paddingBottom) {
                    return@onActivity
                }
                action(list, row)
                found = true
            }
            if (found) return
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError("Line $line did not come into view in the result picker")
    }

    private fun ActivityScenario<EdithPlusActivity>.awaitEarlierInstruction(previousFirst: Int) {
        val deadline = SystemClock.elapsedRealtime() + 10_000L
        do {
            var first: Int? = null
            onActivity { activity -> first = activity.instructionPicker()?.firstVisiblePosition }
            if (first?.let { it < previousFirst } == true) return
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError("The swipe did not scroll the picker earlier than row $previousFirst")
    }

    private fun EdithPlusActivity.instructionPicker(): ListView? =
        findViewById<View>(android.R.id.content).tree().filterIsInstance<ListView>().singleOrNull()

    private fun tapScreen(point: Point) {
        val downTime = SystemClock.uptimeMillis()
        sendPointer(MotionEvent.ACTION_DOWN, point, downTime)
        sendPointer(MotionEvent.ACTION_UP, point, downTime)
    }

    private fun swipeScreen(start: Point, end: Point) {
        val downTime = SystemClock.uptimeMillis()
        sendPointer(MotionEvent.ACTION_DOWN, start, downTime)
        for (step in 1..8) {
            SystemClock.sleep(25)
            val x = start.x + (end.x - start.x) * step / 8
            val y = start.y + (end.y - start.y) * step / 8
            sendPointer(MotionEvent.ACTION_MOVE, Point(x, y), downTime)
        }
        sendPointer(MotionEvent.ACTION_UP, end, downTime)
    }

    private fun sendPointer(action: Int, point: Point, downTime: Long) {
        val event = MotionEvent.obtain(
            downTime, SystemClock.uptimeMillis(), action, point.x.toFloat(), point.y.toFloat(), 0,
        ).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        try {
            InstrumentationRegistry.getInstrumentation().sendPointerSync(event)
        } finally {
            event.recycle()
        }
    }

    private fun View.tree(): Sequence<View> = sequence {
        yield(this@tree)
        if (this@tree is ViewGroup) {
            for (index in 0 until childCount) yieldAll(getChildAt(index).tree())
        }
    }
}
