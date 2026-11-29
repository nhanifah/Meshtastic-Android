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

/**
 * Sequence-number and ordering checks: duplicate seq, RECEIVED/MISSED conflict for one seq, reordered arrivals, rows
 * out of time order in the file, packet events without seq. Resets and wraparound are flagged by the normalizer.
 */
internal object QcSequenceChecks {
    fun run(work: List<QcWork>) {
        work
            .groupBy { it.m.sessionId to it.m.segmentId }
            .values
            .forEach { segment ->
                val timeOrdered = segment.sortedWith(compareBy({ it.m.timestampMs }, { it.m.recordIndex }))
                duplicates(timeOrdered)
                reordering(timeOrdered)
            }
        work.groupBy { it.m.sessionId }.values.forEach { fileOrder(it) }
        work.filter { it.m.kind.isPacketEvent && it.m.seqUnwrapped == null }.forEach { it.flags += QcFlag.SEQ_MISSING }
    }

    private fun duplicates(timeOrdered: List<QcWork>) {
        timeOrdered
            .filter { it.m.kind.isPacketEvent && it.m.seqUnwrapped != null }
            .groupBy { it.m.seqUnwrapped }
            .values
            .forEach { same ->
                val received = same.filter { it.m.kind == RowKind.RECEIVED }
                val missed = same.filter { it.m.kind == RowKind.MISSED }
                received.drop(1).forEach { it.flags += QcFlag.DUPLICATE_SEQ }
                missed.drop(1).forEach { it.flags += QcFlag.DUPLICATE_SEQ }
                if (received.isNotEmpty()) missed.forEach { it.flags += QcFlag.SEQ_CONFLICT }
            }
    }

    /** A reception whose seq is below one already received in this segment arrived out of order. */
    private fun reordering(timeOrdered: List<QcWork>) {
        var max: Long? = null
        timeOrdered
            .filter { it.m.kind == RowKind.RECEIVED }
            .forEach { w ->
                val seq = w.m.seqUnwrapped ?: return@forEach
                val m = max
                if (m != null && seq < m) w.flags += QcFlag.SEQ_REORDERED
                max = if (m == null) seq else maxOf(m, seq)
            }
    }

    /** A row whose time is earlier than a row before it in the file (MISSED rows carry their earlier due time). */
    private fun fileOrder(rows: List<QcWork>) {
        var maxTime = Long.MIN_VALUE
        rows
            .sortedBy { it.m.recordIndex }
            .forEach { w ->
                val t = w.m.timestampMs
                if (t != null && t < maxTime) w.flags += QcFlag.OUT_OF_ORDER_ROW
                if (t != null) maxTime = maxOf(maxTime, t)
            }
    }
}
