package de.messplan.app.edithplus.recognition

import kotlin.math.abs

/** A candidate location in the local script catalog. Source lines are one-based. */
data class PhotoMatch(val file: String, val line: Int, val score: Double, val confident: Boolean)

internal data class VisibleCommand(val text: String, val distance: Double?)

internal data class PhotoAnchor(
    val text: List<String>,
    val before: List<VisibleCommand>,
    val after: List<VisibleCommand>,
    val highlighted: Boolean,
)

internal object ScriptPhotoMatcher {
    private val sourceCall = Regex("""^([a-z][a-z0-9_]{0,48})\s*\(([^)]*)\)""")
    private val visibleCall = Regex("""^([a-z][a-z0-9_ .-]{0,48})[({\[]([^)}\]]{0,110})""")
    private val commentPrefix = Regex("""^\s*(?://|/\s+/|#|;)""")
    private val numericArguments = Regex("""[\d.\-]+(?:\s*[;:,]\s*[\d.\-]+)*""")
    private val filenameExtension = Regex("""(?i)[. ][s58][5s]4\b""")

    fun looksLikeCommand(text: String): Boolean = parseVisible(text) != null

    fun looksLikeTitle(text: String): Boolean =
        !looksLikeCommand(text) && filenameExtension.containsMatchIn(text)

    fun match(
        scripts: Map<String, List<String>>,
        titles: List<String>,
        anchors: List<PhotoAnchor>,
    ): List<PhotoMatch> {
        if (anchors.isEmpty()) return emptyList()
        val titlesByFile = titleScores(scripts.keys, titles)
        val exactTitle = titlesByFile.containsValue(1.0)
        val observations = anchors.map(::readAnchor)
        val candidates = mutableMapOf<Pair<String, Int>, Candidate>()
        scripts.forEach { (file, lines) ->
            val titleScore = titlesByFile.getValue(file)
            // A correctly read filename takes precedence over script clones with the same commands.
            if (titleScore == 0.0 && exactTitle) return@forEach
            val program = lines.mapIndexedNotNull { index, text ->
                parseSource(text)?.let { SourceCommand(index + 1, it) }
            }
            observations.forEach anchorLoop@{ anchor ->
                if (anchor.active.isEmpty() &&
                    (titleScore < 0.65 || anchor.before.isEmpty() || anchor.after.isEmpty())
                ) return@anchorLoop
                program.forEachIndexed { index, current ->
                    val activeScore = anchor.active.maxOfOrNull { it.scoreAgainst(current.command) } ?: 0.0
                    if (anchor.active.isNotEmpty() && activeScore < 0.69) return@forEachIndexed

                    val previous = contextMatch(anchor.before, program, index, -1)
                    val following = contextMatch(anchor.after, program, index, 1)
                    val contextWeight = anchor.before.size + anchor.after.size
                    val context = if (contextWeight == 0) 0.0 else {
                        (previous * anchor.before.size + following * anchor.after.size) / contextWeight
                    }
                    if (anchor.active.isEmpty() && (previous < 0.58 || following < 0.58)) {
                        return@forEachIndexed
                    }
                    val score = if (anchor.active.isEmpty()) {
                        0.60 * context + 0.25 * titleScore
                    } else {
                        0.42 * activeScore + 0.33 * context + 0.25 * titleScore
                    }
                    if (score < 0.34) return@forEachIndexed

                    val eligible = anchor.highlighted && titleScore >= 0.77 && activeScore >= 0.89 &&
                        contextWeight >= 3 && context >= 0.58
                    val candidate = Candidate(file, current.line, score, eligible)
                    val key = file to current.line
                    val existing = candidates[key]
                    if (existing == null || candidate.score > existing.score ||
                        (candidate.score == existing.score && candidate.eligible && !existing.eligible)
                    ) {
                        candidates[key] = candidate
                    }
                }
            }
        }

        val ranked = candidates.values.sortedWith(
            compareByDescending<Candidate> { it.score }.thenBy { it.file }.thenBy { it.line },
        )
        return ranked.take(6).mapIndexed { index, candidate ->
            val margin = candidate.score - (ranked.getOrNull(1)?.score ?: 0.0)
            PhotoMatch(
                candidate.file,
                candidate.line,
                candidate.score,
                index == 0 && candidate.eligible && candidate.score >= 0.78 && margin >= 0.07,
            )
        }
    }

    private fun titleScores(files: Set<String>, titles: List<String>): Map<String, Double> {
        val references = files.associateWith { compact(it) }
        val observed = titles.flatMap { title ->
            val name = title.substringAfterLast('\\').substringAfterLast('/').trim()
            val suffix = filenameExtension.find(name)
            listOf(
                compact(name),
                suffix?.let { compact(name.take(it.range.first)) + "s54" }.orEmpty(),
            )
        }.filter { it.length >= 5 }.distinct()
        val exact = references.values.filterTo(mutableSetOf()) { it in observed }
        val scores = references.mapValues { (_, reference) ->
            when {
                reference in exact -> 1.0
                exact.isNotEmpty() -> 0.0
                else -> observed.maxOfOrNull { guess ->
                    val distance = editDistance(guess, reference)
                    when {
                        guess.endsWith("s54") && lookalike(guess) == lookalike(reference) -> 0.94
                        guess.endsWith("s54") && distance == 1 -> 0.82
                        guess == reference.removeSuffix("s54") -> 0.64
                        distance <= 2 && guess.length >= 8 -> 0.62
                        else -> 0.0
                    }
                } ?: 0.0
            }
        }
        if (scores.values.count { it >= 0.77 } <= 1) return scores
        // The same OCR text can describe several sibling scripts.
        return scores.mapValues { (_, score) -> if (score >= 0.77 && score < 1.0) 0.69 else score }
    }

    private fun readAnchor(anchor: PhotoAnchor): ReadAnchor = ReadAnchor(
        active = anchor.text.mapNotNull(::parseVisible).distinct().map(::ReadCommand),
        before = anchor.before.mapNotNull(::readContext).take(7),
        after = anchor.after.mapNotNull(::readContext).take(7),
        highlighted = anchor.highlighted,
    )

    private fun readContext(row: VisibleCommand): ReadContext? =
        parseVisible(row.text)?.let { ReadContext(ReadCommand(it), row.distance) }

    private fun contextMatch(
        seen: List<ReadContext>,
        program: List<SourceCommand>,
        anchorIndex: Int,
        direction: Int,
    ): Double {
        if (seen.isEmpty()) return 0.0
        val anchor = program[anchorIndex]
        val window = (1..15).mapNotNull { program.getOrNull(anchorIndex + direction * it) }
        var matches = DoubleArray(window.size + 1)
        var totalWeight = 0.0
        // Align nearest-to-farthest in each direction and allow unread rows to be skipped.
        seen.forEachIndexed { index, row ->
            val weight = 1.0 / (1.0 + index * 0.23)
            totalWeight += weight
            val updated = DoubleArray(window.size + 1)
            window.forEachIndexed { sourceIndex, command ->
                val physicalDistance = abs(command.line - anchor.line)
                val positionWeight = row.distance?.let {
                    1.0 / (1.0 + (abs(it - physicalDistance) - 0.5).coerceAtLeast(0.0) * 0.40)
                } ?: 1.0
                val similarity = row.command.scoreAgainst(command.command)
                val evidence = ((similarity - 0.68) / 0.32).coerceIn(0.0, 1.0)
                updated[sourceIndex + 1] = maxOf(
                    matches[sourceIndex + 1],
                    updated[sourceIndex],
                    matches[sourceIndex] + weight * positionWeight * evidence,
                )
            }
            matches = updated
        }
        return matches.last() / totalWeight
    }

    private fun parseSource(text: String): Command? {
        val match = sourceCall.find(text.trim().lowercase()) ?: return null
        val (name, args) = match.destructured
        return Command(compact(name), normalizedArguments(args), args.trim())
    }

    private fun parseVisible(text: String): Command? {
        if (commentPrefix.containsMatchIn(text)) return null
        val match = visibleCall.find(text.trim().lowercase()) ?: return null
        val (name, args) = match.destructured
        return Command(compact(name), normalizedArguments(args), args.trim())
    }

    private fun normalizedArguments(args: String): String =
        args.filter { it.isLetterOrDigit() || it == '-' }

    private fun compact(text: String): String = text.lowercase().filter(Char::isLetterOrDigit)

    private fun lookalike(text: String): String = text.map { char ->
        when (char) {
            'i', 'l' -> '1'
            's' -> '5'
            'o' -> '0'
            else -> char
        }
    }.joinToString("")

    private fun editDistance(first: String, second: String): Int {
        var row = IntArray(second.length + 1) { it }
        var next = IntArray(second.length + 1)
        first.forEachIndexed { firstIndex, a ->
            next[0] = firstIndex + 1
            second.forEachIndexed { secondIndex, b ->
                next[secondIndex + 1] = minOf(
                    row[secondIndex + 1] + 1,
                    next[secondIndex] + 1,
                    row[secondIndex] + if (a == b) 0 else 1,
                )
            }
            val previous = row
            row = next
            next = previous
        }
        return row.last()
    }

    private data class Command(val name: String, val args: String, val rawArgs: String) {
        fun similarity(source: Command): Double {
            val nameMatch = when {
                name == source.name -> 1.0
                abs(name.length - source.name.length) > 2 -> return 0.0
                else -> {
                    val distance = editDistance(name, source.name)
                    if (distance > 2 || (distance > 1 && minOf(name.length, source.name.length) < 8)) return 0.0
                    1.0 - 0.55 * distance / maxOf(name.length, source.name.length)
                }
            }
            val argumentMatch = when {
                numericArguments.matches(source.rawArgs) -> numericSimilarity(source)
                args == source.args -> 1.0
                args.isEmpty() || source.args.isEmpty() -> 0.20
                else -> 1.0 - editDistance(args, source.args).toDouble() / maxOf(args.length, source.args.length)
            }
            return 0.63 * nameMatch + 0.37 * argumentMatch
        }

        private fun numericSimilarity(source: Command): Double {
            val seen = rawArgs.map { char ->
                when (char) {
                    'o' -> '0'
                    'l', 'i', '|' -> '1'
                    's' -> '5'
                    else -> char
                }
            }.filter { it.isLetterOrDigit() || it in ".;:,-" }.joinToString("")
            val expected = source.rawArgs.split(';', ':', ',').map(String::trim)
            if (expected.size > 1) {
                // A missing separator is common, as is a semicolon read as a thin vertical glyph.
                val withOcrSeparators = expected.joinToString("[;:,1]?") { Regex.escape(it) }
                if (Regex(withOcrSeparators).matches(seen)) return 1.0
            } else if (seen == expected.single()) {
                return 1.0
            }
            return if (seen.isEmpty()) 0.20 else 0.34
        }
    }

    private data class SourceCommand(val line: Int, val command: Command)
    private class ReadCommand(private val command: Command) {
        private val scores = mutableMapOf<Command, Double>()

        fun scoreAgainst(source: Command): Double = scores.getOrPut(source) { command.similarity(source) }
    }

    private data class ReadContext(val command: ReadCommand, val distance: Double?)
    private data class ReadAnchor(
        val active: List<ReadCommand>,
        val before: List<ReadContext>,
        val after: List<ReadContext>,
        val highlighted: Boolean,
    )
    private data class Candidate(val file: String, val line: Int, val score: Double, val eligible: Boolean)
}
