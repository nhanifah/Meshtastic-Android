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

import org.meshtastic.core.rfsim.model.HeightSource
import org.meshtastic.core.rfsim.model.ValueSource
import org.meshtastic.core.rfsim.model.WallMaterial
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OverpassParserTest {
    private val result = OverpassParser().parse(Fixtures.overpassGeom)

    @Test
    fun multipolygonFromTwoOuterWaysKeepsItsHole() {
        val b = assertNotNull(result.buildings.find { it.id == "relation/10#0" })
        assertEquals(4, b.outer.size, "two open outer ways chain into one 4-vertex ring")
        assertEquals(1, b.holes.size)
        assertEquals(4, b.holes[0].size)
        assertEquals(HeightSource.LEVELS, b.heightSource)
        // 4 levels × 3.1 m (CTBUH residential floor-to-floor), no roof.
        assertEquals(12.4, b.heightM, 1e-9)
        assertEquals("apartments", b.buildingType)
    }

    @Test
    fun explicitHeightAndTaggedMaterial() {
        val house = assertNotNull(result.buildings.find { it.id == "way/20" })
        assertEquals(7.0, house.heightM)
        assertEquals(HeightSource.EXPLICIT_HEIGHT, house.heightSource)
        assertEquals(WallMaterial.BRICK, house.material)
        assertEquals(ValueSource.USER_PROVIDED, house.materialSource)
        assertEquals("openstreetmap@2026-11-20T10:00:00Z", house.dataset)
        assertEquals("2026-11-20T10:00:00Z", result.dataset.version)
    }

    @Test
    fun outlineWithBuildingPartIsReplacedByThePart() {
        assertNull(result.buildings.find { it.id == "way/30" })
        val part = assertNotNull(result.buildings.find { it.id == "way/31" })
        assertEquals(40.0, part.heightM)
        assertEquals(1, result.stats.outlinesReplacedByParts)
        assertEquals(1, result.stats.buildingParts)
        // Commercial outline and unknown-type part: only an inferred prior for a known class is recorded.
        assertFalse("way/31" in result.materialPriors)
    }

    @Test
    fun vegetationFromWoodTreeRowAndTreeButNotABarePark() {
        val kinds = result.vegetation.associate { it.id to it }
        assertEquals(setOf("way/40", "way/41", "node/42"), kinds.keys)
        assertEquals("wood:needleleaved", kinds.getValue("way/40").kind)
        assertEquals(ValueSource.DEFAULT_ASSUMPTION, kinds.getValue("way/40").canopySource)
        assertEquals(12.0, kinds.getValue("node/42").canopyHeightM)
        assertEquals(ValueSource.USER_PROVIDED, kinds.getValue("node/42").canopySource)
        assertEquals(12, kinds.getValue("node/42").outer.size)
        // Tree row: a line buffered into a 4-vertex strip (2 points left, 2 back on the right).
        assertEquals(4, kinds.getValue("way/41").outer.size)
    }

    @Test
    fun outBodyWithNodesResolvesGeometryAndCountsIncompleteWays() {
        val r = OverpassParser().parse(Fixtures.overpassBody)
        val b = assertNotNull(r.buildings.find { it.id == "relation/7#0" })
        assertEquals(4, b.outer.size)
        assertEquals(1, b.holes.size)
        assertEquals(HeightSource.STATISTICAL, b.heightSource)
        assertNull(b.buildingType)
        // way/3 references node 999, which is not in the answer: dropped, never patched.
        assertNull(r.buildings.find { it.id == "way/3" })
        assertEquals(1, r.stats.incompleteWays)
    }

    @Test
    fun queryCoversBuildingsAndVegetationWithFixedPointBbox() {
        val box = BoundingBox(-6.21, 106.8001, -6.2, 106.81)
        val q = OverpassQuery.buildingsAndVegetation(box, timeoutS = 60)
        assertTrue(q.startsWith("[out:json][timeout:60]"))
        assertTrue("[bbox:-6.2100000,106.8001000,-6.2000000,106.8100000]" in q, q)
        assertTrue("""relation["building"]["type"="multipolygon"];""" in q)
        assertTrue("""way["building:part"];""" in q)
        assertTrue("""node["natural"="tree"];""" in q)
        assertTrue(q.trimEnd().endsWith("out geom qt;"))
        assertTrue("ODbL" in OverpassQuery.attribution())
        assertEquals("0.0001000", BoundingBox.fixed7(0.0001), "no exponent notation")
        assertEquals(64, box.hash().length)
    }

    @Test
    fun ringAssemblerReversesWaysAndCountsUnclosed() {
        val a = listOf(Fixtures.ll(0.0, 0.0), Fixtures.ll(0.0, 1.0))
        val b = listOf(Fixtures.ll(1.0, 1.0), Fixtures.ll(0.0, 1.0)) // reversed relative to a
        val c = listOf(Fixtures.ll(1.0, 1.0), Fixtures.ll(1.0, 0.0), Fixtures.ll(0.0, 0.0))
        val dangling = listOf(Fixtures.ll(9.0, 9.0), Fixtures.ll(9.0, 10.0))
        val r = RingAssembler.assemble(listOf(a, dangling, b, c))
        assertEquals(1, r.rings.size)
        assertEquals(4, r.rings[0].size)
        assertEquals(1, r.unclosedChains)
    }
}
