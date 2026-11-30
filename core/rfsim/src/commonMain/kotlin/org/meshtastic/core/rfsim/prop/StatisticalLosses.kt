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
import org.meshtastic.core.rfsim.model.EnvironmentType
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

@Serializable
enum class BuildingEntryType {
    TRADITIONAL,
    THERMALLY_EFFICIENT,
}

/** Building-entry loss quantiles, dB (P.2109 is itself a distribution: no single certain number). */
@Serializable
data class BuildingEntryLoss(
    val type: BuildingEntryType,
    val elevationDeg: Double,
    val medianDb: Double,
    val p10Db: Double,
    val p90Db: Double,
)

/**
 * ITU-R P.2109-1 building-entry loss (§3, eqs. 1–10, Table 1), valid 80 MHz–100 GHz, for a terminal inside a building,
 * the other outside. f in GHz, θ the path elevation at the facade (degrees), P the probability that the loss is not
 * exceeded (0 < P < 1).
 */
object P2109 {
    private data class Coeffs(
        val r: Double,
        val s: Double,
        val t: Double,
        val u: Double,
        val v: Double,
        val w: Double,
        val x: Double,
        val y: Double,
        val z: Double,
    )

    /** Table 1. */
    private val TRADITIONAL = Coeffs(12.64, 3.72, 0.96, 9.6, 2.0, 9.1, -3.0, 4.5, -2.0)
    private val THERMAL = Coeffs(28.19, -3.00, 8.48, 13.5, 3.8, 27.8, -2.9, 9.4, -2.1)

    fun lossDb(frequencyGHz: Double, elevationDeg: Double, probability: Double, type: BuildingEntryType): Double {
        val c = if (type == BuildingEntryType.TRADITIONAL) TRADITIONAL else THERMAL
        val lf = log10(frequencyGHz)
        val lh = c.r + c.s * lf + c.t * lf * lf // eq. 2
        val le = 0.212 * abs(elevationDeg) // eq. 3
        val mu1 = lh + le // eq. 4
        val mu2 = c.w + c.x * lf // eq. 5
        val sigma1 = c.u + c.v * lf // eq. 6
        val sigma2 = c.y + c.z * lf // eq. 7
        val z = NormalDist.inverseCdf(probability)
        val a = z * sigma1 + mu1 // eq. 8
        val b = z * sigma2 + mu2 // eq. 9
        val cc = -3.0 // eq. 10
        return 10 * log10(10.0.pow(0.1 * a) + 10.0.pow(0.1 * b) + 10.0.pow(0.1 * cc)) // eq. 1
    }

    fun quantiles(frequencyGHz: Double, elevationDeg: Double, type: BuildingEntryType) = BuildingEntryLoss(
        type,
        elevationDeg,
        lossDb(frequencyGHz, elevationDeg, 0.5, type),
        lossDb(frequencyGHz, elevationDeg, 0.1, type),
        lossDb(frequencyGHz, elevationDeg, 0.9, type),
    )
}

/**
 * ITU-R P.833-10 §2.1 vegetation (woodland) excess loss: A = Am·[1 − exp(−d·γ/Am)], d the length of the ray inside the
 * canopy (m), γ the specific attenuation (dB/m) of very short vegetative paths, Am the maximum attenuation for one
 * terminal within woodland (dB). Applicability per P.833: one terminal in woodland, 30 MHz–30 GHz; used here as the
 * through-canopy term of the direct ray. Am defaults to eq. (2) Am = A1·f^α with the recommendation's worked example A1
 * = 0.18 dB, α = 0.752 (f in MHz, measured 900–1800 MHz) — a default assumption, not a site value.
 */
object P833 {
    const val EXAMPLE_A1_DB = 0.18
    const val EXAMPLE_ALPHA = 0.752

    /**
     * γ default 0.2 dB/m: order-of-magnitude reading of P.833-10 Fig. 2 (in-leaf woodland) at 300 MHz–1 GHz. A default
     * assumption; site measurements must override it.
     */
    const val DEFAULT_GAMMA_DB_PER_M = 0.2

    fun maxAttenuationDb(frequencyMHz: Double, a1Db: Double = EXAMPLE_A1_DB, alpha: Double = EXAMPLE_ALPHA): Double =
        a1Db * frequencyMHz.pow(alpha)

    fun lossDb(depthM: Double, gammaDbPerM: Double, amDb: Double): Double =
        if (depthM <= 0.0 || amDb <= 0.0) 0.0 else amDb * (1.0 - exp(-depthM * gammaDbPerM / amDb))
}

/**
 * ITU-R P.2108-1 §3.1 terminal clutter loss (the P.452/P.1812 height-gain model), valid 30 MHz–3 GHz, for one terminal
 * of height h below the representative clutter height R (Table 3: 10 m open/suburban, 15 m urban/trees, 20 m dense
 * urban). Urban/trees/forest (eq. 3): Ah = J(ν) − 6.03, ν = Knu·√(hdif·θclut), Knu = 0.342·√f, hdif = R − h, θclut =
 * atan(hdif/ws) in degrees, street width ws = 27 m. Open/suburban (eq. 4): Ah = −Kh2·log10(h/R), Kh2 = 21.8 +
 * 6.2·log10(f). f in GHz. It is a statistical allowance, not a traced obstacle.
 */
object P2108 {
    const val STREET_WIDTH_M = 27.0

    /** Representative clutter height R (Table 3), or null when the environment is unknown (no allowance). */
    fun clutterHeightM(env: EnvironmentType): Double? = when (env) {
        EnvironmentType.DENSE_URBAN -> 20.0

        EnvironmentType.URBAN,
        EnvironmentType.FOREST,
        -> 15.0

        EnvironmentType.SUBURBAN,
        EnvironmentType.RURAL,
        EnvironmentType.MOUNTAINOUS,
        EnvironmentType.COASTAL,
        -> 10.0

        EnvironmentType.UNKNOWN -> null
    }

    /**
     * The §3.1 urban height-gain model with a local representative clutter height [clutterHeightM] (null = open ground,
     * no allowance) and street width [streetWidthM], e.g. from [org.meshtastic.core.rfsim.model.UrbanMorphology].
     */
    fun terminalLossDb(
        heightAglM: Double,
        frequencyGHz: Double,
        clutterHeightM: Double?,
        streetWidthM: Double,
    ): Double {
        val r = clutterHeightM
        if (r == null || heightAglM >= r) return 0.0
        val hdif = r - heightAglM.coerceAtLeast(0.1)
        val thetaDeg = atan(hdif / streetWidthM) * 180.0 / kotlin.math.PI
        return P526.knifeEdgeDb(0.342 * sqrt(frequencyGHz) * sqrt(hdif * thetaDeg)) - 6.03
    }

    fun terminalLossDb(heightAglM: Double, frequencyGHz: Double, env: EnvironmentType): Double {
        val r = clutterHeightM(env)
        val h = heightAglM.coerceAtLeast(0.1)
        val urbanLike =
            env == EnvironmentType.URBAN || env == EnvironmentType.DENSE_URBAN || env == EnvironmentType.FOREST
        return when {
            r == null || heightAglM >= r -> 0.0

            urbanLike -> {
                val hdif = r - h
                val thetaDeg = atan(hdif / STREET_WIDTH_M) * 180.0 / kotlin.math.PI
                P526.knifeEdgeDb(0.342 * sqrt(frequencyGHz) * sqrt(hdif * thetaDeg)) - 6.03
            }

            else -> -(21.8 + 6.2 * log10(frequencyGHz)) * log10(h / r)
        }
    }
}
