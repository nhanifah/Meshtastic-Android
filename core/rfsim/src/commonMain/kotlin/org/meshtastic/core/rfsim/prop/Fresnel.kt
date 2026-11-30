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

package org.meshtastic.core.rfsim.prop

import kotlinx.serialization.Serializable
import kotlin.math.sqrt

/**
 * Line-of-sight classes from the largest Fresnel–Kirchhoff parameter v along the whole profile (v = −√2·c/F1, c the
 * clearance of the surface below the ray, P.526-15 §4.1 eq. 26). Thresholds:
 *
 * * [CLEAR_LOS]: v ≤ −0.6·√2 ≈ −0.85, i.e. ≥ 60 % of F1 clear everywhere (the classical clearance criterion, P.530
 *   §2.2.2 / P.526: diffraction loss ≈ 0).
 * * [PARTIAL_FRESNEL]: −0.85 < v < 0 — the ray is clear but the first Fresnel zone is intruded (J(v) ≤ 6 dB).
 * * [OBSTRUCTED_LOS]: 0 ≤ v < 1 — the geometric ray is just blocked (6–14 dB single-edge loss).
 * * [NLOS]: 1 ≤ v < 3 (14–22.5 dB).
 * * [SEVERE_NLOS]: v ≥ 3 (> 22.5 dB from the worst single edge alone).
 */
@Serializable
enum class LosClass {
    CLEAR_LOS,
    PARTIAL_FRESNEL,
    OBSTRUCTED_LOS,
    NLOS,
    SEVERE_NLOS,
    ;

    companion object {
        val CLEAR_V: Double = -0.6 * sqrt(2.0)
        const val NLOS_V = 1.0
        const val SEVERE_V = 3.0

        fun of(maxV: Double): LosClass = when {
            maxV <= CLEAR_V -> CLEAR_LOS
            maxV < 0.0 -> PARTIAL_FRESNEL
            maxV < NLOS_V -> OBSTRUCTED_LOS
            maxV < SEVERE_V -> NLOS
            else -> SEVERE_NLOS
        }
    }
}

/**
 * Fresnel clearance over every interior profile sample: [minClearanceRatio] = min(c/F1) (1 = the first zone just clear,
 * < 0 = the ray is blocked) at [worstIndex] / [worstDistanceM], with [maxV] the matching v. All null (and the class
 * CLEAR_LOS) when the path is too short to have an interior sample.
 */
@Serializable
data class FresnelSummary(
    val losClass: LosClass,
    val minClearanceRatio: Double?,
    val worstIndex: Int?,
    val worstDistanceM: Double?,
    val maxV: Double?,
)

object FresnelAnalysis {
    /** Samples closer than this to either terminal are skipped (F1 → 0 there), meters. */
    const val END_GUARD_M = 1.0

    fun analyze(profile: SurfaceProfile, useSurface: Boolean = true): FresnelSummary {
        val heights = if (useSurface) profile.surfaceM else profile.terrainM
        val total = profile.lengthM
        var minRatio = Double.POSITIVE_INFINITY
        var worst = -1
        for (i in 1 until profile.size - 1) {
            val d1 = profile.distanceM[i]
            val f1 = profile.fresnelRadiusM(i)
            val guarded = d1 < END_GUARD_M || total - d1 < END_GUARD_M || f1 <= 0.0
            val ratio = if (guarded) Double.POSITIVE_INFINITY else (profile.losHeightM(i) - heights[i]) / f1
            if (ratio < minRatio) {
                minRatio = ratio
                worst = i
            }
        }
        if (worst < 0) return FresnelSummary(LosClass.CLEAR_LOS, null, null, null, null)
        val maxV = -sqrt(2.0) * minRatio
        return FresnelSummary(LosClass.of(maxV), minRatio, worst, profile.distanceM[worst], maxV)
    }
}
