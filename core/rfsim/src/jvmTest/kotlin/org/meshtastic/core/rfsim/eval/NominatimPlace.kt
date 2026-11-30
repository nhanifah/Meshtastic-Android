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
package org.meshtastic.core.rfsim.eval

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.meshtastic.core.rfsim.geo.LatLon

/** The first result of a Nominatim `format=jsonv2` search response (place_rank-sorted by Nominatim itself). */
internal class NominatimPlace(
    val osmType: String,
    val osmId: String,
    val category: String,
    val type: String,
    val displayName: String,
    val position: LatLon,
) {
    companion object {
        @Suppress("ReturnCount")
        fun first(json: String): NominatimPlace? {
            val arr = runCatching { Json.parseToJsonElement(json) as? JsonArray }.getOrNull() ?: return null
            val o = arr.firstOrNull() as? JsonObject ?: return null
            fun s(k: String) = o[k]?.jsonPrimitive?.content.orEmpty()
            val lat = s("lat").toDoubleOrNull()
            val lon = s("lon").toDoubleOrNull()
            return if (lat == null || lon == null) {
                null
            } else {
                NominatimPlace(
                    s("osm_type"),
                    s("osm_id"),
                    s("category"),
                    s("type"),
                    s("display_name"),
                    LatLon(lat, lon),
                )
            }
        }
    }
}
