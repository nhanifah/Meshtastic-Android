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

import org.meshtastic.core.rfsim.geo.Wgs84
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/** Ground electrical constants for the spherical-earth term: P.452-17 §4.2.2.1 land and sea values. */
data class GroundConstants(val relativePermittivity: Double, val conductivitySPerM: Double) {
    companion object {
        val LAND = GroundConstants(22.0, 0.003)
        val SEA = GroundConstants(80.0, 5.0)
    }
}

/**
 * Spherical-earth diffraction loss Ldsph, the smooth-earth part of the delta-Bullington method: ITU-R P.452-17 §4.2.2
 * (the same text as P.526-15 §4.5.2, built on the P.526 §3.2 first-term residue series). Heights are the terminal
 * heights above the smooth surface, meters; distance in meters; f in GHz. Valid for the frequencies of P.452 (0.1–50
 * GHz) and, as used in P.1812, down to 30 MHz.
 */
object SphericalEarth {
    /**
     * Ldsph, dB, for [seaFraction] ω of the path over sea (P.452 eq. 29: ω·Ldft,sea + (1 − ω)·Ldft,land). An infinite
     * [kFactor] (flat earth) has no spherical-earth term and returns 0.
     */
    fun lossDb(
        distanceM: Double,
        htsM: Double,
        hrsM: Double,
        frequencyGHz: Double,
        kFactor: Double,
        vertical: Boolean,
        seaFraction: Double = 0.0,
    ): Double {
        if (!kFactor.isFinite() || distanceM <= 0.0) return 0.0
        val ae = Wgs84.MEAN_RADIUS_M / 1000.0 * kFactor
        val d = distanceM / 1000.0
        val dlos = sqrt(2.0 * ae) * (sqrt(0.001 * htsM) + sqrt(0.001 * hrsM))
        val ft = FirstTerm(frequencyGHz, vertical, seaFraction)
        return if (d >= dlos) ft.lossDb(ae, d, htsM, hrsM) else withinHorizon(ae, d, htsM, hrsM, frequencyGHz, ft)
    }

    /** P.452-17 §4.2.2 eqs. for d < dlos: first-term loss scaled by the clearance deficit of the smooth-earth path. */
    private fun withinHorizon(ae: Double, d: Double, hts: Double, hrs: Double, f: Double, ft: FirstTerm): Double {
        val c = (hts - hrs) / (hts + hrs)
        val m = 250.0 * d * d / (ae * (hts + hrs))
        val arg = (3.0 * c / 2.0 * sqrt(3.0 * m / (m + 1.0).pow(3))).coerceIn(-1.0, 1.0)
        val b = 2.0 * sqrt((m + 1.0) / (3.0 * m)) * cos(PI / 3.0 + acos(arg) / 3.0)
        val dse1 = d * (1.0 + b) / 2.0
        val dse2 = d - dse1
        val hse = ((hts - 500.0 * dse1 * dse1 / ae) * dse2 + (hrs - 500.0 * dse2 * dse2 / ae) * dse1) / d
        val hreq = 17.456 * sqrt(dse1 * dse2 * d / f)
        if (hse > hreq) return 0.0
        val aem = 500.0 * (d / (sqrt(hts) + sqrt(hrs))).let { it * it }
        val ldft = ft.lossDb(aem, d, hts, hrs)
        return if (ldft < 0.0) 0.0 else (1.0 - hse / hreq) * ldft
    }

    /** First-term spherical-earth loss Ldft (P.452-17 §4.2.2.1, eqs. 30–37), land/sea weighted. */
    private class FirstTerm(private val f: Double, private val vertical: Boolean, private val omega: Double) {
        fun lossDb(adft: Double, d: Double, hte: Double, hre: Double): Double {
            val land = single(adft, d, hte, hre, GroundConstants.LAND)
            if (omega <= 0.0) return land
            return omega * single(adft, d, hte, hre, GroundConstants.SEA) + (1 - omega) * land
        }

        private fun single(adft: Double, d: Double, hte: Double, hre: Double, g: GroundConstants): Double {
            val s = 18.0 * g.conductivitySPerM / f
            val kh = 0.036 * (adft * f).pow(-1.0 / 3.0) * ((g.relativePermittivity - 1).pow(2) + s * s).pow(-0.25)
            val k = if (vertical) kh * sqrt(g.relativePermittivity.pow(2) + s * s) else kh
            val k2 = k * k
            val beta = (1 + 1.6 * k2 + 0.67 * k2 * k2) / (1 + 4.5 * k2 + 1.53 * k2 * k2)
            val x = 21.88 * beta * (f / (adft * adft)).pow(1.0 / 3.0) * d
            val yFactor = 0.9575 * beta * (f * f / adft).pow(1.0 / 3.0)
            val fx = if (x >= 1.6) 11 + 10 * log10(x) - 17.6 * x else -20 * log10(x) - 5.6488 * x.pow(1.425)
            return -fx - heightGain(beta * yFactor * hte, k) - heightGain(beta * yFactor * hre, k)
        }

        /** G(Y) with B = β·Y already formed, limited to ≥ 2 + 20·log10(K) (P.452-17 eq. 35). */
        private fun heightGain(b: Double, k: Double): Double {
            val g = if (b > 2.0) 17.6 * sqrt(b - 1.1) - 5 * log10(b - 1.1) - 8 else 20 * log10(b + 0.1 * b * b * b)
            return max(g, 2 + 20 * log10(k))
        }
    }
}
