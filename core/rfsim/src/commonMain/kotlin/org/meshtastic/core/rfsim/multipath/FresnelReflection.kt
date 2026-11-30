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

package org.meshtastic.core.rfsim.multipath

import org.meshtastic.core.rfsim.geo.Vec3
import org.meshtastic.core.rfsim.model.Complex
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max

/**
 * Result of one specular interaction: [powerFactor] = |Γ|²·ρ²·(1 − S²) (linear, ≤ 1), its loss in positive dB, and the
 * phase of the dominant polarisation component's coefficient, radians.
 */
data class ReflectionResult(
    val gammaTe: Complex,
    val gammaTm: Complex,
    val teWeight: Double,
    val roughnessFactor: Double,
    val powerFactor: Double,
    val phaseRad: Double,
) {
    val lossDb: Double
        get() = -10.0 * log10(max(powerFactor, MIN_POWER_FACTOR))

    private companion object {
        const val MIN_POWER_FACTOR = 1e-30
    }
}

/**
 * Fresnel reflection coefficients of a smooth, electrically thick, homogeneous half space with complex relative
 * permittivity η = ε'r − j·17.98·σ/f (ITU-R P.2040-3 eq. 9b), angle of incidence θ measured from the surface normal.
 *
 * * TE (E perpendicular to the plane of incidence): Γ⊥ = (cosθ − √(η − sin²θ)) / (cosθ + √(η − sin²θ))
 * * TM (E in the plane of incidence): Γ∥ = (η·cosθ − √(η − sin²θ)) / (η·cosθ + √(η − sin²θ))
 *
 * (ITU-R P.2040-3 §2.2, planar-interface TE/TM coefficients; Balanis, Advanced Engineering Electromagnetics, ch. 5.) At
 * normal incidence both reduce to |(1 − √η)/(1 + √η)|; at grazing incidence both → −1, magnitude 1.
 *
 * Polarisation: the plane of incidence contains the incident direction k and the surface normal n. A vertical dipole
 * illuminating a vertical wall with a horizontal k has its E field vertical, i.e. perpendicular to that (horizontal)
 * plane of incidence: it is **TE**. The same dipole over flat ground is **TM**. For oblique geometry the field is split
 * into TE/TM parts by projecting the transmit polarisation onto ê⊥ = k × n / |k × n|.
 *
 * Applicability: single smooth interface, no wall-thickness (slab) resonance; a slab of finite thickness (P.2040 §3)
 * reflects differently, especially at low loss. Rough surfaces use the Rayleigh factor below.
 */
object FresnelReflection {
    fun gammaTe(eta: Complex, cosTheta: Double): Complex {
        val root = rootTerm(eta, cosTheta)
        val c = Complex(cosTheta, 0.0)
        return (c - root) / (c + root)
    }

    fun gammaTm(eta: Complex, cosTheta: Double): Complex {
        val root = rootTerm(eta, cosTheta)
        val ec = eta * cosTheta
        return (ec - root) / (ec + root)
    }

    /**
     * Rayleigh specular roughness reduction of the **field** (Ament 1953; Beckmann & Spizzichino 1963): ρ =
     * exp(−8·(π·σh·cosθ/λ)²) for surface-height standard deviation σh (m). The power factor is ρ².
     */
    fun rayleighRoughness(sigmaHeightM: Double, cosTheta: Double, wavelengthM: Double): Double {
        val g = PI * sigmaHeightM * cosTheta / wavelengthM
        return exp(-8.0 * g * g)
    }

    /**
     * Fraction of the incident power in the TE (⊥) component for transmit polarisation [polarization] and incident
     * direction [incident] on a surface with unit normal [normal]. At normal incidence the split is undefined and
     * irrelevant (Γ⊥ = −Γ∥ magnitude); 1 is returned.
     */
    fun teWeight(polarization: Vec3, incident: Vec3, normal: Vec3): Double {
        val k = incident.normalized()
        val ePerp = k cross normal
        // Field polarisation: the transmit polarisation projected perpendicular to the direction of travel.
        val e = (polarization - k * (polarization dot k)).normalized()
        val p = e dot ePerp.normalized()
        return if (ePerp.length < PERP_EPS || e.length == 0.0) 1.0 else (p * p).coerceIn(0.0, 1.0)
    }

    /**
     * Full specular interaction for [incident] direction on a surface with unit [normal] (pointing to the incident
     * side), permittivity [eta], roughness σh, and a diffuse scattering coefficient [scatteringS] whose energy is
     * removed from the specular ray ((1 − S²) per Degli-Esposti et al. 2007 energy balance).
     */
    @Suppress("LongParameterList")
    fun interact(
        incident: Vec3,
        normal: Vec3,
        eta: Complex,
        polarization: Vec3,
        roughnessSigmaM: Double,
        wavelengthM: Double,
        scatteringS: Double = 0.0,
    ): ReflectionResult {
        val cosTheta = abs(incident.normalized() dot normal.normalized()).coerceIn(0.0, 1.0)
        val te = gammaTe(eta, cosTheta)
        val tm = gammaTm(eta, cosTheta)
        val w = teWeight(polarization, incident, normal)
        val rho = rayleighRoughness(roughnessSigmaM, cosTheta, wavelengthM)
        val power = (w * te.abs * te.abs + (1 - w) * tm.abs * tm.abs) * rho * rho * (1 - scatteringS * scatteringS)
        val dominant = if (w >= 0.5) te else tm
        return ReflectionResult(te, tm, w, rho, power, atan2(dominant.im, dominant.re))
    }

    private fun rootTerm(eta: Complex, cosTheta: Double): Complex {
        val sin2 = 1 - cosTheta * cosTheta
        return (eta - Complex(sin2, 0.0)).sqrt()
    }

    private const val PERP_EPS = 1e-9
}
