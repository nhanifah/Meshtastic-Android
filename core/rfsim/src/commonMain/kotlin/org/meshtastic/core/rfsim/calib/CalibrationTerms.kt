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

import kotlinx.serialization.Serializable
import org.meshtastic.core.rfsim.model.ValueSource

/**
 * One physically-named correction to the physics prediction. The calibrated RSSI is linear in the parameters:
 *
 *     rssi = physicsRssi + Σ_k sign_k · (θ_k − baseline_k) · x_k
 *
 * where x_k = `features[featureKey]` (or 1 for an intercept), `baseline_k` is the value the physics already used (0 for
 * an offset, 1 for a scale) and `sign_k` is +1 for a gain term and −1 for a loss term. A Gaussian prior N([priorMean],
 * [priorSd]²) regularizes θ_k and [lower]..[upper] are hard physical bounds.
 *
 * [priority] orders terms when the effective sample size caps how many may be free: lower values are freed first.
 */
@Serializable
data class CalibrationTerm(
    val name: String,
    val featureKey: String?,
    val sign: Double,
    val baseline: Double,
    val priorMean: Double,
    val priorSd: Double,
    val lower: Double,
    val upper: Double,
    val unit: String,
    val priority: Int = 0,
    val priorSource: ValueSource = ValueSource.DEFAULT_ASSUMPTION,
) {
    init {
        require(priorSd > 0) { "prior sd must be > 0 for $name" }
        require(lower <= priorMean && priorMean <= upper) { "prior mean outside bounds for $name" }
        featureKey?.let { FeatureKeys.requireAllowed(listOf(it)) }
    }

    /** Regressor x̃ = sign · x for [sample]; null when the feature is missing. */
    fun regressor(sample: CalibrationSample): Double? =
        if (featureKey == null) sign else FeatureKeys.value(sample, featureKey)?.let { sign * it }
}

/**
 * The standard correction terms. Priors are weakly-informative DEFAULT_ASSUMPTIONs, not measured values: they encode
 * "the physics is right on average" (offset 0 dB, scale 1) with a spread wide enough for the data to move them. Bounds
 * are physical: a loss scale cannot be negative, clutter cannot add gain.
 */
@Suppress("MagicNumber")
object CalibrationTerms {
    /** Combined hardware / cable / antenna-gain error, dB. ±4 dB prior covers typical RSSI reporting + cable loss. */
    val HARDWARE_OFFSET_DB = CalibrationTerm("hardwareOffsetDb", null, 1.0, 0.0, 0.0, 4.0, -20.0, 20.0, "dB", 0)

    val BUILDING_PENETRATION_SCALE =
        CalibrationTerm("buildingPenetrationScale", FeatureKeys.BUILDING_LOSS_DB, -1.0, 1.0, 1.0, 0.3, 0.0, 3.0, "×", 1)

    val DIFFRACTION_SCALE =
        CalibrationTerm("diffractionScale", FeatureKeys.DIFFRACTION_LOSS_DB, -1.0, 1.0, 1.0, 0.3, 0.0, 3.0, "×", 2)

    val CLUTTER_DB_PER_KM =
        CalibrationTerm("clutterDbPerKm", FeatureKeys.CLUTTER_PATH_KM, -1.0, 0.0, 0.0, 2.0, 0.0, 20.0, "dB/km", 3)

    val VEGETATION_SCALE =
        CalibrationTerm("vegetationScale", FeatureKeys.VEGETATION_LOSS_DB, -1.0, 1.0, 1.0, 0.3, 0.0, 3.0, "×", 4)

    val DEFAULT: List<CalibrationTerm> =
        listOf(HARDWARE_OFFSET_DB, BUILDING_PENETRATION_SCALE, DIFFRACTION_SCALE, CLUTTER_DB_PER_KM, VEGETATION_SCALE)
}

/** Why a parameter ended where it did. */
@Serializable
enum class Identifiability {
    /** Posterior sd meaningfully below prior sd: the data constrain it. */
    IDENTIFIED,

    /** Data did not shrink the uncertainty: kept at the prior mean. */
    NOT_IDENTIFIABLE,

    /** Not freed because the effective sample size / spatial bins allow fewer free parameters. Kept at prior. */
    CAPPED_BY_SAMPLE_SIZE,

    /** Feature absent or constant in the data. Kept at prior. */
    NO_DATA,
}

/** A fitted (or retained) parameter value with its posterior uncertainty. */
@Serializable
data class CalibratedParameter(
    val term: CalibrationTerm,
    val value: Double,
    val posteriorSd: Double,
    val status: Identifiability,
    val atBound: Boolean = false,
) {
    val name: String
        get() = term.name

    /** Contribution to the RSSI correction for [sample] (dB); 0 when the feature is missing. */
    fun correctionDb(sample: CalibrationSample): Double = (term.regressor(sample) ?: 0.0) * (value - term.baseline)
}
