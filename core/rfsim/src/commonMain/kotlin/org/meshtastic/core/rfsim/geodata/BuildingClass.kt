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

/**
 * Coarse building classes with the priors the height estimator uses. Every number here is a documented **prior**, not a
 * measurement; buildings that end up using them carry `HeightSource.LEVELS` (floor height) or
 * `HeightSource.STATISTICAL` (median height) and a correspondingly large σ.
 *
 * Floor-to-floor heights: residential 3.1 m and office 3.9 m are the CTBUH Height Calculator values (Council on Tall
 * Buildings and Urban Habitat, "Height Calculator", floor-to-floor assumptions); 3.0 m is the generic per-level value
 * the OSM wiki (Key:building:levels, Simple 3D Buildings) and 3D renderers assume. The other classes' values are our
 * engineering assumptions (larger σ).
 *
 * Statistical medians ([medianHeightM]) and log-σ ([logSigma]) are engineering priors for a log-normal height
 * distribution per class (heights are positive and right-skewed). They are deliberately wide: log-σ 0.5 means the 68 %
 * band is a factor 1.65 either side of the median. The idea that type and footprint area predict height comes from
 * Biljecki, Ledoux & Stoter (2017), "Generating 3D city models without elevation data", Computers, Environment and
 * Urban Systems 64:1-18; the coefficients here are not fitted to that study.
 *
 * @property floorHeightM floor-to-floor height prior, m
 * @property floorSigmaM σ of one floor height, m
 * @property medianHeightM median total height for the statistical path (suburban baseline), m
 * @property logSigma σ of ln(height) for the statistical path
 * @property scalesWithEnvironment whether denser environments push the median up (multi-storey classes only)
 */
enum class BuildingClass(
    val floorHeightM: Double,
    val floorSigmaM: Double,
    val medianHeightM: Double,
    val logSigma: Double,
    val scalesWithEnvironment: Boolean,
) {
    DETACHED_HOUSE(3.0, 0.3, 6.5, 0.45, false),
    RESIDENTIAL_MULTI(3.1, 0.3, 12.0, 0.55, true),
    COMMERCIAL_OFFICE(3.9, 0.4, 12.0, 0.6, true),
    RETAIL(4.0, 0.6, 6.0, 0.5, false),
    INDUSTRIAL(5.0, 1.5, 8.0, 0.5, false),
    MINOR(2.7, 0.4, 3.0, 0.4, false),
    RELIGIOUS(4.5, 1.5, 12.0, 0.6, false),
    CIVIC(3.6, 0.5, 10.0, 0.55, true),
    AGRICULTURAL(4.0, 1.0, 6.0, 0.5, false),
    UNKNOWN(3.0, 0.5, 7.0, 0.65, true),
    ;

    companion object {
        private val classes =
            mapOf(
                DETACHED_HOUSE to
                    setOf("house", "detached", "semidetached_house", "terrace", "bungalow", "farm", "static_caravan"),
                RESIDENTIAL_MULTI to setOf("apartments", "residential", "dormitory", "hotel"),
                COMMERCIAL_OFFICE to setOf("commercial", "office"),
                RETAIL to setOf("retail", "supermarket", "kiosk"),
                INDUSTRIAL to setOf("industrial", "warehouse", "manufacture", "hangar", "storage_tank"),
                MINOR to
                    setOf(
                        "garage",
                        "garages",
                        "shed",
                        "carport",
                        "hut",
                        "cabin",
                        "roof",
                        "service",
                        "toilets",
                        "transformer_tower",
                    ),
                RELIGIOUS to setOf("church", "cathedral", "chapel", "mosque", "temple", "synagogue", "shrine"),
                CIVIC to
                    setOf(
                        "school",
                        "university",
                        "college",
                        "hospital",
                        "public",
                        "civic",
                        "government",
                        "kindergarten",
                        "train_station",
                        "fire_station",
                    ),
                AGRICULTURAL to setOf("barn", "farm_auxiliary", "greenhouse", "stable", "cowshed", "sty", "silo"),
            )

        /** Class of an OSM `building=*` / `building:part=*` value; `yes`, null and unlisted values are [UNKNOWN]. */
        fun classify(buildingTag: String?): BuildingClass {
            val v = buildingTag?.trim()?.lowercase() ?: return UNKNOWN
            return classes.entries.firstOrNull { v in it.value }?.key ?: UNKNOWN
        }
    }
}
