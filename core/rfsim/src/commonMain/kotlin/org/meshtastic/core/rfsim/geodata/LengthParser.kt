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
 * Parses OSM length and level values. Follows the OSM wiki "Map features/Units": a bare number is meters, `m` may be
 * spelled out, feet are `ft` / `'`, and feet+inches are written `12'6"`. Anything else (ranges, `;` lists, words,
 * negative or exponent notation, comma decimals) is rejected rather than guessed.
 */
object LengthParser {
    /** The tallest structure (Burj Khalifa) is 828 m; anything above this is a tagging error. */
    const val MAX_PLAUSIBLE_HEIGHT_M = 1000.0

    /** Merdeka 118 / Burj Khalifa have ~118-163 floors; more than this is not a real level count. */
    const val MAX_PLAUSIBLE_LEVELS = 200.0

    private const val FOOT_M = 0.3048
    private const val INCH_M = 0.0254

    private val metric = Regex("""^(\d+(?:\.\d+)?)\s*(m|meters?|metres?)?$""", RegexOption.IGNORE_CASE)
    private val feet = Regex("""^(\d+(?:\.\d+)?)\s*(ft|feet|foot|')$""", RegexOption.IGNORE_CASE)
    private val feetInches = Regex("""^(\d+)\s*(?:'|ft)\s*(\d+(?:\.\d+)?)\s*(?:"|in|'')$""", RegexOption.IGNORE_CASE)
    private val levels = Regex("""^\d+(?:\.\d+)?$""")

    /**
     * Meters, or null when [raw] is absent or not a plausible length. [allowZero] is for `min_height`, where 0 is a
     * valid value; a building `height` of 0 is not.
     */
    fun parseMeters(raw: String?, allowZero: Boolean = false): Double? {
        val s = raw?.trim().orEmpty()
        val m =
            metric.matchEntire(s)?.let { it.groupValues[1].toDoubleOrNull() }
                ?: feet.matchEntire(s)?.let { it.groupValues[1].toDoubleOrNull()?.times(FOOT_M) }
                ?: feetInches.matchEntire(s)?.let { r ->
                    val ft = r.groupValues[1].toDoubleOrNull()
                    val inch = r.groupValues[2].toDoubleOrNull()
                    if (ft == null || inch == null || inch >= 12.0) null else ft * FOOT_M + inch * INCH_M
                }
        return m?.takeIf { (it > 0.0 || (allowZero && it == 0.0)) && it <= MAX_PLAUSIBLE_HEIGHT_M }
    }

    /** A level count (`building:levels`, `roof:levels`, `building:min_level`); half levels are allowed. */
    fun parseLevels(raw: String?): Double? {
        val s = raw?.trim().orEmpty()
        return if (levels.matches(s)) s.toDoubleOrNull()?.takeIf { it <= MAX_PLAUSIBLE_LEVELS } else null
    }
}
