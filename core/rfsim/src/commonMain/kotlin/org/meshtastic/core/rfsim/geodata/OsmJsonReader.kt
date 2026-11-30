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

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import org.meshtastic.core.rfsim.geo.LatLon

internal class OsmNode(val id: Long, val tags: Map<String, String>, val point: LatLon)

/** A way; [points] is empty when its geometry could not be resolved (a node missing from the response). */
internal class OsmWay(val id: Long, val tags: Map<String, String>, val points: List<LatLon>)

internal class OsmMember(val type: String, val ref: Long, val role: String, val points: List<LatLon>)

internal class OsmRelation(val id: Long, val tags: Map<String, String>, val members: List<OsmMember>)

internal class OsmDocument(
    val nodes: List<OsmNode>,
    val ways: List<OsmWay>,
    val relations: List<OsmRelation>,
    /** Overpass `osm3s.timestamp_osm_base`: the database state the answer reflects; this is the dataset version. */
    val timestampOsmBase: String?,
    val incompleteWays: Int,
)

/**
 * Reads Overpass API JSON (`[out:json]`). Handles both `out geom` (ways and relation members carry `geometry`) and `out
 * body` followed by the referenced nodes (`(._;>;); out body;`), where geometry is resolved from node ids.
 */
internal object OsmJsonReader {
    private val json = Json { ignoreUnknownKeys = true }

    fun read(text: String): OsmDocument {
        val root = json.parseToJsonElement(text) as? JsonObject ?: throw IllegalArgumentException("not a JSON object")
        val elements = (root["elements"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val nodes = elements.filter { it.str("type") == "node" }.mapNotNull(::node)
        val byId = nodes.associate { it.id to it.point }
        var incomplete = 0
        val ways =
            elements
                .filter { it.str("type") == "way" }
                .map { e ->
                    way(e, byId).also { if (it.points.isEmpty()) incomplete++ }
                }
        val wayGeom = ways.associate { it.id to it.points }
        val relations = elements.filter { it.str("type") == "relation" }.map { relation(it, wayGeom) }
        val stamp = (root["osm3s"] as? JsonObject)?.str("timestamp_osm_base")
        return OsmDocument(nodes, ways, relations, stamp, incomplete)
    }

    private fun node(e: JsonObject): OsmNode? {
        val p = point(e)
        val id = e.lng("id")
        return if (p == null || id == null) null else OsmNode(id, tags(e), p)
    }

    private fun point(o: JsonObject): LatLon? {
        val lat = o.dbl("lat")
        val lon = o.dbl("lon")
        return if (lat == null || lon == null) null else LatLon(lat, lon)
    }

    private fun way(e: JsonObject, nodes: Map<Long, LatLon>): OsmWay {
        val inline = geometry(e["geometry"])
        val points =
            (
                inline
                    ?: (e["nodes"] as? JsonArray)?.let { ids ->
                        val resolved = ids.map { (it as? JsonPrimitive)?.longOrNull?.let(nodes::get) }
                        if (resolved.any { it == null }) emptyList() else resolved.filterNotNull()
                    }
                )
                .orEmpty()
        return OsmWay(e.lng("id") ?: -1, tags(e), points)
    }

    private fun relation(e: JsonObject, ways: Map<Long, List<LatLon>>): OsmRelation {
        val members =
            (e["members"] as? JsonArray).orEmpty().mapNotNull { m ->
                val o = m as? JsonObject ?: return@mapNotNull null
                val type = o.str("type").orEmpty()
                val ref = o.lng("ref") ?: -1
                val pts = geometry(o["geometry"]) ?: if (type == "way") ways[ref].orEmpty() else emptyList()
                OsmMember(type, ref, o.str("role").orEmpty(), pts)
            }
        return OsmRelation(e.lng("id") ?: -1, tags(e), members)
    }

    /** `out geom` geometry; null when absent, empty when any vertex is null (Overpass marks unresolved ones so). */
    private fun geometry(el: JsonElement?): List<LatLon>? {
        val arr = el as? JsonArray ?: return null
        val pts = arr.map { p -> (p as? JsonObject)?.let(::point) }
        return if (pts.any { it == null }) emptyList() else pts.filterNotNull()
    }

    private fun tags(e: JsonObject): Map<String, String> = (e["tags"] as? JsonObject)
        ?.mapNotNull { (k, v) ->
            (v as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull?.let { k to it }
        }
        ?.toMap()
        .orEmpty()

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.dbl(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

    private fun JsonObject.lng(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
}
