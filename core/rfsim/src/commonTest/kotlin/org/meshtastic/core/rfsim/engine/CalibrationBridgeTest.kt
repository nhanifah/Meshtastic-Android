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

import org.meshtastic.core.rfsim.calib.CalibrationTerms
import org.meshtastic.core.rfsim.calib.Identifiability
import org.meshtastic.core.rfsim.calib.SampleScope
import org.meshtastic.core.rfsim.calib.VerdictOutcome
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Synthetic truth: measured RSSI = engine BALANCED physics + [offsetDb] + N(0, 2 dB) (seeded), on a 2 km area with a
 * few buildings. The bridge must recover the offset and claim an improvement only when one exists.
 */
class CalibrationBridgeTest {
    private val fx = EngineFixtures
    private val scene =
        fx.scene(
            listOf(
                fx.box("a", 150.0, -80.0, 190.0, 80.0, 25.0),
                fx.box("b", -400.0, 300.0, -340.0, 380.0, 35.0),
                fx.box("c", 500.0, 500.0, 560.0, 540.0, 18.0),
            ),
        )
    private val config = fx.config(radiusM = 2_000.0)

    private fun observations(offsetDb: Double, seed: Int): List<Observation> {
        val rnd = Random(seed)
        val truth = PointPredictor(scene, config)
        return (0 until 360).mapNotNull { k ->
            val x = -1_000.0 + rnd.nextDouble() * 2_000.0
            val y = -1_000.0 + rnd.nextDouble() * 2_000.0
            val pos = fx.at(x, y)
            val phys = truth.physics(pos) ?: return@mapNotNull null
            val noise = 2.0 * gaussian(rnd)
            Observation(
                id = "o$k",
                position = pos,
                measuredRssiDbm = truth.evaluator.physicsRssiDbm(phys) + offsetDb + noise,
                received = true,
                scope = SampleScope.DIRECT_LINK,
                sessionId = "s1",
                timestampMs = k.toLong(),
            )
        }
    }

    @Test
    fun recoversAKnownOffsetAndClaimsImprovement() {
        val bridge =
            CalibrationBridge(scene, config, terms = listOf(CalibrationTerms.HARDWARE_OFFSET_DB), kriging = null)
        val samples = bridge.samples(observations(offsetDb = -6.0, seed = 3))
        assertTrue(samples.size > 300)
        assertTrue(samples.all { CalibrationBridge.rssiKey(CalibrationBridge.FSPL) in it.features })
        val report = bridge.compare(samples)
        assertEquals(VerdictOutcome.IMPROVED, report.primary.outcome, "${report.primary}")
        assertTrue(report.improvementClaimed)
        val cal = bridge.fit(samples, trainedAtMs = 0L)
        val offset = cal.model.parameters.single { it.term.name == CalibrationTerms.HARDWARE_OFFSET_DB.name }
        assertEquals(Identifiability.IDENTIFIED, offset.status)
        assertTrue(
            abs(offset.value + 6.0) < 3 * offset.posteriorSd + 0.3,
            "offset ${offset.value} ± ${offset.posteriorSd}",
        )
        assertEquals(2.0, cal.model.shadowSigmaDb, 0.4)
        // The calibrated engine now predicts the truth at a fresh point.
        val pos = fx.at(700.0, -300.0)
        val raw = assertNotNull(PointPredictor(scene, config).predict(pos))
        val calibrated = assertNotNull(PointPredictor(scene, config, cal).predict(pos))
        assertEquals(raw.link.meanRssiDbm + offset.value, calibrated.link.meanRssiDbm, 1e-6)
    }

    @Test
    fun noImprovementIsClaimedWhenThePhysicsIsAlreadyRight() {
        val bridge = CalibrationBridge(scene, config)
        val samples = bridge.samples(observations(offsetDb = 0.0, seed = 5))
        val report = bridge.compare(samples)
        assertNotEquals(VerdictOutcome.IMPROVED, report.primary.outcome, "${report.primary}")
        assertFalse(report.improvementClaimed)
        assertEquals(5, report.comparison.models.size)
    }

    @Test
    fun receiverGroupsAreNeverPooledButZeroWeightRowsAreIgnored() {
        val bridge = CalibrationBridge(scene, config)
        val obs = observations(offsetDb = 0.0, seed = 9).take(20)
        val whip = obs.take(10).map { it.copy(receiverGroup = "whip") }
        val yagi = obs.drop(10).map { it.copy(receiverGroup = "hand-aimed-yagi") }
        assertFailsWith<IllegalArgumentException> { bridge.samples(whip + yagi) }
        assertEquals(20, bridge.samples(whip + yagi.map { it.copy(weight = 0.0) }).size)
    }

    private fun gaussian(rnd: Random): Double {
        val u1 = rnd.nextDouble().coerceAtLeast(1e-12)
        val u2 = rnd.nextDouble()
        return sqrt(-2 * ln(u1)) * cos(2 * kotlin.math.PI * u2)
    }
}
