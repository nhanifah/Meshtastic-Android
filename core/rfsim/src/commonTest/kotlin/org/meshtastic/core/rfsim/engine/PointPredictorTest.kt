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

import org.meshtastic.core.rfsim.lora.LoraPhy
import org.meshtastic.core.rfsim.model.PathType
import org.meshtastic.core.rfsim.prop.P525
import kotlin.math.log10
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PointPredictorTest {
    private val fx = EngineFixtures

    @Test
    fun freeSpaceLinkBudgetMatchesHandCalculation() {
        // Flat empty scene, 500 m LOS, both 10 m: RSSI = 22 − 1 − 1 + G_tx + G_rx − FSPL(3D) (P.525).
        val scene = fx.scene(emptyList())
        val cfg = fx.config().copy(receiver = fx.config().receiver.copy(heightAglM = 10.0))
        val p = assertNotNull(PointPredictor(scene, cfg).predict(fx.at(500.0, 0.0), 10.0))
        assertEquals(PathType.DIRECT_LOS, p.dominantMechanism)
        val fspl = P525.fsplDb(p.direct.geometry.distance3dM, fx.F_MHZ)
        assertEquals(
            20.0 + p.txGainDbi + p.rxGainDbi - fspl - p.direct.dominant.diffractionLossDb,
            p.link.meanRssiDbm,
            1e-6,
        )
        // Analytic quantiles: P90 − P10 = 2·1.2816σ with the URBAN/UNKNOWN default σ = 8 dB.
        assertEquals(2 * LinkEvaluator.Z90 * 8.0, p.link.p90RssiDbm - p.link.p10RssiDbm, 1e-6)
        val n = LoraPhy.noiseFloorDbm(250_000.0, 6.0)
        assertEquals(p.link.medianRssiDbm - n, p.link.snrDb, 1e-9)
        assertEquals(-174 + 10 * log10(250_000.0) + 6, n, 1e-9)
        assertTrue(p.link.receptionProbability > 0.99)
        assertTrue(p.provenance.assumptions.any { "noise figure" in it })
    }

    @Test
    fun interferenceLowersSinrInLinearPower() {
        val scene = fx.scene(emptyList())
        val n = LoraPhy.noiseFloorDbm(250_000.0, 6.0)
        val cfg = fx.config().copy(interferenceDbm = n) // I = N → SINR = SNR − 3.01 dB
        val p = assertNotNull(PointPredictor(scene, cfg).predict(fx.at(300.0, 0.0)))
        assertEquals(p.link.snrDb - 10 * log10(2.0), p.link.sinrDb, 1e-9)
    }

    @Test
    fun bidirectionalFlagsAsymmetryAndNeedsReceiverPower() {
        val scene = fx.scene(emptyList())
        val cfg = fx.config()
        assertNull(PointPredictor(scene, cfg).predictBidirectional(fx.at(800.0, 0.0)))
        val weakRx = cfg.copy(receiver = cfg.receiver.copy(txPowerDbm = 10.0))
        val b = assertNotNull(PointPredictor(scene, weakRx).predictBidirectional(fx.at(800.0, 0.0), attempts = 3))
        assertEquals(12.0, b.link.forward.marginDb - b.link.reverse.marginDb, 1e-6)
        assertTrue(b.asymmetric && b.warnings.any { "Asymmetric" in it })
        assertTrue(b.link.ackReliability >= b.link.bidirectionalProbability)
    }

    @Test
    fun inspectionCarriesProfileFresnelAndPerPathLosses() {
        val scene = fx.scene(listOf(fx.box("b", 200.0, -20.0, 230.0, 20.0, 30.0, sigmaM = 3.0)))
        val pp = PointPredictor(scene, fx.config())
        val ins = assertNotNull(pp.inspect(fx.at(400.0, 0.0)))
        assertEquals(ins.distanceM.size, ins.fresnelRadiusM.size)
        assertTrue(ins.surfaceM.max() >= 30.0 - 1e-9, "roof in the surface profile")
        assertTrue(ins.paths.count { it.contributes } >= 1)
        assertTrue(ins.paths.any { it.type == PathType.PENETRATION })
        val p = assertNotNull(pp.predict(fx.at(400.0, 0.0)))
        assertEquals(1, p.obstructingBuildingCount)
        // Building-height σ only matters when the over-rooftop path is the one kept.
        val u = p.link.uncertainty
        if (p.physics.directChoiceType == PathType.DIFFRACTED) assertTrue(u.buildingHeightSigmaDb >= 0.0)
        assertTrue(u.totalDb >= u.shadowingSigmaDb.value!!)
    }

    @Test
    fun snapshotRoundTripsAsJson() {
        val scene = fx.scene(emptyList())
        val snap = SimulationSnapshot.of(fx.config().copy(kFactor = Double.POSITIVE_INFINITY), scene)
        val back = SimulationSnapshot.fromJson(snap.toJson())
        assertEquals(snap, back)
        assertEquals(Engine.VERSION, back.engineVersion)
    }

    @Test
    fun bodyLossPriorShiftsRssiAndWidensUncertainty() {
        val scene = fx.scene(emptyList())
        val cfg = fx.config()
        val worn = cfg.copy(receiver = cfg.receiver.copy(bodyLoss = BodyLoss.DEFAULT))
        val a = assertNotNull(PointPredictor(scene, cfg).predict(fx.at(300.0, 0.0)))
        val b = assertNotNull(PointPredictor(scene, worn).predict(fx.at(300.0, 0.0)))
        assertEquals(6.0, a.link.meanRssiDbm - b.link.meanRssiDbm, 1e-9)
        assertTrue(b.link.uncertainty.totalDb > a.link.uncertainty.totalDb)
        val terms = CalibrationPriors.terms(BodyLoss.DEFAULT, txGainSigmaDb = 3.0)
        val offset = terms.single { it.name == CalibrationPriors.OFFSET_NAME }
        assertEquals(kotlin.math.sqrt(16.0 + 36.0 + 9.0), offset.priorSd, 1e-9)
    }
}
