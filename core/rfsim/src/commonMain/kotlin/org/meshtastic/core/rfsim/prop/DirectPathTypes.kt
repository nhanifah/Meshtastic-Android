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
package org.meshtastic.core.rfsim.prop

import kotlinx.serialization.Serializable
import org.meshtastic.core.rfsim.antenna.Polarization
import org.meshtastic.core.rfsim.geo.SceneRay
import org.meshtastic.core.rfsim.model.EnvironmentType
import org.meshtastic.core.rfsim.model.PropagationPath
import org.meshtastic.core.rfsim.model.UrbanMorphology

/**
 * Settings of [DirectPathModel]. Every default is a documented assumption: [polarization] VERTICAL (Meshtastic
 * whips/collinears), [kFactor] 4/3 (standard atmosphere, P.453/P.452), [buildingEntryType] TRADITIONAL (P.2109 class
 * unknown), vegetation γ/Am per [P833].
 */
data class DirectPathConfig(
    /** Effective Earth-radius factor; [Double.POSITIVE_INFINITY] = flat earth. */
    val kFactor: Double = SceneRay.K_STANDARD,
    /** Wave polarization; anything but HORIZONTAL is treated as vertical (TE wall incidence, vertical ground). */
    val polarization: Polarization = Polarization.VERTICAL,
    val sampling: ProfileSampling = ProfileSampling(),
    /** Fraction of the path over sea for the spherical-earth term (P.452 ω). */
    val seaFraction: Double = 0.0,
    val penetration: PenetrationConfig = PenetrationConfig(),
    val buildingEntryType: BuildingEntryType = BuildingEntryType.TRADITIONAL,
    val vegetationGammaDbPerM: Double = P833.DEFAULT_GAMMA_DB_PER_M,
    /** P.833 Am, dB; null = eq. (2) with the recommendation's example coefficients. */
    val vegetationMaxAttenuationDb: Double? = null,
    val includeCornerDiffraction: Boolean = true,
    /** Fast mode: terrain-only profile + statistical P.2108 terminal clutter; buildings are not traced. */
    val fastMode: Boolean = false,
    /** Environment for the fast-mode clutter allowance; UNKNOWN = no allowance (and a warning). */
    val fastClutterEnvironment: EnvironmentType = EnvironmentType.UNKNOWN,
    /** Where the receiver is: AUTO infers indoor from the footprint containing it, OUTDOOR is a user declaration. */
    val rxPlacement: TerminalPlacement = TerminalPlacement.AUTO,
    /**
     * Fast mode: take each terminal's P.2108 clutter height and street width from the scene's buildings
     * ([org.meshtastic.core.rfsim.model.Scene.morphology], within [clutterRadiusM]) instead of the environment's table
     * values. Without buildings in the scene the table values stay.
     */
    val fastClutterFromBuildings: Boolean = false,
    val clutterRadiusM: Double = UrbanMorphology.DEFAULT_RADIUS_M,
) {
    val vertical: Boolean
        get() = polarization != Polarization.HORIZONTAL
}

/**
 * Where a terminal is. [AUTO]: indoor when its position lies inside a building prism (P.2109 entry loss applied, the
 * host excluded from the profile). [OUTDOOR]: the user says it is outside (a vehicle, a rider, a mast), so a fix that
 * falls inside a footprint is a position error: that footprint is still excluded from the link (the terminal is beside
 * it, on an unknown side) but no building-entry loss is applied, and the result carries a warning.
 */
@Serializable
enum class TerminalPlacement {
    AUTO,
    OUTDOOR,
}

/** Straight-path geometry between the terminals. Heights are orthometric meters in the terrain datum. */
data class PathGeometry(
    val geodesicDistanceM: Double,
    /** Initial bearing TX→RX, degrees from north. */
    val bearingDeg: Double,
    /** Bearing from RX back toward TX, degrees. */
    val reverseBearingDeg: Double,
    /** Elevation of the direct ray above the TX local horizontal (k-factor curvature included), degrees. */
    val elevationAngleDeg: Double,
    val distance3dM: Double,
    val txTerrainM: Double,
    val rxTerrainM: Double,
    val txAntennaM: Double,
    val rxAntennaM: Double,
    val txIndoor: Boolean,
    val rxIndoor: Boolean,
)

/** Every mechanism's loss, positive dB, kept separate (alternatives are never summed here). */
data class MechanismLosses(
    val freeSpaceDb: Double,
    /** Delta-Bullington over the terrain-only profile. */
    val terrainDiffraction: DeltaBullingtonResult,
    /** Delta-Bullington over terrain + buildings (the over-rooftop loss); null in fast mode. */
    val surfaceDiffraction: DeltaBullingtonResult?,
    val cornerDiffraction: CornerPath?,
    val penetration: PenetrationLoss?,
    val txBuildingEntry: BuildingEntryLoss?,
    val rxBuildingEntry: BuildingEntryLoss?,
    val vegetationDepthM: Double,
    val vegetationDb: Double,
    /** Fast mode only: P.2108 §3.1 terminal clutter allowance (statistical). */
    val clutterDb: Double?,
)

enum class EdgeRole {
    /** The point setting the TX horizon slope (Bullington Stim). */
    TX_HORIZON,

    /** The point setting the RX horizon slope (Bullington Srim). */
    RX_HORIZON,

    /** The equivalent Bullington knife edge (intersection of the horizon rays) or the max-v point on a LOS path. */
    BULLINGTON_POINT,
}

/** A diffraction edge for the path-inspection view; [profileIndex] is null for the virtual Bullington point. */
data class DiffractionEdge(val role: EdgeRole, val profileIndex: Int?, val distanceM: Double, val heightM: Double)

/**
 * Output of [DirectPathModel.analyze]. [paths] are the ALTERNATIVE direct-family paths (LOS or terrain-diffracted;
 * over-rooftop diffracted; building penetration; corner diffracted), each with its own angles and pattern gains;
 * [dominant] is the strongest. The multipath aggregator combines them in linear power, never in dB.
 */
data class DirectPathResult(
    val geometry: PathGeometry,
    val fresnel: FresnelSummary,
    /** Buildings the straight ray passes through (null in fast mode, where buildings are not traced). */
    val obstructingBuildingCount: Int?,
    val losses: MechanismLosses,
    val paths: List<PropagationPath>,
    val dominant: PropagationPath,
    val profile: SurfaceProfile,
    val diffractionEdges: List<DiffractionEdge>,
    val warnings: List<String>,
    val fastMode: Boolean,
) {
    val losClass: LosClass
        get() = fresnel.losClass
}
