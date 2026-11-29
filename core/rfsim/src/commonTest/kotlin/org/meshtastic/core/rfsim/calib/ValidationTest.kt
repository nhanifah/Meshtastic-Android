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
package org.meshtastic.core.rfsim.calib

import org.meshtastic.core.rfsim.calib.Synthetic.gaussian
import org.meshtastic.core.rfsim.geo.Vec3
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ValidationTest {
    // --- Metrics against hand-computed cases --------------------------------------------------------------------

    private val p = doubleArrayOf(0.1, 0.4, 0.35, 0.8)
    private val y = booleanArrayOf(false, false, true, true)

    @Test
    fun rocAucMatchesHandComputation() {
        // Pos/neg pairs: (0.35>0.1 ✓, 0.35>0.4 ✗, 0.8>0.1 ✓, 0.8>0.4 ✓) → 3/4 (as sklearn roc_auc_score).
        assertEquals(0.75, Metrics.rocAuc(p, y), 1e-12)
        // A tie counts ½: scores [0.5, 0.5], labels [0, 1] → 0.5.
        assertEquals(0.5, Metrics.rocAuc(doubleArrayOf(0.5, 0.5), booleanArrayOf(false, true)), 1e-12)
    }

    @Test
    fun averagePrecisionMatchesHandComputation() {
        // Descending: 0.8(+) P=1 R=.5; 0.4(−); 0.35(+) P=2/3 R=1 → AP = .5·1 + .5·2/3 = 0.8333 (sklearn value).
        assertEquals(0.5 + 0.5 * 2.0 / 3.0, Metrics.averagePrecision(p, y), 1e-12)
    }

    @Test
    fun brierLogLossPrecisionRecall() {
        val m = Metrics.pdr(p, y)
        // Brier = (0.01 + 0.16 + 0.4225 + 0.04) / 4.
        assertEquals(0.158125, m.brier, 1e-12)
        val ll = -(ln(0.9) + ln(0.6) + ln(0.35) + ln(0.8)) / 4
        assertEquals(ll, m.logLoss, 1e-12)
        // Threshold 0.5: only 0.8 predicted positive → precision 1, recall 1/2.
        assertEquals(1.0, m.precision)
        assertEquals(0.5, m.recall)
        assertEquals(0.75, m.rocAuc)
        assertEquals(4, m.reliability.sumOf { it.n })
    }

    @Test
    fun rocAucNullWithOneClass() {
        assertEquals(null, Metrics.pdr(doubleArrayOf(0.2, 0.9), booleanArrayOf(true, true)).rocAuc)
    }

    @Test
    fun rssiAndIntervalMetrics() {
        val m = Metrics.rssi(doubleArrayOf(1.0, 2.0, 3.0, 4.0), DoubleArray(4))
        assertEquals(2.5, m.maeDb, 1e-12)
        assertEquals(sqrt(7.5), m.rmseDb, 1e-12)
        assertEquals(2.5, m.meanBiasDb, 1e-12)
        assertEquals(2.5, m.medianAeDb, 1e-12)
        // Type-7 quantile: h = 0.9·3 = 2.7 → 3 + 0.7·(4 − 3).
        assertEquals(3.7, m.p90AeDb, 1e-12)
        val i = Metrics.interval(doubleArrayOf(-1.0, 0.0), doubleArrayOf(1.0, 4.0), doubleArrayOf(0.0, 5.0))
        assertEquals(0.5, i.coverage)
        assertEquals(3.0, i.meanWidthDb)
    }

    @Test
    fun normalCdfReference() {
        // Φ(1.96) = 0.9750021 (standard normal tables).
        assertEquals(0.9750021, RobustStats.normalCdf(1.96), 1e-6)
        assertEquals(0.5, RobustStats.normalCdf(0.0), 1e-7)
        assertTrue(RobustStats.logNormalCdf(-30.0).isFinite())
    }

    // --- Cross-validation -------------------------------------------------------------------------------------

    /** Spatially correlated residual (length 300 m, ~6 dB) + 1 dB noise on a 3 km square. */
    private fun correlated(): List<CalibrationSample> {
        val rnd = Random(41)
        val f = Synthetic.field(300.0, 3000.0, 6.0, rnd)
        return Synthetic.positions(500, 3000.0, rnd).mapIndexed { i, pos ->
            Synthetic.sample(i, pos, -100 + f(pos) + gaussian(rnd))
        }
    }

    @Test
    fun spatialBlockCvIsMoreHonestThanRandomRows() {
        val data = correlated()
        val hybrid = CalibratedHybridPredictor(terms = listOf(CalibrationTerms.HARDWARE_OFFSET_DB))
        val random = ModelComparison.run(data, listOf(hybrid), FoldScheme.RandomRow(5, 1))
        val block = ModelComparison.run(data, listOf(hybrid), FoldScheme.SpatialBlock(750.0, 5, 1))
        val maeRandom = random.models.single().pooledRssi.maeDb
        val maeBlock = block.models.single().pooledRssi.maeDb
        assertTrue(maeBlock > 1.2 * maeRandom, "block $maeBlock vs random $maeRandom")
    }

    @Test
    fun groupAndTemporalFolds() {
        val data = correlated().take(60)
        val sessions = CrossValidation.folds(data, FoldScheme.BySession)
        assertEquals(3, sessions.size)
        sessions.forEach { f ->
            assertEquals(1, f.testIds.map { id -> data.first { it.id == id }.sessionId }.toSet().size)
        }
        val noRoute = data.mapIndexed { i, s -> if (i < 10) s.copy(routeId = null) else s }
        val routes = CrossValidation.folds(noRoute, FoldScheme.HoldoutRoute)
        assertTrue(routes.all { f -> noRoute.take(10).all { it.id in f.trainIds } })
        assertEquals(2, CrossValidation.folds(data, FoldScheme.HoldoutTransmitter).size)
        val t = CrossValidation.folds(data, FoldScheme.Temporal(0.25)).single()
        val maxTrain = t.trainIds.maxOf { id -> data.first { it.id == id }.timestampMs }
        val minTest = t.testIds.minOf { id -> data.first { it.id == id }.timestampMs }
        assertTrue(maxTrain < minTest)
        assertEquals(15, t.testIds.size)
    }

    @Test
    fun verdictClaimsImprovementOnlyWhenCiExcludesZero() {
        // Physics is biased by −5 dB; calibration removes the bias.
        val data = correlated().map { it.copy(physicsRssiDbm = it.physicsRssiDbm - 5) }
        val physics = FeaturePredictor("physics", FeatureKeys.PHYSICS_RSSI_DBM)
        val hybrid = CalibratedHybridPredictor(terms = listOf(CalibrationTerms.HARDWARE_OFFSET_DB), kriging = null)
        val copy = FeaturePredictor("physics-copy", FeatureKeys.PHYSICS_RSSI_DBM)
        val report = ModelComparison.run(data, listOf(physics, hybrid, copy), FoldScheme.SpatialBlock(750.0))
        assertEquals(report.models[0].perFold.size, report.models[1].perFold.size)
        val v = ModelComparison.verdict(report, data, "physics", "calibrated-hybrid")
        assertEquals(VerdictOutcome.IMPROVED, v.outcome, "$v")
        assertTrue(v.ciUpper < 0)
        val same = ModelComparison.verdict(report, data, "physics", "physics-copy")
        assertEquals(VerdictOutcome.INCONCLUSIVE, same.outcome)
        val worse = ModelComparison.verdict(report, data, "calibrated-hybrid", "physics")
        assertEquals(VerdictOutcome.WORSE, worse.outcome)
    }

    // --- Kriging ----------------------------------------------------------------------------------------------

    @Test
    fun krigingVarianceGrowsAwayFromDataAndNeverRaisesUnsupportedCoverage() {
        val rnd = Random(51)
        val f = Synthetic.field(200.0, 1000.0, 5.0, rnd)
        val pos = Synthetic.positions(300, 1000.0, rnd)
        val res = DoubleArray(pos.size) { f(pos[it]) + 0.5 * gaussian(rnd) }
        val k = assertNotNull(ResidualKriging.fit(pos, res))
        val inside = k.predict(pos[0])
        val edge = k.predict(Synthetic.FRAME.toGeo(Vec3(1000.0 + 0.5 * k.supportRadiusM, 500.0, 0.0)).first)
        val far = k.predict(Synthetic.FRAME.toGeo(Vec3(20_000.0, 20_000.0, 0.0)).first)
        assertTrue(inside.supported)
        assertTrue(inside.varianceDb2 < edge.varianceDb2, "${inside.varianceDb2} < ${edge.varianceDb2}")
        assertTrue(edge.varianceDb2 <= far.varianceDb2)
        assertFalse(far.supported)
        assertEquals(k.variogram.sillDb2, far.varianceDb2, 1e-9)
        assertTrue(far.residualDb <= 0.0)
        assertTrue(abs(inside.residualDb - res[0]) < 2.0, "filtered estimate near the datum")
    }

    @Test
    fun variogramFitRecoversExponentialParameters() {
        // Bins generated exactly from γ(h) = 1 + 4(1 − e^(−h/250)).
        val truth = VariogramModel(VariogramFamily.EXPONENTIAL, 1.0, 4.0, 250.0)
        val bins = (1..15).map { SemivarianceBin(it * 80.0, truth.gamma(it * 80.0), 100) }
        val fit = assertNotNull(Variogram.fit(bins, VariogramFamily.EXPONENTIAL))
        assertTrue(abs(fit.rangeParamM - 250) / 250 < 0.08, "range ${fit.rangeParamM}")
        assertTrue(abs(fit.sillDb2 - 5) < 0.2, "sill ${fit.sillDb2}")
    }

    // --- Model versioning -------------------------------------------------------------------------------------

    @Test
    fun calibrationModelRoundTripsWithProvenance() {
        val data = correlated()
        val cal = RssiCalibrator.fit(data)
        val model =
            CalibrationModel(
                provenance = TrainingProvenance.of(data, FoldScheme.SpatialBlock(750.0).label, 1_700_000_000_000),
                parameters = cal.parameters,
                shadowSigmaDb = cal.shadowSigmaDb,
            )
        val back = CalibrationModel.fromJson(model.toJson())
        assertEquals(model, back)
        assertEquals(listOf("s0", "s1", "s2"), back.provenance.sessionIds)
        assertEquals(CalibrationModel.CURRENT_VERSION, back.version)
        assertFalse("latitude" in model.toJson(), "no positions in the model")
    }
}
