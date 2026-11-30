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
package org.meshtastic.core.rfsim.eval

import org.meshtastic.core.rfsim.calib.CalibrationSample
import org.meshtastic.core.rfsim.engine.CalibrationBridge
import org.meshtastic.core.rfsim.engine.PointPredictor
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.Wgs84
import org.meshtastic.core.rfsim.lora.LoraPhy
import org.meshtastic.core.rfsim.prop.P525
import org.meshtastic.kp1812.Atmosphere
import org.meshtastic.kp1812.P1812
import org.meshtastic.kp1812.Polarization
import org.meshtastic.kp1812.TerrainPath
import kotlin.math.sqrt

/**
 * The app's existing coverage model (`feature/coverage` `LocalCoverage.predictAt`): ITU-R P.1812 via kp1812 0.2.0 over
 * the same DEM, with the app's defaults — 0.1 km profile step, 1 m clutter height on every profile point, zone 4
 * (inland), 50 % time, vertical polarization, default atmosphere. Only the propagation loss differs from the `fspl`
 * feature: the link budget (TX power, body-loss prior, cable losses) and the straight-ray Yagi/whip pattern gains are
 * identical, obtained as `rssi:fspl + FSPL(d3D) − Lb(P.1812)`.
 */
internal class AppP1812Baseline(private val predictor: PointPredictor, private val txGroundM: Double) {
    private val config = predictor.config
    private val txAgl = predictor.transmitter?.heightAglM ?: config.transmitter.heightAglM
    private val txAmsl = predictor.transmitter?.antennaAmslM ?: (txGroundM + txAgl)
    private val noise = predictor.evaluator.sensitivity.noiseFloorDbm

    /** Adds `rssi:p1812` / `sinr:p1812` to [s], or returns it unchanged where the DEM has a gap on the profile. */
    fun augment(s: CalibrationSample): CalibrationSample {
        val fspl = s.features[CalibrationBridge.rssiKey(CalibrationBridge.FSPL)] ?: return s
        val lb = basicLossDb(s.position) ?: return s
        val tx = config.transmitter.position
        val d = Wgs84.inverse(tx, s.position).distanceM
        val rxGround = predictor.scene.terrain.elevationM(s.position) ?: return s
        val dh = rxGround + config.receiver.heightAglM - txAmsl
        val rssi = fspl + P525.fsplDb(sqrt(d * d + dh * dh), config.modem.frequencyMHz) - lb
        val sinr = LoraPhy.sinrDb(rssi, noise, listOfNotNull(config.interferenceDbm))
        return s.copy(features = s.features + mapOf(RSSI to rssi, SINR to sinr))
    }

    /** P.1812 basic transmission loss Lb (dB) exactly as the app sets it up, or null on a DEM gap. */
    fun basicLossDb(rx: LatLon): Double? {
        val tx = config.transmitter.position
        val inv = Wgs84.inverse(tx, rx)
        val km = inv.distanceM / M_PER_KM
        val n = maxOf((km / STEP_KM).toInt() + 1, MIN_POINTS)
        val step = km / (n - 1)
        val h = DoubleArray(n)
        for (i in 0 until n) {
            val p = Wgs84.direct(tx, inv.initialBearingDeg, step * i * M_PER_KM)
            h[i] = predictor.scene.terrain.elevationM(p) ?: return null
        }
        val prediction =
            P1812.predict(
                path =
                TerrainPath(DoubleArray(n) { step * it }, h, DoubleArray(n) { CLUTTER_M }, IntArray(n) { INLAND }),
                frequencyGhz = config.modem.frequencyMHz / MHZ_PER_GHZ,
                txHeightM = txAgl,
                rxHeightM = config.receiver.heightAglM,
                timePercent = TIME_PERCENT,
                pathCenterLatitudeDeg = (tx.latitude + rx.latitude) / 2,
                polarization = Polarization.VERTICAL,
                atmosphere = Atmosphere(),
            )
        return prediction.basicTransmissionLossDb
    }

    companion object {
        const val NAME = "p1812-app"
        val RSSI = CalibrationBridge.rssiKey(NAME)
        val SINR = CalibrationBridge.sinrKey(NAME)
        private const val STEP_KM = 0.1
        private const val MIN_POINTS = 3
        private const val CLUTTER_M = 1.0
        private const val INLAND = 4
        private const val TIME_PERCENT = 50.0
        private const val MHZ_PER_GHZ = 1000.0
        private const val M_PER_KM = 1000.0
    }
}
