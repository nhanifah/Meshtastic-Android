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
@file:Suppress("MagicNumber")

package org.meshtastic.core.rfsim.engine

import kotlinx.serialization.Serializable

/**
 * How much physics runs per receiver point. The cell sizes are grid *resolutions*: a finer grid only samples the same
 * model more densely, it does not make the model more accurate. Accuracy comes from the mechanisms below and, above
 * all, from the input data (DEM resolution, building heights, antenna patterns) and from calibration against
 * measurements.
 *
 * * [FAST] — `DirectPathModel` fast mode: terrain-only profile, delta-Bullington (P.526-15 §4.5) as the simplified
 *   diffraction, and the P.2108-1 §3.1 statistical terminal clutter allowance. Buildings are not traced. Reflections
 *   are not traced either: the statistical reflection allowance is the P.2108 clutter statistic itself (it is fitted to
 *   measurements that already contain reflected and scattered energy), so nothing is added on top of it and every path
 *   is flagged statistical. Adding a separate reflection gain would count that energy twice.
 * * [BALANCED] — full `DirectPathModel`: terrain + buildings, P.2040 penetration, delta-Bullington over rooftops,
 *   corner diffraction, P.833 vegetation; first-order specular reflections by the image-source method; a calibrated
 *   residual when a calibration is supplied.
 * * [HIGH_ACCURACY] — BALANCED plus selected second-order reflections, Degli-Esposti diffuse scattering and Monte Carlo
 *   (Rician × log-normal) fading instead of the analytic log-normal quantiles.
 *
 * @property minCellM / [maxCellM] the cell-size range the mode is meant for; [defaultCellM] is used when the config has
 *   no explicit cell size.
 * @property maxReflectionOrder the highest specular order the mode traces (a config asking for more is capped and
 *   warned about).
 */
@Serializable
enum class SimulationMode(
    val minCellM: Double,
    val maxCellM: Double,
    val defaultCellM: Double,
    val maxReflectionOrder: Int,
    val buildingsTraced: Boolean,
    val diffuseScattering: Boolean,
    val monteCarloFading: Boolean,
) {
    FAST(100.0, 200.0, 150.0, 0, false, false, false),
    BALANCED(25.0, 50.0, 40.0, 1, true, false, false),
    HIGH_ACCURACY(5.0, 20.0, 10.0, 2, true, true, true),
}
