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
package org.meshtastic.core.rfsim.engine

import org.meshtastic.core.rfsim.antenna.AntennaOrientation
import org.meshtastic.core.rfsim.antenna.AntennaPattern
import org.meshtastic.core.rfsim.antenna.AntennaProfile
import org.meshtastic.core.rfsim.antenna.AntennaType
import org.meshtastic.core.rfsim.antenna.PatternSource
import org.meshtastic.core.rfsim.antenna.Polarization
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.LocalFrame
import org.meshtastic.core.rfsim.geo.Vec3
import org.meshtastic.core.rfsim.geo.Wgs84
import org.meshtastic.core.rfsim.lora.LimitStatus
import org.meshtastic.core.rfsim.lora.LoraPreset
import org.meshtastic.core.rfsim.lora.LoraPresets
import org.meshtastic.core.rfsim.lora.PowerReference
import org.meshtastic.core.rfsim.lora.RegionalCompliance
import org.meshtastic.core.rfsim.lora.RegulatoryLimit
import org.meshtastic.core.rfsim.lora.TransmitterSetup
import org.meshtastic.core.rfsim.model.Building
import org.meshtastic.core.rfsim.model.FlatTerrain
import org.meshtastic.core.rfsim.model.HeightSource
import org.meshtastic.core.rfsim.model.PathType
import org.meshtastic.core.rfsim.model.Scene
import org.meshtastic.core.rfsim.model.WallMaterial
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Physics-validation scenario for the Citylofts Sudirman transmitter. TX values are the user's: −6.2088593,
 * 106.8184756, antenna 96 m AMSL, 922.875 MHz, 22 dBm, 1 dB cable, Yagi 11 dBi, HPBW 48°/48°, FBR 20 dB, vertical,
 * mechanical tilt "−13.96°" (read as 13.96° below the horizon, i.e. a downtilt of +13.96° in the antenna package's
 * positive-down convention), azimuth auto-targeted. Receiver 2 dBi, 1.5 m AGL, 1 dB cable. 20 km, k = 4/3, BALANCED,
 * reflection order 1, delta-Bullington.
 *
 * ASSUMPTIONS (not measured): the Yagi pattern is the 3GPP parametric model fitted to the stated gain/HPBW/FBR; both
 * cable losses; the receiver gain; the noise figure (6 dB default). The SCENE IS SYNTHETIC: flat terrain at 0 m (so the
 * 96 m AMSL is 96 m AGL) and a few authored buildings — it is not Jakarta and says nothing about real coverage.
 *
 * Target "Green Central City", resolved by a Nominatim search response fetched 2026-11-29
 * (https://nominatim.openstreetmap.org/search?q=Green+Central+City+Jakarta&format=jsonv2&limit=5): one result, OSM way
 * 514126375, building=apartments, lat −6.1473785, lon 106.8150170, "Green Central City, Jalan Kemurnian VI, Glodok,
 * Taman Sari, Jakarta Barat". Data © OpenStreetMap contributors, ODbL 1.0.
 */
class CityloftsScenarioTest {
    private val tx = LatLon(-6.2088593, 106.8184756)
    private val nominatimGreenCentralCity = LatLon(-6.1473785, 106.8150170)
    private val frame = LocalFrame(tx)

    private fun yagi(tiltDeg: Double = 13.96) = AntennaProfile(
        id = "citylofts-yagi",
        name = "Yagi 11 dBi (user-stated gain/HPBW/FBR; parametric pattern)",
        type = AntennaType.YAGI_UDA,
        frequencyMHz = 922.875,
        gainDbi = 11.0,
        horizontalHpbwDeg = 48.0,
        verticalHpbwDeg = 48.0,
        mechanicalTiltDeg = tiltDeg,
        polarization = Polarization.VERTICAL,
        frontToBackRatioDb = 20.0,
        patternSource = PatternSource.USER_PROVIDED,
    )

    private fun rxAntenna() = EngineFixtures.omni(2.0)

    private fun config(target: LatLon, preset: LoraPreset = LoraPreset.LONG_FAST, tilt: Double = 13.96) =
        SimulationConfig(
            transmitter =
            TransmitterConfig(
                id = "citylofts",
                position = tx,
                heightAglM = 96.0,
                heightAmslM = 96.0,
                antenna = yagi(tilt),
                txPowerDbm = 22.0,
                cableLossDb = 1.0,
                aimAt = target,
                assumptions = listOf("TX cable loss 1 dB (user value, unmeasured)", "Yagi pattern parametric"),
            ),
            receiver = ReceiverTemplate(heightAglM = 1.5, antenna = rxAntenna(), cableLossDb = 1.0),
            modem = ModemConfig(frequencyMHz = 922.875, preset = preset),
            radiusM = 20_000.0,
            mode = SimulationMode.BALANCED,
            reflectionOrder = 1,
        )

    /** Point at [distanceM] from TX along the TX→target azimuth, offset [lateralM] to the right. */
    private fun along(target: LatLon, distanceM: Double, lateralM: Double = 0.0): LatLon {
        val az = Wgs84.inverse(tx, target).initialBearingDeg
        val p = Wgs84.direct(tx, az, distanceM)
        return if (lateralM == 0.0) p else Wgs84.direct(p, az + 90.0, lateralM)
    }

    private fun boxAround(id: String, c: LatLon, halfM: Double, h: Double): Building {
        val v = frame.toLocal(c)
        val ring =
            listOf(-1 to -1, 1 to -1, 1 to 1, -1 to 1).map { (sx, sy) ->
                frame.toGeo(Vec3(v.x + sx * halfM, v.y + sy * halfM, 0.0)).first
            }
        return Building(
            id,
            ring,
            heightM = h,
            heightSigmaM = 0.1 * h,
            heightSource = HeightSource.EXPLICIT_HEIGHT,
            material = WallMaterial.CONCRETE,
            dataset = "synthetic-test",
        )
    }

    @Test
    fun targetGeometryFromTheGeocodedFixture() {
        val target = nominatimGreenCentralCity
        val inv = Wgs84.inverse(tx, target)
        // Cross-check against a spherical haversine (R = 6 371 km). The path is almost due north, so the WGS84 length
        // scales with the meridional radius M = a(1 − e²)/(1 − e²·sin²φ)^1.5 (≈ 6 336 km at 6.18° S), not with R:
        // hav · M/R must match Vincenty within 0.1 %.
        val hav = haversineM(tx, target)
        val e2 = Wgs84.F * (2 - Wgs84.F)
        val s2 = sin((tx.latitude + target.latitude) / 2 * PI / 180).let { it * it }
        val m = Wgs84.A * (1 - e2) / (1 - e2 * s2).pow(1.5)
        assertEquals(hav * m / 6_371_000.0, inv.distanceM, inv.distanceM * 0.001)
        assertTrue(inv.distanceM in 6_700.0..6_950.0, "distance ${inv.distanceM}")
        assertTrue(inv.initialBearingDeg in 355.0..358.5, "azimuth ${inv.initialBearingDeg}")
        // Geometric elevation from the 96 m antenna to a 1.5 m street receiver (flat synthetic ground, k = 4/3).
        val elevDeg = kotlin.math.atan((1.5 - 96.0) / inv.distanceM) * 180 / PI
        println("Citylofts → Green Central City: ${inv.distanceM} m, az ${inv.initialBearingDeg}°, elev $elevDeg°")
        assertTrue(elevDeg in -1.0..-0.5, "the target is < 1° below the horizon, the configured downtilt is 13.96°")
    }

    @Test
    fun eirpAndComplianceWarningWithUserLimit() {
        val setup =
            TransmitterSetup(22.0, 11.0, 1.0, 922.875, LoraPresets.modulation(LoraPreset.LONG_FAST).bandwidthHz / 1_000)
        val compliance = RegionalCompliance()
        val builtIn = compliance.check(assertNotNull(compliance.limit("ID_920_923")), setup)
        assertEquals(32.0, builtIn.eirpDbm, 1e-9)
        assertTrue(builtIn.warnings.isNotEmpty(), "Indonesian limit is unverified → must warn")
        // A user-entered limit (example value typed by the user, not a statement of Indonesian law).
        val user =
            RegulatoryLimit(
                "USER_ID",
                "user-entered EIRP limit",
                920.0,
                923.0,
                30.0,
                PowerReference.EIRP,
                null,
                status = LimitStatus.USER_PROVIDED,
                source = "user",
            )
        val r = RegionalCompliance().withLimit(user).check(user, setup)
        assertTrue(r.warnings.any { "30" in it.message || it.code.contains("POWER") }, "${r.warnings}")
    }

    @Test
    fun antennaOrientationChangesGainTowardTarget() {
        val target = nominatimGreenCentralCity
        val inv = Wgs84.inverse(tx, target)
        val elev = kotlin.math.atan((1.5 - 96.0) / inv.distanceM) * 180 / PI
        val dir = AntennaOrientation.direction(inv.initialBearingDeg, elev)
        val aimed = AntennaPattern.of(yagi().copy(azimuthDeg = inv.initialBearingDeg)).gainDbi(dir)
        val sideways = AntennaPattern.of(yagi().copy(azimuthDeg = inv.initialBearingDeg + 90)).gainDbi(dir)
        val noTilt = AntennaPattern.of(yagi(0.0).copy(azimuthDeg = inv.initialBearingDeg)).gainDbi(dir)
        println("gain toward target: aimed+13.96° tilt $aimed dBi, untilted $noTilt dBi, 90° off $sideways dBi")
        assertTrue(aimed > sideways + 10, "aimed $aimed vs sideways $sideways")
        assertTrue(noTilt > aimed, "the 13.96° downtilt costs gain at a target < 1° below the horizon")
        // The engine's auto-aim uses exactly that azimuth.
        val scene = Scene.build(tx, FlatTerrain(0.0), emptyList())
        val p = assertNotNull(PointPredictor(scene, config(target)).predict(target))
        assertEquals(aimed, p.txGainDbi, 0.3)
    }

    @Test
    fun tallBuildingShadowsTheStreetBehindIt() {
        val target = nominatimGreenCentralCity
        val wall = boxAround("tower", along(target, 6_400.0), 25.0, 60.0)
        val scene = Scene.build(tx, FlatTerrain(0.0), listOf(wall))
        val pp = PointPredictor(scene, config(target))
        val behind = assertNotNull(pp.predict(along(target, 6_600.0)))
        val beside = assertNotNull(pp.predict(along(target, 6_600.0, lateralM = 300.0)))
        assertTrue(behind.physics.buildingShadow && !beside.physics.buildingShadow)
        assertTrue(
            behind.link.medianRssiDbm < beside.link.medianRssiDbm - 10,
            "${behind.link.medianRssiDbm} vs ${beside.link.medianRssiDbm}",
        )
    }

    @Test
    fun reflectionsOnlyAddPhysicallyValidPaths() {
        val target = nominatimGreenCentralCity
        val street = along(target, 3_000.0)
        // A wall just beyond the receiver, facing the transmitter: the specular point lies on it (image method).
        val facade = boxAround("facade", along(target, 3_045.0), 15.0, 30.0)
        val scene = Scene.build(tx, FlatTerrain(0.0), listOf(facade))
        val with = assertNotNull(PointPredictor(scene, config(target)).predict(street))
        val without = assertNotNull(PointPredictor(scene, config(target).copy(reflectionOrder = 0)).predict(street))
        assertTrue(without.reflections.isEmpty())
        assertTrue(with.reflections.isNotEmpty(), "the facade beside the street reflects")
        val roof = scene.buildings.single().roofM
        for (r in with.reflections) {
            assertEquals(PathType.REFLECTED_1, r.path.type)
            assertTrue(r.path.reflectionLossDb > 0.0)
            assertTrue(r.path.distanceM > with.distanceM, "reflected path longer than direct")
            assertTrue(r.path.interactionPoints.all { it.z in 0.0..roof }, "bounce on the wall")
        }
        assertTrue(with.link.meanRssiDbm >= without.link.meanRssiDbm - 1e-9, "a reflection never removes power")
        assertTrue(with.physics.reflectionGainDb >= 0.0)
    }

    @Test
    fun marginChangesWithPresetAndRooftopBeatsStreet() {
        val target = nominatimGreenCentralCity
        val gcc = boxAround("green-central-city-synthetic", target, 30.0, 40.0)
        val blocker = boxAround("blocker", along(target, 6_000.0), 40.0, 45.0)
        val scene = Scene.build(tx, FlatTerrain(0.0), listOf(gcc, blocker))
        val margins =
            listOf(LoraPreset.SHORT_FAST, LoraPreset.LONG_FAST, LoraPreset.LONG_SLOW).map { pr ->
                assertNotNull(PointPredictor(scene, config(target, pr)).predict(along(target, 6_600.0))).link.marginDb
            }
        println("margins SHORT_FAST/LONG_FAST/LONG_SLOW at 6.6 km: $margins")
        assertTrue(margins[0] < margins[1] && margins[1] < margins[2], "$margins")
        val pp = PointPredictor(scene, config(target))
        val rooftop = assertNotNull(pp.predict(target, rxHeightAglM = 40.0 + 1.5))
        val street = assertNotNull(pp.predict(along(target, 6_870.0, lateralM = 60.0), rxHeightAglM = 1.5))
        println("rooftop ${rooftop.link.medianRssiDbm} dBm vs street ${street.link.medianRssiDbm} dBm")
        assertTrue(rooftop.link.medianRssiDbm > street.link.medianRssiDbm)
        assertTrue(rooftop.provenance.assumptions.any { "flat assumption" in it || "cable" in it })
    }

    private fun haversineM(a: LatLon, b: LatLon): Double {
        val r = 6_371_000.0
        val p1 = a.latitude * PI / 180
        val p2 = b.latitude * PI / 180
        val dp = p2 - p1
        val dl = (b.longitude - a.longitude) * PI / 180
        val h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * r * asin(sqrt(h))
    }
}
