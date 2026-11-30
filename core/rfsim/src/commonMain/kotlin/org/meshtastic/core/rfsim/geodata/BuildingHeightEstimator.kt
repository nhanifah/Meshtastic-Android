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

package org.meshtastic.core.rfsim.geodata

import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.LocalFrame
import org.meshtastic.core.rfsim.geo.Polygons
import org.meshtastic.core.rfsim.model.DatasetInfo
import org.meshtastic.core.rfsim.model.EnvironmentType
import org.meshtastic.core.rfsim.model.HeightSource
import org.meshtastic.core.rfsim.model.centroid
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sqrt

/** A building height from an external dataset (GHSL raster, Microsoft ML height...), meters above ground. */
data class ExternalHeight(val heightM: Double, val sigmaM: Double, val dataset: String)

/** Step 3 of the height priority: a dataset that can tell a building's height from its footprint. */
interface ExternalHeightSource {
    val info: DatasetInfo

    /** Height for the footprint [outer], or null where the dataset has nothing (nodata, not built-up). */
    fun heightFor(outer: List<LatLon>): ExternalHeight?
}

/** The raw OSM height-related tag values; parsing and validation happen in [BuildingHeightEstimator]. */
data class HeightTags(
    val height: String? = null,
    val minHeight: String? = null,
    val levels: String? = null,
    val minLevel: String? = null,
    val roofHeight: String? = null,
    val roofLevels: String? = null,
) {
    companion object {
        /** `building:height` is the deprecated spelling of `height`, still found on old outlines. */
        fun fromOsm(tags: Map<String, String>) = HeightTags(
            height = tags["height"] ?: tags["building:height"],
            minHeight = tags["min_height"],
            levels = tags["building:levels"],
            minLevel = tags["building:min_level"],
            roofHeight = tags["roof:height"],
            roofLevels = tags["roof:levels"],
        )
    }
}

/**
 * A height with its provenance. [heightM] is the top of the structure above ground (roof included, as OSM Simple 3D
 * Buildings defines `height`), [minHeightM] the bottom of the walls (raised parts, bridges between towers). [rejected]
 * lists tag values that were present but implausible, so the UI can show why a tagged height was not used.
 */
data class HeightEstimate(
    val heightM: Double,
    val sigmaM: Double,
    val source: HeightSource,
    val minHeightM: Double,
    val detail: String,
    val rejected: List<String> = emptyList(),
)

/**
 * Building height by priority, never one default for every building:
 * 1. explicit `height` (σ = max([explicitMinSigmaM], [explicitRelativeSigma]·h): mappers often estimate it),
 * 2. `building:levels` × class floor height + roof height (σ adds per-floor and a 1 m base/parapet term in quadrature),
 * 3. external dataset ([ExternalHeight] passed in, then [externalSources] in order),
 * 4. statistical log-normal prior by class, footprint area and [environment] — the largest σ.
 *
 * See [BuildingClass] for where the priors come from.
 */
class BuildingHeightEstimator(
    val environment: EnvironmentType = EnvironmentType.UNKNOWN,
    val externalSources: List<ExternalHeightSource> = emptyList(),
    val explicitRelativeSigma: Double = 0.1,
    val explicitMinSigmaM: Double = 1.0,
) {
    fun estimate(
        tags: HeightTags,
        buildingType: String?,
        outer: List<LatLon>,
        external: ExternalHeight? = null,
    ): HeightEstimate {
        val cls = BuildingClass.classify(buildingType)
        val rejected = mutableListOf<String>()
        val explicitM = LengthParser.parseMeters(tags.height)
        if (tags.height != null && explicitM == null) rejected += "height=${tags.height}"
        val levels = LengthParser.parseLevels(tags.levels)
        if (tags.levels != null && levels == null) rejected += "building:levels=${tags.levels}"
        val base =
            when {
                explicitM != null ->
                    HeightEstimate(
                        explicitM,
                        maxOf(explicitMinSigmaM, explicitRelativeSigma * explicitM),
                        HeightSource.EXPLICIT_HEIGHT,
                        0.0,
                        "height tag",
                    )

                levels != null && levels > 0.0 -> fromLevels(levels, tags, cls, rejected)

                else -> fromExternal(outer, external) ?: statistical(cls, footprintAreaM2(outer))
            }
        val minM = minHeight(tags, cls, base.heightM, rejected)
        return base.copy(minHeightM = minM, rejected = rejected)
    }

    private fun fromLevels(
        levels: Double,
        tags: HeightTags,
        cls: BuildingClass,
        rejected: MutableList<String>,
    ): HeightEstimate {
        val roofTagM = LengthParser.parseMeters(tags.roofHeight, allowZero = true)
        if (tags.roofHeight != null && roofTagM == null) rejected += "roof:height=${tags.roofHeight}"
        val roofLevels = LengthParser.parseLevels(tags.roofLevels)
        val (roofM, roofSigmaM) =
            when {
                roofTagM != null -> roofTagM to 0.1 * roofTagM
                roofLevels != null -> roofLevels * cls.floorHeightM to roofLevels * cls.floorHeightM * 0.3
                else -> 0.0 to 0.0
            }
        val wallsM = levels * cls.floorHeightM
        val sigma = sqrt((levels * cls.floorSigmaM).pow(2) + LEVELS_BASE_SIGMA_M.pow(2) + roofSigmaM.pow(2))
        return HeightEstimate(
            wallsM + roofM,
            sigma,
            HeightSource.LEVELS,
            0.0,
            "building:levels=$levels × ${cls.floorHeightM} m (${cls.name}) + roof $roofM m",
        )
    }

    private fun fromExternal(outer: List<LatLon>, external: ExternalHeight?): HeightEstimate? {
        val candidate =
            sequenceOf(external).plus(externalSources.asSequence().map { it.heightFor(outer) }).firstOrNull {
                it != null && it.heightM > 0.0 && it.heightM <= LengthParser.MAX_PLAUSIBLE_HEIGHT_M
            }
        return candidate?.let {
            HeightEstimate(it.heightM, it.sigmaM, HeightSource.EXTERNAL_DATASET, 0.0, "external ${it.dataset}")
        }
    }

    /**
     * Log-normal prior: median = class median × environment factor × area factor, where the area factor is (A / 150
     * m²)^0.1 clamped to 0.75–1.5 (a weak, documented assumption that larger footprints are taller). The reported σ is
     * the log-normal standard deviation, median·exp(s²/2)·√(exp(s²) − 1).
     */
    fun statistical(cls: BuildingClass, footprintAreaM2: Double): HeightEstimate {
        val envFactor = if (cls.scalesWithEnvironment) environmentFactor(environment) else 1.0
        val areaFactor =
            if (footprintAreaM2 > 0.0) (footprintAreaM2 / REFERENCE_AREA_M2).pow(0.1).coerceIn(0.75, 1.5) else 1.0
        val s = cls.logSigma + if (environment == EnvironmentType.UNKNOWN) 0.1 else 0.0
        val median = cls.medianHeightM * envFactor * areaFactor
        val sigma = median * exp(s * s / 2) * sqrt(exp(s * s) - 1)
        return HeightEstimate(
            median,
            sigma,
            HeightSource.STATISTICAL,
            0.0,
            "statistical prior ${cls.name}, $environment, area ${footprintAreaM2.toLong()} m²",
        )
    }

    private fun minHeight(
        tags: HeightTags,
        cls: BuildingClass,
        heightM: Double,
        rejected: MutableList<String>,
    ): Double {
        val tagged = LengthParser.parseMeters(tags.minHeight, allowZero = true)
        if (tags.minHeight != null && tagged == null) rejected += "min_height=${tags.minHeight}"
        val fromLevel = LengthParser.parseLevels(tags.minLevel)?.let { it * cls.floorHeightM }
        val min = tagged ?: fromLevel ?: 0.0
        return if (min < heightM) {
            min
        } else {
            rejected += "min_height $min m ≥ height $heightM m"
            0.0
        }
    }

    companion object {
        /** Ground-floor, foundation and parapet deviations not captured by the per-floor σ. */
        const val LEVELS_BASE_SIGMA_M = 1.0
        const val REFERENCE_AREA_M2 = 150.0

        /** Engineering assumption; dense cores have taller multi-storey stock than suburbs. */
        fun environmentFactor(env: EnvironmentType): Double = when (env) {
            EnvironmentType.DENSE_URBAN -> 1.8

            EnvironmentType.URBAN -> 1.3

            EnvironmentType.SUBURBAN -> 1.0

            EnvironmentType.RURAL,
            EnvironmentType.MOUNTAINOUS,
            EnvironmentType.FOREST,
            -> 0.85

            EnvironmentType.COASTAL,
            EnvironmentType.UNKNOWN,
            -> 1.0
        }

        /** Planar area in a local ENU frame at the footprint centroid, m². */
        fun footprintAreaM2(outer: List<LatLon>): Double {
            if (outer.size < 3) return 0.0
            val frame = LocalFrame(outer.centroid())
            return abs(Polygons.signedArea(outer.map { frame.toLocal(it).xy }))
        }
    }
}

/** Samples a gridded built-height raster (e.g. GHSL GHS-BUILT-H, 100 m) at the footprint centroid. */
class GriddedHeightSource(
    private val grid: GriddedTerrain,
    override val info: DatasetInfo,
    /** σ of the raster value as a building height; the caller supplies it from the product's validation report. */
    private val sigmaM: Double,
) : ExternalHeightSource {
    override fun heightFor(outer: List<LatLon>): ExternalHeight? =
        grid.elevationM(outer.centroid())?.takeIf { it > 0.0 }?.let { ExternalHeight(it, sigmaM, info.name) }
}
