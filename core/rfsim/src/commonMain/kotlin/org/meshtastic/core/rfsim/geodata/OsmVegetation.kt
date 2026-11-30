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

package org.meshtastic.core.rfsim.geodata

import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.LocalFrame
import org.meshtastic.core.rfsim.geo.Vec2
import org.meshtastic.core.rfsim.geo.Vec3
import org.meshtastic.core.rfsim.model.ValueSource
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Which OSM features are vegetation, and their canopy height. Tagged `height` wins (USER_PROVIDED); otherwise the
 * per-kind default below is used and marked [ValueSource.DEFAULT_ASSUMPTION]. The defaults are engineering assumptions
 * (temperate/tropical mixed stands ~15 m, scrub ~2 m, single urban trees ~8 m), not measurements; a canopy-height
 * product (e.g. a GEDI-derived raster) should replace them when available.
 *
 * `leisure=park` is vegetation only when it carries tree evidence (`leaf_type`, `leaf_cycle`, `trees`, `wood`): most
 * parks are lawns, and treating every park as forest would invent foliage loss.
 */
internal object VegetationClassifier {
    data class Kind(val base: String, val defaultCanopyM: Double, val isLine: Boolean = false)

    private val forest = Kind("forest", 15.0)
    private val wood = Kind("wood", 15.0)
    private val scrub = Kind("scrub", 2.0)
    private val park = Kind("park_trees", 10.0)
    private val treeRow = Kind("tree_row", 10.0, isLine = true)
    val tree = Kind("tree", 8.0)

    /** Default crown radius for `natural=tree` / `tree_row` without `diameter_crown`, meters (assumption). */
    const val DEFAULT_CROWN_RADIUS_M = 3.0

    private val treeEvidence = listOf("leaf_type", "leaf_cycle", "trees", "wood")

    fun classify(tags: Map<String, String>): Kind? = when {
        tags["natural"] == "wood" -> wood
        tags["landuse"] == "forest" -> forest
        tags["natural"] == "scrub" -> scrub
        tags["natural"] == "tree_row" -> treeRow
        tags["natural"] == "tree" -> tree
        tags["leisure"] == "park" && treeEvidence.any { it in tags } -> park
        else -> null
    }

    /** `kind` string stored on the area: base plus leaf type, e.g. `forest:needleleaved`. */
    fun kindName(kind: Kind, tags: Map<String, String>): String =
        tags["leaf_type"]?.let { "${kind.base}:$it" } ?: kind.base

    fun canopy(kind: Kind, tags: Map<String, String>): Pair<Double, ValueSource> =
        LengthParser.parseMeters(tags["height"])?.let { it to ValueSource.USER_PROVIDED }
            ?: (kind.defaultCanopyM to ValueSource.DEFAULT_ASSUMPTION)

    fun crownRadiusM(tags: Map<String, String>): Double =
        LengthParser.parseMeters(tags["diameter_crown"])?.div(2) ?: DEFAULT_CROWN_RADIUS_M
}

/** Polygons for point and line vegetation, built in a local ENU frame so radii are true meters. */
internal object TreeGeometry {
    /** A regular [sides]-gon of radius [radiusM] around [center]. */
    fun disc(center: LatLon, radiusM: Double, sides: Int = 12): List<LatLon> {
        val f = LocalFrame(center)
        return (0 until sides).map { i ->
            val a = 2 * PI * i / sides
            f.toGeo(Vec3(radiusM * cos(a), radiusM * sin(a), 0.0)).first
        }
    }

    /**
     * Flat-capped buffer of half-width [radiusM] around a polyline: left offsets forward, right offsets back, with
     * mitre joins limited to 2·radius so sharp corners do not spike. Valid for the simple, gently curving lines tree
     * rows are.
     */
    fun buffer(line: List<LatLon>, radiusM: Double): List<LatLon> {
        if (line.size < 2) return emptyList()
        val f = LocalFrame(line[0])
        val pts = line.map { f.toLocal(it).xy }
        val normals = pts.indices.map { i -> vertexNormal(pts, i, radiusM) }
        val left = pts.indices.map { pts[it] + normals[it] }
        val right = pts.indices.reversed().map { pts[it] - normals[it] }
        return (left + right).map { f.toGeo(Vec3(it.x, it.y, 0.0)).first }
    }

    private fun vertexNormal(pts: List<Vec2>, i: Int, r: Double): Vec2 {
        val prev = if (i > 0) unitNormal(pts[i - 1], pts[i]) else null
        val next = if (i < pts.size - 1) unitNormal(pts[i], pts[i + 1]) else null
        val n =
            when {
                prev != null && next != null -> (prev + next).let { s -> s * (1 / s.length.coerceAtLeast(1e-9)) }
                else -> prev ?: next ?: Vec2(0.0, 0.0)
            }
        // Mitre length r / cos(θ/2), where cos(θ/2) = n · segment normal; capped at 2r.
        val cosHalf = (prev ?: n).dot(n).coerceAtLeast(0.5)
        return n * (r / cosHalf)
    }

    private fun unitNormal(a: Vec2, b: Vec2): Vec2? {
        val d = b - a
        val len = d.length
        return if (len == 0.0) null else Vec2(-d.y / len, d.x / len)
    }
}
