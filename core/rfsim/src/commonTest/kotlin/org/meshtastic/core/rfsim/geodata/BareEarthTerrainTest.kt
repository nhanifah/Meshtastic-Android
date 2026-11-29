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
import org.meshtastic.core.rfsim.geo.LocalFrame
import org.meshtastic.core.rfsim.geo.Polygons
import org.meshtastic.core.rfsim.geo.Vec2
import org.meshtastic.core.rfsim.geo.Vec3
import org.meshtastic.core.rfsim.model.Building
import org.meshtastic.core.rfsim.model.DatasetInfo
import org.meshtastic.core.rfsim.model.HeightSource
import org.meshtastic.core.rfsim.model.TerrainModel
import org.meshtastic.core.rfsim.model.TerrainSurfaceKind
import org.meshtastic.core.rfsim.model.VerticalDatum
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BareEarthTerrainTest {
    private val origin = LatLon(-6.2, 106.8)
    private val frame = LocalFrame(origin)

    /** Sloped ground (10 % east, 4 % north: a hillside) plus a sinusoidal undulation of ±1 m over 400 m. */
    private fun ground(x: Double, y: Double) = 20.0 + 0.10 * x + 0.04 * y + kotlin.math.sin(x / 400.0 * 6.283) * 1.0

    /** Box footprints (local x0, y0, x1, y1, height): a block of three towers and one lone house. */
    private val boxes =
        listOf(
            doubleArrayOf(0.0, 0.0, 60.0, 40.0, 30.0),
            doubleArrayOf(80.0, 0.0, 120.0, 60.0, 45.0),
            doubleArrayOf(0.0, 70.0, 50.0, 110.0, 18.0),
            doubleArrayOf(300.0, 250.0, 315.0, 262.0, 7.0),
        )
    private val rings = boxes.map { b ->
        listOf(Vec2(b[0], b[1]), Vec2(b[2], b[1]), Vec2(b[2], b[3]), Vec2(b[0], b[3]))
    }

    /** A DSM: ground + building height on the footprints, at 10 m resolution (sampled exactly, no blur). */
    private val dsm =
        object : TerrainModel {
            override val datum = VerticalDatum.EGM2008
            override val info =
                DatasetInfo("synthetic-dsm", "1", "test", resolutionM = 10.0, surfaceKind = TerrainSurfaceKind.DSM)

            override fun elevationM(p: LatLon): Double {
                val v = frame.toLocal(p)
                val xy = Vec2(v.x, v.y)
                val roof = boxes.indices.firstOrNull { Polygons.contains(rings[it], xy) }?.let { boxes[it][4] } ?: 0.0
                return ground(v.x, v.y) + roof
            }
        }

    private fun geo(x: Double, y: Double) = frame.toGeo(Vec3(x, y, 0.0)).first

    private val buildings = rings.mapIndexed { i, r ->
        Building(
            id = "b$i",
            outer = r.map { geo(it.x, it.y) },
            heightM = boxes[i][4],
            heightSigmaM = 0.0,
            heightSource = HeightSource.EXPLICIT_HEIGHT,
            dataset = "test",
        )
    }

    private val bare = assertNotNull(BareEarthTerrain.build(dsm, frame, buildings, emptyList()))

    @Test
    fun recoversSlopedGroundUnderBuildings() {
        // Inside each block ≥ 4 cells wide, one cell in from its edge (the DSM edge is a sharp step in this test and
        // the lowering is interpolated between cell centres).
        for ((i, b) in boxes.take(3).withIndex()) {
            val inset = 12.0
            var worst = 0.0
            var y = b[1] + inset
            while (y <= b[3] - inset) {
                var x = b[0] + inset
                while (x <= b[2] - inset) {
                    worst = maxOf(worst, abs(bare.elevationM(geo(x, y))!! - ground(x, y)))
                    x += 3.0
                }
                y += 3.0
            }
            // Tolerance: the 1 m undulation is not planar over the ≥ 60 m fit radius; DSM building height is 7–45 m.
            assertTrue(worst < 0.6, "building $i: worst ground error $worst m")
        }
        // A house narrower than two cells is only partly resolved (as in the DSM itself): lowered, never below ground.
        val house = bare.elevationM(geo(307.5, 256.0))!!
        assertTrue(house < dsm.elevationM(geo(307.5, 256.0)) - 3.0 && house > ground(307.5, 256.0) - 0.6, "$house")
        val c = assertNotNull(bare.cell(geo(100.0, 30.0)))
        assertEquals(GroundProvenance.PLANE_FIT, c.provenance)
        assertEquals(45.0, c.loweringM, 0.6)
        assertTrue(c.sigmaM > 0.0 && c.sigmaM < 1.0, "σ ${c.sigmaM}")
        assertTrue(bare.stats.filledCells > 0)
        assertEquals(TerrainSurfaceKind.DTM, bare.info.surfaceKind)
    }

    @Test
    fun nothingChangesAwayFromFootprints() {
        for (p in listOf(Vec2(-300.0, -300.0), Vec2(500.0, -200.0), Vec2(200.0, 450.0), Vec2(-200.0, 300.0))) {
            val ll = geo(p.x, p.y)
            assertEquals(dsm.elevationM(ll), bare.elevationM(ll), "at $p")
            assertEquals(0.0, bare.cell(ll)?.loweringM ?: 0.0)
        }
        // Outside the estimation grid the DSM is returned as is.
        val far = geo(5_000.0, 5_000.0)
        assertNull(bare.cell(far))
        assertEquals(dsm.elevationM(far), bare.elevationM(far))
    }

    @Test
    fun neverRaisesTheGround() {
        val rnd = Random(42)
        repeat(5_000) {
            val ll = geo(rnd.nextDouble(-200.0, 500.0), rnd.nextDouble(-200.0, 500.0))
            assertTrue(bare.elevationM(ll)!! <= dsm.elevationM(ll) + 1e-9)
        }
        // A pit in the "DSM" under a footprint (a sunken courtyard) must not be filled up.
        val pit =
            object : TerrainModel by dsm {
                override fun elevationM(p: LatLon): Double = dsm.elevationM(p) - 100.0
            }
        val est = assertNotNull(BareEarthTerrain.build(pit, frame, buildings.take(1), emptyList()))
        val inside = geo(30.0, 20.0)
        val cell = assertNotNull(est.cell(inside))
        assertTrue(est.elevationM(inside)!! <= pit.elevationM(inside) + 1e-9)
        assertTrue(cell.loweringM >= 0.0)
    }

    @Test
    fun noFootprintsMeansNoEstimate() {
        assertNull(BareEarthTerrain.build(dsm, frame, emptyList(), emptyList()))
    }

    @Test
    fun sceneAssemblerAppliesItOnlyToSurfaceModels() {
        val osm = OverpassResult(buildings, emptyList(), emptyMap(), GeoDatasets.osm("t"), OverpassStats())
        fun assemble(kind: TerrainSurfaceKind): AssembledScene {
            val info = dsm.info.copy(surfaceKind = kind)
            val model =
                object : TerrainModel by dsm {
                    override val info = info
                }
            return SceneAssembler()
                .assemble(
                    SceneInputs(
                        origin,
                        DatasetResult.Loaded(model, info),
                        osm = DatasetResult.Loaded(osm, osm.dataset),
                    ),
                )
        }
        val surface = assemble(TerrainSurfaceKind.DSM)
        assertIs<BareEarthTerrain>(surface.scene.terrain)
        assertTrue(surface.warnings.any { it.code == GeoWarnings.TERRAIN_DSM_GROUND_ESTIMATED })
        assertTrue(!surface.degraded)
        // Roofs now stand on the estimated ground, not on the DSM roof: no double counting.
        val tower = surface.scene.buildings.first { it.source.id == "b1" }
        assertEquals(ground(100.0, 30.0) + 45.0, tower.roofM, 1.0)
        for (kind in listOf(TerrainSurfaceKind.DTM, TerrainSurfaceKind.UNKNOWN)) {
            val s = assemble(kind)
            assertTrue(s.scene.terrain !is BareEarthTerrain, "$kind")
            assertTrue(s.warnings.none { it.code == GeoWarnings.TERRAIN_DSM_GROUND_ESTIMATED })
        }
    }
}
