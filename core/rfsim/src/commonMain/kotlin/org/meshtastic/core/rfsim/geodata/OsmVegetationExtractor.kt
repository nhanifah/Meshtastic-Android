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

import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.model.DatasetInfo
import org.meshtastic.core.rfsim.model.VegetationArea

/**
 * Vegetation areas from an OSM document. Areas come from closed ways and multipolygon outers; `natural=tree_row` lines
 * are buffered by the crown radius and `natural=tree` nodes become crown discs. [VegetationArea] has no holes, so a
 * multipolygon's inner rings (clearings) are dropped and counted — the canopy is then over-, never under-stated.
 */
internal object OsmVegetationExtractor {
    class Result(val areas: List<VegetationArea>, val unclosed: Int, val holesDropped: Int)

    fun extract(doc: OsmDocument, info: DatasetInfo): Result {
        val out = mutableListOf<VegetationArea>()
        var unclosed = 0
        var holes = 0
        for (n in doc.nodes) {
            val kind = VegetationClassifier.classify(n.tags)
            if (kind == VegetationClassifier.tree) {
                val ring = TreeGeometry.disc(n.point, VegetationClassifier.crownRadiusM(n.tags))
                out += area("node/${n.id}", ring, kind, n.tags, info)
            }
        }
        for (w in doc.ways) {
            val kind = VegetationClassifier.classify(w.tags)
            if (kind == null || isBuildingTagged(w.tags) || w.points.size < 2) continue
            val closed = RingAssembler.isClosed(w.points)
            val ring =
                when {
                    kind.isLine -> TreeGeometry.buffer(w.points, VegetationClassifier.crownRadiusM(w.tags))
                    closed -> w.points.dropLast(1)
                    else -> emptyList<LatLon>().also { unclosed++ }
                }
            if (ring.size >= RingAssembler.MIN_RING_POINTS) out += area("way/${w.id}", ring, kind, w.tags, info)
        }
        for (r in doc.relations) {
            val kind = VegetationClassifier.classify(r.tags)
            if (kind == null || r.tags["type"] != "multipolygon" || isBuildingTagged(r.tags)) continue
            val ways = r.members.filter { it.type == "way" && it.points.isNotEmpty() }
            val outer = RingAssembler.assemble(ways.filter { it.role != "inner" }.map { it.points })
            unclosed += outer.unclosedChains
            holes += ways.count { it.role == "inner" }
            outer.rings.forEachIndexed { k, ring -> out += area("relation/${r.id}#$k", ring, kind, r.tags, info) }
        }
        return Result(out, unclosed, holes)
    }

    private fun area(
        id: String,
        ring: List<LatLon>,
        kind: VegetationClassifier.Kind,
        tags: Map<String, String>,
        info: DatasetInfo,
    ): VegetationArea {
        val (canopyM, source) = VegetationClassifier.canopy(kind, tags)
        return VegetationArea(id, ring, canopyM, source, VegetationClassifier.kindName(kind, tags), info.tag)
    }

    private fun isBuildingTagged(tags: Map<String, String>) = tags["building"].let { it != null && it != "no" }
}
