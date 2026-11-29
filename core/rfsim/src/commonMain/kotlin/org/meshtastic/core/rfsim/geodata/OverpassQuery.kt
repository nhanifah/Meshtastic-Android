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

import kotlinx.serialization.Serializable
import okio.ByteString.Companion.encodeUtf8
import kotlin.math.abs
import kotlin.math.roundToLong

/** A geographic box in degrees, south < north, west < east (boxes across the antimeridian are not supported). */
@Serializable
data class BoundingBox(val south: Double, val west: Double, val north: Double, val east: Double) {
    init {
        require(south in -90.0..90.0 && north in -90.0..90.0 && south < north) { "bad latitudes $south..$north" }
        require(west in -180.0..180.0 && east in -180.0..180.0 && west < east) { "bad longitudes $west..$east" }
    }

    /** `s,w,n,e` with 7 decimals (OSM precision), never exponent notation. */
    fun overpassString(): String = listOf(south, west, north, east).joinToString(",") { fixed7(it) }

    /** Stable cache key: SHA-256 of [overpassString]. */
    fun hash(): String = overpassString().encodeUtf8().sha256().hex()

    internal companion object {
        fun fixed7(v: Double): String {
            val e7 = (v * 1e7).roundToLong()
            val sign = if (e7 < 0) "-" else ""
            val a = abs(e7)
            return "$sign${a / 10_000_000}.${(a % 10_000_000).toString().padStart(7, '0')}"
        }
    }
}

/**
 * Overpass QL for everything the scene needs in a box: buildings and building parts (ways and multipolygons) and the
 * vegetation the parser understands. Output is `out geom qt`, so geometry is inline and no node recursion is needed.
 */
object OverpassQuery {
    const val ATTRIBUTION = "© OpenStreetMap contributors"
    const val LICENSE = "Open Database License (ODbL) 1.0"
    const val COPYRIGHT_URL = "https://www.openstreetmap.org/copyright"

    private val areaFilters =
        listOf(
            """["building"]""",
            """["building:part"]""",
            """["natural"="wood"]""",
            """["landuse"="forest"]""",
            """["natural"="scrub"]""",
            """["leisure"="park"]""",
        )

    /**
     * @param timeoutS server-side `[timeout:]`, seconds
     * @param maxSizeBytes server-side `[maxsize:]` memory cap, bytes
     */
    fun buildingsAndVegetation(box: BoundingBox, timeoutS: Int = 90, maxSizeBytes: Long = 536_870_912L): String {
        require(timeoutS > 0 && maxSizeBytes > 0)
        val body = buildString {
            for (f in areaFilters) {
                append("  way").append(f).append(";\n")
                append("  relation").append(f).append("""["type"="multipolygon"];""").append('\n')
            }
            append("""  way["natural"="tree_row"];""").append('\n')
            append("""  node["natural"="tree"];""").append('\n')
        }
        val settings = "[out:json][timeout:$timeoutS][maxsize:$maxSizeBytes][bbox:${box.overpassString()}];"
        return "$settings\n(\n$body);\nout geom qt;\n"
    }

    /** The attribution line ODbL §4.3 requires wherever the derived scene is shown. */
    fun attribution(): String = "$ATTRIBUTION, $LICENSE — $COPYRIGHT_URL"
}
