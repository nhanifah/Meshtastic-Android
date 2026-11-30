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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import okio.ByteString.Companion.encodeUtf8
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.model.Building
import org.meshtastic.core.rfsim.model.DatasetInfo
import org.meshtastic.core.rfsim.model.ValueSource
import org.meshtastic.core.rfsim.model.WallMaterial

/**
 * One Microsoft ML footprint. [heightM] and [confidence] are null where the file says -1 (unknown). [id] is derived
 * from the geometry (the dataset ships no ids), so the same footprint keeps its id across re-downloads.
 */
data class MsFootprint(
    val id: String,
    val outer: List<LatLon>,
    val holes: List<List<LatLon>>,
    val heightM: Double?,
    val confidence: Double?,
)

/**
 * Microsoft Global ML Building Footprints (GeoJSON `FeatureCollection`, a single `Feature`, or the line-delimited
 * `.geojsonl` the dataset is distributed as). Geometry is `Polygon` or `MultiPolygon` in [lon, lat]; properties
 * `height` (m, -1 unknown) and `confidence` (0–1, -1 unknown).
 *
 * The ML height enters the height estimator as an external dataset. Its σ is max([heightMinSigmaM],
 * [heightRelativeSigma]·h): an assumption the caller should replace with the regional accuracy the dataset publishes.
 */
class MsFootprintParser(private val heightRelativeSigma: Double = 0.25, private val heightMinSigmaM: Double = 2.0) {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(text: String): List<MsFootprint> {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val lineDelimited = lines.size > 1 && lines.all { it.startsWith("{") && it.endsWith("}") }
        val docs =
            if (lineDelimited) lines.map(json::parseToJsonElement) else listOf(json.parseToJsonElement(text.trim()))
        return docs.flatMap(::features).flatMap(::footprints)
    }

    /** Footprints as base buildings; footprint-only data carries no type and no material. */
    fun toBuildings(
        footprints: List<MsFootprint>,
        estimator: BuildingHeightEstimator,
        info: DatasetInfo,
    ): List<Building> = footprints.map { f ->
        val ext = f.heightM?.let { ExternalHeight(it, maxOf(heightMinSigmaM, heightRelativeSigma * it), info.name) }
        val h = estimator.estimate(HeightTags(), null, f.outer, ext)
        Building(
            id = f.id,
            outer = f.outer,
            holes = f.holes,
            heightM = h.heightM,
            heightSigmaM = h.sigmaM,
            heightSource = h.source,
            material = WallMaterial.UNKNOWN,
            materialSource = ValueSource.UNKNOWN,
            dataset = info.tag,
        )
    }

    private fun features(doc: JsonElement): List<JsonObject> {
        val o = doc as? JsonObject ?: return emptyList()
        return when (o.str("type")) {
            "FeatureCollection" -> (o["features"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            "Feature" -> listOf(o)
            else -> emptyList()
        }
    }

    private fun footprints(feature: JsonObject): List<MsFootprint> {
        val geom = feature["geometry"] as? JsonObject
        val coords = geom?.get("coordinates") as? JsonArray
        val polygons =
            when (geom?.str("type")) {
                "Polygon" -> listOfNotNull(coords)
                "MultiPolygon" -> coords.orEmpty().mapNotNull { it as? JsonArray }
                else -> emptyList()
            }
        val props = feature["properties"] as? JsonObject
        val height = props?.num("height")?.takeIf { it >= 0.0 }
        val confidence = props?.num("confidence")?.takeIf { it in 0.0..1.0 }
        return polygons.mapNotNull { poly ->
            val rings = poly.mapNotNull { r -> ring(r)?.takeIf { it.size >= RingAssembler.MIN_RING_POINTS } }
            rings.firstOrNull()?.let { outer ->
                MsFootprint(geometryId(outer), outer, rings.drop(1), height, confidence)
            }
        }
    }

    private fun ring(el: JsonElement): List<LatLon>? {
        val pts =
            (el as? JsonArray)?.map { p ->
                val a = p as? JsonArray
                val lon = (a?.getOrNull(0) as? JsonPrimitive)?.doubleOrNull
                val lat = (a?.getOrNull(1) as? JsonPrimitive)?.doubleOrNull
                if (lon == null || lat == null) null else LatLon(lat, lon)
            }
        return pts?.takeIf { l -> l.all { it != null } }?.filterNotNull()?.let(RingAssembler::openRing)
    }

    private fun geometryId(outer: List<LatLon>): String = "ms:" +
        outer.joinToString(";") { "${it.latitude},${it.longitude}" }.encodeUtf8().sha256().hex().take(ID_HEX_CHARS)

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.num(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

    private companion object {
        /** 64 bits of the geometry hash: collisions are negligible at dataset scale (~1.4 billion footprints). */
        const val ID_HEX_CHARS = 16
    }
}
