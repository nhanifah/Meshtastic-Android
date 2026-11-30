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

import org.meshtastic.core.rfsim.geo.Vec2
import org.meshtastic.core.rfsim.model.HeightSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FootprintConflationTest {
    private fun ring(vararg p: Pair<Double, Double>) =
        p.joinToString(",", "[", "]") { (y, x) -> Fixtures.ll(y, x).let { "[${it.longitude},${it.latitude}]" } }

    // SYNTHETIC Microsoft-style GeoJSON.
    private val collection =
        """
        {"type":"FeatureCollection","features":[
          {"type":"Feature","properties":{"height":8.5,"confidence":0.93},
           "geometry":{"type":"Polygon","coordinates":[${ring(*Fixtures.square(0.0, 0.0, 1.0))}]}},
          {"type":"Feature","properties":{"height":-1,"confidence":-1},
           "geometry":{"type":"MultiPolygon","coordinates":[
             [${ring(*Fixtures.square(5.0, 0.0, 1.0))}],
             [${ring(*Fixtures.square(8.0, 0.0, 2.0))},${ring(*Fixtures.square(8.5, 0.5, 1.0))}]]}}
        ]}
        """
            .trimIndent()

    @Test
    fun parsesPolygonMultiPolygonHeightAndUnknowns() {
        val fs = MsFootprintParser().parse(collection)
        assertEquals(3, fs.size)
        assertEquals(8.5, fs[0].heightM)
        assertEquals(0.93, fs[0].confidence)
        assertNull(fs[1].heightM, "height −1 means unknown")
        assertNull(fs[1].confidence)
        assertEquals(4, fs[0].outer.size, "closing vertex stripped")
        assertEquals(1, fs[2].holes.size)
        assertEquals(fs, MsFootprintParser().parse(collection), "geometry-derived ids are stable")
        assertTrue(fs.map { it.id }.toSet().size == 3)
    }

    @Test
    fun parsesLineDelimitedGeoJson() {
        val line = { y: Double ->
            """{"type":"Feature","properties":{"height":-1},""" +
                """"geometry":{"type":"Polygon","coordinates":[${ring(*Fixtures.square(y, 0.0, 1.0))}]}}"""
        }
        assertEquals(2, MsFootprintParser().parse(line(0.0) + "\n" + line(3.0) + "\n").size)
    }

    @Test
    fun mlHeightIsExternalUnknownHeightIsStatistical() {
        val info = GeoDatasets.msFootprints("2026-01")
        val bs = MsFootprintParser().toBuildings(MsFootprintParser().parse(collection), BuildingHeightEstimator(), info)
        assertEquals(HeightSource.EXTERNAL_DATASET, bs[0].heightSource)
        assertEquals(8.5, bs[0].heightM)
        assertEquals(2.125, bs[0].heightSigmaM, 1e-9, "max(2 m, 0.25·8.5 m)")
        assertEquals(HeightSource.STATISTICAL, bs[1].heightSource)
        assertEquals("microsoft-global-ml-building-footprints@2026-01", bs[1].dataset)
    }

    @Test
    fun conflationKeepsOsmAndDropsOverlappedMlFootprints() {
        val osm = listOf(Fixtures.building("way/1", 0.0, 0.0, 2.0, "osm@1"))
        val ml =
            listOf(
                Fixtures.building("ms:shifted", 0.1, 0.1, 2.0, "ms@1"), // misregistered copy of way/1
                Fixtures.building("ms:far", 10.0, 10.0, 1.0, "ms@1"), // no OSM building there
                Fixtures.building("ms:touching", 0.0, 1.9, 2.0, "ms@1"), // neighbour sharing a sliver
            )
        val r = BuildingConflation().conflate(osm, ml)
        assertEquals(listOf("way/1", "ms:far", "ms:touching"), r.buildings.map { it.id })
        assertEquals(1, r.mlDropped)
        assertEquals(2, r.mlKept)
    }

    @Test
    fun iouOfHalfOverlappingSquaresIsOneThird() {
        // Two unit squares overlapping by half: intersection 0.5, union 1.5 → IoU = 1/3 (exact geometry).
        val a = LocalFootprint(listOf(Vec2(0.0, 0.0), Vec2(10.0, 0.0), Vec2(10.0, 10.0), Vec2(0.0, 10.0)))
        val b = LocalFootprint(listOf(Vec2(5.0, 0.0), Vec2(15.0, 0.0), Vec2(15.0, 10.0), Vec2(5.0, 10.0)))
        assertEquals(1.0 / 3.0, BuildingConflation().iou(a, b), 0.01)
        assertTrue(BuildingConflation().overlaps(a, b))
    }
}
