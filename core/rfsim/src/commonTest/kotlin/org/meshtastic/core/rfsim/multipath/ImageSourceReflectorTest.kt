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

import org.meshtastic.core.rfsim.geo.RayPoint
import org.meshtastic.core.rfsim.geo.SceneRay
import org.meshtastic.core.rfsim.geo.Vec2
import org.meshtastic.core.rfsim.model.PathType
import org.meshtastic.core.rfsim.multipath.MultipathFixtures.ALWAYS_CLEAR
import org.meshtastic.core.rfsim.multipath.MultipathFixtures.F_HZ
import org.meshtastic.core.rfsim.multipath.MultipathFixtures.box
import org.meshtastic.core.rfsim.multipath.MultipathFixtures.end
import org.meshtastic.core.rfsim.multipath.MultipathFixtures.scene
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ImageSourceReflectorTest {
    // A 20 × 100 m block, west wall on x = 10 (outward normal −x), 30 m tall.
    private val wall = box("wall", 10.0, -50.0, 30.0, 50.0, 30.0)

    @Test
    fun firstOrderGeometryMatchesHandCalculation() {
        // Hand calc: TX (0,0,5) mirrored in x = 10 → (20,0). Line (20,0)→(0,40) crosses x = 10 at t = 0.5 → P =
        // (10,20).
        // Unfolded length √(20² + 40²) = 44.7214 m; departure az atan2(10, 20) = 26.565°; arrival az 153.435°.
        val paths =
            ImageSourceReflector(scene(wall), ALWAYS_CLEAR).trace(end(0.0, 0.0, 5.0), end(0.0, 40.0, 5.0), F_HZ, 0.0)
        assertEquals(1, paths.size)
        val p = paths.single().path
        assertEquals(PathType.REFLECTED_1, p.type)
        assertEquals(sqrt(20.0 * 20 + 40.0 * 40), p.distanceM, 1e-9)
        val pt = p.interactionPoints.single()
        assertEquals(10.0, pt.x, 1e-9)
        assertEquals(20.0, pt.y, 1e-9)
        assertEquals(5.0, pt.z, 1e-9)
        assertEquals(26.56505, p.departureAzimuthDeg, 1e-4)
        assertEquals(153.43495, p.arrivalAzimuthDeg, 1e-4)
        // Pr = 0 dBm − FSPL(44.72 m, 915 MHz) − reflection loss; FSPL = 20·log10(4π·d/λ).
        val lambda = 299_792_458.0 / F_HZ
        assertEquals(20 * log10(4 * PI * p.distanceM / lambda), p.freeSpaceLossDb, 1e-9)
        assertEquals(-p.freeSpaceLossDb - p.reflectionLossDb, p.receivedPowerDbm, 1e-9)
        assertEquals(p.distanceM / 299_792_458.0 * 1e9, p.propagationDelayNs, 1e-9)
    }

    @Test
    fun heightsFollowTheUnfoldedLine() {
        // TX 2 m, RX 12 m: P is halfway along the unfolded line, so 7 m.
        val g =
            ReflectionChain.solve(
                RayPoint(Vec2(0.0, 0.0), 2.0),
                RayPoint(Vec2(0.0, 40.0), 12.0),
                Facades.of(wall).filter {
                    it.normal.x < -0.5
                },
            )
        assertEquals(7.0, g!!.points.single().heightM, 1e-9)
        assertEquals(sqrt(44.72135955 * 44.72135955 + 100.0), g.lengthM, 1e-6)
    }

    @Test
    fun reflectionPointOutsideFacadeIsRejected() {
        // RX at y = 150 puts P at (10, 75): beyond the wall's y ∈ [−50, 50].
        val west = Facades.of(wall).single { it.normal.x < -0.5 }
        assertNull(ReflectionChain.solve(RayPoint(Vec2(0.0, 0.0), 5.0), RayPoint(Vec2(0.0, 150.0), 5.0), listOf(west)))
        val paths =
            ImageSourceReflector(scene(wall), ALWAYS_CLEAR).trace(end(0.0, 0.0, 5.0), end(0.0, 150.0, 5.0), F_HZ, 0.0)
        assertTrue(paths.isEmpty(), "$paths")
    }

    @Test
    fun reflectionAboveTheRoofIsRejected() {
        val low = box("low", 10.0, -50.0, 30.0, 50.0, 3.0)
        val paths =
            ImageSourceReflector(scene(low), ALWAYS_CLEAR).trace(end(0.0, 0.0, 5.0), end(0.0, 40.0, 5.0), F_HZ, 0.0)
        assertTrue(paths.isEmpty())
    }

    @Test
    fun blockedReflectionIsRejected() {
        // A tower on the TX→P leg (the leg passes (5, 10)).
        val tower = box("tower", 4.0, 9.0, 6.0, 11.0, 30.0)
        val paths =
            ImageSourceReflector(scene(wall, tower), ALWAYS_CLEAR)
                .trace(end(0.0, 0.0, 5.0), end(0.0, 40.0, 5.0), F_HZ, 0.0)
        assertTrue(paths.none { "wall" in it.buildingIds }, "$paths")
        // Terrain blocking is honoured too.
        val terrainBlocked =
            ImageSourceReflector(scene(wall), { _, _ -> false })
                .trace(end(0.0, 0.0, 5.0), end(0.0, 40.0, 5.0), F_HZ, 0.0)
        assertTrue(terrainBlocked.isEmpty())
    }

    @Test
    fun endpointBehindTheWallIsRejected() {
        val west = Facades.of(wall).single { it.normal.x < -0.5 }
        // RX inside the building footprint: on the inner side of the west wall.
        assertNull(ReflectionChain.solve(RayPoint(Vec2(0.0, 0.0), 5.0), RayPoint(Vec2(15.0, 20.0), 5.0), listOf(west)))
    }

    @Test
    fun secondOrderStreetCanyonMatchesImages() {
        // Walls at x = 10 (facing −x) and x = −10 (facing +x). TX (0,0) → image in x=10: (20,0) → in x=−10: (−40,0).
        // Unfolded length to RX (0,100): √(40² + 100²) = 107.703 m.
        val east = box("east", 10.0, -200.0, 20.0, 200.0, 30.0)
        val westB = box("west", -20.0, -200.0, -10.0, 200.0, 30.0)
        val tracer = ImageSourceReflector(scene(east, westB), ALWAYS_CLEAR, ReflectorConfig(highAccuracy = true))
        val paths = tracer.trace(end(0.0, 0.0, 5.0), end(0.0, 100.0, 5.0), F_HZ, 0.0)
        val second = paths.filter { it.path.type == PathType.REFLECTED_2 }
        assertTrue(second.any { abs(it.path.distanceM - sqrt(40.0 * 40 + 100.0 * 100)) < 1e-6 }, "$second")
        assertEquals(2, paths.count { it.path.type == PathType.REFLECTED_1 })
        // Without the flag only first order.
        val fast =
            ImageSourceReflector(scene(east, westB), ALWAYS_CLEAR)
                .trace(end(0.0, 0.0, 5.0), end(0.0, 100.0, 5.0), F_HZ, 0.0)
        assertTrue(fast.all { it.path.type == PathType.REFLECTED_1 })
    }

    @Test
    fun randomScenesNeverReturnGeometricallyInvalidRays() {
        val rng = Random(42)
        var checked = 0
        var secondOrder = 0
        repeat(60) { trial ->
            val buildings =
                (0 until 25).map { i ->
                    val x = rng.nextDouble(-300.0, 300.0)
                    val y = rng.nextDouble(-300.0, 300.0)
                    box(
                        "b$trial-$i",
                        x,
                        y,
                        x + rng.nextDouble(5.0, 40.0),
                        y + rng.nextDouble(5.0, 40.0),
                        rng.nextDouble(3.0, 40.0),
                    )
                }
            val sc = scene(*buildings.toTypedArray())
            val tx = end(rng.nextDouble(-300.0, 300.0), rng.nextDouble(-300.0, 300.0), rng.nextDouble(1.5, 20.0))
            val rx = end(rng.nextDouble(-300.0, 300.0), rng.nextDouble(-300.0, 300.0), rng.nextDouble(1.5, 20.0))
            val paths =
                ImageSourceReflector(sc, ALWAYS_CLEAR, ReflectorConfig(highAccuracy = true)).trace(tx, rx, F_HZ, 0.0)
            paths.forEach { assertValid(sc, tx, rx, it) }
            checked += paths.size
            secondOrder += paths.count { it.path.type == PathType.REFLECTED_2 }
        }
        // The property must not hold vacuously.
        assertTrue(checked > 20 && secondOrder > 0, "checked $checked rays, $secondOrder second-order")
    }

    private fun assertValid(
        sc: org.meshtastic.core.rfsim.model.Scene,
        tx: LinkEndpoint,
        rx: LinkEndpoint,
        t: TracedPath,
    ) {
        val pts = t.path.interactionPoints.map { RayPoint(Vec2(it.x, it.y), it.z) }
        val seq = listOf(tx.position) + pts + rx.position
        var length = 0.0
        pts.forEachIndexed { i, p ->
            val b = sc.buildings.single { it.source.id == t.buildingIds[i] }
            val f = Facades.of(b).minBy { abs(it.signedDistance(p.xy)) }
            assertTrue(abs(f.signedDistance(p.xy)) < 1e-6, "P on wall plane")
            val u = (p.xy - f.a).dot(f.b - f.a) / (f.lengthM * f.lengthM)
            assertTrue(u in -1e-9..1 + 1e-9, "P inside facade segment")
            assertTrue(p.heightM in b.baseM..b.roofM, "P between base and roof")
            // Law of reflection: equal angles to the normal on both sides.
            val inc = (p.xy - seq[i].xy)
            val out = (seq[i + 2].xy - p.xy)
            val cosIn = -(inc dot f.normal) / inc.length
            val cosOut = (out dot f.normal) / out.length
            assertEquals(cosIn, cosOut, 1e-6)
            assertTrue(f.signedDistance(seq[i].xy) > 0 && f.signedDistance(seq[i + 2].xy) > 0, "outward side")
        }
        val nudged = pts.mapIndexed { i, p ->
            val b = sc.buildings.single { it.source.id == t.buildingIds[i] }
            val f = Facades.of(b).minBy { abs(it.signedDistance(p.xy)) }
            RayPoint(p.xy + f.normal * 0.05, p.heightM)
        }
        (listOf(tx.position) + nudged + rx.position).zipWithNext().forEach { (a, b) ->
            assertTrue(SceneRay.crossings(sc, a, b).isEmpty(), "leg clear")
        }
        seq.zipWithNext().forEach { (a, b) -> length += a.vectorTo(b).length }
        assertEquals(length, t.path.distanceM, 1e-6)
    }
}
