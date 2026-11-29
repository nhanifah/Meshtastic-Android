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

import org.meshtastic.core.rfsim.model.P2040
import org.meshtastic.core.rfsim.model.PathType
import org.meshtastic.core.rfsim.model.Sourced
import org.meshtastic.core.rfsim.multipath.MultipathFixtures.ALWAYS_CLEAR
import org.meshtastic.core.rfsim.multipath.MultipathFixtures.F_HZ
import org.meshtastic.core.rfsim.multipath.MultipathFixtures.box
import org.meshtastic.core.rfsim.multipath.MultipathFixtures.end
import org.meshtastic.core.rfsim.multipath.MultipathFixtures.scene
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DiffuseAndGroundTest {
    private val wall = box("wall", 10.0, -50.0, 30.0, 50.0, 30.0)

    @Test
    fun diffuseScatteringIsStatisticalLowConfidenceAndMatchesSingleTileFormula() {
        // One 1 m × 1 m tile at (10, 0, 0.5): build a 1 m wide, 1 m tall wall segment.
        val tile = box("tile", 10.0, -0.5, 11.0, 0.5, 1.0)
        val cfg = DiffuseConfig(scatteringS = Sourced.assumed(0.4), tileSizeM = 1.0)
        val tx = end(0.0, 0.0, 0.5)
        val rx = end(0.0, 0.0001, 0.5)
        val paths = DiffuseScattering(scene(tile), ALWAYS_CLEAR, cfg).trace(tx, rx, F_HZ, 30.0)
        val p = paths.single().path
        assertEquals(PathType.DIFFUSE_SCATTER, p.type)
        assertTrue(p.statistical)
        assertTrue(p.confidence <= 0.2)
        // Hand calc at normal incidence: Pr = Pt·λ²·S²·|Γ|²·dS / (16π³·r⁴), r = 10 m, Pt = 1 W.
        val lambda = 299_792_458.0 / F_HZ
        val gamma = FresnelReflection.gammaTe(P2040.CONCRETE.complexPermittivity(0.915), 1.0).abs
        val prW = 1.0 * lambda * lambda * 0.16 * gamma * gamma * 1.0 / (16 * PI * PI * PI * 1e4)
        assertEquals(10 * log10(prW * 1e3), p.receivedPowerDbm, 0.05)
    }

    @Test
    fun diffuseIsWeakerThanSpecularFromTheSameLargeWall() {
        val tx = end(0.0, 0.0, 5.0)
        val rx = end(0.0, 40.0, 5.0)
        val spec = ImageSourceReflector(scene(wall), ALWAYS_CLEAR).trace(tx, rx, F_HZ, 0.0).single()
        val diff = DiffuseScattering(scene(wall), ALWAYS_CLEAR).trace(tx, rx, F_HZ, 0.0)
        assertTrue(diff.isNotEmpty())
        assertTrue(diff.all { it.path.receivedPowerDbm < spec.path.receivedPowerDbm })
    }

    @Test
    fun groundReflectionTwoRayGeometry() {
        // ht = hr = 10 m over 100 m: reflected length √(100² + 20²) = 101.98 m, bounce at the midpoint.
        val tx = end(0.0, 0.0, 10.0)
        val rx = end(100.0, 0.0, 10.0)
        val g =
            assertNotNull(
                GroundReflection.trace(scene(), ALWAYS_CLEAR, tx, rx, 0.0, P2040.MEDIUM_DRY_GROUND, F_HZ, 0.0),
            )
        assertEquals(sqrt(100.0 * 100 + 20.0 * 20), g.path.distanceM, 1e-9)
        assertEquals(50.0, g.path.interactionPoints.single().x, 1e-9)
        assertTrue(g.path.reflectionLossDb > 0.0)
        // Not returned when the direct path is blocked (it is only for LOS links).
        val blocker = box("blk", 40.0, -5.0, 45.0, 5.0, 40.0)
        assertNull(
            GroundReflection.trace(scene(blocker), ALWAYS_CLEAR, tx, rx, 0.0, P2040.MEDIUM_DRY_GROUND, F_HZ, 0.0),
        )
    }
}
