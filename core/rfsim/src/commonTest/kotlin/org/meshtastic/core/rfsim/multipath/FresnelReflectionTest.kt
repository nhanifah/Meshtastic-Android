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
package org.meshtastic.core.rfsim.multipath

import org.meshtastic.core.rfsim.geo.Vec3
import org.meshtastic.core.rfsim.model.Complex
import org.meshtastic.core.rfsim.model.P2040
import kotlin.math.cos
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FresnelReflectionTest {
    private val fGHz = 0.915
    private val lambda = 299_792_458.0 / 915e6

    @Test
    fun normalIncidenceMatchesClosedForm() {
        // |Γ(θ=0)| = |(1 − √η)/(1 + √η)| for both polarisations.
        for (m in listOf(P2040.CONCRETE, P2040.BRICK, P2040.GLASS, P2040.WOOD, P2040.MEDIUM_DRY_GROUND)) {
            val eta = m.complexPermittivity(fGHz)
            val root = eta.sqrt()
            val expected = ((Complex.ONE - root) / (Complex.ONE + root)).abs
            assertEquals(expected, FresnelReflection.gammaTe(eta, 1.0).abs, 1e-12, m.name)
            assertEquals(expected, FresnelReflection.gammaTm(eta, 1.0).abs, 1e-12, m.name)
        }
    }

    @Test
    fun concreteNormalIncidenceReferenceValue() {
        // Hand calc, lossless approximation: ε'r = 5.24 → (√5.24 − 1)/(√5.24 + 1) = 0.3916; the small σ term barely
        // moves it.
        val g = FresnelReflection.gammaTe(P2040.CONCRETE.complexPermittivity(fGHz), 1.0).abs
        assertEquals((sqrt(5.24) - 1) / (sqrt(5.24) + 1), g, 0.01)
    }

    @Test
    fun grazingIncidenceTendsToTotalReflection() {
        val eta = P2040.CONCRETE.complexPermittivity(fGHz)
        assertEquals(1.0, FresnelReflection.gammaTe(eta, 1e-6).abs, 1e-4)
        assertEquals(1.0, FresnelReflection.gammaTm(eta, 1e-6).abs, 1e-4)
        // TM has a pseudo-Brewster minimum; |Γ⊥| grows monotonically from normal (θ = 1°) to grazing (θ = 89°).
        val te = (1..89).map { FresnelReflection.gammaTe(eta, cos(it * kotlin.math.PI / 180)).abs }
        assertTrue(te.zipWithNext().all { (a, b) -> b >= a - 1e-12 })
        val tm = (1..89).map { FresnelReflection.gammaTm(eta, cos(it * kotlin.math.PI / 180)).abs }
        assertTrue(tm.min() < tm.first() && tm.min() < tm.last())
    }

    @Test
    fun metalReflectsAlmostLosslessly() {
        val eta = P2040.METAL.complexPermittivity(fGHz)
        val r =
            FresnelReflection.interact(
                Vec3(1.0, 1.0, 0.0),
                Vec3(-1.0, 0.0, 0.0),
                eta,
                Polarization.VERTICAL,
                0.0,
                lambda,
            )
        assertTrue(r.lossDb in 0.0..0.01, "metal loss ${r.lossDb} dB")
    }

    @Test
    fun verticalDipoleOnVerticalWallIsTeAndOverGroundIsTm() {
        val horizontalK = Vec3(1.0, 0.3, 0.0)
        assertEquals(1.0, FresnelReflection.teWeight(Polarization.VERTICAL, horizontalK, Vec3(-1.0, 0.0, 0.0)), 1e-12)
        val downward = Vec3(1.0, 0.0, -0.2)
        assertEquals(0.0, FresnelReflection.teWeight(Polarization.VERTICAL, downward, Vec3(0.0, 0.0, 1.0)), 1e-12)
    }

    @Test
    fun roughnessReducesSpecularPowerAndScatteringRemovesEnergy() {
        // ρ = exp(−8(π σ cosθ/λ)²): σ = λ/10 at normal incidence → exp(−8π²/100) = 0.4540.
        assertEquals(0.45397, FresnelReflection.rayleighRoughness(lambda / 10, 1.0, lambda), 1e-4)
        val eta = P2040.CONCRETE.complexPermittivity(fGHz)
        val k = Vec3(1.0, 0.0, 0.0)
        val n = Vec3(-1.0, 0.0, 0.0)
        val smooth = FresnelReflection.interact(k, n, eta, Polarization.VERTICAL, 0.0, lambda)
        val split = FresnelReflection.interact(k, n, eta, Polarization.VERTICAL, 0.0, lambda, scatteringS = 0.4)
        assertEquals(smooth.powerFactor * (1 - 0.16), split.powerFactor, 1e-12)
    }
}
