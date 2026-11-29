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

import okio.FileSystem
import okio.Path.Companion.toPath
import okio.buffer
import org.meshtastic.core.rfsim.calib.SampleScope
import org.meshtastic.core.rfsim.ingest.RangeTestKml
import org.meshtastic.core.rfsim.ingest.RangeTestNormalizer
import org.meshtastic.core.rfsim.ingest.SessionMetadata
import org.meshtastic.core.rfsim.model.FlatTerrain
import org.meshtastic.core.rfsim.model.Scene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The user's real KML sessions (git-ignored fixtures; PENDING when absent) go through [IngestObservations] into
 * [CalibrationBridge.samples]. The scene here is the FLAT ASSUMPTION with no buildings — this checks the plumbing only;
 * the real-data calibration on the Jakarta scene is a separate step.
 */
class RealSessionBridgeTest {
    private val dir = "src/jvmTest/resources"
    private val sessions =
        listOf(
            "daf70077-rangetest-buntut-tikus" to 773,
            "220890cb-rangetest-buntuttikus-day2" to 458,
            "d8a2cd14-rangetest-yagi" to 302,
        )

    /**
     * The Yagi points "toward Kemanggisan"; that place is NOT geocoded here (no verified geocoder response), so the
     * azimuth is a free parameter. 0° is used only to exercise the plumbing; no physics output of this test is
     * interpreted.
     */
    private val yagiAzimuthDeg = 0.0

    @Test
    fun realSessionsBecomeDirectLinkCalibrationSamples() {
        val fs = FileSystem.SYSTEM
        for ((name, received) in sessions) {
            val kml = "$dir/$name.kml".toPath()
            val meta = "$dir/$name.meta.json".toPath()
            if (!fs.exists(kml) || !fs.exists(meta)) {
                println("PENDING: $name fixtures not in workspace")
                continue
            }
            val parsed = fs.source(kml).buffer().use { RangeTestKml.read(it) }
            val fromKml = RangeTestKml.session(parsed, name)
            val user = SessionMetadata.fromJson(fs.read(meta) { readUtf8() })
            val session =
                user.copy(
                    transmitter = user.transmitter.copy(position = fromKml.transmitter.position),
                    metadataProvenance = fromKml.metadataProvenance + user.metadataProvenance,
                )
            val obs = IngestObservations.from(RangeTestNormalizer.normalize(parsed.rows, session), session)
            val pointing = IngestObservations.classify(session) == SessionRole.POINTING_EXPERIMENT
            assertEquals(name.contains("yagi"), pointing, "only the hand-aimed Yagi session is a pointing test")
            if (pointing) assertTrue(obs.all { it.weight == 0.0 }, "pointing test excluded from calibration")
            val direct = obs.filter { it.scope == SampleScope.DIRECT_LINK && it.received == true }
            assertEquals(received, direct.size, name)
            assertTrue(direct.all { it.measuredRssiDbm != null }, name)
            assertTrue(
                obs.filter { it.received == false }.all { it.scope == SampleScope.DIRECT_LINK },
                "declared: $name",
            )

            val txPos = assertNotNull(session.transmitter.position)
            val base = EngineFixtures.config(tx = txPos, radiusM = 20_000.0)
            val cfg =
                base.copy(
                    transmitter =
                    base.transmitter.copy(
                        heightAglM = 96.0,
                        txPowerDbm = 22.0,
                        antenna = YagiPrior.sevenElement(922.875, yagiAzimuthDeg),
                    ),
                    receiver = base.receiver.copy(heightAglM = 1.0, bodyLoss = BodyLoss.DEFAULT),
                )
            val terms = CalibrationPriors.terms(BodyLoss.DEFAULT, txGainSigmaDb = YagiPrior.GAIN_SIGMA_DB)
            val bridge = CalibrationBridge(Scene.build(txPos, FlatTerrain(0.0), emptyList()), cfg, terms)
            val samples = bridge.samples(obs.take(60))
            assertEquals(60, samples.size, name)
            val offset = bridge.terms.single { it.name == CalibrationPriors.OFFSET_NAME }
            assertEquals(kotlin.math.sqrt(16.0 + 36.0 + 6.25), offset.priorSd, 1e-9, "hw ⊕ body ⊕ Yagi gain prior")
            println("REAL $name: ${obs.size} observations, ${direct.size} direct receptions")
        }
    }
}
