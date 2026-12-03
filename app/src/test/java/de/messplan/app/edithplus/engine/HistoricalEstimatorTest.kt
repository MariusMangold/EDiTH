package de.messplan.app.edithplus.engine

import java.io.StringReader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HistoricalEstimatorTest {
    @Test
    fun sourceLinePositionsAndExecutableChangesInvalidateTheProfiles() {
        val original = ScriptCatalog(mapOf("Example.S54" to "// note\r\nwait(3)\r\nclose_script()"))
        val cosmetic = ScriptCatalog(mapOf("example.s54" to "// different\n WAIT ( 3 ) // note\nClose_Script()"))
        val moved = ScriptCatalog(mapOf("example.s54" to "wait(3)\nclose_script()"))
        val changed = ScriptCatalog(mapOf("example.s54" to "// note\nwait(4)\nclose_script()"))
        val profile = read(original, "P example.s54 example.s54 0 2 0 30 20 45 14")

        assertEquals(HistoricalProfiles.fingerprint(original), HistoricalProfiles.fingerprint(cosmetic))
        assertNotEquals(HistoricalProfiles.fingerprint(original), HistoricalProfiles.fingerprint(moved))
        assertEquals(30, HistoricalEstimator(cosmetic, profile).estimate("example.s54", 2).estimate?.typicalSeconds)
        val stale = HistoricalEstimator(changed, profile).estimate("example.s54", 2)
        assertNull(stale.estimate)
        assertTrue(stale.note.orEmpty().contains("different script export"))
    }

    @Test
    fun childHistoryRequiresAValidCallerAndUnambiguousOccurrence() {
        val catalog = ScriptCatalog(mapOf(
            "root.s54" to "run_script(child.s54)\nrepeat(2)\nrun_script(child.s54)\nrepeat_end()\nclose_script()",
            "child.s54" to "wait(20)\nclose_script()",
        ))
        val profiles = read(catalog, """
            P root.s54 child.s54 1 1 0 80 70 90 14
            P root.s54 child.s54 3 1 0 40 30 50 14
        """)
        val estimator = HistoricalEstimator(catalog, profiles)
        assertNull(estimator.estimate("child.s54", 1).estimate)
        assertNull(estimator.estimate("child.s54", 1, ParentLocation("root.s54", 2)).estimate)
        assertNull(estimator.estimate("child.s54", 1, ParentLocation("root.s54", 3)).estimate)
        assertEquals(80, estimator.estimate("child.s54", 1, ParentLocation("root.s54", 1)).estimate?.typicalSeconds)
    }

    @Test
    fun unobservedSampleStillOffersItsUpcomingSplitStages() {
        val estimator = HistoricalEstimator(sampleScripts(), HistoricalProfiles.EMPTY)
        val early = estimator.estimate("sample-water.s54", 1)
        assertNull(early.estimate)
        assertEquals(listOf(SplitGas.HELIUM, SplitGas.NEON), early.splits.map { it.gas })
        assertEquals(
            listOf(SplitGas.NEON),
            estimator.estimate("sample-water.s54", 6).splits.map { it.gas },
        )
        assertTrue(estimator.estimate("sample-water.s54", 9).splits.isEmpty())
        assertTrue(estimator.estimate("cal2small.s54", 1).splits.isEmpty())
        assertTrue(estimator.estimate("splitHe.s54", 1).splits.isEmpty())
    }

    @Test
    fun overrideReplacesHistoricalNetDelayAndAccountsForConcurrentWork() {
        val catalog = sampleScripts()
        val profiles = read(catalog, """
            P sample-water.s54 sample-water.s54 0 1 0 5000 4500 6000 12
            S sample-water.s54 he 0 0 0 0 3
            S sample-water.s54 he 1 400 380 450 8
            S sample-water.s54 he 2 250 200 300 1
            G he 700 680 730 10
            A sample-water.s54 he 300 250 320 12
        """)
        val estimator = HistoricalEstimator(catalog, profiles)
        fun result(splits: Int) = estimator.estimate(
            "sample-water.s54", 1, splitOverrides = mapOf(SplitGas.HELIUM to splits),
        )
        val baseline = estimator.estimate("sample-water.s54", 1)
        assertEquals(1, baseline.splits.first().defaultCount)
        assertEquals(5000, baseline.estimate?.typicalSeconds)
        assertEquals(4600, result(0).estimate?.typicalSeconds)
        assertEquals(5000, result(2).estimate?.typicalSeconds)
        assertEquals(6400, result(3).estimate?.typicalSeconds)
        val extra = assertNotNull(result(3).splits.first().extra)
        assertEquals(1800, extra.typicalSeconds)
        assertTrue(extra.typicalSeconds < 3 * 700)
        assertEquals(12, result(3).estimate?.sampleCount)
    }

    @Test
    fun observationOfSplitChildChargesOnlyAdditionalSplits() {
        val catalog = sampleScripts()
        val profiles = read(catalog, """
            S sample-water.s54 he 1 400 380 450 8
            G he 700 680 730 10
            A sample-water.s54 he 300 250 320 12
        """)
        val estimator = HistoricalEstimator(catalog, profiles)
        val active = estimator.estimate(
            "splitHe.s54", 1, ParentLocation("sample-water.s54", 2),
            splitOverrides = mapOf(SplitGas.HELIUM to 1),
        )
        val next = active.splits.first()
        assertTrue(next.excludingInProgress)
        assertEquals(0, next.defaultCount)
        assertEquals(700, next.extra?.typicalSeconds)
        assertFalse(active.splits.last().excludingInProgress)
        assertEquals(SplitGas.NEON, active.splits.last().gas)
    }

    @Test
    fun parentWaitingForUnknownSplitBranchDoesNotApplyAnUncertainAdjustment() {
        val catalog = sampleScripts()
        val profiles = read(catalog, """
            P sample-water.s54 sample-water.s54 0 4 0 2000 1900 2400 12
            S sample-water.s54 he 1 400 380 450 8
            G he 700 680 730 10
            A sample-water.s54 he 300 250 320 12
        """)
        val result = HistoricalEstimator(catalog, profiles).estimate(
            "sample-water.s54", 4, splitOverrides = mapOf(SplitGas.HELIUM to 2),
        )
        val stage = result.splits.first()
        assertNull(stage.defaultCount)
        assertFalse(stage.excludingInProgress)
        assertTrue(assertNotNull(stage.extra).typicalSeconds > 0)
        assertEquals(2000, result.estimate?.typicalSeconds)
        assertTrue(result.note.orEmpty().contains("shown separately"))
    }

    @Test
    fun historicalRangeRespectsTheScriptMinimumAndShowsBorrowedEvidence() {
        val catalog = sampleScripts()
        val profiles = read(catalog, "P cal2small.s54 cal2small.s54 0 1 0 80 40 100 8 calibration-family")
        val estimator = HistoricalEstimator(catalog, profiles)
        val result = estimator.estimate("cal2small.s54", 1, minimumSeconds = 60)
        assertEquals(60, result.estimate?.lowerSeconds)
        assertEquals(80, result.estimate?.typicalSeconds)
        assertEquals(HistoricalConfidence.LOW, result.estimate?.confidence)
        assertTrue(result.note.orEmpty().contains("comparable calibration"))
        assertNull(estimator.estimate("cal2small.s54", 1, minimumSeconds = 101).estimate)
    }

    private fun read(catalog: ScriptCatalog, body: String): HistoricalProfiles = HistoricalProfiles.read(
        StringReader(buildString {
            appendLine("GLASKUGEL-HISTORY\t1")
            appendLine("C\t" + HistoricalProfiles.fingerprint(catalog))
            for (record in body.trimIndent().lineSequence().filter { it.isNotBlank() }) {
                appendLine(record.trim().replace(' ', '\t'))
            }
        }),
    )

    private fun sampleScripts() = ScriptCatalog(mapOf(
        "sample-water.s54" to """
            run_script(FHe_1time.s54)
            rga_check_signal(a;4;5E-11;noSplit.s54;splitHe.s54)
            wait(2)
            stop_and_wait(split)
            stop_and_wait(FHe_done)
            rga_check_signal(a;20;2E-11;noSplit.s54;splitNe.s54)
            wait(2)
            stop_and_wait(split)
            sample_prep_finished()
        """.trimIndent(),
        "FHe_1time.s54" to "wait(400)\nproceed_script(FHe_done)\nclose_script()",
        "splitHe.s54" to "wait(670)\nrga_check_signal(a;4;5E-11;noSplit.s54;splitHe.s54)\nclose_script()",
        "splitNe.s54" to "wait(700)\nrga_check_signal(a;20;2E-11;noSplit.s54;splitNe.s54)\nclose_script()",
        "noSplit.s54" to "wait(15)\nproceed_script(split)\nclose_script()",
        "cal2small.s54" to "wait(20)\nsample_prep_finished()",
    ))
}
