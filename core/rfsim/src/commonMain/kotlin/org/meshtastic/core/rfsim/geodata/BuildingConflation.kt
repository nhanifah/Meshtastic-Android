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
package org.meshtastic.core.rfsim.geodata

import org.meshtastic.core.rfsim.geo.Bounds2
import org.meshtastic.core.rfsim.geo.LocalFrame
import org.meshtastic.core.rfsim.geo.Polygons
import org.meshtastic.core.rfsim.geo.StrTree
import org.meshtastic.core.rfsim.geo.Vec2
import org.meshtastic.core.rfsim.model.Building
import org.meshtastic.core.rfsim.model.centroid
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class ConflationResult(val buildings: List<Building>, val mlKept: Int, val mlDropped: Int)

/** A footprint projected into a [LocalFrame], with its exact (shoelace, holes subtracted) area. */
class LocalFootprint(val outer: List<Vec2>, val holes: List<List<Vec2>> = emptyList()) {
    val bounds: Bounds2 = Bounds2.of(outer)
    val areaM2: Double = abs(Polygons.signedArea(outer)) - holes.sumOf { abs(Polygons.signedArea(it)) }
    val centroid: Vec2 = Vec2(outer.sumOf { it.x } / outer.size, outer.sumOf { it.y } / outer.size)

    fun contains(p: Vec2): Boolean = Polygons.contains(outer, p) && holes.none { Polygons.contains(it, p) }
}

/**
 * OSM wins: every OSM building is kept, and an ML footprint is added only where no OSM footprint overlaps it. Overlap
 * means either footprint's vertex centroid lies inside the other, or their intersection-over-union is at least
 * [iouThreshold]. A small threshold (default 0.1) tolerates the 1–2 m misregistration between imagery-derived and
 * mapped outlines without dropping a separate neighbouring building.
 *
 * IoU is computed exactly for the areas (shoelace) and by sampling for the intersection: [samplesPerAxis]² cell centres
 * over the intersection of the two bounding boxes; the error is bounded by the cells crossed by the edges,
 * O(1/[samplesPerAxis]) of the box.
 */
class BuildingConflation(val iouThreshold: Double = 0.1, val samplesPerAxis: Int = 32) {
    fun conflate(osm: List<Building>, ml: List<Building>): ConflationResult {
        if (ml.isEmpty() || osm.isEmpty()) return ConflationResult(osm + ml, ml.size, 0)
        val frame = LocalFrame((osm + ml).map { it.outer.centroid() }.centroid())
        val local = { b: Building ->
            LocalFootprint(b.outer.map { frame.toLocal(it).xy }, b.holes.map { h -> h.map { frame.toLocal(it).xy } })
        }
        val osmLocal = osm.map(local)
        val index = StrTree(osmLocal.map { it.bounds to it })
        val kept = ml.filter { m ->
            val fm = local(m)
            index.query(fm.bounds).none { overlaps(it, fm) }
        }
        return ConflationResult(osm + kept, kept.size, ml.size - kept.size)
    }

    fun overlaps(a: LocalFootprint, b: LocalFootprint): Boolean =
        a.bounds.intersects(b.bounds) && (a.contains(b.centroid) || b.contains(a.centroid) || iou(a, b) >= iouThreshold)

    fun iou(a: LocalFootprint, b: LocalFootprint): Double {
        val minX = max(a.bounds.minX, b.bounds.minX)
        val maxX = min(a.bounds.maxX, b.bounds.maxX)
        val minY = max(a.bounds.minY, b.bounds.minY)
        val maxY = min(a.bounds.maxY, b.bounds.maxY)
        if (minX >= maxX || minY >= maxY) return 0.0
        val dx = (maxX - minX) / samplesPerAxis
        val dy = (maxY - minY) / samplesPerAxis
        var hits = 0
        for (i in 0 until samplesPerAxis) {
            for (j in 0 until samplesPerAxis) {
                val p = Vec2(minX + (i + CELL_CENTRE) * dx, minY + (j + CELL_CENTRE) * dy)
                if (a.contains(p) && b.contains(p)) hits++
            }
        }
        val inter = hits * dx * dy
        val union = a.areaM2 + b.areaM2 - inter
        return if (union <= 0.0) 0.0 else inter / union
    }

    private companion object {
        const val CELL_CENTRE = 0.5
    }
}
