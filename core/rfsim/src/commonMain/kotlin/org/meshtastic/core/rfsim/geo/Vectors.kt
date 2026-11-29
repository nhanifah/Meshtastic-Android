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

package org.meshtastic.core.rfsim.geo

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** A local metric vector. In a [LocalFrame]: x = east, y = north, z = up (meters). */
data class Vec3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)

    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)

    operator fun times(s: Double) = Vec3(x * s, y * s, z * s)

    infix fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z

    infix fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)

    val length: Double
        get() = sqrt(x * x + y * y + z * z)

    fun normalized(): Vec3 = length.let { if (it == 0.0) this else Vec3(x / it, y / it, z / it) }

    val xy: Vec2
        get() = Vec2(x, y)

    /** Compass azimuth of this direction, degrees from north clockwise. */
    val azimuthDeg: Double
        get() = normalizeDeg(atan2(x, y).toDeg())

    /** Elevation above the local horizontal, degrees. */
    val elevationDeg: Double
        get() = atan2(z, hypot(x, y)).toDeg()
}

/** A local planar vector (east, north), meters. */
data class Vec2(val x: Double, val y: Double) {
    operator fun plus(o: Vec2) = Vec2(x + o.x, y + o.y)

    operator fun minus(o: Vec2) = Vec2(x - o.x, y - o.y)

    operator fun times(s: Double) = Vec2(x * s, y * s)

    infix fun dot(o: Vec2) = x * o.x + y * o.y

    /** z of the 2D cross product. */
    infix fun cross(o: Vec2) = x * o.y - y * o.x

    val length: Double
        get() = hypot(x, y)
}

/**
 * East-North-Up tangent plane at [origin], through ECEF, so it stays exact (no flat-earth scale error) over a 20–50 km
 * scene. Heights are ellipsoidal in the ECEF step; callers pass orthometric heights only together with a geoid
 * separation, or accept the (constant, ~tens of meters, cancels in relative geometry) offset explicitly.
 *
 * Note: ENU z is height above the tangent plane, so it already contains Earth curvature: a point 10 km away at the same
 * height sits ~7.8 m below the plane. Propagation code that applies its own earth-bulge term must work in along-path
 * distance + height above ellipsoid instead of raw ENU z.
 */
class LocalFrame(val origin: LatLon, val originHeightM: Double = 0.0) {
    private val lat0 = origin.latitude.toRad()
    private val lon0 = origin.longitude.toRad()
    private val o = ecef(lat0, lon0, originHeightM)
    private val sLat = sin(lat0)
    private val cLat = cos(lat0)
    private val sLon = sin(lon0)
    private val cLon = cos(lon0)

    fun toLocal(p: LatLon, heightM: Double = 0.0): Vec3 {
        val e = ecef(p.latitude.toRad(), p.longitude.toRad(), heightM)
        val dx = e[0] - o[0]
        val dy = e[1] - o[1]
        val dz = e[2] - o[2]
        val east = -sLon * dx + cLon * dy
        val north = -sLat * cLon * dx - sLat * sLon * dy + cLat * dz
        val up = cLat * cLon * dx + cLat * sLon * dy + sLat * dz
        return Vec3(east, north, up)
    }

    /** Inverse of [toLocal]; returns the position and its ellipsoidal height. */
    fun toGeo(v: Vec3): Pair<LatLon, Double> {
        val dx = -sLon * v.x - sLat * cLon * v.y + cLat * cLon * v.z
        val dy = cLon * v.x - sLat * sLon * v.y + cLat * sLon * v.z
        val dz = cLat * v.y + sLat * v.z
        return geodetic(o[0] + dx, o[1] + dy, o[2] + dz)
    }

    private companion object {
        private val E2 = Wgs84.F * (2 - Wgs84.F)

        fun ecef(lat: Double, lon: Double, h: Double): DoubleArray {
            val n = Wgs84.A / sqrt(1 - E2 * sin(lat) * sin(lat))
            val r = (n + h) * cos(lat)
            return doubleArrayOf(r * cos(lon), r * sin(lon), (n * (1 - E2) + h) * sin(lat))
        }

        /** Bowring-style iteration; converges to sub-millimeter in a few steps for terrestrial heights. */
        fun geodetic(x: Double, y: Double, z: Double): Pair<LatLon, Double> {
            val lon = atan2(y, x)
            val p = hypot(x, y)
            var lat = atan2(z, p * (1 - E2))
            var h = 0.0
            repeat(8) {
                val n = Wgs84.A / sqrt(1 - E2 * sin(lat) * sin(lat))
                h = p / cos(lat) - n
                lat = atan2(z, p * (1 - E2 * n / (n + h)))
            }
            return LatLon(lat.toDeg(), lon.toDeg()) to h
        }
    }
}
