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

import org.meshtastic.core.rfsim.antenna.AntennaProfile
import org.meshtastic.core.rfsim.antenna.AntennaType
import org.meshtastic.core.rfsim.antenna.PatternSource
import org.meshtastic.core.rfsim.antenna.Polarization
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.LocalFrame
import org.meshtastic.core.rfsim.geo.Vec3
import org.meshtastic.core.rfsim.model.Building
import org.meshtastic.core.rfsim.model.DatasetInfo
import org.meshtastic.core.rfsim.model.FlatTerrain
import org.meshtastic.core.rfsim.model.HeightSource
import org.meshtastic.core.rfsim.model.Scene
import org.meshtastic.core.rfsim.model.TerrainModel
import org.meshtastic.core.rfsim.model.VerticalDatum
import org.meshtastic.core.rfsim.model.WallMaterial
import kotlin.random.Random

/** Synthetic scenes for engine tests. Everything here is authored test data, not a real place. */
internal object EngineFixtures {
    val ORIGIN = LatLon(-6.2, 106.8)
    const val F_MHZ = 922.875

    fun frame(origin: LatLon = ORIGIN) = LocalFrame(origin)

    fun at(x: Double, y: Double, origin: LatLon = ORIGIN): LatLon = frame(origin).toGeo(Vec3(x, y, 0.0)).first

    fun box(
        id: String,
        x0: Double,
        y0: Double,
        x1: Double,
        y1: Double,
        h: Double,
        origin: LatLon = ORIGIN,
        sigmaM: Double = 0.0,
    ) = Building(
        id = id,
        outer =
        listOf(Vec3(x0, y0, 0.0), Vec3(x1, y0, 0.0), Vec3(x1, y1, 0.0), Vec3(x0, y1, 0.0)).map {
            frame(origin).toGeo(it).first
        },
        heightM = h,
        heightSigmaM = sigmaM,
        heightSource = HeightSource.EXPLICIT_HEIGHT,
        material = WallMaterial.CONCRETE,
        dataset = "synthetic-test",
    )

    fun scene(buildings: List<Building>, origin: LatLon = ORIGIN, terrain: TerrainModel = FlatTerrain(0.0)) =
        Scene.build(origin, terrain, buildings)

    fun omni(gainDbi: Double = 2.0) = AntennaProfile(
        id = "omni",
        name = "whip (assumed)",
        type = AntennaType.OMNI,
        frequencyMHz = F_MHZ,
        gainDbi = gainDbi,
        polarization = Polarization.VERTICAL,
        patternSource = PatternSource.DEFAULT_ASSUMPTION,
    )

    fun config(
        tx: LatLon = ORIGIN,
        radiusM: Double = 300.0,
        mode: SimulationMode = SimulationMode.BALANCED,
        cellM: Double = 25.0,
        levels: Int = 0,
        txHeightM: Double = 10.0,
        txPowerDbm: Double = 22.0,
    ) = SimulationConfig(
        transmitter =
        TransmitterConfig(
            position = tx,
            heightAglM = txHeightM,
            antenna = omni(),
            txPowerDbm = txPowerDbm,
            cableLossDb = 1.0,
        ),
        receiver = ReceiverTemplate(heightAglM = 1.5, antenna = omni(), cableLossDb = 1.0),
        modem = ModemConfig(frequencyMHz = F_MHZ),
        radiusM = radiusM,
        mode = mode,
        cellSizeM = cellM,
        refinementLevels = levels,
        monteCarloSamples = 400,
    )

    /** A regular block of [n]×[n] buildings of random (seeded) height inside ±[halfM]. */
    fun city(n: Int, halfM: Double, seed: Int = 7): List<Building> {
        val rnd = Random(seed)
        val pitch = 2 * halfM / n
        val size = pitch * 0.55
        return (0 until n * n).map { k ->
            val x0 = -halfM + (k % n) * pitch + (pitch - size) / 2
            val y0 = -halfM + (k / n) * pitch + (pitch - size) / 2
            box("c$k", x0, y0, x0 + size, y0 + size, 6.0 + rnd.nextDouble() * 34.0)
        }
    }

    /** Flat ground with no DEM data east of [xM] (scene frame of [origin]), and a counter of elevation queries. */
    class PartialTerrain(private val xM: Double, origin: LatLon = ORIGIN) : TerrainModel {
        private val f = frame(origin)
        override val datum = VerticalDatum.EGM2008
        override val info = DatasetInfo("synthetic-partial", "1", "test")
        var calls = 0L
            private set

        override fun elevationM(p: LatLon): Double? {
            calls++
            return if (f.toLocal(p).x > xM) null else 0.0
        }
    }
}
