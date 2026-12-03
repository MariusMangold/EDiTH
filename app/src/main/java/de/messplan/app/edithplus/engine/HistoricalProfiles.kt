package de.messplan.app.edithplus.engine

import java.io.Reader
import java.security.MessageDigest
import java.util.Locale

enum class SplitGas(val label: String, internal val key: String, internal val script: String) {
    HELIUM("Helium", "he", "splithe.s54"),
    NEON("Neon", "ne", "splitne.s54"),
}

enum class HistoricalConfidence { LOW, MODERATE }

data class HistoricalEstimate(
    val typicalSeconds: Long,
    val lowerSeconds: Long,
    val upperSeconds: Long,
    val sampleCount: Int,
    val confidence: HistoricalConfidence,
)

data class SplitOption(
    val gas: SplitGas,
    val defaultCount: Int?,
    val selectedCount: Int?,
    val supportedCounts: List<Int>,
    val extra: HistoricalEstimate?,
    val excludingInProgress: Boolean,
)

data class HistoricalAssessment(
    val estimate: HistoricalEstimate?,
    val splits: List<SplitOption>,
    val note: String?,
    val milestones: List<MilestoneEstimate> = emptyList(),
)

/** Aggregated historical data. Source logs and individual run identifiers stay off-device. */
class HistoricalProfiles private constructor(
    internal val fingerprint: String?,
    internal val remaining: Map<HistoryLocation, TimeRange>,
    internal val splitTimes: Map<GasStage, Map<Int, TimeRange>>,
    internal val cycles: Map<SplitGas, TimeRange>,
    internal val overlap: Map<GasStage, TimeRange>,
    internal val milestones: Map<MilestoneLocation, RecordedMilestone>,
) {
    companion object {
        val EMPTY = HistoricalProfiles(null, emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap())

        /** Read the versioned UTF-8 TSV emitted by the desktop profile builder. */
        fun read(reader: Reader): HistoricalProfiles {
            val rows = reader.buffered().lineSequence().iterator()
            require(rows.hasNext() && rows.next().removePrefix("\uFEFF") == "GLASKUGEL-HISTORY\t1") {
                "Unrecognized timing profile format."
            }
            var fingerprint: String? = null
            val remaining = mutableMapOf<HistoryLocation, TimeRange>()
            val splits = mutableMapOf<GasStage, MutableMap<Int, TimeRange>>()
            val cycles = mutableMapOf<SplitGas, TimeRange>()
            val overlap = mutableMapOf<GasStage, TimeRange>()
            val milestones = mutableMapOf<MilestoneLocation, RecordedMilestone>()
            var line = 1
            while (rows.hasNext()) {
                val value = rows.next()
                line++
                if (value.isBlank()) continue
                val parts = value.split('\t')
                try {
                    when (parts.first()) {
                        "C" -> {
                            require(parts.size == 2 && fingerprint == null && parts[1].matches(sha256))
                            fingerprint = parts[1]
                        }
                        "P" -> {
                            require(parts.size in 10..11)
                            val key = location(parts)
                            val basis = parts.getOrElse(10) { "direct" }
                            require(basis in setOf("direct", "calibration-family", "equivalent-suffix"))
                            require(remaining.put(key, range(parts, 6).copy(basis = basis)) == null)
                        }
                        "M" -> {
                            require(parts.size == 9)
                            val milestone = requireNotNull(RunMilestone.entries.firstOrNull { it.key == parts[6] })
                            val key = MilestoneLocation(location(parts), milestone)
                            val record = RecordedMilestone(dimension(parts[7], minimum = 1), parts[8].toLong())
                            require(milestones.put(key, record) == null)
                        }
                        "S" -> {
                            require(parts.size == 8)
                            val key = GasStage(profileFile(parts[1], pooled = true), gas(parts[2]))
                            val count = dimension(parts[3])
                            val measurement = range(parts, 4)
                            require(count > 0 || measurement.high == 0L)
                            require(splits.getOrPut(key, ::mutableMapOf).put(count, measurement) == null)
                        }
                        "G" -> {
                            require(parts.size == 6)
                            require(cycles.put(gas(parts[1]), range(parts, 2)) == null)
                        }
                        "A" -> {
                            require(parts.size == 7)
                            val key = GasStage(profileFile(parts[1], pooled = true), gas(parts[2]))
                            require(overlap.put(key, range(parts, 3)) == null)
                        }
                        else -> throw IllegalArgumentException("Unknown record type.")
                    }
                } catch (error: IllegalArgumentException) {
                    throw IllegalArgumentException("Invalid timing profile record at line $line.", error)
                }
            }
            require(fingerprint != null) { "Timing profiles have no script fingerprint." }
            return HistoricalProfiles(fingerprint, remaining, splits, cycles, overlap, milestones)
        }

        /** Changes to executable content or its physical source line numbers invalidate the profiles. */
        fun fingerprint(catalog: ScriptCatalog): String {
            val digest = MessageDigest.getInstance("SHA-256")
            fun hash(text: String) = digest.update(text.toByteArray(Charsets.UTF_8))
            for ((file, lines) in catalog.scripts.entries.sortedBy { it.key.lowercase(Locale.ROOT) }) {
                hash(file.lowercase(Locale.ROOT) + "\n")
                lines.forEachIndexed { index, text ->
                    val code = text.substringBefore("//").lowercase(Locale.ROOT)
                        .filterNot { it in "\t\n\u000B\u000C\r " }
                    if (code.isNotEmpty()) hash("${index + 1}\t$code\n")
                }
                hash("\n")
            }
            return digest.digest().joinToString("") { byte ->
                (byte.toInt() and 0xff).toString(16).padStart(2, '0')
            }
        }

        private val sha256 = Regex("[0-9a-f]{64}")

        private fun profileFile(text: String, pooled: Boolean = false): String {
            require((pooled && text == "*") || (text == nameKey(text) && text.endsWith(".s54")))
            return text
        }

        private fun location(parts: List<String>): HistoryLocation {
            val root = profileFile(parts[1])
            val observed = profileFile(parts[2])
            val launch = dimension(parts[3])
            require(launch > 0 || root == observed)
            return HistoryLocation(root, observed, launch, dimension(parts[4], minimum = 1), dimension(parts[5]))
        }

        private fun range(parts: List<String>, index: Int): TimeRange {
            val typical = parts[index].toLong()
            val low = parts[index + 1].toLong()
            val high = parts[index + 2].toLong()
            require(low in 0..typical && high >= typical)
            return TimeRange(typical, low, high, dimension(parts[index + 3], minimum = 1))
        }

        private fun gas(text: String): SplitGas = requireNotNull(SplitGas.entries.firstOrNull { it.key == text })

        private fun dimension(text: String, minimum: Int = 0): Int = text.toInt().also { require(it >= minimum) }
    }
}

internal data class HistoryLocation(
    val root: String,
    val observed: String,
    val launch: Int,
    val line: Int,
    val occurrence: Int,
)

internal data class GasStage(val root: String, val gas: SplitGas)

internal data class MilestoneLocation(val observation: HistoryLocation, val milestone: RunMilestone)

internal data class RecordedMilestone(val markerLine: Int, val signedSeconds: Long)

internal data class TimeRange(
    val typical: Long,
    val low: Long,
    val high: Long,
    val count: Int,
    val basis: String = "direct",
) {
    fun estimate(modeled: Boolean = false): HistoricalEstimate = HistoricalEstimate(
        typical, low, high, count,
        if (modeled || count < 5 || basis != "direct") HistoricalConfidence.LOW else HistoricalConfidence.MODERATE,
    )
}
