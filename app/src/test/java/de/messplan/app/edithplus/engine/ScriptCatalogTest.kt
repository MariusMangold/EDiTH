package de.messplan.app.edithplus.engine

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptCatalogTest {
    @Test
    fun `keeps original lines and expands nested repeats after the observation`() {
        val source = listOf(
            "display(start) // wait(100)",
            "wait(1)",
            "repeat(3)",
            "  wait(7)",
            "  repeat(2)",
            "    wAiT(4)  // timed inside both repeats",
            "  repeat_end()",
            "repeat_end()",
            "// wait(40)",
            "wait(6)",
            "sample_prep_finished()",
            "wait(800)",
        )
        val catalog = ScriptCatalog(mapOf("Calibration.S54" to "\uFEFF" + source.joinToString("\r\n")))
        assertEquals(source, catalog.scripts["Calibration.S54"])
        assertEquals(52L, catalog.estimate("calibration.s54", 1).minimumSeconds)
        assertEquals(51L, catalog.estimate("calibration.s54", 2).minimumSeconds)
        assertEquals(6L, catalog.estimate("calibration.s54", 6).minimumSeconds)
        assertTrue(catalog.estimate("calibration.s54", 6).notes.any { it.contains("iteration is unknown") })
    }

    @Test
    fun `overlaps child time and counts handshake waits that determine parent finish`() {
        val catalog = catalogOf(
            "parent.s54" to """
                display(start)
                run_script(CHILD.S54)
                wait(5)
                stop_and_wait(half)
                wait(2)
                proceed_script(go)
                wait(3)
                stop_and_wait(done)
                close_script()
            """,
            "child.s54" to """
                wait(8)
                proceed_script(half)
                stop_and_wait(go)
                wait(4)
                proceed_script(done)
                close_script()
            """,
        )
        val estimate = catalog.estimate("parent.s54", 1)
        assertEquals(10L, estimate.directSeconds)
        assertEquals(14L, estimate.minimumSeconds)
        assertTrue(estimate.notes.any { it.contains("timing of signal half") })
        assertTrue(estimate.notes.any { it.contains("timing of signal done") })
    }

    @Test
    fun `recovers a previously launched child blocked by a later parent signal`() {
        val catalog = catalogOf(
            "parent.s54" to """
                run_script(child.s54)
                display(observed)
                wait(5)
                proceed_script(go)
                stop_and_wait(done)
                close_script()
            """,
            "child.s54" to """
                wait(1000)
                stop_and_wait(go)
                wait(4)
                proceed_script(done)
            """,
        )
        assertEquals(9L, catalog.estimate("parent.s54", 2).minimumSeconds)
    }

    @Test
    fun `uses the fastest exclusive branch and flags the unknown RGA result`() {
        val catalog = catalogOf(
            "parent.s54" to """
                display(start)
                rga_check_signal(a;40;8E-11;short.s54;long.s54)
                wait(5)
                stop_and_wait(done)
                wait(2)
                close_script()
            """,
            "short.s54" to """
                wait(7)
                proceed_script(done)
            """,
            "long.s54" to """
                wait(90)
                proceed_script(done)
            """,
        )
        val estimate = catalog.estimate("parent.s54", 1)
        assertEquals(7L, estimate.directSeconds)
        assertEquals(9L, estimate.minimumSeconds)
        assertTrue(estimate.notes.any { it.contains("RGA result") })
    }

    @Test
    fun `allows an unknown external signal and does not wait for an unjoined child`() {
        val catalog = catalogOf(
            "parent.s54" to """
                display(start)
                run_script(child.s54)
                stop_and_wait(external)
                wait(3)
                close_script()
            """,
            "child.s54" to "wait(990)",
        )
        val estimate = catalog.estimate("parent.s54", 1)
        assertEquals(3L, estimate.minimumSeconds)
        assertTrue(estimate.notes.any { it.contains("signal external is unknown") })
    }

    @Test
    fun `reports only gates that contribute to the earliest finish as determining completion`() {
        val catalog = catalogOf(
            "parent.s54" to """
                display(start)
                run_script(child.s54)
                wait(5)
                proceed_script(go)
                wait(100)
                stop_and_wait(done)
                close_script()
            """,
            "child.s54" to """
                stop_and_wait(go)
                wait(4)
                proceed_script(done)
            """,
        )
        val estimate = catalog.estimate("parent.s54", 1)
        assertEquals(105L, estimate.minimumSeconds)
        assertTrue(estimate.notes.none { it.contains("Completion depends") })
    }

    @Test
    fun `does not require a signal emitted in only one alternative`() {
        val catalog = catalogOf(
            "parent.s54" to """
                display(start)
                rga_check_signal(a;40;8E-11;short.s54;long.s54)
                stop_and_wait(done)
                wait(5)
            """,
            "short.s54" to "message(operator prompt)",
            "long.s54" to """
                wait(90)
                proceed_script(done)
            """,
        )
        val estimate = catalog.estimate("parent.s54", 1)
        assertEquals(5L, estimate.minimumSeconds)
        assertTrue(estimate.notes.any { it.contains("signal done is unknown") })
    }

    @Test
    fun `uses the selected parent and launch site when the photo shows a shared child`() {
        val catalog = catalogOf(
            "first.s54" to """
                run_script(CHILD.S54)
                stop_and_wait(done)
                wait(4)
            """,
            "second.s54" to """
                display(another)
                run_script(child.s54)
                stop_and_wait(done)
                wait(9)
            """,
            "child.s54" to """
                wait(20)
                wait(7)
                proceed_script(done)
            """,
        )
        assertEquals(listOf(ParentLocation("first.s54", 1), ParentLocation("second.s54", 2)), catalog.parentLocations("Child.S54"))
        assertEquals(11L, catalog.estimateFromChild("first.s54", 1, "child.s54", 1).minimumSeconds)
        assertEquals(16L, catalog.estimateFromChild("second.s54", 2, "child.s54", 1).minimumSeconds)
    }

    @Test
    fun `flags a missing file and preserves later fixed waits`() {
        val catalog = catalogOf("parent.s54" to """
            display(start)
            run_script(missing.s54)
            wait(4)
        """)
        val reference = "Missing script missing.s54 referenced by parent.s54:2."
        assertTrue(reference in catalog.catalogNotes)
        val estimate = catalog.estimate("parent.s54", 1)
        assertEquals(4L, estimate.minimumSeconds)
        assertTrue(reference in estimate.notes)
    }

    @Test
    fun `matches the supplied calibration and finds its missing related file`() {
        val scripts = generateSequence(File(".").canonicalFile) { it.parentFile }
            .map { File(it, "src/main/assets/scripts") }
            .first { File(it, "cal5small.s54").isFile }
        val sources = scripts.listFiles().orEmpty()
            .filter { it.extension.equals("s54", ignoreCase = true) }
            .associate { it.name to it.readText(Charsets.ISO_8859_1) }
        val catalog = ScriptCatalog(sources)
        assertEquals(110, catalog.scripts.size)
        assertEquals("cryo_wait(2;140)", catalog.scripts.getValue("cal5small.s54")[335].trim())
        val estimate = catalog.estimate("CAL5SMALL.S54", 336)
        assertEquals(3146L, estimate.directSeconds)
        assertEquals(3146L, estimate.minimumSeconds)
        assertEquals("Waiting for cryostat 2 (setpoint 140).", estimate.notes.first())
        assertTrue(catalog.catalogNotes.any { it.contains("StdInfo_4small.s54 referenced by cal4small.s54:") })
    }

    private fun catalogOf(vararg scripts: Pair<String, String>): ScriptCatalog =
        ScriptCatalog(scripts.associate { (file, script) -> file to script.trimIndent() })
}
