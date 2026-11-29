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
package org.meshtastic.core.rfsim.prop

import org.meshtastic.core.rfsim.antenna.AntennaPattern
import org.meshtastic.core.rfsim.antenna.AntennaProfile
import org.meshtastic.core.rfsim.antenna.AntennaType
import org.meshtastic.core.rfsim.antenna.PatternSource
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.LocalFrame
import org.meshtastic.core.rfsim.geo.SceneRay
import org.meshtastic.core.rfsim.geo.Vec3
import org.meshtastic.core.rfsim.model.Building
import org.meshtastic.core.rfsim.model.EnvironmentType
import org.meshtastic.core.rfsim.model.FlatTerrain
import org.meshtastic.core.rfsim.model.HeightSource
import org.meshtastic.core.rfsim.model.PathType
import org.meshtastic.core.rfsim.model.Scene
import org.meshtastic.core.rfsim.model.WallMaterial
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DirectPathModelTest {
    private val origin = LatLon(-6.2, 106.8)
    private val frame = LocalFrame(origin)
    private val iso = AntennaPattern.ISOTROPIC
    private val f = 915.0

    private fun at(x: Double, y: Double, h: Double) = Endpoint(frame.toGeo(Vec3(x, y, 0.0)).first, h)

    private fun box(
        id: String,
        x0: Double,
        y0: Double,
        x1: Double,
        y1: Double,
        h: Double,
        m: WallMaterial = WallMaterial.UNKNOWN,
    ) = Building(
        id = id,
        outer =
        listOf(Vec3(x0, y0, 0.0), Vec3(x1, y0, 0.0), Vec3(x1, y1, 0.0), Vec3(x0, y1, 0.0)).map {
            frame.toGeo(it).first
        },
        heightM = h,
        heightSigmaM = 0.0,
        heightSource = HeightSource.EXPLICIT_HEIGHT,
        material = m,
        dataset = "test",
    )

    private fun model(vararg b: Building, config: DirectPathConfig = DirectPathConfig()) =
        DirectPathModel(Scene.build(origin, FlatTerrain(0.0), b.toList()), config)

    @Test
    fun shadowBehindTallBuildingButNotBesideIt() {
        val m = model(box("b", 240.0, -10.0, 260.0, 10.0, 30.0))
        val behind = m.analyze(at(0.0, 0.0, 2.0), at(500.0, 0.0, 2.0), f, iso, iso)
        val beside = m.analyze(at(0.0, 0.0, 2.0), at(500.0, 150.0, 2.0), f, iso, iso)
        assertEquals(1, behind.obstructingBuildingCount)
        assertEquals(0, beside.obstructingBuildingCount)
        assertTrue(behind.losClass >= LosClass.NLOS, "behind ${behind.losClass}")
        assertEquals(PathType.DIRECT_LOS, beside.dominant.type)
        assertTrue(
            behind.dominant.receivedPowerDbm < beside.dominant.receivedPowerDbm - 15.0,
            "behind ${behind.dominant.receivedPowerDbm} beside ${beside.dominant.receivedPowerDbm}",
        )
        // Rooftop, penetration and corner come back as separate alternatives.
        val types = behind.paths.map { it.type }
        assertTrue(PathType.PENETRATION in types && types.count { it == PathType.DIFFRACTED } == 2, "$types")
        assertNotNull(behind.losses.penetration)
    }

    @Test
    fun lineOfSightOverALowBuilding() {
        val m = model(box("low", 240.0, -10.0, 260.0, 10.0, 3.0))
        val r = m.analyze(at(0.0, 0.0, 10.0), at(500.0, 0.0, 10.0), f, iso, iso)
        assertEquals(LosClass.CLEAR_LOS, r.losClass)
        assertEquals(0, r.obstructingBuildingCount)
        assertEquals(1, r.paths.size)
        assertEquals(PathType.DIRECT_LOS, r.dominant.type)
        assertEquals(0.0, r.dominant.diffractionLossDb, 0.01)
        assertEquals(P525.fsplDb(r.geometry.distance3dM, f), r.dominant.freeSpaceLossDb, 1e-9)
        // The low roof is in the profile all the same.
        assertTrue(r.profile.buildingIndex.any { it >= 0 })
    }

    @Test
    fun partialFresnelOverFlatGround() {
        // 1 km, antennas 2.5 m: F1 at mid-path = √(λ·500·500/1000) ≈ 9.05 m, clearance ≈ 2.49 m → ratio ≈ 0.27.
        val r = model().analyze(at(0.0, 0.0, 2.5), at(1_000.0, 0.0, 2.5), f, iso, iso)
        assertEquals(LosClass.PARTIAL_FRESNEL, r.losClass)
        val ratio = r.fresnel.minClearanceRatio!!
        assertEquals(0.275, ratio, 0.01)
        assertEquals(500.0, r.fresnel.worstDistanceM!!, 40.0)
        assertTrue(r.dominant.diffractionLossDb > 1.0)
        assertEquals(PathType.DIRECT_LOS, r.dominant.type)
    }

    @Test
    fun cornerIsCheaperThanRooftopForATallNarrowTower() {
        val m = model(box("tower", 495.0, -5.0, 505.0, 5.0, 100.0))
        val r = m.analyze(at(0.0, 0.0, 2.0), at(1_000.0, 0.0, 2.0), f, iso, iso)
        val corner = assertNotNull(r.losses.cornerDiffraction)
        val rooftop = r.losses.surfaceDiffraction!!.lossDb
        assertTrue(corner.lossDb < rooftop, "corner ${corner.lossDb} rooftop $rooftop")
        // The alternatives stay separate: the rooftop path does not carry the corner loss and vice versa.
        val diffracted = r.paths.filter { it.type == PathType.DIFFRACTED }.map { it.diffractionLossDb }
        assertTrue(diffracted.any { kotlin.math.abs(it - corner.lossDb) < 1e-9 })
        assertTrue(diffracted.any { kotlin.math.abs(it - rooftop) < 1e-9 })
        assertTrue(
            r.paths
                .first { it.interactionPoints.isNotEmpty() && it.diffractionLossDb == corner.lossDb }
                .departureAzimuthDeg
                .let { kotlin.math.abs(it - r.geometry.bearingDeg) in 0.1..5.0 },
        )
    }

    @Test
    fun penetrationGrowsWithWallCount() {
        val one = model(box("a", 200.0, -20.0, 210.0, 20.0, 30.0, WallMaterial.BRICK))
        val two =
            model(
                box("a", 200.0, -20.0, 210.0, 20.0, 30.0, WallMaterial.BRICK),
                box("b", 300.0, -20.0, 310.0, 20.0, 30.0, WallMaterial.BRICK),
            )
        val p1 = one.analyze(at(0.0, 0.0, 2.0), at(500.0, 0.0, 2.0), f, iso, iso).losses.penetration!!
        val p2 = two.analyze(at(0.0, 0.0, 2.0), at(500.0, 0.0, 2.0), f, iso, iso).losses.penetration!!
        assertEquals(2, p1.wallCount)
        assertEquals(4, p2.wallCount)
        assertTrue(p2.statistics.meanDb > p1.statistics.meanDb + 3.0, "${p1.statistics} vs ${p2.statistics}")
        // A distribution, not one certain number.
        assertTrue(p1.statistics.p90Db > p1.statistics.p10Db)
    }

    @Test
    fun unknownMaterialIsAMixtureWithSpread() {
        val m = model(box("u", 200.0, -20.0, 210.0, 20.0, 30.0))
        val p = m.analyze(at(0.0, 0.0, 2.0), at(500.0, 0.0, 2.0), f, iso, iso).losses.penetration!!
        assertEquals(1, p.unknownMaterialBuildings)
        assertTrue(p.statistics.sigmaDb > 1.0, "${p.statistics}")
        assertTrue(p.extrapolatedMaterials) // P.2040 fits start at 1 GHz
    }

    @Test
    fun earthBulgeAt20KmVersusFlatEarth() {
        val tx = at(0.0, 0.0, 10.0)
        val rx = at(20_000.0, 0.0, 10.0)
        val curved = model().analyze(tx, rx, f, iso, iso)
        val flat = model(config = DirectPathConfig(kFactor = Double.POSITIVE_INFINITY)).analyze(tx, rx, f, iso, iso)
        val mid = curved.profile.distanceM.indices.minBy { kotlin.math.abs(curved.profile.distanceM[it] - 10_000.0) }
        // k = 4/3 bulge at mid-path: 10 km · 10 km / (2 · 4/3 · R) ≈ 5.89 m.
        assertEquals(SceneRay.bulgeM(10_000.0, 10_000.0), curved.profile.bulgeM(mid), 0.05)
        assertEquals(5.89, curved.profile.bulgeM(mid), 0.05)
        assertEquals(0.0, flat.profile.bulgeM(mid), 0.0)
        assertTrue(curved.fresnel.minClearanceRatio!! < flat.fresnel.minClearanceRatio!!)
        assertTrue(curved.dominant.diffractionLossDb > flat.dominant.diffractionLossDb)
    }

    @Test
    fun antennaTiltChangesReceivedGain() {
        fun sector(tilt: Double) = AntennaPattern.of(
            AntennaProfile(
                "s",
                "sector",
                AntennaType.SECTOR,
                f,
                14.0,
                horizontalHpbwDeg = 60.0,
                verticalHpbwDeg = 8.0,
                azimuthDeg = 90.0,
                mechanicalTiltDeg = tilt,
                frontToBackRatioDb = 25.0,
                patternSource = PatternSource.DATASHEET,
            ),
        )
        val m = model()
        val tx = at(0.0, 0.0, 10.0)
        val rx = at(2_000.0, 0.0, 10.0) // due east, same height
        val level = m.analyze(tx, rx, f, sector(0.0), iso).dominant
        val tilted = m.analyze(tx, rx, f, sector(12.0), iso).dominant
        assertEquals(14.0, level.txGainDbi, 0.05)
        assertTrue(tilted.txGainDbi < level.txGainDbi - 10.0, "tilted ${tilted.txGainDbi}")
        assertEquals(level.txGainDbi - tilted.txGainDbi, level.receivedPowerDbm - tilted.receivedPowerDbm, 1e-9)
    }

    @Test
    fun indoorReceiverGetsP2109BuildingEntry() {
        val m = model(box("home", 480.0, -10.0, 500.0, 10.0, 9.0))
        val r = m.analyze(at(0.0, 0.0, 10.0), at(490.0, 0.0, 1.5), f, iso, iso)
        assertTrue(r.geometry.rxIndoor)
        val entry = assertNotNull(r.losses.rxBuildingEntry)
        assertEquals(entry.medianDb, r.dominant.penetrationLossDb, 1e-9)
        assertTrue(entry.p90Db > entry.medianDb)
        // The host building is not an obstacle to itself.
        assertEquals(0, r.obstructingBuildingCount)
    }

    @Test
    fun outdoorDeclaredReceiverInsideAFootprintIsAPositionErrorNotAnIndoorReceiver() {
        val home = box("home", 480.0, -10.0, 500.0, 10.0, 9.0)
        val auto = model(home).analyze(at(0.0, 0.0, 10.0), at(490.0, 0.0, 1.5), f, iso, iso)
        val out =
            model(home, config = DirectPathConfig(rxPlacement = TerminalPlacement.OUTDOOR))
                .analyze(at(0.0, 0.0, 10.0), at(490.0, 0.0, 1.5), f, iso, iso)
        assertFalse(out.geometry.rxIndoor)
        assertNull(out.losses.rxBuildingEntry)
        // The footprint is still excluded (the rider is beside it), so only the entry loss disappears.
        assertEquals(0, out.obstructingBuildingCount)
        val entry = assertNotNull(auto.losses.rxBuildingEntry).medianDb
        assertEquals(auto.dominant.penetrationLossDb - entry, out.dominant.penetrationLossDb, 1e-9)
        assertTrue(out.warnings.any { "declared outdoor" in it && "home" in it })
    }

    @Test
    fun narrowBuildingIsExactInTheProfileOnACoarseDem() {
        val m =
            model(
                box("thin", 100.0, -20.0, 105.0, 20.0, 12.0),
                config = DirectPathConfig(sampling = ProfileSampling(stepM = 30.0)),
            )
        val p = m.analyze(at(0.0, 0.0, 2.0), at(300.0, 0.0, 2.0), f, iso, iso).profile
        val roof = p.distanceM.indices.filter { p.buildingIndex[it] >= 0 }
        assertTrue(roof.isNotEmpty())
        assertEquals(100.0, p.distanceM[roof.first()], 0.1)
        assertEquals(105.0, p.distanceM[roof.last()], 0.1)
        assertTrue(roof.all { p.surfaceM[it] == 12.0 })
    }

    @Test
    fun fastModeIsTerrainOnlyAndStatistical() {
        val cfg = DirectPathConfig(fastMode = true, fastClutterEnvironment = EnvironmentType.URBAN)
        val m = model(box("b", 240.0, -10.0, 260.0, 10.0, 30.0), config = cfg)
        val r = m.analyze(at(0.0, 0.0, 2.0), at(500.0, 0.0, 2.0), f, iso, iso)
        assertTrue(r.fastMode)
        assertTrue(r.dominant.statistical)
        assertNull(r.obstructingBuildingCount)
        assertTrue(r.losses.clutterDb!! > 0.0)
        assertTrue(r.profile.buildingIndex.all { it < 0 })
    }
}
