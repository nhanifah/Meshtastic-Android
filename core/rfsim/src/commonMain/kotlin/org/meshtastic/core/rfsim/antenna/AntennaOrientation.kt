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
package org.meshtastic.core.rfsim.antenna

import org.meshtastic.core.rfsim.geo.Vec3
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** A direction in the antenna's own frame: azimuth from boresight (clockwise from above, −180..180), elevation. */
data class LocalDirection(val azimuthDeg: Double, val elevationDeg: Double)

/**
 * Rigid rotation between the world ENU frame at the antenna and the antenna's own frame. The antenna frame is the world
 * frame yawed to [azimuthDeg] (compass, clockwise from north) and then pitched down by [downtiltDeg] about the
 * antenna's horizontal right axis (no roll):
 *
 * forward f = (sin a·cos t, cos a·cos t, −sin t), right r = (cos a, −sin a, 0), up u = r × f.
 *
 * A world direction d maps to local (d·f, d·r, d·u). This is a real rotation, not an elevation offset: a downtilted
 * sector looks below the horizon in front, above it behind, and exactly at the horizon 90° to the side.
 */
class AntennaOrientation(val azimuthDeg: Double, val downtiltDeg: Double) {
    private val a = azimuthDeg * DEG
    private val t = downtiltDeg * DEG
    private val fx = sin(a) * cos(t)
    private val fy = cos(a) * cos(t)
    private val fz = -sin(t)
    private val rx = cos(a)
    private val ry = -sin(a)

    // u = r × f with r = (rx, ry, 0).
    private val ux = ry * fz
    private val uy = -rx * fz
    private val uz = rx * fy - ry * fx

    /** World ENU direction (any length) → antenna-local angles. */
    fun toLocal(d: Vec3): LocalDirection {
        val lx = d.x * fx + d.y * fy + d.z * fz
        val ly = d.x * rx + d.y * ry
        val lz = d.x * ux + d.y * uy + d.z * uz
        return LocalDirection(atan2(ly, lx) / DEG, atan2(lz, hypot(lx, ly)) / DEG)
    }

    /** Antenna-local angles → unit world ENU direction (inverse of [toLocal]). */
    fun toWorld(local: LocalDirection): Vec3 {
        val az = local.azimuthDeg * DEG
        val el = local.elevationDeg * DEG
        val lx = cos(el) * cos(az)
        val ly = cos(el) * sin(az)
        val lz = sin(el)
        return Vec3(lx * fx + ly * rx + lz * ux, lx * fy + ly * ry + lz * uy, lx * fz + lz * uz)
    }

    companion object {
        private const val DEG = PI / 180.0

        /** Unit ENU vector for a compass azimuth and an elevation above the local horizontal, degrees. */
        fun direction(azimuthDeg: Double, elevationDeg: Double): Vec3 {
            val az = azimuthDeg * DEG
            val el = elevationDeg * DEG
            return Vec3(sin(az) * cos(el), cos(az) * cos(el), sin(el))
        }
    }
}
