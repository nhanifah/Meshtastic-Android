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

package org.meshtastic.core.rfsim.multipath

import org.meshtastic.core.rfsim.geo.RayPoint
import org.meshtastic.core.rfsim.geo.Vec3
import org.meshtastic.core.rfsim.model.SPEED_OF_LIGHT
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.pow

/** dBm → mW. Powers are summed in this domain only. */
internal fun dbmToMw(dbm: Double): Double = 10.0.pow(dbm / 10.0)

/** mW → dBm; zero power maps to −∞. */
internal fun mwToDbm(mw: Double): Double = if (mw <= 0.0) Double.NEGATIVE_INFINITY else 10.0 * log10(mw)

/** Wavelength in meters for a frequency in Hz. */
internal fun wavelengthM(frequencyHz: Double): Double = SPEED_OF_LIGHT / frequencyHz

/** ITU-R P.525-4 eq. (4) in linear form: free-space basic loss 20·log10(4πd/λ), dB, for d in meters (far field). */
internal fun freeSpaceLossDb(distanceM: Double, frequencyHz: Double): Double =
    20.0 * log10(4.0 * PI * distanceM / wavelengthM(frequencyHz))

/** 3D vector between two ray points (planar xy + orthometric height). */
internal fun RayPoint.vectorTo(o: RayPoint): Vec3 = Vec3(o.xy.x - xy.x, o.xy.y - xy.y, o.heightM - heightM)

/** Propagation delay in nanoseconds over [distanceM]. */
internal fun delayNs(distanceM: Double): Double = distanceM / SPEED_OF_LIGHT * 1e9
