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
import org.meshtastic.core.rfsim.model.Building
import org.meshtastic.core.rfsim.model.HeightSource

/**
 * SYNTHETIC fixtures authored for these tests. Coordinates are offsets (units of 1e-4 degree, ~11 m) from an arbitrary
 * base point; nothing here is real OSM or Microsoft data.
 */
internal object Fixtures {
    const val BASE_LAT = -6.2
    const val BASE_LON = 106.8
    private const val STEP = 1e-4

    fun ll(dy: Double, dx: Double) = LatLon(BASE_LAT + dy * STEP, BASE_LON + dx * STEP)

    fun pt(dy: Double, dx: Double): String = ll(dy, dx).let { """{"lat":${it.latitude},"lon":${it.longitude}}""" }

    fun geom(vararg p: Pair<Double, Double>) = p.joinToString(",", "[", "]") { pt(it.first, it.second) }

    /** Closed square ring (first vertex repeated) of side [s] at (y, x). */
    fun square(y: Double, x: Double, s: Double) = arrayOf(y to x, y to x + s, y + s to x + s, y + s to x, y to x)

    fun building(id: String, y: Double, x: Double, s: Double, dataset: String = "test@1") = Building(
        id = id,
        outer = square(y, x, s).dropLast(1).map { ll(it.first, it.second) },
        heightM = 10.0,
        heightSigmaM = 1.0,
        heightSource = HeightSource.EXPLICIT_HEIGHT,
        dataset = dataset,
    )

    /** `out geom` answer: multipolygon with a hole from two outer ways, a house, an outline with a part, vegetation. */
    val overpassGeom: String =
        """
        {"version":0.6,"generator":"synthetic","osm3s":{"timestamp_osm_base":"2026-11-20T10:00:00Z"},"elements":[
          {"type":"relation","id":10,"tags":{"type":"multipolygon","building":"apartments","building:levels":"4"},
           "members":[
             {"type":"way","ref":1,"role":"outer","geometry":${geom(0.0 to 0.0, 0.0 to 2.0, 2.0 to 2.0)}},
             {"type":"way","ref":2,"role":"outer","geometry":${geom(0.0 to 0.0, 2.0 to 0.0, 2.0 to 2.0)}},
             {"type":"way","ref":3,"role":"inner","geometry":${geom(*square(0.5, 0.5, 1.0))}}
           ]},
          {"type":"way","id":20,"tags":{"building":"house","height":"7 m","building:material":"brick"},
           "geometry":${geom(*square(5.0, 0.0, 1.0))}},
          {"type":"way","id":30,"tags":{"building":"commercial"},"geometry":${geom(*square(10.0, 0.0, 4.0))}},
          {"type":"way","id":31,"tags":{"building:part":"yes","height":"40"},"geometry":${geom(
            *square(11.0, 1.0, 1.0),
        )}},
          {"type":"way","id":40,"tags":{"natural":"wood","leaf_type":"needleleaved"},
           "geometry":${geom(*square(20.0, 0.0, 5.0))}},
          {"type":"way","id":41,"tags":{"natural":"tree_row"},"geometry":${geom(30.0 to 0.0, 30.0 to 5.0)}},
          {"type":"node","id":42,"lat":${ll(35.0, 0.0).latitude},"lon":${ll(35.0, 0.0).longitude},
           "tags":{"natural":"tree","height":"12"}},
          {"type":"way","id":43,"tags":{"leisure":"park"},"geometry":${geom(*square(40.0, 0.0, 3.0))}}
        ]}
        """
            .trimIndent()

    /** `out body` + nodes: the relation references its ways, ways reference nodes; no inline geometry anywhere. */
    val overpassBody: String = run {
        val outer = square(0.0, 0.0, 2.0).dropLast(1)
        val inner = square(0.5, 0.5, 1.0).dropLast(1)
        val nodes =
            (outer + inner).mapIndexed { i, p ->
                val q = ll(p.first, p.second)
                """{"type":"node","id":${100 + i},"lat":${q.latitude},"lon":${q.longitude}}"""
            }
        """
        {"version":0.6,"osm3s":{"timestamp_osm_base":"2026-11-21T00:00:00Z"},"elements":[
          ${nodes.joinToString(",\n")},
          {"type":"way","id":1,"nodes":[100,101,102,103,100]},
          {"type":"way","id":2,"nodes":[104,105,106,107,104]},
          {"type":"way","id":3,"tags":{"building":"school"},"nodes":[100,101,102,103,999]},
          {"type":"relation","id":7,"tags":{"type":"multipolygon","building":"yes"},"members":[
            {"type":"way","ref":1,"role":"outer"},{"type":"way","ref":2,"role":"inner"}]}
        ]}
        """
            .trimIndent()
    }
}
