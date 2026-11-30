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

import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.Vec2
import org.meshtastic.core.rfsim.prop.P2108
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UrbanMorphologyTest {
    /** A regular grid of [side]-m square blocks on a [pitch]-m spacing, all [height] m tall, around the origin. */
    private fun grid(side: Double, pitch: Double, height: Double, n: Int = 40): List<LocalBuilding> =
        (0 until n * n).map { k ->
            val x = (k % n - n / 2) * pitch
            val y = (k / n - n / 2) * pitch
            val ring = listOf(Vec2(x, y), Vec2(x + side, y), Vec2(x + side, y + side), Vec2(x, y + side))
            val src =
                Building(
                    id = "b$k",
                    outer = List(4) { LatLon(0.0, 0.0) },
                    heightM = height,
                    heightSigmaM = 1.0,
                    heightSource = HeightSource.EXPLICIT_HEIGHT,
                    dataset = "test",
                )
            LocalBuilding(src, ring, emptyList(), 0.0)
        }

    @Test
    fun recoversBuiltFractionHeightAndStreetWidthOfARegularGrid() {
        // 20 m blocks on a 30 m pitch: λp = 400/900 = 0.44, street width 10 m.
        val m = assertNotNull(UrbanMorphology.of(grid(20.0, 30.0, 24.0)))
        val p = m.at(Vec2(5.0, 5.0), 150.0)
        assertTrue(abs(p.builtFraction - 0.444) < 0.06, "λp ${p.builtFraction}")
        assertEquals(24.0, assertNotNull(p.clutterHeightM), 1e-9)
        assertTrue(abs(p.streetWidthM - 10.0) < 2.5, "ws ${p.streetWidthM}")
    }

    @Test
    fun openGroundHasNoClutterAndNoLoss() {
        val m = assertNotNull(UrbanMorphology.of(grid(20.0, 30.0, 24.0, n = 4)))
        val far = m.at(Vec2(5_000.0, 5_000.0), 150.0)
        assertNull(far.clutterHeightM)
        assertEquals(0.0, P2108.terminalLossDb(1.0, 0.92, far.clutterHeightM, far.streetWidthM))
    }

    @Test
    fun tallerAndDenserClutterCostsMore() {
        val low = P2108.terminalLossDb(1.0, 0.92, 10.0, 20.0)
        val high = P2108.terminalLossDb(1.0, 0.92, 30.0, 20.0)
        val narrow = P2108.terminalLossDb(1.0, 0.92, 30.0, 8.0)
        assertTrue(low < high && high < narrow, "$low $high $narrow")
        assertEquals(0.0, P2108.terminalLossDb(40.0, 0.92, 30.0, 20.0))
    }
}
