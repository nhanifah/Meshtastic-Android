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
package org.meshtastic.core.rfsim.mesh

import kotlin.math.log10
import kotlin.math.pow
import kotlin.random.Random

/** The discrete-event state of one flood (see [FloodSimulator]). */
internal class FloodRun(
    private val nodes: List<MeshNode>,
    private val links: LinkMatrix,
    private val config: FloodConfig,
    private val source: Int,
    private val rnd: Random,
) {
    private class Event(val timeMs: Double, val order: Int, val seq: Long, val node: Int, val tx: Tx?, val version: Int)

    private class Tx(val record: TransmissionRecord, val heard: BooleanArray)

    private class Pending(var timeMs: Double, val hopLimit: Int, var version: Int, var late: Boolean = false)

    private val n = nodes.size
    private val queue = ArrayList<Event>()
    private var seq = 0L
    private val transmissions = ArrayList<Tx>()
    private val seen = BooleanArray(n)
    private val hops = IntArray(n) { -1 }
    private val firstSnr = DoubleArray(n) { Double.NaN }
    private val pending = arrayOfNulls<Pending>(n)
    private val hopStart = nodes[source].hopLimit

    fun run(): FloodTrace {
        seen[source] = true
        hops[source] = 0
        pending[source] = Pending(0.0, hopStart, 0)
        push(Event(0.0, START, seq++, source, null, 0))
        var events = 0
        while (queue.isNotEmpty() && events++ < config.maxEventsPerFlood) {
            val e = queue.removeAt(0)
            if (e.tx != null) finish(e.tx, e.timeMs) else start(e)
        }
        return FloodTrace(source, seen.copyOf(), hops.copyOf(), transmissions.map { it.record })
    }

    /** Ordered insertion: time, then END before START at the same instant, then FIFO. */
    private fun push(e: Event) {
        var lo = 0
        var hi = queue.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            val m = queue[mid]
            if (precedes(m, e)) lo = mid + 1 else hi = mid
        }
        queue.add(lo, e)
    }

    private fun precedes(a: Event, b: Event): Boolean = when {
        a.timeMs != b.timeMs -> a.timeMs < b.timeMs
        a.order != b.order -> a.order < b.order
        else -> a.seq < b.seq
    }

    private fun audible(tx: Int, rx: Int): Boolean =
        links.snr(tx, rx).let { !it.isNaN() && it >= config.interfererMinSnrDb }

    private fun start(e: Event) {
        val p = pending[e.node]
        if (p == null || p.version != e.version) return
        val t = e.timeMs
        val busy = transmissions.any {
            it.record.startMs <= t && it.record.endMs > t && audible(it.record.nodeIndex, e.node)
        }
        if (busy) {
            p.timeMs = t + ContentionWindow.channelBusyDelayMs(config.channelUtilizationPct, config.slotTimeMs, rnd)
            p.version++
            push(Event(p.timeMs, START, seq++, e.node, null, p.version))
            return
        }
        pending[e.node] = null
        val heard = BooleanArray(n) { j -> j != e.node && rnd.nextDouble() < links.p(e.node, j) }
        val tx = Tx(TransmissionRecord(e.node, t, t + config.airtimeMs, p.hopLimit), heard)
        transmissions.add(tx)
        push(Event(tx.record.endMs, END, seq++, e.node, tx, 0))
    }

    private fun finish(tx: Tx, t: Double) {
        val r = tx.record
        for (j in 0 until n) {
            if (!tx.heard[j] || !survives(tx, j)) continue
            receive(j, r, t)
        }
    }

    /** Half duplex and capture: false if j transmitted during [tx] or an overlapping audible packet is too strong. */
    @Suppress("ReturnCount")
    private fun survives(tx: Tx, j: Int): Boolean {
        val r = tx.record
        val overlapping = transmissions.filter {
            it !== tx && it.record.startMs < r.endMs && it.record.endMs > r.startMs
        }
        if (overlapping.any { it.record.nodeIndex == j }) return false
        val interferers = overlapping.filter { audible(it.record.nodeIndex, j) }
        if (interferers.isEmpty()) return true
        val signal = links.snr(r.nodeIndex, j)
        val interferenceLin = interferers.sumOf { 10.0.pow(links.snr(it.record.nodeIndex, j) / DB) }
        return !signal.isNaN() && signal - DB * log10(interferenceLin) >= config.captureThresholdDb
    }

    private fun receive(j: Int, r: TransmissionRecord, t: Double) {
        val snr = links.snr(r.nodeIndex, j)
        if (!seen[j]) {
            seen[j] = true
            hops[j] = hopStart - r.hopLimit
            firstSnr[j] = snr
            if (nodes[j].isRebroadcaster && r.hopLimit > 0) {
                val delay = ContentionWindow.rebroadcastDelayMs(nodes[j].role, snr, config.slotTimeMs, rnd)
                pending[j] = Pending(t + delay, r.hopLimit - 1, 0)
                push(Event(t + delay, START, seq++, j, null, 0))
            }
            return
        }
        val p = pending[j] ?: return
        val role = nodes[j].role
        if (role.cancelsOnDuplicate) {
            pending[j] = null
        } else if (role.lateOnDuplicate && !p.late) {
            val late = t + ContentionWindow.worstClientDelayMs(firstSnr[j], config.slotTimeMs)
            p.late = true
            if (late > p.timeMs) {
                p.timeMs = late
                p.version++
                push(Event(late, START, seq++, j, null, p.version))
            }
        }
    }

    private companion object {
        const val END = 0
        const val START = 1
        const val DB = 10.0
    }
}
