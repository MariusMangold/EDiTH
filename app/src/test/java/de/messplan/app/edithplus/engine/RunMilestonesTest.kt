package de.messplan.app.edithplus.engine

import java.io.StringReader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RunMilestonesTest {
    @Test
    fun usesPhysicalMarkersAndDoesNotAdvanceABlankBeforeOne() {
        val catalog = root("wait(50)", "", " //  GAS\u00A0is\ttrapped   to KF ", "wait(100)", "close_script()")
        val history = profiles(
            catalog,
            "M root.s54 root.s54 0 1 0 kf 3 35",
            "M root.s54 root.s54 0 4 0 kf 3 -8",
            "M root.s54 root.s54 0 1 0 turbo 5 100",
        )
        val estimator = HistoricalEstimator(catalog, history)
        val upcoming = estimator.estimate("root.s54", 1)
        assertNull(upcoming.estimate)
        assertEquals(
            listOf(MilestoneEstimate(RunMilestone.KF_TRAPPED, MilestoneState.UPCOMING, 35)),
            upcoming.milestones,
        )
        assertEquals(
            MilestoneEstimate(RunMilestone.KF_TRAPPED, MilestoneState.UPCOMING, 0),
            estimator.estimate("root.s54", 2).milestones.single(),
        )
        assertEquals(
            listOf(MilestoneEstimate(RunMilestone.KF_TRAPPED, MilestoneState.REACHED)),
            estimator.estimate("root.s54", 3).milestones,
        )
        assertEquals(MilestoneState.REACHED, estimator.estimate("root.s54", 4).milestones.single().state)
    }

    @Test
    fun checksMarkerSourceLineEvenWhenTheExecutableFingerprintIsUnchanged() {
        val old = root("wait(50)", "// gas is trapped to KF", "", "wait(100)", "close_script()")
        val moved = root("wait(50)", "", "// gas is trapped to KF", "wait(100)", "close_script()")
        val removed = root("wait(50)", "", "// operator checks the valve", "wait(100)", "close_script()")
        val history = profiles(old, "M root.s54 root.s54 0 1 0 kf 2 35")
        assertEquals(HistoricalProfiles.fingerprint(old), HistoricalProfiles.fingerprint(moved))
        assertEquals(
            listOf(MilestoneEstimate(RunMilestone.KF_TRAPPED, MilestoneState.UNAVAILABLE)),
            HistoricalEstimator(moved, history).estimate("root.s54", 1).milestones,
        )
        assertTrue(HistoricalEstimator(removed, history).estimate("root.s54", 1).milestones.isEmpty())
    }

    @Test
    fun staleTimingDoesNotPreventKnowingAVisibleMarkerHasBeenReached() {
        val old = root("wait(50)", "// AB JETZT Turbo switch möglich", "close_script()")
        val revised = root("wait(60)", "// AB JETZT Turbo switch möglich", "close_script()")
        val estimator = HistoricalEstimator(revised, profiles(old, "M root.s54 root.s54 0 1 0 turbo 2 35"))
        assertEquals(
            MilestoneEstimate(RunMilestone.TURBO_SWITCH, MilestoneState.UNAVAILABLE),
            estimator.estimate("root.s54", 1).milestones.single(),
        )
        assertEquals(MilestoneState.REACHED, estimator.estimate("root.s54", 2).milestones.single().state)
    }

    @Test
    fun aChildCanForecastOrInferAPastMilestoneWithoutProvingIt() {
        val catalog = ScriptCatalog(mapOf(
            "root.s54" to """
                run_script(child.s54)
                // gas is trapped to KF
                wait(40)
                run_script(child.s54)
                close_script()
            """.trimIndent(),
            "child.s54" to "wait(60)\nwait(80)\nclose_script()",
        ))
        val history = profiles(
            catalog,
            "M root.s54 child.s54 1 1 0 kf 2 15",
            "M root.s54 child.s54 1 2 0 kf 2 -45",
        )
        val estimator = HistoricalEstimator(catalog, history)
        val early = ParentLocation("root.s54", 1)
        val late = ParentLocation("root.s54", 4)
        assertTrue(estimator.estimate("child.s54", 1).milestones.isEmpty())
        assertEquals(
            MilestoneEstimate(RunMilestone.KF_TRAPPED, MilestoneState.UPCOMING, 15),
            estimator.estimate("child.s54", 1, early).milestones.single(),
        )
        assertEquals(
            MilestoneEstimate(RunMilestone.KF_TRAPPED, MilestoneState.LIKELY_REACHED),
            estimator.estimate("child.s54", 2, early).milestones.single(),
        )
        assertEquals(MilestoneState.REACHED, estimator.estimate("child.s54", 1, late).milestones.single().state)
        assertEquals(MilestoneState.UNAVAILABLE, estimator.estimate("child.s54", 3, early).milestones.single().state)
    }

    @Test
    fun splitAdjustmentsAffectOnlyMarkersAfterTheStage() {
        val sample = "sample-water-evening.s54"
        val catalog = ScriptCatalog(mapOf(
            sample to """
                wait(30)
                // gas is trapped to KF
                rga_check_signal(a;4;5E-11;noSplit.s54;splitHe.s54)
                stop_and_wait(split)
                // AB JETZT TURBO SWITCH MOEGLICH
                wait(60)
                sample_prep_finished()
            """.trimIndent(),
            "splitHe.s54" to "wait(670)\nrga_check_signal(a;4;5E-11;noSplit.s54;splitHe.s54)\nclose_script()",
            "noSplit.s54" to "wait(15)\nproceed_script(split)\nclose_script()",
        ))
        val history = profiles(
            catalog,
            "M $sample $sample 0 1 0 kf 2 20",
            "M $sample $sample 0 1 0 turbo 5 200",
            "S $sample he 0 0 0 0 12",
            "S $sample he 1 400 380 450 3",
        )
        val estimator = HistoricalEstimator(catalog, history)
        val baseline = estimator.estimate(sample, 1)
        val override = estimator.estimate(sample, 1, splitOverrides = mapOf(SplitGas.HELIUM to 1))
        assertEquals(listOf(20L, 200L), baseline.milestones.map { it.seconds })
        assertEquals(listOf(20L, 600L), override.milestones.map { it.seconds })
    }

    private fun root(vararg lines: String) = ScriptCatalog(mapOf("root.s54" to lines.joinToString("\n")))

    private fun profiles(catalog: ScriptCatalog, vararg records: String): HistoricalProfiles = HistoricalProfiles.read(
        StringReader(buildString {
            appendLine("GLASKUGEL-HISTORY\t1")
            appendLine("C\t" + HistoricalProfiles.fingerprint(catalog))
            for (record in records) appendLine(record.replace(' ', '\t'))
        }),
    )
}
