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
package org.meshtastic.core.rfsim.geo

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GeoTest {
    @Test
    fun vincentyMatchesReferenceFlindersPeakToBuninyong() {
        // Vincenty's own worked example (Geoscience Australia): 54 972.271 m, 306°52'05.37".
        val r = Wgs84.inverse(LatLon(-37.95103342, 144.42486789), LatLon(-37.65282114, 143.92649554))
        assertEquals(54_972.271, r.distanceM, 0.01)
        assertEquals(306.8681583, r.initialBearingDeg, 1e-5)
    }

    @Test
    fun directInvertsInverse() {
        val a = LatLon(-6.2088593, 106.8184756)
        val b = Wgs84.direct(a, 37.0, 12_345.0)
        val back = Wgs84.inverse(a, b)
        assertEquals(12_345.0, back.distanceM, 1e-3)
        assertEquals(37.0, back.initialBearingDeg, 1e-7)
    }

    @Test
    fun localFrameRoundTripsAndShowsCurvature() {
        val f = LocalFrame(LatLon(-6.2, 106.8))
        val p = Wgs84.direct(LatLon(-6.2, 106.8), 90.0, 10_000.0)
        val v = f.toLocal(p, 0.0)
        assertEquals(10_000.0, v.x, 5.0)
        // A point 10 km away on the ellipsoid lies ~7.8 m below the tangent plane.
        assertTrue(abs(v.z + 7.8) < 0.3, "z=${v.z}")
        val (geo, h) = f.toGeo(v)
        assertEquals(p.latitude, geo.latitude, 1e-9)
        assertEquals(p.longitude, geo.longitude, 1e-9)
        assertEquals(0.0, h, 1e-3)
    }

    @Test
    fun strTreeFindsOnlyNearbyItemsAndCrossingsAreExact() {
        val squares =
            (0 until 1000).map { i ->
                val x = (i % 40) * 50.0
                val y = (i / 40) * 50.0
                listOf(Vec2(x, y), Vec2(x + 6, y), Vec2(x + 6, y + 6), Vec2(x, y + 6))
            }
        val tree = StrTree(squares.map { Bounds2.of(it) to it })
        val hits = tree.querySegment(Vec2(-1.0, 3.0), Vec2(120.0, 3.0))
        assertEquals(3, hits.size)
        val t = Polygons.segmentCrossings(squares[0], Vec2(-1.0, 3.0), Vec2(9.0, 3.0))
        assertEquals(listOf(0.1, 0.7), t.map { (it * 1e9).toLong() / 1e9 })
    }
}
