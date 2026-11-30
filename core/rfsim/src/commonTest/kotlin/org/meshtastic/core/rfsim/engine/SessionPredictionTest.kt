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

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okio.Buffer
import org.meshtastic.core.rfsim.calib.SampleScope
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.ingest.DeviceProfile
import org.meshtastic.core.rfsim.ingest.DirectLinkDeclaration
import org.meshtastic.core.rfsim.ingest.MeasurementQc
import org.meshtastic.core.rfsim.ingest.MeasurementSession
import org.meshtastic.core.rfsim.ingest.ModemInfo
import org.meshtastic.core.rfsim.ingest.QcConfig
import org.meshtastic.core.rfsim.ingest.RFMeasurement
import org.meshtastic.core.rfsim.ingest.RangeTestKml
import org.meshtastic.core.rfsim.ingest.RangeTestNormalizer
import org.meshtastic.core.rfsim.model.DatasetInfo
import org.meshtastic.core.rfsim.model.FlatTerrain
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Synthetic session on flat terrain: the "measured" RSSI is the engine's own uncalibrated physics for the session's
 * setup plus a constant −8 dB offset and ±1 dB noise. The pipeline must apply the calibration (the verdict is
 * IMPROVED), and the displayed model must then fit the measurements.
 */
class SessionPredictionTest {
    private val fx = EngineFixtures
    private val terrain = FlatTerrain(0.0)
    private val scene = SessionPrediction.scene(fx.ORIGIN, terrain, DatasetInfo("flat", "1", "test")).scene

    private fun session(points: List<Pair<LatLon, Int?>>, withTx: Boolean = true): MeasurementSession {
        val kml = kml(points)
        val base = RangeTestKml.session(RangeTestKml.read(Buffer().writeUtf8(kml)), "synthetic")
        return base.copy(
            transmitter =
            base.transmitter.copy(
                position = base.transmitter.position.takeIf { withTx },
                profile = DeviceProfile("tx", txPowerDbm = 20.0, antennaGainDbi = 2.0, antennaHeightAglM = 30.0),
            ),
            receiver = base.receiver.copy(profile = DeviceProfile("rx", antennaGainDbi = 2.0, antennaHeightAglM = 1.5)),
            modem = ModemInfo(presetName = "LONG_FAST", frequencyMhz = fx.F_MHZ),
            directLinkDeclaration = DirectLinkDeclaration("single sender, no relays"),
        )
    }

    private fun measurements(points: List<Pair<LatLon, Int?>>, s: MeasurementSession): List<RFMeasurement> {
        val r = RangeTestKml.read(Buffer().writeUtf8(kml(points)))
        return MeasurementQc.run(RangeTestNormalizer.normalize(r.rows, s), QcConfig(), s).measurements
    }

    private fun kml(points: List<Pair<LatLon, Int?>>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<kml xmlns=\"http://www.opengis.net/kml/2.2\"><Document>\n")
        append("<name>Range test – Tower</name>\n")
        append("<Placemark><name>Tower</name><Point><coordinates>")
        append("${fx.ORIGIN.longitude},${fx.ORIGIN.latitude}</coordinates></Point></Placemark>\n")
        points.forEachIndexed { k, (p, rssi) ->
            val name = if (rssi == null) "missed seq ${k + 1}" else "seq ${k + 1} snr 0.0 rssi $rssi hops ?"
            append("<Placemark><name>$name</name><Point><coordinates>")
            append("${p.longitude},${p.latitude}</coordinates></Point></Placemark>\n")
        }
        append("</Document></kml>\n")
    }

    private fun positions(): List<LatLon> {
        val rnd = Random(11)
        return List(140) { fx.at(-1_500.0 + rnd.nextDouble() * 3_000.0, -1_500.0 + rnd.nextDouble() * 3_000.0) }
            .filter { abs(it.latitude - fx.ORIGIN.latitude) + abs(it.longitude - fx.ORIGIN.longitude) > 0.002 }
    }

    private fun truth(): List<Pair<LatLon, Int?>> {
        val pos = positions()
        val placeholder = pos.map { it to -90 }
        val s = session(placeholder)
        val setup = assertNotNull(SessionPrediction.setup(measurements(placeholder, s), s))
        val predictor = PointPredictor(scene, setup.config)
        val rnd = Random(5)
        return pos.map { p ->
            val rssi = predictor.predict(p)!!.link.medianRssiDbm - 8.0 + (rnd.nextDouble() * 2 - 1)
            p to rssi.roundToInt()
        }
    }

    @Test
    fun appliesAProvenCalibrationAndFitsTheMeasurements() = runTest {
        val points = truth()
        val s = session(points)
        val events = SessionPrediction.run(scene, measurements(points, s), s, Dispatchers.Default, 0L).toList()
        val done = assertIs<SessionPredictionEvent.Done>(events.last())
        val r = done.result
        assertTrue(events.any { it is SessionPredictionEvent.Coverage })
        assertTrue(r.calibrationApplied, "skip reason: ${r.calibrationSkipReason}")
        assertTrue(r.coverage.raster.computedCells() > 0)
        assertTrue(r.residuals.size >= SessionPrediction.MIN_RSSI_SAMPLES)
        val mae = r.residuals.map { abs(it.residualDb) }.average()
        assertTrue(mae < 2.0, "in-sample MAE $mae dB")
        assertTrue(r.residuals.all { it.heldOutRssiDbm != null })
        assertTrue(r.scores.any { it.model == CalibrationBridge.HYBRID })
        // Unknown values are stated, never silent.
        assertTrue(r.setup.assumptions.any { "cable loss" in it })
    }

    @Test
    fun failsWithoutATransmitterPosition() = runTest {
        val points = positions().map { it to -90 }
        val s = session(points, withTx = false)
        val events = SessionPrediction.run(scene, measurements(points, s), s, Dispatchers.Default, 0L).toList()
        assertEquals(SessionPredictionEvent.Failed(SessionPrediction.NO_TRANSMITTER_POSITION), events.single())
    }

    @Test
    fun infersTheYagiBoresightFromDirectReceptions() {
        val north = fx.at(0.0, 2_000.0)
        val obs =
            listOf(
                Observation("a", north, -80.0, true, SampleScope.DIRECT_LINK, "s"),
                Observation("b", fx.at(100.0, 2_000.0), -85.0, true, SampleScope.DIRECT_LINK, "s"),
            )
        val az = assertNotNull(SessionSetups.boresight(fx.ORIGIN, obs))
        assertTrue(az < 5.0 || az > 355.0, "azimuth $az")
    }
}
