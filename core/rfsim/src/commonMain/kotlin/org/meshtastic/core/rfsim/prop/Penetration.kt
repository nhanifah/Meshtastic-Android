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
import org.meshtastic.core.rfsim.geo.BuildingCrossing
import org.meshtastic.core.rfsim.geo.Vec2
import org.meshtastic.core.rfsim.model.Complex
import org.meshtastic.core.rfsim.model.P2040
import org.meshtastic.core.rfsim.model.P2040Material
import org.meshtastic.core.rfsim.model.WallMaterial
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.min

/**
 * ITU-R P.2040-3 §3 single-layer slab: with η the complex relative permittivity, θ the incidence angle and q =
 * (2π·d/λ)·√(η − sin²θ), the slab transmission coefficient is T = (1 − R′²)·e^(−jq) / (1 − R′²·e^(−j2q)), R′ the
 * single-interface Fresnel coefficient (TE: (cos θ − √(η − sin²θ))/(cos θ + √(η − sin²θ)); TM: with η·cos θ). Loss =
 * −20·log10|T|. Multiple internal reflections are included, so thin walls show their sub-GHz Fabry–Perot behaviour.
 */
object P2040Slab {
    fun transmissionLossDb(
        m: P2040Material,
        frequencyGHz: Double,
        thicknessM: Double,
        cosIncidence: Double,
        te: Boolean,
    ): Double {
        val eta = m.complexPermittivity(frequencyGHz)
        val c = cosIncidence.coerceIn(1e-3, 1.0)
        val sin2 = 1.0 - c * c
        val root = (eta - Complex(sin2, 0.0)).sqrt()
        val near = if (te) Complex(c, 0.0) else eta * c
        val r = (near - root) / (near + root)
        val r2 = r * r
        val lambda = 0.299792458 / frequencyGHz
        val q = root * (2.0 * PI * thicknessM / lambda)
        // e^(−jq) with q = a + jb  →  e^b · e^(−ja); b ≤ 0 for a lossy slab.
        val e1 = Complex.polar(exp(q.im), -q.re)
        val e2 = e1 * e1
        val t = (Complex.ONE - r2) * e1 / (Complex.ONE - r2 * e2)
        val mag = t.abs
        return if (mag <= 0.0) Double.POSITIVE_INFINITY else -20.0 * log10(mag)
    }
}

/**
 * Assumptions for wall penetration. Every default here is a DEFAULT_ASSUMPTION of typical construction (not data),
 * visible in the result, and overridable. [unknownMaterialMix] is the prior over materials when a building's material
 * is unknown; thicknesses and extra losses are equally weighted alternatives.
 */
@Serializable
data class PenetrationConfig(
    val unknownMaterialMix: Map<WallMaterial, Double> =
        mapOf(
            WallMaterial.BRICK to 0.30,
            WallMaterial.CONCRETE to 0.25,
            WallMaterial.REINFORCED_CONCRETE to 0.20,
            WallMaterial.WOOD to 0.10,
            WallMaterial.GLASS to 0.10,
            WallMaterial.METAL_COATED_GLASS to 0.05,
        ),
    val thicknessesM: Map<WallMaterial, List<Double>> =
        mapOf(
            WallMaterial.CONCRETE to listOf(0.10, 0.20, 0.30),
            WallMaterial.REINFORCED_CONCRETE to listOf(0.15, 0.25, 0.35),
            WallMaterial.BRICK to listOf(0.10, 0.20, 0.30),
            WallMaterial.GLASS to listOf(0.006, 0.012, 0.024),
            WallMaterial.METAL_COATED_GLASS to listOf(0.006, 0.012, 0.024),
            WallMaterial.METAL to listOf(0.001, 0.002),
            WallMaterial.WOOD to listOf(0.02, 0.05, 0.10),
            WallMaterial.PLASTERBOARD to listOf(0.0125, 0.025, 0.05),
        ),
    /** Uncertain extra loss per wall beyond the P.2040 bulk slab: rebar mesh, metallic (low-e) glazing coats. */
    val extraLossPerWallDb: Map<WallMaterial, List<Double>> =
        mapOf(
            WallMaterial.REINFORCED_CONCRETE to listOf(0.0, 5.0, 10.0),
            WallMaterial.METAL_COATED_GLASS to listOf(15.0, 25.0, 35.0),
        ),
    /** Interior walls/furniture as a linear attenuation, dB/m (order of the COST 231 linear-attenuation model). */
    val indoorAttenuationDbPerM: List<Double> = listOf(0.3, 0.6, 0.9),
    /** Numerical cap per wall: above it the path is irrelevant anyway (metal sheets compute to hundreds of dB). */
    val perWallCapDb: Double = 150.0,
)

/** Penetration loss of the straight ray through every building it crosses (P.2040 slabs + indoor attenuation). */
@Serializable
data class PenetrationLoss(
    val statistics: LossStatistics,
    val buildingCount: Int,
    val wallCount: Int,
    val indoorLengthM: Double,
    /** True when any material in the mixture uses a P.2040 fit outside its validity range at this frequency. */
    val extrapolatedMaterials: Boolean,
    val unknownMaterialBuildings: Int,
)

class WallPenetration(private val config: PenetrationConfig = PenetrationConfig()) {
    /**
     * Distribution of the total penetration loss through [crossings], along the planar ray [a]→[b] with elevation
     * cosine [cosElevation]. Each building's walls share one material/thickness scenario (they are one construction);
     * buildings are independent of each other.
     */
    fun loss(
        crossings: List<BuildingCrossing>,
        a: Vec2,
        b: Vec2,
        cosElevation: Double,
        frequencyGHz: Double,
        te: Boolean,
    ): PenetrationLoss {
        var dist = LossDistribution.certain(0.0)
        var walls = 0
        var indoor = 0.0
        var extrapolated = false
        var unknown = 0
        for (c in crossings) {
            val cosines = wallCosines(c, a, b, cosElevation)
            val mix = materialMix(c.building.source.material)
            if (c.building.source.material == WallMaterial.UNKNOWN) unknown++
            extrapolated = extrapolated || mix.keys.any { P2040.of(it).isExtrapolated(frequencyGHz) }
            dist = dist.plus(LossDistribution.of(scenarios(mix, cosines, c.indoorLengthM, frequencyGHz, te)))
            walls += cosines.size
            indoor += c.indoorLengthM
        }
        return PenetrationLoss(dist.statistics(), crossings.size, walls, indoor, extrapolated, unknown)
    }

    private fun materialMix(m: WallMaterial): Map<WallMaterial, Double> =
        if (m == WallMaterial.UNKNOWN) config.unknownMaterialMix else mapOf(m to 1.0)

    private fun scenarios(
        mix: Map<WallMaterial, Double>,
        cosines: List<Double>,
        indoorM: Double,
        fGHz: Double,
        te: Boolean,
    ): List<Pair<Double, Double>> {
        val out = ArrayList<Pair<Double, Double>>()
        for ((material, weight) in mix) {
            val thicknesses = config.thicknessesM[material] ?: listOf(DEFAULT_THICKNESS_M)
            val extras = config.extraLossPerWallDb[material] ?: listOf(0.0)
            val alphas = config.indoorAttenuationDbPerM.ifEmpty { listOf(0.0) }
            val w = weight / (thicknesses.size * extras.size * alphas.size)
            val p2040 = P2040.of(material)
            for (t in thicknesses) {
                val walls = cosines.sumOf {
                    min(P2040Slab.transmissionLossDb(p2040, fGHz, t, it, te), config.perWallCapDb)
                }
                for (e in extras) {
                    for (alpha in alphas) out += (walls + e * cosines.size + alpha * indoorM) to w
                }
            }
        }
        return out
    }

    /**
     * Incidence cosines of the walls SceneRay counted: an interval end that coincides with a footprint-edge crossing is
     * a wall; cos θ = |û·n̂|·cos(elevation), n̂ the edge's horizontal normal.
     */
    private fun wallCosines(c: BuildingCrossing, a: Vec2, b: Vec2, cosElevation: Double): List<Double> {
        val ring = c.building.ring
        val d = b - a
        val len = d.length
        val out = ArrayList<Double>(c.wallCount)
        for (interval in c.insideIntervals) {
            for (t in doubleArrayOf(interval.start, interval.endInclusive)) {
                if (t <= 0.0 || t >= 1.0) continue
                edgeCosineAt(ring, a, d, t)?.let { out += abs(it) / len * cosElevation }
            }
        }
        return out
    }

    /** |d × ê| for the ring edge crossed at parameter t (d × ê / |ê| = |d|·cos of the angle to the normal), or null. */
    private fun edgeCosineAt(ring: List<Vec2>, a: Vec2, d: Vec2, t: Double): Double? {
        var found: Double? = null
        for (i in ring.indices) {
            val p = ring[i]
            val e = ring[(i + 1) % ring.size] - p
            val denom = d cross e
            val tt = if (denom == 0.0) Double.NaN else ((p - a) cross e) / denom
            if (found == null && abs(tt - t) < 1e-9) found = denom / e.length
        }
        return found
    }

    private companion object {
        const val DEFAULT_THICKNESS_M = 0.2
    }
}
