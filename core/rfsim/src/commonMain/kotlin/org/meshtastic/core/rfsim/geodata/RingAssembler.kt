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

import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.Polygons
import org.meshtastic.core.rfsim.geo.Vec2

/** One polygon of a multipolygon: an outer ring and the inner rings (holes) inside it, no closing vertex repeated. */
data class PolygonRings(val outer: List<LatLon>, val holes: List<List<LatLon>>)

/**
 * Builds closed rings from way geometries, the way OSM multipolygon relations are defined (OSM wiki
 * "Relation:multipolygon/Algorithm"): closed ways are rings on their own; open ways are chained end-to-end (reversing
 * where needed) until they close. Ways that cannot be closed are counted and dropped, never bridged with an invented
 * edge. Endpoints are matched by exact coordinate equality, which holds because both ends are the same OSM node.
 */
object RingAssembler {
    data class Result(val rings: List<List<LatLon>>, val unclosedChains: Int)

    fun assemble(ways: List<List<LatLon>>): Result {
        val rings = mutableListOf<List<LatLon>>()
        val open = ArrayDeque<List<LatLon>>()
        for (w in ways) {
            when {
                isClosed(w) -> rings += w.dropLast(1)
                w.size >= 2 -> open.addLast(w)
            }
        }
        var unclosed = 0
        while (open.isNotEmpty()) {
            val chain = open.removeFirst().toMutableList()
            var idx = nextIndex(open, chain.last())
            while (chain.first() != chain.last() && idx >= 0) {
                val next = open.removeAt(idx)
                chain += (if (next.first() == chain.last()) next else next.reversed()).drop(1)
                idx = nextIndex(open, chain.last())
            }
            if (isClosed(chain)) rings += chain.dropLast(1) else unclosed++
        }
        return Result(rings, unclosed)
    }

    /**
     * Pairs inner rings with the outer ring that contains them (first vertex test, planar in lon/lat, adequate at
     * building scale). Inner rings inside no outer are dropped and counted in the second value.
     */
    fun polygons(outers: List<List<LatLon>>, inners: List<List<LatLon>>): Pair<List<PolygonRings>, Int> {
        val planar = outers.map { r -> r.map { Vec2(it.longitude, it.latitude) } }
        val holes = List(outers.size) { mutableListOf<List<LatLon>>() }
        var orphans = 0
        for (inner in inners) {
            val probe = Vec2(inner[0].longitude, inner[0].latitude)
            val owner = planar.indexOfFirst { Polygons.contains(it, probe) }
            if (owner >= 0) holes[owner] += inner else orphans++
        }
        return outers.mapIndexed { i, o -> PolygonRings(o, holes[i]) } to orphans
    }

    /** Strips the repeated closing vertex of a GeoJSON / OSM ring, if present. */
    fun openRing(ring: List<LatLon>): List<LatLon> =
        if (ring.size > 1 && ring.first() == ring.last()) ring.dropLast(1) else ring

    /** A closed OSM way needs 3 distinct vertices plus the repeated first one. */
    const val MIN_CLOSED_WAY_POINTS = 4

    /** A ring without its closing vertex. */
    const val MIN_RING_POINTS = 3

    fun isClosed(w: List<LatLon>) = w.size >= MIN_CLOSED_WAY_POINTS && w.first() == w.last()

    private fun nextIndex(open: List<List<LatLon>>, end: LatLon) = open.indexOfFirst {
        it.first() == end || it.last() == end
    }
}
