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
package org.meshtastic.core.rfsim.model

import kotlinx.serialization.Serializable

/**
 * Where a value came from. Every parameter that reaches the physics or the calibration carries one, so a default is
 * never mistaken for a measurement.
 */
@Serializable
enum class ValueSource {
    MEASURED,
    USER_PROVIDED,
    INFERRED,
    DEFAULT_ASSUMPTION,
    UNKNOWN,
}

/** A value with its [source] and a 0–1 [confidence]; [value] is null when unknown. */
@Serializable
data class Sourced<T>(val value: T?, val source: ValueSource, val confidence: Double = 0.0) {
    val isKnown: Boolean
        get() = value != null && source != ValueSource.UNKNOWN

    companion object {
        fun <T> unknown(): Sourced<T> = Sourced(null, ValueSource.UNKNOWN, 0.0)

        fun <T> measured(v: T, confidence: Double = 1.0) = Sourced(v, ValueSource.MEASURED, confidence)

        fun <T> user(v: T, confidence: Double = 0.8) = Sourced(v, ValueSource.USER_PROVIDED, confidence)

        fun <T> assumed(v: T, confidence: Double = 0.3) = Sourced(v, ValueSource.DEFAULT_ASSUMPTION, confidence)

        fun <T> inferred(v: T, confidence: Double = 0.5) = Sourced(v, ValueSource.INFERRED, confidence)
    }
}

/** A dataset that fed a simulation, for provenance and reproducible snapshots. */
@Serializable
data class DatasetInfo(
    val name: String,
    val version: String,
    val license: String,
    val resolutionM: Double? = null,
    val retrievedAtMs: Long? = null,
    val checksum: String? = null,
    /** For elevation datasets: what the heights describe (bare ground or the top of buildings and canopy). */
    val surfaceKind: TerrainSurfaceKind = TerrainSurfaceKind.UNKNOWN,
)

/**
 * What an elevation dataset measures. A DTM is bare earth; a DSM is the first reflective surface (roofs, canopy) — the
 * radar/photogrammetric global DEMs (Copernicus GLO-30, SRTM) are DSMs. The scene needs bare earth because buildings
 * and vegetation are added on top of it (`surface = terrain + building height`).
 */
@Serializable
enum class TerrainSurfaceKind {
    DTM,
    DSM,
    UNKNOWN,
}

/** Vertical reference of a height. GPS heights are ellipsoidal; DEMs (Copernicus GLO-30, SRTM) are geoid-based. */
@Serializable
enum class VerticalDatum {
    WGS84_ELLIPSOID,
    EGM2008,
    EGM96,
    GROUND_RELATIVE,
    UNKNOWN,
}

@Serializable
enum class EnvironmentType {
    DENSE_URBAN,
    URBAN,
    SUBURBAN,
    RURAL,
    MOUNTAINOUS,
    COASTAL,
    FOREST,
    UNKNOWN,
}
