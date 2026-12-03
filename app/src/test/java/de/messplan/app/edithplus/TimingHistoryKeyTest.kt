package de.messplan.app.edithplus

import de.messplan.app.edithplus.engine.ParentLocation
import de.messplan.app.edithplus.engine.ScriptCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class TimingHistoryKeyTest {
    @Test
    fun observationsFollowTheExportLineAndCaller() {
        val main = "run_script(child.s54)\nwait(60)"
        val first = ScriptCatalog(mapOf("main.s54" to main, "child.s54" to "wait(3)"))
        val reordered = ScriptCatalog(mapOf("child.s54" to "wait(3)", "main.s54" to main))
        val revised = ScriptCatalog(mapOf("child.s54" to "wait(4)", "main.s54" to main))
        val key = TimingHistory.key(first, "main.s54", 1, null)
        assertEquals(key, TimingHistory.key(reordered, "main.s54", 1, null))
        assertNotEquals(key, TimingHistory.key(revised, "main.s54", 1, null))
        assertNotEquals(key, TimingHistory.key(first, "main.s54", 2, null))
        assertNotEquals(TimingHistory.key(first, "child.s54", 1, null),
            TimingHistory.key(first, "child.s54", 1, ParentLocation("main.s54", 1)))
    }
}
