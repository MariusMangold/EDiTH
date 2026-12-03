package de.messplan.app.edithplus.recognition

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import de.messplan.app.edithplus.AppFiles
import de.messplan.app.edithplus.engine.HistoricalEstimator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExamplePhotoTest {
    @Test
    fun bundledPhotoIdentifiesTheActiveLine() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val catalog = AppFiles.loadCatalog(context)
        val scripts = catalog.scripts
        val photo = AppFiles.loadExample(context)
        val matches = try {
            PhotoRecognizer.recognize(photo, scripts)
        } finally {
            photo.recycle()
        }

        assertTrue("No candidate from the bundled photo", matches.isNotEmpty())
        val best = matches.first()
        assertEquals("cal5small.s54", best.file)
        assertEquals(336, best.line)
        assertTrue("Expected a confident match, got $matches", best.confident)
        val minimum = catalog.estimate(best.file, best.line).minimumSeconds
        assertEquals(3146L, minimum)
        val history = HistoricalEstimator(catalog, AppFiles.loadTimingProfiles(context))
        val assessment = history.estimate(best.file, best.line, minimumSeconds = minimum)
        val remaining = requireNotNull(assessment.estimate)
        // After the setpoint write at 11:10:46, wait(60) puts the photographed instruction
        // at or after 11:11:46. The cryostat reaches 140 K at 11:13:49. The last child
        // launches at 12:33:59, followed by wait(5), giving a modeled finish at 12:34:04.
        val observedWindow = 4815L..4938L
        assertTrue("Unexpected estimate for the monitor photo: $remaining", remaining.typicalSeconds in observedWindow)
        assertTrue("The estimated range should include the observed wait window: $remaining",
            remaining.lowerSeconds <= observedWindow.first && remaining.upperSeconds >= observedWindow.last)
        assertTrue(assessment.splits.isEmpty())
    }
}
