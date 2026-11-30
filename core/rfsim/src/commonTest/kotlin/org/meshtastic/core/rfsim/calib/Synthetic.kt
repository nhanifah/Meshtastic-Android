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
package org.meshtastic.core.rfsim.calib

import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.LocalFrame
import org.meshtastic.core.rfsim.geo.Vec3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.random.Random

/** Synthetic-data helpers for the calibration tests. Every truth value is explicit in the test that uses it. */
internal object Synthetic {
    val ORIGIN = LatLon(-6.2, 106.8)
    val FRAME = LocalFrame(ORIGIN)

    fun gaussian(rnd: Random): Double {
        val u1 = rnd.nextDouble().coerceAtLeast(1e-300)
        val u2 = rnd.nextDouble()
        return sqrt(-2 * ln(u1)) * cos(2 * PI * u2)
    }

    /** Uniform positions in a [sizeM] square around ORIGIN. */
    fun positions(n: Int, sizeM: Double, rnd: Random): List<LatLon> = List(n) {
        FRAME.toGeo(Vec3(rnd.nextDouble() * sizeM, rnd.nextDouble() * sizeM, 0.0)).first
    }

    fun sample(
        i: Int,
        pos: LatLon,
        measured: Double?,
        received: Boolean? = null,
        physics: Double = -100.0,
        sinr: Double? = null,
        features: Map<String, Double> = emptyMap(),
        session: String = "s${i % 3}",
        scope: SampleScope = SampleScope.DIRECT_LINK,
    ) = CalibrationSample(
        id = "x$i",
        sessionId = session,
        routeId = "r${i % 4}",
        txId = "t${i % 2}",
        position = pos,
        timestampMs = i * 1000L,
        measuredRssiDbm = measured,
        received = received,
        scope = scope,
        physicsRssiDbm = physics,
        physicsSinrDb = sinr,
        features = features,
    )

    /** A smooth random field: sum of Gaussian bumps with length scale [lengthM] and amplitude ~[ampDb]. */
    fun field(lengthM: Double, sizeM: Double, ampDb: Double, rnd: Random): (LatLon) -> Double {
        val bumps =
            List((sizeM / lengthM * sizeM / lengthM * 2).toInt().coerceAtLeast(4)) {
                Triple(rnd.nextDouble() * sizeM, rnd.nextDouble() * sizeM, gaussian(rnd) * ampDb)
            }
        return { p ->
            val v = FRAME.toLocal(p)
            bumps.sumOf { (x, y, a) ->
                val d2 = (v.x - x) * (v.x - x) + (v.y - y) * (v.y - y)
                a * exp(-d2 / (2 * lengthM * lengthM))
            }
        }
    }
}
