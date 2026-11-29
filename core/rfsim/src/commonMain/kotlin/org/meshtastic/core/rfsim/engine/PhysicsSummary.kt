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

import org.meshtastic.core.rfsim.model.PathType
import org.meshtastic.core.rfsim.prop.EdgeRole
import org.meshtastic.core.rfsim.prop.LosClass
import org.meshtastic.core.rfsim.prop.P526
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The compact, link-budget-independent physics of one receiver point, at 0 dBm conducted TX power with both antenna
 * patterns applied (so every power is a path gain in dB). A coverage raster keeps one per sample so a change of TX
 * power, modem, noise figure, interference or calibration is re-evaluated without re-tracing.
 *
 * @property pathGainDb incoherent mean of the strongest direct-family path plus every reflection/diffuse path (mW sum).
 * @property steadyGainDb the strongest deterministic path (the Rician steady component); NaN when it is statistical.
 * @property directFamilyGainDb the direct-family path kept by the aggregator.
 * @property minClearanceRatio min c/F1 along the path (NaN when not computed); < 0.6 means Fresnel obstruction.
 * @property obstructingBuildings buildings crossed by the straight ray, −1 when buildings were not traced (FAST).
 * @property buildingHeightSigmaDb linearized loss σ caused by the height σ of the building(s) setting the over-rooftop
 *   diffraction edge, 0 when the dominant mechanism is not rooftop diffraction.
 * @property penetrationSigmaDb σ of the P.2040 wall-penetration mixture when the penetration path is the one kept.
 */
data class PhysicsSummary(
    val pathGainDb: Double,
    val steadyGainDb: Double,
    val directFamilyGainDb: Double,
    val dominantType: PathType?,
    val directChoiceType: PathType?,
    val losClass: LosClass,
    val minClearanceRatio: Double,
    val obstructingBuildings: Int,
    val validReflections: Int,
    val diffusePaths: Int,
    val distanceM: Double,
    val bearingDeg: Double,
    val elevationAngleDeg: Double,
    val txGainDbi: Double,
    val rxGainDbi: Double,
    val txTerrainM: Double,
    val rxTerrainM: Double,
    val rxAntennaM: Double,
    val chosenDiffractionDb: Double,
    val chosenPenetrationDb: Double,
    val chosenVegetationDb: Double,
    val indoorPathKm: Double,
    val buildingHeightSigmaDb: Double,
    val penetrationSigmaDb: Double,
    val reflectionsPruned: Boolean,
    val statistical: Boolean,
) {
    /** The straight ray is unobstructed (CLEAR_LOS or PARTIAL_FRESNEL). */
    val lineOfSight: Boolean
        get() = losClass <= LosClass.PARTIAL_FRESNEL

    /** The straight ray passes through at least one building. */
    val buildingShadow: Boolean
        get() = obstructingBuildings > 0

    /** The kept direct-family path is a diffracted one (rooftop, corner or terrain-obstructed). */
    val diffractionAssisted: Boolean
        get() = directChoiceType == PathType.DIFFRACTED || directChoiceType == PathType.DIRECT_OBSTRUCTED_TERRAIN

    /** Power the reflections and diffuse paths add on top of the direct family, dB (≥ 0). */
    val reflectionGainDb: Double
        get() = max(0.0, pathGainDb - directFamilyGainDb)

    companion object {
        private val LOG_TO_DB = 20.0 / ln(10.0)

        /** Smallest v of the P.526 knife-edge fit (J = 0 below it). */
        private const val KNIFE_EDGE_MIN_V = -0.78

        /** Bullington's edge-count correction coefficients (P.526-15 §4.5.1 eq. 33): (10 + 0.02·d_km). */
        private const val CORRECTION_BASE_DB = 10.0
        private const val CORRECTION_PER_KM = 0.02
        private const val CORRECTION_SCALE_DB = 6.0

        fun of(link: TracedLink): PhysicsSummary {
            val d = link.direct
            val agg = link.aggregate
            val choice = agg.directFamilyChoice
            val dominant = agg.dominant
            val specularDominant = dominant?.takeIf { !it.statistical }
            return PhysicsSummary(
                pathGainDb = agg.totalPowerDbm,
                steadyGainDb = specularDominant?.receivedPowerDbm ?: Double.NaN,
                directFamilyGainDb = choice?.receivedPowerDbm ?: Double.NEGATIVE_INFINITY,
                dominantType = agg.dominantMechanism,
                directChoiceType = choice?.type,
                losClass = d.losClass,
                minClearanceRatio = d.fresnel.minClearanceRatio ?: Double.NaN,
                obstructingBuildings = d.obstructingBuildingCount ?: -1,
                validReflections = link.specular.size,
                diffusePaths = link.diffuse.size,
                distanceM = d.geometry.geodesicDistanceM,
                bearingDeg = d.geometry.bearingDeg,
                elevationAngleDeg = d.geometry.elevationAngleDeg,
                txGainDbi = dominant?.txGainDbi ?: Double.NaN,
                rxGainDbi = dominant?.rxGainDbi ?: Double.NaN,
                txTerrainM = d.geometry.txTerrainM,
                rxTerrainM = d.geometry.rxTerrainM,
                rxAntennaM = d.geometry.rxAntennaM,
                chosenDiffractionDb = choice?.diffractionLossDb ?: 0.0,
                chosenPenetrationDb = choice?.penetrationLossDb ?: 0.0,
                chosenVegetationDb = choice?.vegetationLossDb ?: 0.0,
                indoorPathKm = (d.losses.penetration?.indoorLengthM ?: 0.0) / 1_000.0,
                buildingHeightSigmaDb = buildingHeightSigmaDb(link),
                penetrationSigmaDb =
                if (choice?.type == PathType.PENETRATION) d.losses.penetration?.statistics?.sigmaDb ?: 0.0 else 0.0,
                reflectionsPruned = link.reflectionsPruned,
                statistical = d.fastMode,
            )
        }

        /**
         * First-order (GUM) propagation of building-height uncertainty into the over-rooftop loss: with v = √2·h/F1
         * (P.526-15 eq. 26) and J(v) = 6.9 + 20·log10(√((v−0.1)²+1) + v − 0.1) (eq. 31), dJ/dv = (20/ln
         * 10)/√((v−0.1)²+1). Bullington's correction Lb = Luc + (1 − e^(−Luc/6))(10 + 0.02·d_km) (eq. 33) multiplies it
         * by 1 + e^(−Luc/6)(10 + 0.02·d_km)/6. σ_h is the largest height σ among the buildings at the two horizon
         * points; F1 is taken at the equivalent edge. Terrain edges contribute nothing (no DEM σ).
         */
        @Suppress("ReturnCount")
        internal fun buildingHeightSigmaDb(link: TracedLink): Double {
            val d = link.direct
            val choice = link.aggregate.directFamilyChoice ?: return 0.0
            val surface = d.losses.surfaceDiffraction ?: return 0.0
            val rooftop = choice.type == PathType.DIFFRACTED && abs(choice.diffractionLossDb - surface.lossDb) < 1e-6
            val prof = d.profile
            val sigmaH =
                d.diffractionEdges
                    .filter { it.role != EdgeRole.BULLINGTON_POINT }
                    .mapNotNull { e -> e.profileIndex?.let { prof.buildingIndex[it] }?.takeIf { it >= 0 } }
                    .maxOfOrNull { prof.buildings[it].source.heightSigmaM } ?: 0.0
            val bull = surface.actual
            val total = prof.lengthM
            val d1 = bull.breakpointM.coerceIn(1.0, total - 1.0)
            val f1 = P526.fresnelRadiusM(prof.geometry.wavelengthM, d1, total - d1)
            val ok = rooftop && sigmaH > 0 && bull.v > KNIFE_EDGE_MIN_V && f1 > 0
            if (!ok) return 0.0
            val u = bull.v - 0.1
            val dJdv = LOG_TO_DB / sqrt(u * u + 1)
            val corr =
                1 +
                    exp(-bull.knifeEdgeDb / CORRECTION_SCALE_DB) *
                    (CORRECTION_BASE_DB + CORRECTION_PER_KM * total / 1_000.0) / CORRECTION_SCALE_DB
            return dJdv * corr * sqrt(2.0) / f1 * sigmaH
        }

        /** log10 of km, floored at 1 m so the feature stays finite. */
        internal fun log10Km(distanceM: Double): Double = log10(max(distanceM, 1.0) / 1_000.0)
    }
}
