package de.messplan.app.edithplus.engine

import java.util.ArrayDeque

internal data class Observation(
    val command: Command,
    val parentLaunchLine: Int? = null,
    val child: Program? = null,
)

private const val PAST = -1L
private const val PLAN_LIMIT = 100_000

/** Events have one sequential predecessor. A signal wait also depends on its earliest possible producer. */
internal class TimingPlan(
    private val catalog: ScriptCatalog,
    private val root: Program,
    private val observation: Observation,
) {
    private class PlanLimit : RuntimeException()

    private data class Event(val before: Int, val seconds: Long = 0, val note: String? = null)
    private class Fork(val parent: Choice?) {
        val alternatives = listOf(Choice(this, 0), Choice(this, 1))
    }
    private class Choice(val fork: Fork, val alternative: Int)
    private data class Producer(val event: Int, val choice: Choice?)
    private data class Execution(
        val program: Program,
        val choice: Choice?,
        val endLine: Int,
        val root: Boolean,
    )
    private class Gate(val signal: String, val event: Int, val choice: Choice?) {
        var candidates = emptyList<Producer>()
    }

    private val events = mutableListOf(Event(-1))
    private val producers = mutableMapOf<String, MutableList<Producer>>()
    private val opaque = mutableListOf<Producer>()
    private val gates = mutableListOf<Gate>()
    private val programsInProgress = ArrayDeque<String>()
    private val anchorNotes = mutableListOf<String>()
    private var anchor: Int? = null
    private var visited = 0

    fun estimate(direct: Long): Estimate {
        val current = commandNote(observation.command)
        val notes = linkedSetOf<String>()
        if (current != null) notes += current
        val finish: Int
        val times: LongArray
        try {
            finish = build(Execution(root, null, root.finishLine, root = true), 0, findObservation = true)
            notes += anchorNotes
            if (anchor == null) {
                notes += "The selected instruction could not be reached in the selected execution path."
                return Estimate(direct, direct, notes.toList())
            }
            connectSignals()
            times = earliestTimes()
        } catch (_: PlanLimit) {
            notes += "The script's repeats or signal dependencies exceeded the timing analysis limit."
            notes += "The estimate uses the selected script's fixed waits."
            return Estimate(direct, direct, notes.toList())
        }
        notes += relevantNotes(finish, times)
        return Estimate(maxOf(direct, times[finish]), direct, notes.toList())
    }

    private fun build(execution: Execution, start: Int, findObservation: Boolean = false): Int {
        if (programsInProgress.size >= 128) throw PlanLimit()
        programsInProgress += execution.program.file
        val targetLine = when {
            !findObservation -> null
            execution.root -> observation.parentLaunchLine ?: observation.command.line
            else -> observation.command.line
        }
        val finish = buildBlock(execution, execution.program.body, start, targetLine)
        programsInProgress.removeLast()
        return finish
    }

    private fun buildBlock(
        execution: Execution,
        statements: List<Statement>,
        start: Int,
        targetLine: Int?,
    ): Int {
        var cursor = start
        for (statement in statements) {
            if (statement.line > execution.endLine) break
            if (++visited > PLAN_LIMIT) throw PlanLimit()
            cursor = when (statement) {
                is Command -> buildCommand(execution, statement, cursor, targetLine == statement.line)
                is RepeatBlock -> buildRepeat(execution, statement, cursor, targetLine)
            }
        }
        return cursor
    }

    private fun buildRepeat(
        execution: Execution,
        block: RepeatBlock,
        start: Int,
        targetLine: Int?,
    ): Int {
        val observed = targetLine != null && targetLine in block.line..block.lastLine
        var cursor = start
        if (block.count == null) {
            cursor = event(cursor, note = "Unknown repeat extent at ${execution.program.file}:${block.line}.")
            opaque += Producer(cursor, execution.choice)
            if (!observed) return cursor
        }
        val count = when {
            block.count == 0L -> 0L
            block.lastLine >= execution.endLine -> 1L
            else -> block.count ?: 1L
        }
        if (observed && count > 1) anchorNotes += "The current repeat iteration is unknown."
        if (count > PLAN_LIMIT) throw PlanLimit()
        if (count == 0L && targetLine == block.line) return observe(cursor)
        repeat(count.toInt()) { iteration ->
            if (++visited > PLAN_LIMIT) throw PlanLimit()
            val current = observed && iteration.toLong() == count - 1
            val activeLine = targetLine.takeIf { current }
            if (activeLine == block.line) cursor = observe(cursor)
            cursor = buildBlock(execution, block.body, cursor, activeLine)
            if (activeLine != null && activeLine == block.end?.line) cursor = observe(cursor)
        }
        return cursor
    }

    private fun buildCommand(execution: Execution, command: Command, start: Int, selected: Boolean): Int {
        val program = execution.program
        val choice = execution.choice
        val selectingChild = selected && execution.root && observation.parentLaunchLine != null
        val observed = selected && !selectingChild
        val historical = execution.root && anchor == null && !observed
        val location = "${program.file}:${command.line}"
        if (command.name == "wait") {
            if (observed) return observe(start)
            return command.waitSeconds?.let { event(start, it) }
                ?: event(start, note = "Unknown fixed wait at $location.")
        }
        var cursor = start
        when (command.name) {
            "run_script", "rga_check_signal" -> {
                if (command.name == "rga_check_signal") {
                    cursor = event(cursor, note = commandNote(command).takeUnless { historical })
                }
                val targets = command.targets
                when {
                    targets.isEmpty() -> {
                        cursor = event(cursor, note = "Unrecognized ${command.name} arguments at $location.")
                        opaque += Producer(cursor, choice)
                    }
                    selectingChild -> {
                        val child = checkNotNull(observation.child)
                        build(Execution(child, choice, child.closeLine, root = false), cursor, findObservation = true)
                    }
                    targets.size == 1 -> {
                        val target = targets.single()
                        if (catalog.resolve(target) == null) {
                            cursor = event(cursor, note = catalog.referenceNote(program.file, command, target))
                            opaque += Producer(cursor, choice)
                        } else {
                            launch(program, command, target, cursor, choice)
                        }
                    }
                    else -> {
                        val fork = Fork(choice)
                        targets.forEachIndexed { index, target ->
                            launch(program, command, target, cursor, fork.alternatives[index])
                        }
                    }
                }
            }
            "proceed_script" -> {
                val signal = command.arguments.singleOrNull()?.takeIf(String::isNotEmpty)
                if (signal == null) {
                    cursor = event(cursor, note = "Missing signal name at $location.")
                    opaque += Producer(cursor, choice)
                } else {
                    cursor = event(cursor)
                    producers.getOrPut(nameKey(signal), ::mutableListOf) += Producer(cursor, choice)
                }
            }
            "stop_and_wait" -> {
                if (observed) cursor = observe(cursor)
                val signal = command.arguments.singleOrNull()?.takeIf(String::isNotEmpty)
                if (!historical) {
                    if (signal == null) {
                        return event(cursor, note = "Missing signal name at $location.")
                    }
                    cursor = event(cursor)
                    gates += Gate(signal, cursor, choice)
                }
                return cursor
            }
            in immediateCommands -> Unit
            else -> {
                val knownNote = commandNote(command)
                val note = knownNote ?: "Unsupported instruction at $location: ${command.name.ifEmpty { "unrecognized syntax" }}."
                if (observed) cursor = observe(cursor)
                cursor = event(cursor, note = note.takeUnless { historical })
                if (knownNote == null) opaque += Producer(cursor, choice)
                return cursor
            }
        }
        return if (observed) observe(cursor) else cursor
    }

    private fun launch(program: Program, command: Command, target: String, start: Int, choice: Choice?) {
        val child = catalog.resolve(target)
        when {
            child == null -> {
                val at = event(start, note = catalog.referenceNote(program.file, command, target))
                opaque += Producer(at, choice)
            }
            child.file in programsInProgress -> {
                val at = event(start, note = "Repeated conditional launch of ${child.file} can extend the estimate.")
                val possible = possibleSignals(child, mutableSetOf())
                if (possible == null) opaque += Producer(at, choice)
                else for (signal in possible) {
                    producers.getOrPut(signal, ::mutableListOf) += Producer(at, choice)
                }
            }
            else -> build(Execution(child, choice, child.closeLine, root = false), start)
        }
    }

    private fun possibleSignals(program: Program, seen: MutableSet<String>): Set<String>? {
        if (!seen.add(program.file)) return emptySet()
        val signals = mutableSetOf<String>()
        for (command in program.commands) {
            if (command.line > program.closeLine) break
            if (command.name == "proceed_script") {
                val signal = command.arguments.singleOrNull()?.takeIf(String::isNotEmpty) ?: return null
                signals += nameKey(signal)
            }
            for (target in command.targets) {
                val child = catalog.resolve(target) ?: return null
                signals += possibleSignals(child, seen) ?: return null
            }
        }
        return signals
    }

    private fun event(before: Int, seconds: Long = 0, note: String? = null): Int {
        events += Event(before, seconds, note)
        return events.lastIndex
    }

    private fun observe(before: Int): Int {
        check(anchor == null)
        return event(before).also { anchor = it }
    }

    private fun connectSignals() {
        // Events are created in predecessor order. Each subtree is contiguous because launches are built inline.
        val subtreeEnd = IntArray(events.size) { it }
        for (index in events.lastIndex downTo 1) {
            val previous = events[index].before
            subtreeEnd[previous] = maxOf(subtreeEnd[previous], subtreeEnd[index])
        }
        var inspected = 0L
        for (gate in gates) {
            val matching = producers[nameKey(gate.signal)].orEmpty()
            val candidates = buildList {
                for (producer in matching + opaque) {
                    if (++inspected > PLAN_LIMIT * 10L) throw PlanLimit()
                    if (producer.event !in gate.event..subtreeEnd[gate.event] && compatible(gate.choice, producer.choice)) {
                        add(producer)
                    }
                }
            }
            if (coversAlternatives(candidates, gate.choice)) gate.candidates = candidates
        }
    }

    private fun compatible(consuming: Choice?, producing: Choice?): Boolean {
        var first = consuming
        while (first != null) {
            var second = producing
            while (second != null) {
                if (first.fork === second.fork && first !== second) return false
                second = second.fork.parent
            }
            first = first.fork.parent
        }
        return true
    }

    private fun coversAlternatives(producers: List<Producer>, active: Choice?): Boolean {
        val assumed = mutableSetOf<Choice?>()
        var current = active
        while (current != null) {
            assumed += current
            current = current.fork.parent
        }
        assumed += null
        val supplied = mutableSetOf<Choice>()
        for (producer in producers) {
            var choice = producer.choice
            while (choice != null && supplied.add(choice)) {
                if (choice in assumed) return true
                if (choice.fork.alternatives[1 - choice.alternative] !in supplied) break
                choice = choice.fork.parent
            }
            if (choice in assumed) return true
        }
        return false
    }

    private fun earliestTimes(): LongArray {
        val origin = checkNotNull(anchor)
        val times = LongArray(events.size) { PAST }
        val byEvent = gates.associateBy { it.event }
        val dependents = Array(events.size) { mutableListOf<Int>() }
        for (index in 1 until events.size) dependents[events[index].before] += index
        for (gate in gates) for (candidate in gate.candidates) dependents[candidate.event] += gate.event
        val pending = ArrayDeque<Int>()
        val queued = BooleanArray(events.size)
        times[origin] = 0
        pending += origin
        var inspected = 0L
        while (pending.isNotEmpty()) {
            val changed = pending.removeFirst()
            queued[changed] = false
            for (dependent in dependents[changed]) {
                if (++inspected > PLAN_LIMIT * 10L) throw PlanLimit()
                if (dependent == origin) continue
                val event = events[dependent]
                val earlier = times[event.before]
                val sequential = if (earlier == PAST) PAST else addSeconds(earlier, event.seconds)
                val candidates = byEvent[dependent]?.candidates.orEmpty()
                val supplied = candidates.minOfOrNull { times[it.event] } ?: PAST
                val next = maxOf(sequential, supplied)
                if (next > times[dependent]) {
                    times[dependent] = next
                    if (!queued[dependent]) {
                        pending += dependent
                        queued[dependent] = true
                    }
                }
            }
        }
        return times
    }

    private fun relevantNotes(finish: Int, times: LongArray): Set<String> {
        val notes = linkedSetOf<String>()
        val byEvent = gates.associateBy { it.event }
        val determiningGates = mutableSetOf<Int>()
        val traced = BooleanArray(events.size)
        var index = finish
        while (index != anchor && index > 0 && !traced[index]) {
            traced[index] = true
            val before = events[index].before
            val first = byEvent[index]?.candidates?.minByOrNull { times[it.event] }
            index = if (first != null && times[first.event] > times[before]) {
                determiningGates += index
                first.event
            } else {
                before
            }
        }
        val seen = BooleanArray(events.size)
        val pending = ArrayDeque<Int>().apply { add(finish) }
        while (pending.isNotEmpty()) {
            index = pending.removeFirst()
            if (index == anchor || index == 0 || seen[index]) continue
            seen[index] = true
            val event = events[index]
            val gate = byEvent[index]
            if (gate != null) {
                if (gate.candidates.isEmpty()) notes += "Arrival time for signal ${gate.signal} is unknown."
                else if (gate.candidates.size > 1) notes += "Signal ${gate.signal} can come from several launches or branches."
                if (index in determiningGates) {
                    notes += "Completion depends on the timing of signal ${gate.signal}."
                }
                for (candidate in gate.candidates) pending += candidate.event
            }
            event.note?.let(notes::add)
            pending += event.before
        }
        return notes
    }
}

private fun commandNote(command: Command): String? = when (command.name) {
    "wait" -> command.waitSeconds?.let { "The current fixed wait can have 0–$it s remaining." }
        ?: "The current fixed wait duration is unknown."
    "cryo_wait" -> {
        val cryostat = command.arguments.getOrNull(0)?.takeIf(String::isNotEmpty)
        val setpoint = command.arguments.getOrNull(1)?.takeIf(String::isNotEmpty)
        when {
            cryostat == null -> "Cryostat wait duration is unknown."
            setpoint == null -> "Waiting for cryostat $cryostat."
            else -> "Waiting for cryostat $cryostat (setpoint $setpoint)."
        }
    }
    "wait_for_komparator" -> "Comparator wait duration is unknown."
    "stop_and_wait" -> command.arguments.singleOrNull()?.takeIf(String::isNotEmpty)?.let { "Waiting for signal $it." }
    "message" -> "An operator prompt can add time."
    "check_vschalter" -> "Valve switch confirmation can add time."
    "rga_check_signal" -> "The RGA result can select different child scripts."
    "masslynx_finished", "masslynx_load_tunefile", "masslynx_read_signal_vs_mass",
    "masslynx_read_signal_vs_time", "masslynx_set_magnet", "find_single_peak" ->
        "MassLynx and instrument readings can add time."
    else -> null
}

private val immediateCommands = setOf(
    "assign_isotope_mass", "close_plot", "close_script", "cryo_setpoint", "display", "he_dilution",
    "log_mm5400_message", "log_mm5400", "masslynx_set_strobe", "masslynx_set_time_zero", "ne_dilution",
    "open_plot", "pip", "pip3_close", "pip3_open", "plot_export_picture", "plot_x_label", "plot_y_label",
    "plot_y_type", "reset_counter_pip3", "sample_id", "sample_number", "sample_prep_finished", "sample_type",
    "valve_close", "valve_open",
)
