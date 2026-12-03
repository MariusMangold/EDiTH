package de.messplan.app.edithplus.engine

/** Applies observed remaining times and sample split scenarios to the currently loaded script export. */
class HistoricalEstimator(
    private val catalog: ScriptCatalog,
    profiles: HistoricalProfiles,
) {
    private val stale = profiles.fingerprint != null && profiles.fingerprint != HistoricalProfiles.fingerprint(catalog)
    private val profiles = if (stale) HistoricalProfiles.EMPTY else profiles
    private val sampleSplits = SampleSplits(catalog, this.profiles)

    fun estimate(
        file: String,
        line: Int,
        caller: ParentLocation? = null,
        minimumSeconds: Long = 0,
        splitOverrides: Map<SplitGas, Int> = emptyMap(),
    ): HistoricalAssessment {
        require(minimumSeconds >= 0)
        require(splitOverrides.values.all { it >= 0 })
        val observed = catalog.resolve(file) ?: return unavailable("The observed script is missing or ambiguous.")
        val root = if (caller == null) observed else catalog.resolve(caller.file)
            ?: return unavailable("The calling script is missing or ambiguous.")
        if (caller != null && root.commands.none { command ->
                command.line == caller.line && command.line < root.finishLine &&
                    command.targets.any { catalog.resolve(it) == observed }
            }
        ) return unavailable("This call site does not launch the observed script.")
        if (line !in 1..catalog.scripts.getValue(observed.file).size) {
            return unavailable("The observation line is outside the current script.")
        }
        val boundary = if (caller == null) observed.finishLine else observed.closeLine
        val current = observed.commands.firstOrNull { it.line in line..boundary }
            ?: return unavailable("There are no executable instructions after this line.")
        val repeating = observed.body.hasSeveralOccurrences(current.line) ||
            (caller != null && root.body.hasSeveralOccurrences(caller.line)) ||
            (caller != null && observed.commands.any { nameKey(observed.file) in it.targets.map(::nameKey) })
        val scenarios = sampleSplits.forObservation(root, observed, current.line, caller)
        val options = scenarios.map { it.option(splitOverrides[it.gas]) }
        val notes = mutableListOf<String>()
        if (scenarios.any { it.progress == SplitProgress.BRANCH_UNKNOWN }) {
            notes += "The current split branch is unknown. Its optional adjustment is shown separately from the ETA."
        }
        fun withoutHistory(note: String) = HistoricalAssessment(null, options, (listOf(note) + notes).joinToString(" "))
        if (stale) return withoutHistory("Historical profiles are for a different script export.")
        if (repeating) return withoutHistory("The current repetition is unknown.")

        val key = HistoryLocation(nameKey(root.file), nameKey(observed.file), caller?.line ?: 0, current.line, 0)
        var historical = profiles.remaining[key] ?: profiles.remaining[key.copy(occurrence = 1)]
            ?: return withoutHistory("No historical observations cover this script position.")
        if (historical.high < minimumSeconds) {
            return withoutHistory("Historical observations fall below the current script minimum.")
        }
        when (historical.basis) {
            "calibration-family" -> notes += "Historical timing uses comparable calibration scripts."
            "equivalent-suffix" -> notes += "Historical timing uses equivalent remaining sample instructions."
        }
        var oldDelay = TimeRange(0, 0, 0, 0)
        var newDelay = oldDelay
        var modeled = false
        for (scenario in scenarios) {
            val override = splitOverrides[scenario.gas] ?: continue
            val baseline = scenario.defaultCount
            if (baseline == null) {
                if (override > 0 && scenario.progress != SplitProgress.BRANCH_UNKNOWN) {
                    notes += "The historical ${scenario.gas.label.lowercase()} split allowance is unknown. Its adjustment is shown separately."
                }
                continue
            }
            if (override != baseline) {
                oldDelay = oldDelay + scenario.delay(baseline)
                newDelay = newDelay + scenario.delay(override)
                modeled = true
            }
        }
        if (modeled) historical = historical.replacing(oldDelay, newDelay)
        historical = historical.copy(
            typical = maxOf(minimumSeconds, historical.typical),
            low = maxOf(minimumSeconds, historical.low),
            high = maxOf(minimumSeconds, historical.high),
        )
        return HistoricalAssessment(historical.estimate(modeled), options, notes.joinToString(" ").ifEmpty { null })
    }

    private fun unavailable(note: String) = HistoricalAssessment(null, emptyList(), note)
}

private fun List<Statement>.hasSeveralOccurrences(line: Int): Boolean =
    filterIsInstance<RepeatBlock>().any { block ->
        line in block.line..block.lastLine && (block.count != 1L || block.body.hasSeveralOccurrences(line))
    }

private fun TimeRange.replacing(previous: TimeRange, selected: TimeRange): TimeRange {
    val center = shift(typical, selected.typical - previous.typical)
    val low = minOf(center, shift(low, selected.low - previous.high))
    val high = maxOf(center, shift(high, selected.high - previous.low))
    return copy(typical = center, low = low, high = high)
}

private operator fun TimeRange.plus(other: TimeRange): TimeRange = TimeRange(
    addSeconds(typical, other.typical),
    addSeconds(low, other.low),
    addSeconds(high, other.high),
    0,
)

private fun shift(value: Long, difference: Long): Long =
    if (difference < 0) (value + difference).coerceAtLeast(0) else addSeconds(value, difference)
