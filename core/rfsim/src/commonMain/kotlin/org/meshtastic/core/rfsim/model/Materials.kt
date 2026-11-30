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

package org.meshtastic.core.rfsim.model

import kotlin.math.pow

/** A complex number, enough for permittivities, Fresnel coefficients and coherent field sums. */
data class Complex(val re: Double, val im: Double) {
    operator fun plus(o: Complex) = Complex(re + o.re, im + o.im)

    operator fun minus(o: Complex) = Complex(re - o.re, im - o.im)

    operator fun times(o: Complex) = Complex(re * o.re - im * o.im, re * o.im + im * o.re)

    operator fun times(s: Double) = Complex(re * s, im * s)

    operator fun div(o: Complex): Complex {
        val d = o.re * o.re + o.im * o.im
        return Complex((re * o.re + im * o.im) / d, (im * o.re - re * o.im) / d)
    }

    val abs: Double
        get() = kotlin.math.hypot(re, im)

    /** Principal square root. */
    fun sqrt(): Complex {
        val m = abs
        val r = kotlin.math.sqrt((m + re) / 2)
        val i = kotlin.math.sqrt((m - re) / 2)
        return Complex(r, if (im < 0) -i else i)
    }

    companion object {
        val ONE = Complex(1.0, 0.0)

        fun polar(magnitude: Double, phaseRad: Double) =
            Complex(magnitude * kotlin.math.cos(phaseRad), magnitude * kotlin.math.sin(phaseRad))
    }
}

/**
 * ITU-R P.2040-3 Table 3 material model: ε'r = a·f^b, σ = c·f^d (f in GHz, σ in S/m), and the complex relative
 * permittivity η = ε'r − j·17.98·σ/f (eq. 9b). [validGHz] is the range the recommendation fits; at Meshtastic's 433–928
 * MHz several entries are extrapolated a little below 1 GHz, which [isExtrapolated] reports so the UI can say so.
 */
data class P2040Material(
    val name: String,
    val a: Double,
    val b: Double,
    val c: Double,
    val d: Double,
    val validGHz: ClosedFloatingPointRange<Double>,
) {
    fun relativePermittivity(fGHz: Double): Double = a * fGHz.pow(b)

    fun conductivity(fGHz: Double): Double = c * fGHz.pow(d)

    fun complexPermittivity(fGHz: Double): Complex =
        Complex(relativePermittivity(fGHz), -17.98 * conductivity(fGHz) / fGHz)

    fun isExtrapolated(fGHz: Double): Boolean = fGHz !in validGHz
}

object P2040 {
    val CONCRETE = P2040Material("concrete", 5.24, 0.0, 0.0462, 0.7822, 1.0..100.0)
    val BRICK = P2040Material("brick", 3.91, 0.0, 0.0238, 0.16, 1.0..40.0)
    val PLASTERBOARD = P2040Material("plasterboard", 2.73, 0.0, 0.0085, 0.9395, 1.0..100.0)
    val WOOD = P2040Material("wood", 1.99, 0.0, 0.0047, 1.0718, 0.001..100.0)
    val GLASS = P2040Material("glass", 6.31, 0.0, 0.0036, 1.3394, 0.1..100.0)
    val CHIPBOARD = P2040Material("chipboard", 2.58, 0.0, 0.0217, 0.78, 1.0..100.0)
    val METAL = P2040Material("metal", 1.0, 0.0, 1e7, 0.0, 1.0..100.0)
    val VERY_DRY_GROUND = P2040Material("very dry ground", 3.0, 0.0, 0.00015, 2.52, 1.0..10.0)
    val MEDIUM_DRY_GROUND = P2040Material("medium dry ground", 15.0, -0.1, 0.035, 1.63, 1.0..10.0)
    val WET_GROUND = P2040Material("wet ground", 30.0, -0.4, 0.15, 1.30, 1.0..10.0)

    /**
     * The electrical model for a [WallMaterial]. Reinforced concrete and metal-coated glass have no P.2040 row: their
     * bulk reflection uses concrete/glass, and the extra transmission loss of rebar mesh or a metallic coating is a
     * separate, uncertain term (see the penetration model). UNKNOWN maps to concrete only as the reflection default;
     * penetration of an unknown material must use a distribution instead.
     */
    fun of(m: WallMaterial): P2040Material = when (m) {
        WallMaterial.CONCRETE,
        WallMaterial.REINFORCED_CONCRETE,
        WallMaterial.UNKNOWN,
        -> CONCRETE

        WallMaterial.BRICK -> BRICK

        WallMaterial.GLASS,
        WallMaterial.METAL_COATED_GLASS,
        -> GLASS

        WallMaterial.METAL -> METAL

        WallMaterial.WOOD -> WOOD

        WallMaterial.PLASTERBOARD -> PLASTERBOARD
    }
}
