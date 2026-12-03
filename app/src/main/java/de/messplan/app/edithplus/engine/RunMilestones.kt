package de.messplan.app.edithplus.engine

enum class RunMilestone(internal val key: String) {
    KF_TRAPPED("kf"),
    TURBO_SWITCH("turbo"),
}

enum class MilestoneState { UPCOMING, REACHED, LIKELY_REACHED, UNAVAILABLE }

data class MilestoneEstimate(
    val milestone: RunMilestone,
    val state: MilestoneState,
    val seconds: Long? = null,
)

internal data class SplitAdjustment(
    val joinLine: Int,
    val previous: TimeRange,
    val selected: TimeRange,
)

internal class RunMilestones(
    private val catalog: ScriptCatalog,
    private val profiles: HistoricalProfiles,
) {
    fun estimate(
        root: Program,
        selectedLine: Int,
        caller: ParentLocation?,
        location: HistoryLocation?,
        adjustments: List<SplitAdjustment> = emptyList(),
    ): List<MilestoneEstimate> {
        val markers = catalog.scripts.getValue(root.file).asSequence().withIndex()
            .takeWhile { it.index + 1 < root.finishLine }
            .mapNotNull { (index, line) -> marker(line)?.let { it to index + 1 } }
            .groupBy({ it.first }, { it.second })
        return markers.map { (milestone, lines) ->
            val markerLine = lines.singleOrNull()
            when {
                markerLine == null || root.body.hasSeveralOccurrences(markerLine) ->
                    MilestoneEstimate(milestone, MilestoneState.UNAVAILABLE)
                // A manual selection is a physical source row. A blank immediately before a
                // marker remains before it, even when the next executable command is after it.
                (caller?.line ?: selectedLine) >= markerLine ->
                    MilestoneEstimate(milestone, MilestoneState.REACHED)
                caller == null && root.commands.none { it.line in selectedLine until markerLine } ->
                    MilestoneEstimate(milestone, MilestoneState.UPCOMING, 0)
                else -> {
                    val eligible = location?.let { observation ->
                        if (caller != null) {
                            listOf(observation)
                        } else {
                            listOf(observation.copy(line = selectedLine), observation)
                                .distinct().filter { it.line < markerLine }
                        }
                    }.orEmpty()
                    val seconds = eligible.firstNotNullOfOrNull { find(it, milestone, markerLine) }
                    when {
                        seconds == null -> MilestoneEstimate(milestone, MilestoneState.UNAVAILABLE)
                        seconds < 0 && caller != null -> MilestoneEstimate(milestone, MilestoneState.LIKELY_REACHED)
                        seconds < 0 -> MilestoneEstimate(milestone, MilestoneState.UNAVAILABLE)
                        else -> MilestoneEstimate(
                            milestone, MilestoneState.UPCOMING, applySplits(seconds, markerLine, adjustments),
                        )
                    }
                }
            }
        }
    }

    private fun find(location: HistoryLocation, milestone: RunMilestone, markerLine: Int): Long? =
        sequenceOf(location, location.copy(occurrence = 1))
            .mapNotNull { profiles.milestones[MilestoneLocation(it, milestone)] }
            .firstOrNull { it.markerLine == markerLine }
            ?.signedSeconds

    private fun applySplits(seconds: Long, markerLine: Int, adjustments: List<SplitAdjustment>): Long {
        var oldDelay = 0L
        var newDelay = 0L
        for (adjustment in adjustments) {
            if (adjustment.joinLine >= markerLine) continue
            oldDelay = addSeconds(oldDelay, adjustment.previous.typical)
            newDelay = addSeconds(newDelay, adjustment.selected.typical)
        }
        return shift(seconds, newDelay - oldDelay)
    }

    private fun marker(line: String): RunMilestone? {
        val comment = line.trimStart()
        if (!comment.startsWith("//")) return null
        val text = comment.drop(2).trim().lowercase().replace(spaces, " ")
        return when (text) {
            "gas is trapped to kf" -> RunMilestone.KF_TRAPPED
            "ab jetzt turbo switch moeglich", "ab jetzt turbo switch möglich" -> RunMilestone.TURBO_SWITCH
            else -> null
        }
    }

    private companion object {
        val spaces = Regex("[\\p{Z}\\s]+")
    }
}
