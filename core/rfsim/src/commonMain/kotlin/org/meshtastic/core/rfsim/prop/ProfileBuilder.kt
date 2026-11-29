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

package org.meshtastic.core.rfsim.prop

import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.Polygons
import org.meshtastic.core.rfsim.geo.Vec2
import org.meshtastic.core.rfsim.model.LocalBuilding
import org.meshtastic.core.rfsim.model.Scene
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/** Sampling controls for [ProfileBuilder]. */
data class ProfileSampling(
    /** Base terrain step, meters; null = the DEM resolution ([DEFAULT_STEP_M] when the dataset does not say). */
    val stepM: Double? = null,
    val maxSamples: Int = 2_000,
    /** An interval whose two ends differ by more than this (m) is bisected (up to [maxRefineDepth] times). */
    val refineDeltaM: Double = 5.0,
    val maxRefineDepth: Int = 2,
) {
    companion object {
        const val DEFAULT_STEP_M = 30.0
        const val MIN_SEGMENTS = 8
    }
}

/** What the profile needs to know about the two ends. */
internal data class ProfileEnds(
    val tx: LatLon,
    val rx: LatLon,
    val txXY: Vec2,
    val rxXY: Vec2,
    val txGroundM: Double,
    val rxGroundM: Double,
    val lengthM: Double,
)

/**
 * Builds a [SurfaceProfile]: terrain at an adaptive step (DEM resolution, bisected where the ground changes fast), then
 * the exact footprint crossings of every building the R-tree returns for the segment ([Polygons.segmentCrossings]),
 * each becoming a wall foot + wall top pair at the same distance. Sample positions interpolate latitude/longitude
 * linearly between the ends (sub-meter from the geodesic at scene scale).
 */
internal class ProfileBuilder(private val scene: Scene, private val sampling: ProfileSampling) {
    fun build(
        ends: ProfileEnds,
        txAntennaM: Double,
        rxAntennaM: Double,
        excluded: Set<LocalBuilding>,
        includeBuildings: Boolean,
        kFactor: Double,
        wavelengthM: Double,
    ): SurfaceProfile {
        val t = Doubles()
        val h = Doubles()
        val gaps = terrain(ends, t, h)
        val buildings = if (includeBuildings) buildingsOnPath(ends, excluded) else emptyList()
        val events = edgeEvents(ends, buildings)
        val walls = wallPoints(events)
        val n = t.size + walls.size
        val d = DoubleArray(n)
        val ter = DoubleArray(n)
        val sur = DoubleArray(n)
        val idx = IntArray(n) { -1 }
        merge(ends, t, h, walls, buildings, d, ter, sur, idx)
        markInteriors(events, buildings, d, ends.lengthM, sur, idx)
        val geometry = ProfileGeometry(txAntennaM, rxAntennaM, ends.txXY, ends.rxXY, kFactor, wavelengthM, gaps)
        return SurfaceProfile(d, ter, sur, idx, buildings, geometry)
    }

    /** Coarse uniform samples, bisected where needed; DEM gaps interpolated. Returns the gap count. */
    private fun terrain(ends: ProfileEnds, t: Doubles, h: Doubles): Int {
        val step = sampling.stepM ?: scene.terrain.info.resolutionM ?: ProfileSampling.DEFAULT_STEP_M
        val segs = ceil(ends.lengthM / step).toInt().coerceIn(ProfileSampling.MIN_SEGMENTS, sampling.maxSamples - 1)
        var prevT = 0.0
        var prevH = ends.txGroundM
        t.add(0.0)
        h.add(prevH)
        for (i in 1..segs) {
            val ti = i.toDouble() / segs
            val hi = if (i == segs) ends.rxGroundM else elevation(ends, ti)
            refine(ends, prevT, prevH, ti, hi, sampling.maxRefineDepth, t, h)
            t.add(ti)
            h.add(hi)
            prevT = ti
            prevH = hi
        }
        return fillGaps(h)
    }

    private fun refine(
        ends: ProfileEnds,
        t0: Double,
        h0: Double,
        t1: Double,
        h1: Double,
        depth: Int,
        t: Doubles,
        h: Doubles,
    ) {
        val steep = !h0.isNaN() && !h1.isNaN() && abs(h1 - h0) > sampling.refineDeltaM
        if (depth <= 0 || !steep || t.size >= sampling.maxSamples) return
        val tm = (t0 + t1) / 2
        val hm = elevation(ends, tm)
        refine(ends, t0, h0, tm, hm, depth - 1, t, h)
        t.add(tm)
        h.add(hm)
        refine(ends, tm, hm, t1, h1, depth - 1, t, h)
    }

    private fun elevation(ends: ProfileEnds, t: Double): Double {
        val p =
            LatLon(
                ends.tx.latitude + t * (ends.rx.latitude - ends.tx.latitude),
                ends.tx.longitude + t * (ends.rx.longitude - ends.tx.longitude),
            )
        return scene.terrain.elevationM(p) ?: Double.NaN
    }

    private fun buildingsOnPath(ends: ProfileEnds, excluded: Set<LocalBuilding>): List<LocalBuilding> =
        scene.buildingIndex.querySegment(ends.txXY, ends.rxXY).filter { it !in excluded }

    /**
     * Flattened (t0, t1, buildingIndex) triples of the planar footprint intervals of each building, as a DoubleArray of
     * length 3·k; an interval starting at 0 or ending at 1 means a terminal stands inside the footprint (above it).
     */
    private fun edgeEvents(ends: ProfileEnds, buildings: List<LocalBuilding>): DoubleArray {
        val out = Doubles()
        buildings.forEachIndexed { bi, b ->
            val iv = footprintIntervals(b.ring, ends.txXY, ends.rxXY)
            for (k in iv.indices step 2) {
                out.add(iv[k])
                out.add(iv[k + 1])
                out.add(bi.toDouble())
            }
        }
        return out.toArray()
    }

    /** Wall points (t, isTop, building): foot→top at an entry, top→foot at an exit; none at a terminal inside. */
    private fun wallPoints(events: DoubleArray): List<Triple<Double, Boolean, Int>> {
        val walls = ArrayList<Triple<Double, Boolean, Int>>()
        for (k in events.indices step 3) {
            val bi = events[k + 2].toInt()
            if (events[k] > 0.0) walls += listOf(Triple(events[k], false, bi), Triple(events[k], true, bi))
            if (events[k + 1] < 1.0) walls += listOf(Triple(events[k + 1], true, bi), Triple(events[k + 1], false, bi))
        }
        walls.sortBy { it.first } // stable sort keeps each foot/top pair in order
        return walls
    }

    /** Merges terrain samples with the wall points, in distance order; wall feet take the interpolated terrain. */
    private fun merge(
        ends: ProfileEnds,
        t: Doubles,
        h: Doubles,
        walls: List<Triple<Double, Boolean, Int>>,
        buildings: List<LocalBuilding>,
        d: DoubleArray,
        ter: DoubleArray,
        sur: DoubleArray,
        idx: IntArray,
    ) {
        var i = 0
        var j = 0
        var o = 0
        while (o < d.size && (i < t.size || j < walls.size)) {
            if (j >= walls.size || (i < t.size && t[i] <= walls[j].first)) {
                d[o] = t[i] * ends.lengthM
                ter[o] = h[i]
                sur[o] = h[i]
                i++
            } else {
                val (tw, top, bi) = walls[j]
                val g = interpolate(t, h, tw)
                d[o] = tw * ends.lengthM
                ter[o] = g
                sur[o] = if (top) max(g, buildings[bi].roofM) else g
                if (top) idx[o] = bi
                j++
            }
            o++
        }
    }

    /** Samples strictly inside a footprint interval lie on that roof (the highest roof where buildings overlap). */
    private fun markInteriors(
        events: DoubleArray,
        buildings: List<LocalBuilding>,
        d: DoubleArray,
        lengthM: Double,
        sur: DoubleArray,
        idx: IntArray,
    ) {
        for (k in events.indices step 3) {
            val d0 = events[k] * lengthM
            val d1 = events[k + 1] * lengthM
            val b = buildings[events[k + 2].toInt()]
            val first = if (events[k] == 0.0) 0 else 1
            val last = if (events[k + 1] == 1.0) d.size - 1 else d.size - 2
            for (s in first..last) {
                val inside = s == 0 || s == d.size - 1 || (d[s] > d0 && d[s] < d1)
                if (inside && b.roofM > sur[s]) {
                    sur[s] = b.roofM
                    idx[s] = events[k + 2].toInt()
                }
            }
        }
    }

    /** Linear interpolation of the terrain samples at fraction [tq]. */
    private fun interpolate(t: Doubles, h: Doubles, tq: Double): Double {
        var j = 1
        while (j < t.size - 1 && t[j] < tq) j++
        val t0 = t[j - 1]
        val t1 = t[j]
        return if (t1 == t0) h[j] else h[j - 1] + (h[j] - h[j - 1]) * (tq - t0) / (t1 - t0)
    }
}

/**
 * Planar parameter intervals [t0, t1, t0', t1', ...] where segment a→b is inside [ring] (even-odd), from the exact edge
 * crossings of [Polygons.segmentCrossings].
 */
internal fun footprintIntervals(ring: List<Vec2>, a: Vec2, b: Vec2): DoubleArray {
    val ts = Polygons.segmentCrossings(ring, a, b)
    val startsInside = Polygons.contains(ring, a)
    val edges = Doubles()
    if (startsInside) edges.add(0.0)
    for (x in ts) edges.add(x)
    if (edges.size % 2 == 1) edges.add(1.0)
    return edges.toArray()
}

/** Replaces NaN (no DEM data) by linear interpolation between the nearest valid samples; returns how many. */
private fun fillGaps(h: Doubles): Int {
    var gaps = 0
    var last = 0
    for (i in 1 until h.size) {
        if (h[i].isNaN()) {
            gaps++
        } else {
            for (g in last + 1 until i) h[g] = h[last] + (h[i] - h[last]) * (g - last) / (i - last)
            last = i
        }
    }
    return gaps
}

/** Minimal growable primitive double list (no boxing in the sampling loops). */
internal class Doubles(capacity: Int = 64) {
    private var a = DoubleArray(capacity)
    var size = 0
        private set

    fun add(x: Double) {
        if (size == a.size) a = a.copyOf(a.size * 2)
        a[size++] = x
    }

    operator fun get(i: Int) = a[i]

    operator fun set(i: Int, x: Double) {
        a[i] = x
    }

    fun toArray(): DoubleArray = a.copyOf(size)
}
