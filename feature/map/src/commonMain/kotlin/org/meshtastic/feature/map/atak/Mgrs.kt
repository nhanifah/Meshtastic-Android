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
package org.meshtastic.feature.map.atak

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** A UTM coordinate: zone, latitude band letter, and metres east and north within the zone. */
data class Utm(val zone: Int, val band: Char, val easting: Double, val northing: Double)

/**
 * WGS84 latitude/longitude to UTM and MGRS, the grid ATAK shows. Pure, so it is tested without a map.
 *
 * MGRS is only defined between 80°S and 84°N; outside that (the polar UPS grid) the conversions return null.
 */
@Suppress("MagicNumber")
object Mgrs {
    private const val A = 6_378_137.0
    private const val F = 1 / 298.257223563
    private const val K0 = 0.9996
    private const val FALSE_EASTING = 500_000.0
    private const val FALSE_NORTHING_SOUTH = 10_000_000.0
    private const val BANDS = "CDEFGHJKLMNPQRSTUVWXX"
    private const val COLUMN_LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ"
    private const val ROW_LETTERS = "ABCDEFGHJKLMNPQRSTUV"
    private const val SQUARE = 100_000.0

    fun toUtm(latitude: Double, longitude: Double): Utm? {
        if (latitude < -80.0 || latitude > 84.0 || longitude < -180.0 || longitude > 180.0) return null
        val zone = zoneOf(latitude, longitude)
        val band = BANDS[((latitude + 80.0) / 8.0).toInt().coerceIn(0, BANDS.lastIndex)]
        val lonOrigin = (zone - 1) * 6 - 180 + 3
        val e2 = F * (2 - F)
        val ep2 = e2 / (1 - e2)
        val phi = latitude * PI / 180.0
        val lambda = (longitude - lonOrigin) * PI / 180.0
        val n = A / sqrt(1 - e2 * sin(phi) * sin(phi))
        val t = tan(phi) * tan(phi)
        val c = ep2 * cos(phi) * cos(phi)
        val a = cos(phi) * lambda
        val m =
            A *
                (
                    (1 - e2 / 4 - 3 * e2 * e2 / 64 - 5 * e2 * e2 * e2 / 256) * phi -
                        (3 * e2 / 8 + 3 * e2 * e2 / 32 + 45 * e2 * e2 * e2 / 1024) * sin(2 * phi) +
                        (15 * e2 * e2 / 256 + 45 * e2 * e2 * e2 / 1024) * sin(4 * phi) -
                        (35 * e2 * e2 * e2 / 3072) * sin(6 * phi)
                    )
        val easting =
            K0 *
                n *
                (a + (1 - t + c) * a * a * a / 6 + (5 - 18 * t + t * t + 72 * c - 58 * ep2) * a * a * a * a * a / 120) +
                FALSE_EASTING
        var northing =
            K0 *
                (
                    m +
                        n *
                        tan(phi) *
                        (
                            a * a / 2 +
                                (5 - t + 9 * c + 4 * c * c) * a * a * a * a / 24 +
                                (61 - 58 * t + t * t + 600 * c - 330 * ep2) * a * a * a * a * a * a / 720
                            )
                    )
        if (latitude < 0) northing += FALSE_NORTHING_SOUTH
        return Utm(zone, band, easting, northing)
    }

    /**
     * MGRS for ([latitude], [longitude]) at [digits] digits per axis (5 = 1 m, 4 = 10 m, 3 = 100 m), formatted the way
     * ATAK shows it: `48M UV 12345 67890`.
     */
    fun format(latitude: Double, longitude: Double, digits: Int = 5): String? {
        val utm = toUtm(latitude, longitude) ?: return null
        val set = (utm.zone - 1) % 6
        val columnIndex = floor(utm.easting / SQUARE).toInt() - 1
        // Each of the six sets starts its column letters 8 letters on.
        val column = COLUMN_LETTERS[(set % 3) * 8 + columnIndex]
        val rowOffset = if (set % 2 == 0) 0 else 5
        val row = ROW_LETTERS[(floor(utm.northing / SQUARE).toInt() + rowOffset).mod(ROW_LETTERS.length)]
        val scale = pow10(5 - digits.coerceIn(1, 5))
        val east = (utm.easting % SQUARE / scale).toInt().toString().padStart(digits, '0')
        val north = (utm.northing % SQUARE / scale).toInt().toString().padStart(digits, '0')
        return "${utm.zone}${utm.band} $column$row $east $north"
    }

    private fun pow10(exp: Int): Double {
        var v = 1.0
        repeat(exp) { v *= 10 }
        return v
    }

    /** The UTM zone, with Norway's and Svalbard's exceptions. */
    private fun zoneOf(latitude: Double, longitude: Double): Int {
        var zone = floor((longitude + 180.0) / 6.0).toInt() + 1
        if (zone > 60) zone = 60
        if (latitude >= 56.0 && latitude < 64.0 && longitude >= 3.0 && longitude < 12.0) zone = 32
        if (latitude >= 72.0 && latitude < 84.0) {
            zone =
                when {
                    longitude >= 0.0 && longitude < 9.0 -> 31
                    longitude >= 9.0 && longitude < 21.0 -> 33
                    longitude >= 21.0 && longitude < 33.0 -> 35
                    longitude >= 33.0 && longitude < 42.0 -> 37
                    else -> zone
                }
        }
        return zone
    }
}
