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
package org.meshtastic.core.rfsim.multipath

import org.meshtastic.core.rfsim.multipath.MultipathFixtures.ALWAYS_CLEAR
import org.meshtastic.core.rfsim.multipath.MultipathFixtures.F_HZ
import org.meshtastic.core.rfsim.multipath.MultipathFixtures.box
import org.meshtastic.core.rfsim.multipath.MultipathFixtures.end
import org.meshtastic.core.rfsim.multipath.MultipathFixtures.scene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Regression for the real-data finding "reflections never contribute beyond 500 m": the facade cap used to apply to the
 * raw ellipse list sorted by focal sum, which on a long urban link is filled by walls of buildings that STRADDLE the
 * direct ray (focal sum = d exactly) — walls that cannot host a specular point because the ray separates TX from RX.
 */
class ReflectionCandidateTest {
    // TX 30 m up at the origin, RX 1.5 m up 1 km north; 30 low blocks astride the line (their walls all fail the side
    // test); one 20 m block 10 m behind the receiver whose south wall reflects back toward it.
    private val astride = (0 until 30).map { k -> box("astride$k", -5.0, 100.0 + 15 * k, 5.0, 110.0 + 15 * k, 2.0) }
    private val back = box("back", -50.0, 1_010.0, 50.0, 1_030.0, 20.0)
    private val tx = end(0.0, 0.0, 30.0)
    private val rx = end(0.0, 1_000.0, 1.5)

    @Test
    fun theCapAppliesAfterTheGeometricPreFilter() {
        val sc = scene(*(astride + back).toTypedArray())
        val ellipse = Facades.inEllipse(sc, tx.position.xy, rx.position.xy, 500.0, Int.MAX_VALUE)
        // Under the old rule the 20 nearest-to-the-line walls are all astride ones: the back wall is not among them.
        assertTrue(ellipse.take(20).none { it.first.building.source.id == "back" })
        val paths =
            ImageSourceReflector(sc, ALWAYS_CLEAR, ReflectorConfig(maxExcessPathM = 500.0, maxFacades = 20))
                .trace(tx, rx, F_HZ, 0.0)
        val p = paths.single()
        assertEquals(listOf("back"), p.buildingIds)
        // Image of TX in y = 1010 is (0, 2020): unfolded length √(1020² + 28.5²).
        assertEquals(kotlin.math.hypot(1_020.0, 28.5), p.path.distanceM, 1e-6)
    }

    @Test
    fun preFilterKeepsOnlyWallsFacingBothTerminalsWithAnImagePointOnThem() {
        val sc = scene(*(astride + back).toTypedArray())
        val walls = sc.buildings.flatMap { Facades.of(it) }
        val geos = ImageSourceReflector(sc, ALWAYS_CLEAR).firstOrderGeometries(walls, tx.position, rx.position)
        assertEquals(1, geos.size)
        assertEquals("back", geos.single().facades.single().building.source.id)
    }
}
