package de.messplan.app.edithplus.engine

import java.util.Locale

data class Estimate(
    val minimumSeconds: Long,
    val directSeconds: Long,
    val notes: List<String>,
)

data class ParentLocation(val file: String, val line: Int)

/** Local S54 source and its timing estimates. Source line numbers start at one. */
class ScriptCatalog(sources: Map<String, String>) {
    val scripts: Map<String, List<String>> = sources.mapValues { (_, text) ->
        text.removePrefix("\uFEFF").lineSequence().toList()
    }

    private val programs = scripts.map { (file, lines) -> parseProgram(file, lines) }
    private val programsByName = programs.groupBy { nameKey(it.file) }

    val catalogNotes: List<String> = buildList {
        for ((_, duplicates) in programsByName) {
            if (duplicates.size > 1) {
                add("Ambiguous script filenames: ${duplicates.joinToString { it.file }}.")
            }
        }
        for (program in programs) {
            addAll(program.parseNotes)
            for (command in program.commands) {
                for (target in command.targets) {
                    if (resolve(target) == null) add(referenceNote(program.file, command, target))
                }
            }
        }
    }

    /** Finds the direct launch and branch sites that can open [file]. */
    fun parentLocations(file: String): List<ParentLocation> {
        val child = resolve(file) ?: return emptyList()
        return programs.flatMap { program ->
            program.commands.mapNotNull { command ->
                if (command.targets.any { resolve(it) == child }) {
                    ParentLocation(program.file, command.line)
                } else {
                    null
                }
            }
        }
    }

    /** Estimates normal completion of the selected script as of a captured instruction. */
    fun estimate(file: String, line: Int): Estimate {
        val program = requireProgram(file)
        val command = commandAtOrAfter(program, line)
            ?: return Estimate(0, 0, listOf("There are no executable instructions after this line."))
        val direct = directWaits(program.body, command.line, program.finishLine)
        return TimingPlan(this, program, Observation(command)).estimate(direct)
    }

    /** Estimates the selected parent's completion from an observed direct child at that launch site. */
    fun estimateFromChild(parentFile: String, launchLine: Int, childFile: String, line: Int): Estimate {
        val parent = requireProgram(parentFile)
        val child = requireProgram(childFile)
        val launch = parent.commands.firstOrNull { it.line == launchLine }
        require(launch != null && launch.line <= parent.finishLine && launch.targets.any { resolve(it) == child }) {
            "${parent.file}:$launchLine does not launch ${child.file}."
        }
        val command = commandAtOrAfter(child, line, child.closeLine)
            ?: return Estimate(0, 0, listOf("There are no executable instructions after this child line."))
        return TimingPlan(this, parent, Observation(command, launch.line, child)).estimate(0)
    }

    internal fun resolve(file: String): Program? = programsByName[nameKey(file)]?.singleOrNull()

    internal fun referenceNote(file: String, command: Command, target: String): String {
        val issue = if (programsByName.containsKey(nameKey(target))) "Ambiguous script" else "Missing script"
        return "$issue $target referenced by $file:${command.line}."
    }

    private fun requireProgram(file: String): Program = requireNotNull(resolve(file)) {
        "Missing or ambiguous script: $file"
    }

    private fun commandAtOrAfter(program: Program, line: Int, limit: Int = program.finishLine): Command? {
        require(line in 1..scripts.getValue(program.file).size) { "Line $line is outside ${program.file}." }
        return program.commands.firstOrNull { it.line in line..limit }
    }
}

internal fun nameKey(name: String): String = name.trim().lowercase(Locale.ROOT)

internal data class Program(
    val file: String,
    val commands: List<Command>,
    val body: List<Statement>,
    val parseNotes: List<String>,
) {
    val closeLine = completionLine(body, setOf("close_script"))
    val finishLine = completionLine(body, setOf("sample_prep_finished", "close_script"))
}

internal sealed interface Statement {
    val line: Int
}

internal data class Command(
    override val line: Int,
    val name: String,
    val arguments: List<String>,
) : Statement {
    val targets: List<String>
        get() = when (name) {
            "run_script" -> arguments.takeIf { it.size == 1 && it[0].isNotEmpty() }.orEmpty()
            "rga_check_signal" -> arguments.drop(3).takeIf { it.size == 2 && it.none(String::isEmpty) }.orEmpty()
            else -> emptyList()
        }

    val waitSeconds: Long?
        get() = arguments.singleOrNull()?.toLongOrNull()?.takeIf { it >= 0 }
}

internal data class RepeatBlock(
    val start: Command,
    val end: Command?,
    val body: List<Statement>,
    val count: Long?,
) : Statement {
    override val line get() = start.line
    val lastLine get() = end?.line ?: Int.MAX_VALUE
}

private val commandOpening = Regex("^([A-Za-z_][A-Za-z_0-9]*)\\s*\\(")

private fun parseProgram(file: String, lines: List<String>): Program {
    val notes = mutableListOf<String>()
    val commands = lines.mapIndexedNotNull { index, source ->
        val code = source.substringBefore("//").trim()
        if (code.isEmpty()) return@mapIndexedNotNull null
        val opening = commandOpening.find(code)
        val lastParenthesis = code.substringBefore(")->").let { head ->
            if (head.length < code.length) head.length else code.lastIndexOf(')')
        }
        if (opening == null || lastParenthesis <= opening.range.last) {
            notes += "Unsupported syntax at $file:${index + 1}."
            return@mapIndexedNotNull Command(index + 1, "", emptyList())
        }
        val arguments = code.substring(opening.range.last + 1, lastParenthesis)
        Command(index + 1, nameKey(opening.groupValues[1]), arguments.split(';').map {
            it.trim().removeSurrounding("\"")
        })
    }

    data class OpenBlock(val start: Command?, val statements: MutableList<Statement> = mutableListOf())
    val stack = mutableListOf(OpenBlock(null))

    fun endRepeat(end: Command?) {
        val open = stack.removeAt(stack.lastIndex)
        val start = checkNotNull(open.start)
        val count = start.waitSeconds.takeIf { end != null }
        if (end == null) notes += "Unclosed repeat at $file:${start.line}."
        else if (count == null) notes += "Unknown repeat count at $file:${start.line}."
        stack.last().statements += RepeatBlock(start, end, open.statements, count)
    }

    for (command in commands) {
        when {
            command.name == "repeat" -> stack += OpenBlock(command)
            command.name == "repeat_end" && stack.size > 1 -> endRepeat(command)
            command.name == "repeat_end" -> {
                notes += "Unmatched repeat_end at $file:${command.line}."
                stack.last().statements += command
            }
            else -> stack.last().statements += command
        }
    }
    while (stack.size > 1) endRepeat(null)
    return Program(file, commands, stack.single().statements, notes)
}

private fun directWaits(statements: List<Statement>, observed: Int, finish: Int): Long {
    var total = 0L
    for (statement in statements) {
        if (statement.line >= finish) break
        when (statement) {
            is Command -> if (statement.line > observed && statement.name == "wait") {
                total = addSeconds(total, statement.waitSeconds ?: 0)
            }
            is RepeatBlock -> if (statement.lastLine >= observed && statement.count != 0L) {
                val count = when {
                    observed >= statement.line -> 1L
                    statement.lastLine >= finish && statement.count != null -> 1L
                    else -> statement.count ?: 0L
                }
                val seconds = directWaits(statement.body, observed, finish)
                val repeats = count.coerceAtMost(Long.MAX_VALUE / seconds.coerceAtLeast(1))
                total = addSeconds(total, seconds * repeats)
            }
        }
    }
    return total
}

private fun completionLine(statements: List<Statement>, names: Set<String>): Int {
    for (statement in statements) {
        when (statement) {
            is Command -> if (statement.name in names) return statement.line
            is RepeatBlock -> if (statement.count != 0L) {
                val finish = completionLine(statement.body, names)
                if (finish != Int.MAX_VALUE) return finish
            }
        }
    }
    return Int.MAX_VALUE
}

internal fun addSeconds(first: Long, second: Long): Long = first + second.coerceAtMost(Long.MAX_VALUE - first)
