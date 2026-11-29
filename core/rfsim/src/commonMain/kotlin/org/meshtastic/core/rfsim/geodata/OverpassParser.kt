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
package org.meshtastic.core.rfsim.geodata

import org.meshtastic.core.rfsim.geo.Bounds2
import org.meshtastic.core.rfsim.geo.LocalFrame
import org.meshtastic.core.rfsim.geo.Polygons
import org.meshtastic.core.rfsim.geo.StrTree
import org.meshtastic.core.rfsim.model.Building
import org.meshtastic.core.rfsim.model.DatasetInfo
import org.meshtastic.core.rfsim.model.ValueSource
import org.meshtastic.core.rfsim.model.VegetationArea
import org.meshtastic.core.rfsim.model.WallMaterial
import org.meshtastic.core.rfsim.model.centroid

/** Counts of what the parser could not use, so a sparse scene can be explained rather than trusted. */
data class OverpassStats(
    val buildingOutlines: Int = 0,
    val buildingParts: Int = 0,
    val outlinesReplacedByParts: Int = 0,
    val unclosedRings: Int = 0,
    val incompleteWays: Int = 0,
    val orphanInnerRings: Int = 0,
    val vegetationHolesDropped: Int = 0,
    val rejectedTagValues: Int = 0,
)

/**
 * Buildings and vegetation from one Overpass answer. [materialPriors] holds the distribution for every building whose
 * material is [org.meshtastic.core.rfsim.model.ValueSource.INFERRED], keyed by building id.
 */
data class OverpassResult(
    val buildings: List<Building>,
    val vegetation: List<VegetationArea>,
    val materialPriors: Map<String, Map<WallMaterial, Double>>,
    val dataset: DatasetInfo,
    val stats: OverpassStats,
)

/**
 * Parses Overpass JSON into base [Building]s and [VegetationArea]s.
 *
 * Buildings: ways and `type=multipolygon` relations tagged `building=*` (not `no`) or `building:part=*`. Relation outer
 * and inner members are chained into rings ([RingAssembler]); each outer ring becomes one building (`relation/<id>#k`)
 * with the inner rings it contains as holes. Following OSM Simple 3D Buildings, an outline that contains
 * `building:part`s is replaced by its parts (they carry the per-part heights) when [dropOutlinesWithParts] is set.
 *
 * Heights go through [estimator]; materials through [MaterialInference]. The dataset version is the response's
 * `timestamp_osm_base` (or "unknown" when the response lacks it — it is never invented).
 */
class OverpassParser(
    private val estimator: BuildingHeightEstimator = BuildingHeightEstimator(),
    private val retrievedAtMs: Long? = null,
    private val dropOutlinesWithParts: Boolean = true,
) {
    fun parse(json: String): OverpassResult {
        val doc = OsmJsonReader.read(json)
        val info = GeoDatasets.osm(doc.timestampOsmBase ?: "unknown", retrievedAtMs)
        val acc = Accumulator(info)
        for (w in doc.ways) {
            if (isBuilding(w.tags)) {
                if (RingAssembler.isClosed(w.points)) {
                    acc.addBuilding("way/${w.id}", w.tags, PolygonRings(w.points.dropLast(1), emptyList()))
                } else if (w.points.isNotEmpty()) {
                    acc.unclosed++
                }
            }
        }
        for (r in doc.relations) {
            if (isBuilding(r.tags) && r.tags["type"] == "multipolygon") {
                multipolygon(r, acc).forEachIndexed { k, poly -> acc.addBuilding("relation/${r.id}#$k", r.tags, poly) }
            }
        }
        val veg = OsmVegetationExtractor.extract(doc, info)
        val buildings = if (dropOutlinesWithParts) dropOutlinesWithParts(acc) else acc.buildings
        val stats =
            OverpassStats(
                buildingOutlines = acc.buildings.count { !acc.isPart.getValue(it.id) },
                buildingParts = acc.buildings.count { acc.isPart.getValue(it.id) },
                outlinesReplacedByParts = acc.buildings.size - buildings.size,
                unclosedRings = acc.unclosed + veg.unclosed,
                incompleteWays = doc.incompleteWays,
                orphanInnerRings = acc.orphans,
                vegetationHolesDropped = veg.holesDropped,
                rejectedTagValues = acc.rejected,
            )
        val kept = buildings.map { it.id }.toSet()
        return OverpassResult(buildings, veg.areas, acc.priors.filterKeys { it in kept }, info, stats)
    }

    private fun multipolygon(r: OsmRelation, acc: Accumulator): List<PolygonRings> {
        val ways = r.members.filter { it.type == "way" && it.points.isNotEmpty() }
        val outer = RingAssembler.assemble(ways.filter { it.role != "inner" }.map { it.points })
        val inner = RingAssembler.assemble(ways.filter { it.role == "inner" }.map { it.points })
        acc.unclosed += outer.unclosedChains + inner.unclosedChains
        val (polys, orphans) = RingAssembler.polygons(outer.rings, inner.rings)
        acc.orphans += orphans
        return polys
    }

    /** S3DB: an outline whose area holds at least one part's centroid is represented by its parts instead. */
    private fun dropOutlinesWithParts(acc: Accumulator): List<Building> {
        val parts = acc.buildings.filter { acc.isPart.getValue(it.id) }
        if (parts.isEmpty()) return acc.buildings
        val frame = LocalFrame(acc.buildings.flatMap { it.outer }.centroid())
        val centroids = parts.map { frame.toLocal(it.outer.centroid()).xy }
        val index = StrTree(centroids.map { Bounds2(it.x, it.y, it.x, it.y) to it })
        return acc.buildings.filter { b ->
            if (acc.isPart.getValue(b.id)) {
                true
            } else {
                val ring = b.outer.map { frame.toLocal(it).xy }
                index.query(Bounds2.of(ring)).none { Polygons.contains(ring, it) }
            }
        }
    }

    private fun isBuilding(tags: Map<String, String>): Boolean =
        tags["building"]?.let { it != "no" } == true || tags["building:part"]?.let { it != "no" } == true

    private inner class Accumulator(val info: DatasetInfo) {
        val buildings = mutableListOf<Building>()
        val isPart = mutableMapOf<String, Boolean>()
        val priors = mutableMapOf<String, Map<WallMaterial, Double>>()
        var unclosed = 0
        var orphans = 0
        var rejected = 0

        fun addBuilding(id: String, tags: Map<String, String>, poly: PolygonRings) {
            // S3DB: a part carries building:part and no building tag; "yes" says nothing about the type.
            val part = tags["building:part"] != null && tags["building"].let { it == null || it == "no" }
            val type = (if (part) tags["building:part"] else tags["building"])?.takeUnless { it == "yes" }
            val height = estimator.estimate(HeightTags.fromOsm(tags), type, poly.outer)
            val mat = MaterialInference.estimate(tags, BuildingClass.classify(type))
            rejected += height.rejected.size
            buildings +=
                Building(
                    id = id,
                    outer = poly.outer,
                    holes = poly.holes,
                    heightM = height.heightM,
                    heightSigmaM = height.sigmaM,
                    heightSource = height.source,
                    minHeightM = height.minHeightM,
                    material = mat.material,
                    materialSource = mat.source,
                    buildingType = type,
                    dataset = info.tag,
                )
            isPart[id] = part
            if (mat.source == ValueSource.INFERRED) priors[id] = mat.probabilities
        }
    }
}
