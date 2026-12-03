package de.messplan.app.edithplus.recognition

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptPhotoMatcherTest {
    @Test
    fun matchesPhotographedLineWithMisreadSemicolonAndScreenRowGaps() {
        val script = sequenceOf(File("src/main/assets/scripts/cal5small.s54"), File("app/src/main/assets/scripts/cal5small.s54"))
            .first(File::isFile)
            .readLines(Charsets.ISO_8859_1)
        val observed = PhotoAnchor(
            text = listOf("cryo wait(2' I 140)"),
            before = listOf(
                VisibleCommand("wait(60) //flag PGF", 6.0),
                VisibleCommand("cryo_setpoint(2:140) // Fuer Profis", 8.0),
                VisibleCommand("valve_close(5)", 9.0),
            ),
            after = listOf(
                VisibleCommand("wait(1O0)", 1.0),
                VisibleCommand("valve_close(1l)", 2.0),
                VisibleCommand("valve_open(7) //flag_PGF", 3.0),
                VisibleCommand("wait(300)", 4.0),
            ),
            highlighted = true,
        )

        val matches = ScriptPhotoMatcher.match(
            mapOf("cal5small.s54" to script, "cal4small.s54" to script),
            listOf("caI5small.554"),
            listOf(observed),
        )

        assertEquals("cal5small.s54", matches.first().file)
        assertEquals(336, matches.first().line)
        assertTrue("Expected a confident candidate, got $matches", matches.first().confident)
    }

    @Test
    fun repeatedCommandsWithSameContextRemainAmbiguous() {
        val scripts = mapOf("sample.s54" to listOf(
            "wait(100)", "valve_open(7)", "wait(300)", "valve_close(7)",
        ).let { it + it })
        val matches = ScriptPhotoMatcher.match(
            scripts,
            listOf("sample.s54"),
            listOf(PhotoAnchor(
                text = listOf("wait(100)"),
                before = emptyList(),
                after = listOf(
                    VisibleCommand("valve_open(7)", 1.0),
                    VisibleCommand("wait(300)", 2.0),
                    VisibleCommand("valve_close(7)", 3.0),
                ),
                highlighted = true,
            )),
        )

        assertEquals(listOf(1, 5), matches.take(2).map { it.line })
        assertFalse(matches.any { it.confident })
    }

    @Test
    fun differentArgumentRequiresConfirmationDespiteMatchingContext() {
        val matches = ScriptPhotoMatcher.match(
            mapOf("sample.s54" to listOf(
                "cryo_wait(2;140)", "wait(100)", "valve_open(7)", "wait(300)",
            )),
            listOf("sample.s54"),
            listOf(PhotoAnchor(
                text = listOf("cryo_wait(2;145)"),
                before = emptyList(),
                after = listOf(
                    VisibleCommand("wait(100)", 1.0),
                    VisibleCommand("valve_open(7)", 2.0),
                    VisibleCommand("wait(300)", 3.0),
                ),
                highlighted = true,
            )),
        )

        assertEquals(1, matches.first().line)
        assertFalse(matches.first().confident)
    }

    @Test
    fun readsCandidatesWithoutATitleOrHighlight() {
        val matches = ScriptPhotoMatcher.match(
            mapOf("sample.s54" to listOf(
                "cryo_wait(2;140)", "wait(100)", "valve_open(7)", "wait(300)",
            )),
            emptyList(),
            listOf(PhotoAnchor(
                text = listOf("cryo_wait(2;140)"),
                before = emptyList(),
                after = listOf(
                    VisibleCommand("wait(100)", 1.0),
                    VisibleCommand("valve_open(7)", 2.0),
                    VisibleCommand("wait(300)", 3.0),
                ),
                highlighted = false,
            )),
        )

        assertEquals(1, matches.first().line)
        assertFalse(matches.first().confident)
    }
}
