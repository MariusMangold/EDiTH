package de.messplan.app.edithplus.engine

internal enum class SplitProgress { AHEAD, IN_PROGRESS, BRANCH_UNKNOWN }

internal data class SplitStage(
    val root: Program,
    val gas: SplitGas,
    val launch: Int,
    val join: Int,
    val cycleWaits: Long,
    val concurrentCommands: List<Pair<String, List<String>>>,
)

internal class SampleSplits(
    private val catalog: ScriptCatalog,
    private val profiles: HistoricalProfiles,
) {
    private val stages = sampleNames.mapNotNull(catalog::resolve).flatMap(::findStages)

    fun forObservation(root: Program, program: Program, line: Int, caller: ParentLocation?): List<SplitScenario> {
        return stages.filter { it.root == root }.mapNotNull { stage ->
            val progress = if (caller == null) {
                when {
                    line <= stage.launch -> SplitProgress.AHEAD
                    line <= stage.join -> SplitProgress.BRANCH_UNKNOWN
                    else -> null
                }
            } else {
                childProgress(stage, program, line, caller.line)
            }
            progress?.let { scenario(stage, it) }
        }
    }

    private fun childProgress(stage: SplitStage, child: Program, line: Int, callerLine: Int): SplitProgress? {
        val split = stages.firstOrNull { it.root == stage.root && it.launch == callerLine }
        if (split != null && nameKey(child.file) == split.gas.script) {
            val recursive = child.commands.firstOrNull { it.isSplitBranch(split.gas) }
            if (recursive == null || line > recursive.line) return null
            return when {
                stage == split -> SplitProgress.IN_PROGRESS
                stage.launch > split.join -> SplitProgress.AHEAD
                else -> null
            }
        }
        if (callerLine >= stage.launch) return null
        val childSignals = child.body.filterIsInstance<Command>().filter { it.name == "proceed_script" }
        val alreadySent = childSignals.filter { it.line <= line }.mapNotNull { it.signal() }.toSet()
        val signalsAhead = childSignals.filter { it.line > line }.mapNotNull { it.signal() } - alreadySent
        if (signalsAhead.isEmpty()) return null
        // The parent must still be before this gas stage if it needs a signal this child has yet to send.
        val rootCommands = stage.root.body.filterIsInstance<Command>()
        val requiredGate = rootCommands.firstOrNull { command ->
            command.line in (callerLine + 1) until stage.launch && command.name == "stop_and_wait" &&
                command.signal() in signalsAhead
        } ?: return null
        val signal = checkNotNull(requiredGate.signal())
        val previousGate = rootCommands.lastOrNull {
            it.line < callerLine && it.name == "stop_and_wait" && it.signal() == signal
        }
        if (rootCommands.any { command ->
                command.line in ((previousGate?.line ?: 0) + 1) until requiredGate.line && command.line != callerLine &&
                    ((command.name == "proceed_script" && command.signal() == signal) ||
                        command.targets.any { couldSignal(it, signal, emptySet()) })
            }
        ) return null
        return SplitProgress.AHEAD
    }

    private fun couldSignal(file: String, signal: String, visited: Set<String>): Boolean {
        val key = nameKey(file)
        if (key in visited) return false
        val program = catalog.resolve(file) ?: return true
        return program.commands.any { command ->
            (command.name == "proceed_script" && command.signal() == signal) ||
                command.targets.any { couldSignal(it, signal, visited + key) }
        }
    }

    private fun scenario(stage: SplitStage, progress: SplitProgress): SplitScenario {
        val keys = compatibleKeys(stage)
        val measuredKey = keys.firstOrNull { profiles.splitTimes[it]?.isNotEmpty() == true }
        val rows = measuredKey?.let { key ->
            profiles.splitTimes.getValue(key).mapValues { (_, time) ->
                if (key == keys.first()) time else time.copy(basis = "equivalent-suffix")
            }
        }.orEmpty()
        val cycle = profiles.cycles[stage.gas] ?: TimeRange(stage.cycleWaits, stage.cycleWaits, stage.cycleWaits, 0)
        val slack = keys.firstNotNullOfOrNull { profiles.overlap[it] }
            ?: inferOverlap(rows, cycle, stage.concurrentCommands.isNotEmpty())
        return SplitScenario(stage.gas, stage.join, progress, rows, cycle, slack)
    }

    private fun compatibleKeys(stage: SplitStage): List<GasStage> = buildList {
        add(GasStage(nameKey(stage.root.file), stage.gas))
        if (stage.concurrentCommands.isNotEmpty()) {
            for (candidate in stages) {
                if (candidate.root != stage.root && candidate.gas == stage.gas &&
                    candidate.concurrentCommands == stage.concurrentCommands
                ) add(GasStage(nameKey(candidate.root.file), stage.gas))
            }
        }
        add(GasStage("*", stage.gas))
    }

    private fun findStages(root: Program): List<SplitStage> {
        if (root.commands.none { it.name == "sample_prep_finished" }) return emptyList()
        val commands = root.body.filterIsInstance<Command>().filter { it.line < root.finishLine }
        return SplitGas.entries.mapNotNull { gas ->
            val cycle = catalog.resolve(gas.script) ?: return@mapNotNull null
            val terminal = catalog.resolve("nosplit.s54") ?: return@mapNotNull null
            if (terminal.body.filterIsInstance<Command>()
                    .none { it.name == "proceed_script" && it.signal() == "split" }
            ) return@mapNotNull null
            val launch = commands.singleOrNull { it.isSplitBranch(gas) } ?: return@mapNotNull null
            val recursive = cycle.body.filterIsInstance<Command>().singleOrNull { it.isSplitBranch(gas) }
                ?: return@mapNotNull null
            val cycleWaits = cycle.body.filterIsInstance<Command>()
                .filter { it.line < recursive.line && it.name == "wait" }
                .fold(0L) { total, command -> addSeconds(total, command.waitSeconds ?: return@mapNotNull null) }
            if (cycleWaits == 0L) return@mapNotNull null
            val join = commands.firstOrNull { it.line > launch.line && it.name == "stop_and_wait" }
                ?.takeIf { it.signal() == "split" } ?: return@mapNotNull null
            val concurrent = concurrentCommands(commands, gas, launch.line, join.line)
            SplitStage(root, gas, launch.line, join.line, cycleWaits, concurrent)
        }.sortedBy { it.launch }
    }

    private fun concurrentCommands(
        commands: List<Command>,
        gas: SplitGas,
        launch: Int,
        join: Int,
    ): List<Pair<String, List<String>>> {
        val fastCal = if (gas == SplitGas.HELIUM) "fhe_1time.s54" else "fne_1time.s54"
        val signal = if (gas == SplitGas.HELIUM) "fhe_done" else "fne"
        val start = commands.lastOrNull { it.line < launch && nameKey(it.targets.singleOrNull().orEmpty()) == fastCal }
        val finish = commands.firstOrNull { it.line > join && it.name == "stop_and_wait" }
        if (start == null || finish?.signal() != signal) return emptyList()
        val child = catalog.resolve(fastCal) ?: return emptyList()
        if (child.commands.none { it.name == "proceed_script" && it.signal() == signal }) return emptyList()
        return commands.filter { it.line in start.line..finish.line }.map { it.name to it.arguments.map(::nameKey) }
    }

    private fun inferOverlap(rows: Map<Int, TimeRange>, cycle: TimeRange, possible: Boolean): TimeRange {
        if (!possible) return zero
        val evidence = rows.filterKeys { it > 0 }
        if (evidence.isEmpty()) return TimeRange(0, 0, Long.MAX_VALUE, 0)
        // Differences between gross cycle length and the measured stage delay capture parallel slack.
        val slack = evidence.map { (count, time) ->
            val gross = multiply(cycle.typical, count.toLong())
            (gross - time.typical).coerceAtLeast(0) to time.count
        }
        val typical = weightedMedian(slack) ?: 0
        val low = evidence.minOf { (count, time) ->
            (multiply(cycle.low, count.toLong()) - time.high).coerceAtLeast(0)
        }
        val high = evidence.maxOf { (count, time) ->
            (multiply(cycle.high, count.toLong()) - time.low).coerceAtLeast(0)
        }
        return TimeRange(typical, minOf(typical, low), maxOf(typical, high), evidence.values.maxOf { it.count })
    }

    private fun Command.signal() = arguments.singleOrNull()?.let(::nameKey)

    private fun Command.isSplitBranch(gas: SplitGas): Boolean =
        name == "rga_check_signal" && targets.map(::nameKey) == listOf("nosplit.s54", gas.script)

    companion object {
        private val sampleNames = listOf(
            "sample-water.s54", "sample-water-evening.s54", "sample-air-evening.s54",
        )
    }
}

internal class SplitScenario(
    val gas: SplitGas,
    val joinLine: Int,
    val progress: SplitProgress,
    private val measured: Map<Int, TimeRange>,
    private val cycle: TimeRange,
    private val slack: TimeRange,
) {
    val defaultCount: Int? = when (progress) {
        SplitProgress.AHEAD -> weightedMedian(measured.map { (count, range) -> count.toLong() to range.count })?.toInt()
        SplitProgress.IN_PROGRESS -> weightedMedian(
            measured.filterKeys { it > 0 }.map { (count, range) -> (count - 1L) to range.count },
        )?.toInt()
        SplitProgress.BRANCH_UNKNOWN -> null
    }

    fun option(override: Int?): SplitOption {
        val selected = override ?: defaultCount
        val counts = (0..5).toSet() + measured.keys.map { count ->
            if (progress == SplitProgress.IN_PROGRESS) (count - 1).coerceAtLeast(0) else count
        }
        val extra = selected?.let { count ->
            delay(count).estimate(modeled = progress != SplitProgress.AHEAD || count !in measured)
        }
        return SplitOption(gas, defaultCount, selected, counts.sorted(), extra, progress == SplitProgress.IN_PROGRESS)
    }

    fun delay(count: Int): TimeRange {
        if (count == 0) return zero.copy(count = measured[0]?.count ?: 0)
        if (progress == SplitProgress.AHEAD) return netDelay(count.toLong())
        if (progress == SplitProgress.BRANCH_UNKNOWN) {
            val delayed = netDelay(count + 1L)
            val underway = netDelay(1L)
            val before = netDelay(count.toLong())
            return TimeRange(
                maxOf(before.typical, delayed.typical - underway.typical),
                minOf(before.low, (delayed.low - underway.high).coerceAtLeast(0)),
                maxOf(before.high, multiply(cycle.high, count.toLong())),
                minOf(before.count, delayed.count),
            )
        }
        // The split already running is part of the current run. Only charge the marginal delay.
        val underway = netDelay(1L)
        val total = netDelay(count + 1L)
        val typical = (total.typical - underway.typical).coerceAtLeast(0)
        return TimeRange(
            typical,
            minOf(typical, (total.low - underway.high).coerceAtLeast(0)),
            maxOf(typical, (total.high - underway.low).coerceAtLeast(0), multiply(cycle.high, count.toLong())),
            minOf(underway.count, total.count),
        )
    }

    private fun netDelay(count: Long): TimeRange {
        val known = measured.filterKeys { it > 0 }.toSortedMap()
        val exact = known.entries.firstOrNull { it.key.toLong() == count }?.value
        val lower = known.filterKeys { it < count }.values
        val upper = known.entries.firstOrNull { it.key > count }
        val projected = exact ?: TimeRange(
            (multiply(cycle.typical, count) - slack.typical).coerceAtLeast(0),
            (multiply(cycle.low, count) - slack.high).coerceAtLeast(0),
            (multiply(cycle.high, count) - slack.low).coerceAtLeast(0),
            listOf(cycle.count, slack.count).filter { it > 0 }.minOrNull() ?: 0,
        )
        // A faster historical cohort cannot make additional splits shorten the same run.
        val floor = lower.maxOfOrNull { it.typical } ?: 0
        val ceiling = if (exact == null && upper != null) maxOf(floor, upper.value.typical) else Long.MAX_VALUE
        val typical = projected.typical.coerceIn(floor, ceiling)
        return TimeRange(
            typical,
            minOf(typical, maxOf(projected.low, lower.maxOfOrNull { it.low } ?: 0)),
            maxOf(typical, projected.high, lower.maxOfOrNull { it.high } ?: 0),
            projected.count,
            projected.basis,
        )
    }
}

private val zero = TimeRange(0, 0, 0, 0)

private fun multiply(value: Long, count: Long): Long =
    if (value == 0L || count <= Long.MAX_VALUE / value) value * count else Long.MAX_VALUE

private fun weightedMedian(values: List<Pair<Long, Int>>): Long? {
    val half = (values.sumOf { it.second.toLong() } + 1) / 2
    var seen = 0L
    return values.sortedBy { it.first }.firstOrNull { (_, count) ->
        seen += count
        seen >= half
    }?.first
}
