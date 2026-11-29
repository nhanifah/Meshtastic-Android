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

import org.meshtastic.core.rfsim.model.PathType
import org.meshtastic.core.rfsim.model.PropagationPath
import kotlin.math.abs

/**
 * Incoherent mean of a set of paths.
 *
 * @property directFamilyChoice the one direct-family path kept (strongest), null when none was supplied.
 * @property dominant the single strongest contributing path.
 * @property specularMw power of the deterministic (non-statistical) contributions; [diffuseMw] the statistical ones.
 */
data class AggregateResult(
    val totalPowerDbm: Double,
    val directFamilyChoice: PropagationPath?,
    val reflectedMw: Double,
    val diffuseMw: Double,
    val specularMw: Double,
    val dominant: PropagationPath?,
    val contributing: List<TracedPath>,
) {
    val dominantMechanism: PathType?
        get() = dominant?.type
}

/**
 * Combines propagation paths in the linear power domain.
 *
 * **Direct family** (LOS, terrain-obstructed, diffracted, penetration, corner diffraction) are alternative models of
 * the *same* energy that travels from TX toward RX through or around the first obstacle: a diffraction loss and a
 * penetration loss both describe the one wavefront that reaches RX in the direct direction. Adding them would count
 * that energy twice, so only the strongest is used. **Reflections and diffuse scattering** arrive from other directions
 * via other surfaces and are physically additional, so their powers are added: P = 10·log10(Σ 10^(Pᵢ/10)) (incoherent
 * mean, i.e. the local average over a few wavelengths where phases are uncorrelated).
 */
object MultipathAggregator {
    val DIRECT_FAMILY: Set<PathType> =
        setOf(PathType.DIRECT_LOS, PathType.DIRECT_OBSTRUCTED_TERRAIN, PathType.DIFFRACTED, PathType.PENETRATION)

    /**
     * Removes duplicates: same type, same bounce buildings, length within [toleranceM] and every interaction point
     * within [toleranceM]. The first (strongest after sorting) copy is kept.
     */
    fun dedupe(paths: List<TracedPath>, toleranceM: Double = 0.1): List<TracedPath> {
        val out = ArrayList<TracedPath>()
        for (p in paths.sortedByDescending { it.path.receivedPowerDbm }) {
            if (out.none { same(it, p, toleranceM) }) out += p
        }
        return out
    }

    /**
     * Incoherent mean of the strongest of [directFamily] plus all (deduplicated) [scattered] paths. [scattered] must
     * not contain direct-family types.
     */
    fun incoherent(directFamily: List<PropagationPath>, scattered: List<TracedPath>): AggregateResult {
        require(scattered.none { it.path.type in DIRECT_FAMILY }) { "direct-family paths go in directFamily" }
        require(directFamily.all { it.type in DIRECT_FAMILY }) { "directFamily must only hold direct-family types" }
        val direct = directFamily.maxByOrNull { it.receivedPowerDbm }
        val unique = dedupe(scattered)
        val reflected = unique.filter { !it.path.statistical }.sumOf { dbmToMw(it.path.receivedPowerDbm) }
        val diffuse = unique.filter { it.path.statistical }.sumOf { dbmToMw(it.path.receivedPowerDbm) }
        val directMw = direct?.let { dbmToMw(it.receivedPowerDbm) } ?: 0.0
        val all = listOfNotNull(direct) + unique.map { it.path }
        return AggregateResult(
            totalPowerDbm = mwToDbm(directMw + reflected + diffuse),
            directFamilyChoice = direct,
            reflectedMw = reflected,
            diffuseMw = diffuse,
            specularMw = directMw + reflected,
            dominant = all.maxByOrNull { it.receivedPowerDbm },
            contributing = listOfNotNull(direct?.let { TracedPath(it) }) + unique,
        )
    }

    private fun same(a: TracedPath, b: TracedPath, tol: Double): Boolean {
        val pa = a.path
        val pb = b.path
        val pointsMatch =
            pa.interactionPoints.size == pb.interactionPoints.size &&
                pa.interactionPoints.zip(pb.interactionPoints).all { (x, y) ->
                    (x.toVec3() - y.toVec3()).length <= tol
                }
        return pa.type == pb.type &&
            a.buildingIds == b.buildingIds &&
            abs(pa.distanceM - pb.distanceM) <= tol &&
            pointsMatch
    }
}
