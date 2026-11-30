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

import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** A WGS84 position in decimal degrees. Height is not part of it: vertical datums are tracked separately. */
@kotlinx.serialization.Serializable data class LatLon(val latitude: Double, val longitude: Double)

/** Result of the WGS84 inverse problem: ellipsoidal distance and the initial/final azimuths (degrees, 0..360). */
data class GeodesicInverse(val distanceM: Double, val initialBearingDeg: Double, val finalBearingDeg: Double)

/**
 * WGS84 ellipsoid geodesics (Vincenty 1975, iterated to 1e-12 rad, ~0.1 mm). Nearly-antipodal pairs, where Vincenty
 * fails to converge, fall back to a spherical great circle on the mean radius; LoRa links never get there.
 */
object Wgs84 {
    const val A = 6_378_137.0
    const val F = 1 / 298.257223563
    const val B = A * (1 - F)
    const val MEAN_RADIUS_M = 6_371_008.8
    private const val MAX_ITER = 200
    private const val EPS = 1e-12

    @Suppress("ReturnCount")
    fun inverse(a: LatLon, b: LatLon): GeodesicInverse {
        if (a.latitude == b.latitude && a.longitude == b.longitude) return GeodesicInverse(0.0, 0.0, 0.0)
        val l = (b.longitude - a.longitude).toRad()
        val u1 = atan((1 - F) * tan(a.latitude.toRad()))
        val u2 = atan((1 - F) * tan(b.latitude.toRad()))
        val sinU1 = sin(u1)
        val cosU1 = cos(u1)
        val sinU2 = sin(u2)
        val cosU2 = cos(u2)
        var lambda = l
        repeat(MAX_ITER) {
            val sinL = sin(lambda)
            val cosL = cos(lambda)
            val sinSigma =
                sqrt((cosU2 * sinL) * (cosU2 * sinL) + (cosU1 * sinU2 - sinU1 * cosU2 * cosL).let { v -> v * v })
            if (sinSigma == 0.0) return GeodesicInverse(0.0, 0.0, 0.0)
            val cosSigma = sinU1 * sinU2 + cosU1 * cosU2 * cosL
            val sigma = atan2(sinSigma, cosSigma)
            val sinAlpha = cosU1 * cosU2 * sinL / sinSigma
            val cos2Alpha = 1 - sinAlpha * sinAlpha
            val cos2SigmaM = if (cos2Alpha != 0.0) cosSigma - 2 * sinU1 * sinU2 / cos2Alpha else 0.0
            val c = F / 16 * cos2Alpha * (4 + F * (4 - 3 * cos2Alpha))
            val prev = lambda
            lambda =
                l +
                (1 - c) *
                F *
                sinAlpha *
                (sigma + c * sinSigma * (cos2SigmaM + c * cosSigma * (-1 + 2 * cos2SigmaM * cos2SigmaM)))
            if (abs(lambda - prev) < EPS) {
                val uSq = cos2Alpha * (A * A - B * B) / (B * B)
                val bigA = 1 + uSq / 16384 * (4096 + uSq * (-768 + uSq * (320 - 175 * uSq)))
                val bigB = uSq / 1024 * (256 + uSq * (-128 + uSq * (74 - 47 * uSq)))
                val deltaSigma =
                    bigB *
                        sinSigma *
                        (
                            cos2SigmaM +
                                bigB / 4 *
                                (
                                    cosSigma * (-1 + 2 * cos2SigmaM * cos2SigmaM) -
                                        bigB / 6 *
                                        cos2SigmaM *
                                        (-3 + 4 * sinSigma * sinSigma) *
                                        (-3 + 4 * cos2SigmaM * cos2SigmaM)
                                    )
                            )
                val s = B * bigA * (sigma - deltaSigma)
                val az1 = atan2(cosU2 * sin(lambda), cosU1 * sinU2 - sinU1 * cosU2 * cos(lambda))
                val az2 = atan2(cosU1 * sin(lambda), -sinU1 * cosU2 + cosU1 * sinU2 * cos(lambda))
                return GeodesicInverse(s, normalizeDeg(az1.toDeg()), normalizeDeg(az2.toDeg()))
            }
        }
        return sphericalInverse(a, b)
    }

    fun distanceM(a: LatLon, b: LatLon): Double = inverse(a, b).distanceM

    /** Destination after [distanceM] along initial azimuth [bearingDeg] (Vincenty direct). */
    fun direct(start: LatLon, bearingDeg: Double, distanceM: Double): LatLon {
        val alpha1 = bearingDeg.toRad()
        val sinA1 = sin(alpha1)
        val cosA1 = cos(alpha1)
        val tanU1 = (1 - F) * tan(start.latitude.toRad())
        val cosU1 = 1 / sqrt(1 + tanU1 * tanU1)
        val sinU1 = tanU1 * cosU1
        val sigma1 = atan2(tanU1, cosA1)
        val sinAlpha = cosU1 * sinA1
        val cos2Alpha = 1 - sinAlpha * sinAlpha
        val uSq = cos2Alpha * (A * A - B * B) / (B * B)
        val bigA = 1 + uSq / 16384 * (4096 + uSq * (-768 + uSq * (320 - 175 * uSq)))
        val bigB = uSq / 1024 * (256 + uSq * (-128 + uSq * (74 - 47 * uSq)))
        var sigma = distanceM / (B * bigA)
        var cos2SigmaM: Double
        var sinSigma: Double
        var cosSigma: Double
        var iter = 0
        while (true) {
            cos2SigmaM = cos(2 * sigma1 + sigma)
            sinSigma = sin(sigma)
            cosSigma = cos(sigma)
            val deltaSigma =
                bigB *
                    sinSigma *
                    (
                        cos2SigmaM +
                            bigB / 4 *
                            (
                                cosSigma * (-1 + 2 * cos2SigmaM * cos2SigmaM) -
                                    bigB / 6 *
                                    cos2SigmaM *
                                    (-3 + 4 * sinSigma * sinSigma) *
                                    (-3 + 4 * cos2SigmaM * cos2SigmaM)
                                )
                        )
            val prev = sigma
            sigma = distanceM / (B * bigA) + deltaSigma
            if (abs(sigma - prev) < EPS || ++iter > MAX_ITER) break
        }
        val tmp = sinU1 * sinSigma - cosU1 * cosSigma * cosA1
        val lat2 = atan2(sinU1 * cosSigma + cosU1 * sinSigma * cosA1, (1 - F) * sqrt(sinAlpha * sinAlpha + tmp * tmp))
        val lambda = atan2(sinSigma * sinA1, cosU1 * cosSigma - sinU1 * sinSigma * cosA1)
        val c = F / 16 * cos2Alpha * (4 + F * (4 - 3 * cos2Alpha))
        val l =
            lambda -
                (1 - c) *
                F *
                sinAlpha *
                (sigma + c * sinSigma * (cos2SigmaM + c * cosSigma * (-1 + 2 * cos2SigmaM * cos2SigmaM)))
        return LatLon(lat2.toDeg(), normalizeLon(start.longitude + l.toDeg()))
    }

    private fun sphericalInverse(a: LatLon, b: LatLon): GeodesicInverse {
        val p1 = a.latitude.toRad()
        val p2 = b.latitude.toRad()
        val dl = (b.longitude - a.longitude).toRad()
        val h = sin((p2 - p1) / 2).let { it * it } + cos(p1) * cos(p2) * sin(dl / 2).let { it * it }
        val d = 2 * MEAN_RADIUS_M * atan2(sqrt(h), sqrt(1 - h))
        val az = atan2(sin(dl) * cos(p2), cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl))
        return GeodesicInverse(d, normalizeDeg(az.toDeg()), normalizeDeg(az.toDeg()))
    }
}

internal fun Double.toRad(): Double = this * kotlin.math.PI / 180.0

internal fun Double.toDeg(): Double = this * 180.0 / kotlin.math.PI

/** Wrap to [0, 360). */
fun normalizeDeg(deg: Double): Double = ((deg % 360.0) + 360.0) % 360.0

/** Wrap to [-180, 180). */
fun normalizeLon(deg: Double): Double = ((deg + 540.0) % 360.0) - 180.0
