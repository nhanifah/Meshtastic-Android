/*
 * Copyright (c) 2026 Meshtastic LLC
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package org.meshtastic.core.rfsim.ingest

import kotlinx.serialization.Serializable

/** Why a segment started. */
@Serializable
enum class SegmentStart {
    FILE_START,
    SEQ_RESET,
    TIME_GAP,
}

/** One run inside a file. Times in ms since epoch; sequence numbers are unwrapped. */
@Serializable
data class SegmentInfo(
    val segmentId: Int,
    val start: SegmentStart,
    val startMs: Long?,
    val endMs: Long?,
    val firstSeq: Long?,
    val lastSeq: Long?,
    val rowCount: Int,
)

/**
 * Splitting rules. [resetBacktrack] mirrors `BeaconTracker.RESTART_BACKTRACK` (a number more than 10 below the highest
 * seen is a restarted sender, a smaller step back is reordering). [wrapModuli] are counter widths that can wrap; a drop
 * from within [wrapWindow] of a modulus to below [wrapWindow] is a wraparound, not a reset.
 */
@Serializable
data class SegmentationConfig(
    val resetBacktrack: Long = 10,
    val maxGapMs: Long = DEFAULT_MAX_GAP_MS,
    val wrapModuli: List<Long> = listOf(MODULUS_16, MODULUS_32),
    val wrapWindow: Long = 1000,
)

private const val DEFAULT_MAX_GAP_MS = 30L * 60L * 1000L
private const val MODULUS_16 = 1L shl 16
private const val MODULUS_32 = 1L shl 32

/** Segment assignment of one row (rows given in time order). */
internal class SegmentAssignment(val segmentId: Int, val seqUnwrapped: Long?, val reset: Boolean, val wrapped: Boolean)

/** Assigns segment ids to time-ordered rows: a new run starts on a sequence reset or a time gap. */
object SessionSegmenter {
    internal fun assign(rows: List<MeshtasticRangeTestRow>, config: SegmentationConfig): List<SegmentAssignment> {
        val state = State()
        return rows.map { row ->
            val previous = state.lastTime
            val time = row.timeMillis
            if (previous != null && time != null && time - previous > config.maxGapMs) state.newSegment()
            if (time != null) state.lastTime = time
            val raw = row.seq?.takeIf { row.kind.isPacketEvent }
            if (raw == null) SegmentAssignment(state.segment, row.seq, false, false) else state.place(raw, config)
        }
    }

    /**
     * A drop of more than [SegmentationConfig.resetBacktrack] below the segment's highest seq is a new run only when
     * the number was already seen in this segment or lies below its first one; an unseen number inside the range is a
     * late arrival (flagged as reordering by QC), as when a relayed beacon turns up after newer ones.
     */
    private class State {
        var segment = 0
        var lastTime: Long? = null
        private var maxSeq: Long? = null
        private var minSeq: Long? = null
        private var offset = 0L
        private val seen = HashSet<Long>()

        fun newSegment() {
            segment++
            maxSeq = null
            minSeq = null
            offset = 0L
            seen.clear()
        }

        fun place(raw: Long, config: SegmentationConfig): SegmentAssignment {
            var reset = false
            var wrapped = false
            val m = maxSeq
            if (m != null && raw + offset + config.resetBacktrack < m) {
                val modulus =
                    config.wrapModuli.firstOrNull { m - offset >= it - config.wrapWindow && raw < config.wrapWindow }
                val candidate = raw + offset
                if (modulus != null) {
                    offset += modulus
                    wrapped = true
                } else if (candidate in seen || candidate < (minSeq ?: candidate)) {
                    newSegment()
                    reset = true
                }
            }
            val unwrapped = raw + offset
            seen += unwrapped
            maxSeq = maxOf(maxSeq ?: unwrapped, unwrapped)
            minSeq = minOf(minSeq ?: unwrapped, unwrapped)
            return SegmentAssignment(segment, unwrapped, reset, wrapped)
        }
    }

    /** Summaries of the segments in [measurements]. */
    fun segments(
        measurements: List<RFMeasurement>,
        config: SegmentationConfig = SegmentationConfig(),
    ): List<SegmentInfo> {
        val bySegment = measurements.groupBy { it.segmentId }.entries.sortedBy { it.key }
        return bySegment.map { (id, ms) ->
            val seqs = ms.filter { it.kind.isPacketEvent }.mapNotNull { it.seqUnwrapped }
            val times = ms.mapNotNull { it.timestampMs }
            val firstTime = times.minOrNull()
            val start =
                when {
                    id == 0 -> SegmentStart.FILE_START
                    ms.any { QcFlag.SEQ_RESET in it.qcFlags } -> SegmentStart.SEQ_RESET
                    else -> startReason(measurements, id, firstTime, config)
                }
            SegmentInfo(id, start, firstTime, times.maxOrNull(), seqs.minOrNull(), seqs.maxOrNull(), ms.size)
        }
    }

    private fun startReason(
        all: List<RFMeasurement>,
        id: Int,
        firstTime: Long?,
        config: SegmentationConfig,
    ): SegmentStart {
        val previousEnd = all.filter { it.segmentId == id - 1 }.mapNotNull { it.timestampMs }.maxOrNull()
        return if (previousEnd != null && firstTime != null && firstTime - previousEnd > config.maxGapMs) {
            SegmentStart.TIME_GAP
        } else {
            SegmentStart.SEQ_RESET
        }
    }
}
