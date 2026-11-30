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
package org.meshtastic.core.rfsim.engine

import org.meshtastic.core.rfsim.model.PathType
import org.meshtastic.core.rfsim.model.Vec3Dto
import org.meshtastic.core.rfsim.prop.DiffractionEdge

/** One path's loss breakdown for the inspection view; losses positive dB, [receivedDbm] at the configured TX power. */
data class PathLossBreakdown(
    val type: PathType,
    val lengthM: Double,
    val freeSpaceDb: Double,
    val diffractionDb: Double,
    val reflectionDb: Double,
    val penetrationDb: Double,
    val vegetationDb: Double,
    val txGainDbi: Double,
    val rxGainDbi: Double,
    val receivedDbm: Double,
    val statistical: Boolean,
    /** True for the one path of the direct family the aggregator keeps (or a reflection/diffuse path that adds). */
    val contributes: Boolean,
)

/**
 * Everything needed to draw a link: along-path [distanceM], [terrainM] and [surfaceM] (terrain + roofs), the straight
 * [losM] line (Earth bulge removed, same frame as the profile heights), [fresnelRadiusM] (F1), [earthBulgeM], the
 * reflection/diffraction [interactionPoints] (scene frame x, y, orthometric z), the Bullington [diffractionEdges] and
 * one [PathLossBreakdown] per path. Heights are orthometric meters in the terrain datum.
 */
@Suppress("LongParameterList") // a result holder: one field per output
class PathInspection(
    val distanceM: DoubleArray,
    val terrainM: DoubleArray,
    val surfaceM: DoubleArray,
    val losM: DoubleArray,
    val fresnelRadiusM: DoubleArray,
    val earthBulgeM: DoubleArray,
    val interactionPoints: List<Pair<PathType, List<Vec3Dto>>>,
    val diffractionEdges: List<DiffractionEdge>,
    val paths: List<PathLossBreakdown>,
) {
    companion object {
        fun of(p: PointPrediction, conductedOffsetDb: Double): PathInspection {
            val prof = p.direct.profile
            val n = prof.size
            val kept = p.direct.paths.maxByOrNull { it.receivedPowerDbm }
            val direct = p.direct.paths.map { it to (it === kept) }
            val others = p.reflections.map { it.path to true }
            return PathInspection(
                distanceM = prof.distanceM.copyOf(),
                terrainM = prof.terrainM.copyOf(),
                surfaceM = prof.surfaceM.copyOf(),
                losM = DoubleArray(n) { prof.losHeightM(it) },
                fresnelRadiusM = DoubleArray(n) { prof.fresnelRadiusM(it) },
                earthBulgeM = DoubleArray(n) { prof.bulgeM(it) },
                interactionPoints =
                (direct + others)
                    .filter { it.first.interactionPoints.isNotEmpty() }
                    .map { it.first.type to it.first.interactionPoints },
                diffractionEdges = p.direct.diffractionEdges,
                paths =
                (direct + others).map { (path, contributes) ->
                    PathLossBreakdown(
                        type = path.type,
                        lengthM = path.distanceM,
                        freeSpaceDb = path.freeSpaceLossDb,
                        diffractionDb = path.diffractionLossDb,
                        reflectionDb = path.reflectionLossDb,
                        penetrationDb = path.penetrationLossDb,
                        vegetationDb = path.vegetationLossDb,
                        txGainDbi = path.txGainDbi,
                        rxGainDbi = path.rxGainDbi,
                        receivedDbm = path.receivedPowerDbm + conductedOffsetDb,
                        statistical = path.statistical,
                        contributes = contributes,
                    )
                },
            )
        }
    }
}
