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

import org.meshtastic.core.rfsim.geo.LocalFrame
import org.meshtastic.core.rfsim.geo.normalizeDeg
import kotlin.math.floor

/** A bin key with its numeric bounds (null for categorical bins); [order] sorts the bins. */
private class BinKey(val key: String, val lower: Double?, val upper: Double?, val order: Double)

/**
 * PDR per distance band, grid cell, bearing sector (from the transmitter), time bin, mobility class and environment.
 * Only seqs with a representative row (RECEIVED or MISSED) can be placed; unaccounted seqs are left out here.
 */
internal class PdrBreakdowns(
    outcomes: List<SeqOutcome>,
    private val sessions: List<MeasurementSession>,
    private val config: PdrConfig,
) {
    private val placed = outcomes.filter { it.representative != null }

    fun byDistance(): List<PdrBin> = bins { o ->
        o.representative?.bestDistanceM?.let { d ->
            val i = floor(d / config.distanceBinM)
            val lo = i * config.distanceBinM
            BinKey("${lo.toLong()}-${(lo + config.distanceBinM).toLong()} m", lo, lo + config.distanceBinM, lo)
        }
    }

    fun byGridCell(): List<PdrBin> {
        val origin = placed.firstNotNullOfOrNull { it.representative?.bestPosition } ?: return emptyList()
        val frame = LocalFrame(origin)
        return bins { o ->
            o.representative?.bestPosition?.let { p ->
                val cell = SpatialWeights.cellOf(frame, p, config.gridCellM)
                BinKey("E${cell.east}N${cell.north}", null, null, cell.north * GRID_ORDER + cell.east.toDouble())
            }
        }
    }

    fun byBearing(): List<PdrBin> {
        val width = FULL_TURN_DEG / config.bearingSectors
        return bins { o ->
            o.representative?.bearingFromTxDeg?.let { b ->
                val sector = floor(normalizeDeg(b + width / 2) / width).toInt() % config.bearingSectors
                val centre = sector * width
                val lo = normalizeDeg(centre - width / 2)
                BinKey("${centre.toLong()}°", lo, normalizeDeg(centre + width / 2), centre)
            }
        }
    }

    fun byTime(): List<PdrBin> {
        val start = placed.mapNotNull { it.representative?.timestampMs }.minOrNull() ?: return emptyList()
        return bins { o ->
            o.representative?.timestampMs?.let { t ->
                val i = (t - start) / config.timeBinMs
                val lo = (i * config.timeBinMs).toDouble() / MS_PER_S
                val hi = lo + config.timeBinMs / MS_PER_S
                BinKey("${lo.toLong()}-${hi.toLong()} s", lo, hi, lo)
            }
        }
    }

    fun byMobility(): List<PdrBin> = bins { o ->
        o.representative?.mobility?.let { BinKey(it.name, null, null, it.ordinal.toDouble()) }
    }

    fun byEnvironment(): List<PdrBin> {
        val bySession = sessions.associateBy { it.sessionId }
        val single = sessions.singleOrNull()
        return bins { o ->
            val session = o.representative?.sessionId?.let { bySession[it] } ?: single
            val type = session?.environment?.type ?: return@bins null
            BinKey(type.name, null, null, type.ordinal.toDouble())
        }
    }

    private fun bins(keyOf: (SeqOutcome) -> BinKey?): List<PdrBin> = placed
        .mapNotNull { o -> keyOf(o)?.let { it to o } }
        .groupBy({ it.first.key }, { it })
        .values
        .map { group -> group.first().first to group.map { it.second } }
        .sortedBy { it.first.order }
        .map { (key, members) -> PdrBin(key.key, key.lower, key.upper, PdrCalculator.estimate(members, config.z)) }

    private companion object {
        const val FULL_TURN_DEG = 360.0
        const val MS_PER_S = 1000.0
        const val GRID_ORDER = 1e6
    }
}
