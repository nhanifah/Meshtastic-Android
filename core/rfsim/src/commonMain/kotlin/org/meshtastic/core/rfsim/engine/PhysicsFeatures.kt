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

import org.meshtastic.core.rfsim.calib.CalibrationModel
import org.meshtastic.core.rfsim.calib.FeatureKeys
import org.meshtastic.core.rfsim.calib.ResidualKriging
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * A calibration for the engine: the versioned [model] (parameters, shadow σ, reception curves) and, optionally, the
 * residual [kriging] field re-fitted from data the caller is allowed to hold (the model itself stores no positions).
 */
class EngineCalibration(val model: CalibrationModel, val kriging: ResidualKriging? = null)

/** The physics terms the calib package regresses on, built from one [PhysicsSummary] ([FeatureKeys] names). */
object PhysicsFeatures {
    fun of(s: PhysicsSummary, marginDb: Double?, sensitivityDbm: Double?, presetName: String?): Map<String, Double> =
        buildMap {
            put(FeatureKeys.DISTANCE_M, s.distanceM)
            put(FeatureKeys.LOG10_DISTANCE_KM, PhysicsSummary.log10Km(s.distanceM))
            if (s.minClearanceRatio.isFinite()) put(FeatureKeys.FRESNEL_CLEARANCE, s.minClearanceRatio)
            if (s.obstructingBuildings >= 0) put(FeatureKeys.OBSTRUCTION_COUNT, s.obstructingBuildings.toDouble())
            put(FeatureKeys.BUILDING_LOSS_DB, s.chosenPenetrationDb)
            put(FeatureKeys.DIFFRACTION_LOSS_DB, s.chosenDiffractionDb)
            put(FeatureKeys.VEGETATION_LOSS_DB, s.chosenVegetationDb)
            put(FeatureKeys.CLUTTER_PATH_KM, s.indoorPathKm)
            put(FeatureKeys.REFLECTION_AVAILABLE, if (s.validReflections > 0) 1.0 else 0.0)
            marginDb?.let { put(FeatureKeys.MARGIN_DB, it) }
            sensitivityDbm?.let { put(FeatureKeys.SENSITIVITY_DBM, it) }
            presetName?.let { put(FeatureKeys.PRESET_PREFIX + it, 1.0) }
        }
}

/**
 * E[f(σ·Z)], Z ~ N(0, 1), by the trapezoid rule on z ∈ [−5, 5] with 0.25 steps (41 nodes, weights φ(z) renormalized to
 * sum 1). For the smooth reception curves used here the error is far below 1e-4. Deterministic and allocation-free.
 */
internal object NormalExpectation {
    private const val NODES = 41
    private const val Z_MAX = 5.0
    private val z = DoubleArray(NODES) { -Z_MAX + it * (2 * Z_MAX / (NODES - 1)) }
    private val w: DoubleArray =
        DoubleArray(NODES) { exp(-z[it] * z[it] / 2) / sqrt(2 * PI) }
            .let { raw ->
                val sum = raw.sum()
                DoubleArray(NODES) { raw[it] / sum }
            }

    fun of(sigma: Double, f: (Double) -> Double): Double = if (sigma <= 0.0 || !sigma.isFinite()) {
        f(0.0)
    } else {
        var acc = 0.0
        for (i in 0 until NODES) acc += w[i] * f(sigma * z[i])
        acc
    }
}
