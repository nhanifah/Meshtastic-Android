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

import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.LocalFrame
import kotlin.math.floor

/** A square cell of an East-North grid anchored at a [LocalFrame] origin. */
data class GridCell(val east: Long, val north: Long)

/**
 * Hierarchical (cell-then-sample) weights so that hundreds of samples taken at one stop do not outweigh a drive past
 * many places: weight = confidence × accuracyFactor / n_cell, where n_cell counts the kept samples of the same kind
 * class (packet events, or TRACK fixes) in the same [QcConfig.spatialBinM] cell. Each occupied cell then carries a
 * total weight of about one. Rejected or position-less measurements get weight 0.
 */
object SpatialWeights {
    /** Accuracy factor 1 / (1 + (σ / scale)²), or [QcConfig.unknownAccuracyFactor] when σ is not reported. */
    fun accuracyFactor(accuracyM: Double?, config: QcConfig): Double {
        if (accuracyM == null) return config.unknownAccuracyFactor
        val r = accuracyM / config.accuracyScaleM
        return 1.0 / (1.0 + r * r)
    }

    /** The cell of [p] in a grid of [cellM] metres on the tangent plane of [frame]. */
    fun cellOf(frame: LocalFrame, p: LatLon, cellM: Double): GridCell {
        val v = frame.toLocal(p)
        return GridCell(floor(v.x / cellM).toLong(), floor(v.y / cellM).toLong())
    }

    internal fun assign(work: List<QcWork>, config: QcConfig) {
        val kept = work.filter { !it.rejected && it.position != null }
        val origin = kept.firstOrNull()?.position ?: return
        val frame = LocalFrame(origin)
        val keyed = kept.mapNotNull { w ->
            w.position?.let { Triple(w.m.kind == RowKind.TRACK, cellOf(frame, it, config.spatialBinM), w) }
        }
        val counts = keyed.groupingBy { it.first to it.second }.eachCount()
        keyed.forEach { (isTrack, cell, w) ->
            val n = counts.getValue(isTrack to cell)
            w.weight = w.m.observationConfidence * accuracyFactor(w.m.gpsAccuracyM, config) / n
        }
    }
}
