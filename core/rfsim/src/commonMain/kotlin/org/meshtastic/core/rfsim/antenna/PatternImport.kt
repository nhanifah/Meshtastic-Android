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

package org.meshtastic.core.rfsim.antenna

import kotlinx.serialization.json.Json

/** A pattern import that failed, with the 1-based line that caused it (0 when not line-specific). */
class PatternImportException(message: String, val line: Int = 0) : IllegalArgumentException(message)

/** Importers for antenna data: CSV pattern cuts, JSON profiles/patterns, NEC2 radiation-pattern tables. */
object PatternImport {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    /**
     * A pattern cut as CSV `angle,gain` (degrees, dB), one sample per line. Blank lines, `#` comments and a non-numeric
     * header line are skipped; `;` and tab are accepted as separators.
     */
    fun parseCsvCut(text: String): List<PatternPoint> {
        val out = ArrayList<PatternPoint>()
        text.lineSequence().forEachIndexed { idx, raw ->
            val line = raw.substringBefore('#').trim()
            val cols = line.split(',', ';', '\t').map { it.trim() }.filter { it.isNotEmpty() }
            val angle = cols.getOrNull(0)?.toDoubleOrNull()
            val gain = cols.getOrNull(1)?.toDoubleOrNull()
            when {
                angle != null && gain != null -> out += PatternPoint(angle, gain)
                line.isEmpty() || out.isEmpty() -> Unit
                else -> throw PatternImportException("not an angle,gain row: '$raw'", idx + 1)
            }
        }
        if (out.isEmpty()) throw PatternImportException("no angle,gain rows found")
        return out
    }

    fun decodeProfile(text: String): AntennaProfile = json.decodeFromString(AntennaProfile.serializer(), text)

    fun encodeProfile(profile: AntennaProfile): String = json.encodeToString(AntennaProfile.serializer(), profile)

    fun decodePattern(text: String): MeasuredPattern = json.decodeFromString(MeasuredPattern.serializer(), text)

    /**
     * The `RADIATION PATTERNS` table of NEC2 output (columns THETA PHI VERT HOR TOTAL ... in degrees and dBi). NEC
     * angles are converted to the antenna frame assuming the model's boresight is +X and +Z is up: elevation = 90° − θ,
     * local azimuth = −φ (NEC φ is counter-clockwise, local azimuth clockwise). TOTAL gain is used; NEC's −999.99 "no
     * field" values are floored at [floorBelowPeakDb] below the table's peak so interpolation stays finite. The table
     * must be a full θ × φ product.
     */
    fun parseNecRadiationPattern(text: String, floorBelowPeakDb: Double = NEC_FLOOR_DB): PatternGrid {
        val rows = necRows(text)
        if (rows.isEmpty()) throw PatternImportException("no RADIATION PATTERNS table found")
        val peak = rows.maxOf { it[2] }
        val cells = HashMap<Pair<Double, Double>, Double>()
        for (r in rows) {
            val key = wrap180(-r[1]).roundAngle() to (90.0 - r[0]).roundAngle()
            cells[key] = maxOf(r[2], peak - floorBelowPeakDb)
        }
        val az = cells.keys.map { it.first }.distinct().sorted()
        val el = cells.keys.map { it.second }.distinct().sorted()
        val gains = ArrayList<Double>(az.size * el.size)
        for (e in el) {
            for (a in az) gains += cells[a to e] ?: throw PatternImportException("NEC table is not a full θ×φ grid")
        }
        return PatternGrid(az, el, gains)
    }

    /** Rows of [theta, phi, totalDb] from every RADIATION PATTERNS block. */
    private fun necRows(text: String): List<DoubleArray> {
        val out = ArrayList<DoubleArray>()
        var inTable = false
        for (raw in text.lineSequence()) {
            if (raw.contains("RADIATION PATTERNS")) {
                inTable = true
                continue
            }
            val tok = raw.trim().split(Regex("\\s+"))
            val nums = tok.take(NEC_NUMERIC_COLUMNS).mapNotNull { it.toDoubleOrNull() }
            val isRow = nums.size == NEC_NUMERIC_COLUMNS
            if (inTable && isRow) {
                out += doubleArrayOf(nums[0], nums[1], nums[NEC_TOTAL_COLUMN])
            } else if (inTable && out.isNotEmpty() && raw.isNotBlank() && !isRow) {
                inTable = false
            }
        }
        return out
    }

    private fun Double.roundAngle(): Double = kotlin.math.round(this * ANGLE_ROUNDING) / ANGLE_ROUNDING

    private const val NEC_NUMERIC_COLUMNS = 5
    private const val NEC_TOTAL_COLUMN = 4
    private const val ANGLE_ROUNDING = 1e6

    /** Default floor below the peak for NEC −999.99 entries, dB (numerical, not physical). */
    const val NEC_FLOOR_DB = 60.0
}
