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

import org.meshtastic.core.rfsim.model.ValueSource
import org.meshtastic.core.rfsim.model.WallMaterial

/** A wall material with its provenance; [probabilities] is the distribution it was taken from (mode = [material]). */
data class MaterialEstimate(
    val material: WallMaterial,
    val source: ValueSource,
    val probabilities: Map<WallMaterial, Double>,
)

/**
 * Wall material: `facade:material` (what the wave meets first), then `building:material`, else a per-class prior
 * distribution marked [ValueSource.INFERRED], else [WallMaterial.UNKNOWN]. OSM tags are crowd-mapped, so they come out
 * as [ValueSource.USER_PROVIDED], not measured.
 *
 * Tag values without an ITU-R P.2040 counterpart (stone, plaster render, sandstone, ...) map to nothing and fall
 * through to the prior rather than being forced onto a wrong material. The class priors are engineering assumptions,
 * region-agnostic and deliberately spread; they exist so the multipath model can sample materials instead of using one
 * material everywhere.
 */
object MaterialInference {
    private val tagMap =
        mapOf(
            "concrete" to WallMaterial.CONCRETE,
            "cement_block" to WallMaterial.CONCRETE,
            "reinforced_concrete" to WallMaterial.REINFORCED_CONCRETE,
            "brick" to WallMaterial.BRICK,
            "glass" to WallMaterial.GLASS,
            "mirror" to WallMaterial.METAL_COATED_GLASS,
            "metal" to WallMaterial.METAL,
            "steel" to WallMaterial.METAL,
            "metal_plates" to WallMaterial.METAL,
            "wood" to WallMaterial.WOOD,
            "timber_framing" to WallMaterial.WOOD,
            "plasterboard" to WallMaterial.PLASTERBOARD,
        )

    /** The P.2040 material for an OSM material value, or null when there is no faithful mapping. */
    fun fromTag(value: String?): WallMaterial? = value?.trim()?.lowercase()?.let { tagMap[it] }

    fun estimate(tags: Map<String, String>, cls: BuildingClass): MaterialEstimate {
        val tagged = fromTag(tags["facade:material"]) ?: fromTag(tags["building:material"])
        if (tagged != null) return MaterialEstimate(tagged, ValueSource.USER_PROVIDED, mapOf(tagged to 1.0))
        val prior = prior(cls)
        return if (prior.isEmpty()) {
            MaterialEstimate(WallMaterial.UNKNOWN, ValueSource.UNKNOWN, emptyMap())
        } else {
            MaterialEstimate(prior.maxBy { it.value }.key, ValueSource.INFERRED, prior)
        }
    }

    /** Per-class prior; empty for [BuildingClass.UNKNOWN] (no basis for any guess). Each sums to 1. */
    fun prior(cls: BuildingClass): Map<WallMaterial, Double> = when (cls) {
        BuildingClass.DETACHED_HOUSE ->
            mapOf(WallMaterial.BRICK to 0.4, WallMaterial.CONCRETE to 0.3, WallMaterial.WOOD to 0.3)

        BuildingClass.RESIDENTIAL_MULTI ->
            mapOf(WallMaterial.REINFORCED_CONCRETE to 0.5, WallMaterial.CONCRETE to 0.2, WallMaterial.BRICK to 0.3)

        BuildingClass.COMMERCIAL_OFFICE ->
            mapOf(
                WallMaterial.REINFORCED_CONCRETE to 0.4,
                WallMaterial.GLASS to 0.3,
                WallMaterial.METAL_COATED_GLASS to 0.3,
            )

        BuildingClass.RETAIL ->
            mapOf(WallMaterial.CONCRETE to 0.5, WallMaterial.BRICK to 0.2, WallMaterial.GLASS to 0.3)

        BuildingClass.INDUSTRIAL,
        BuildingClass.AGRICULTURAL,
        ->
            mapOf(WallMaterial.METAL to 0.5, WallMaterial.CONCRETE to 0.4, WallMaterial.WOOD to 0.1)

        BuildingClass.MINOR ->
            mapOf(WallMaterial.WOOD to 0.4, WallMaterial.METAL to 0.3, WallMaterial.CONCRETE to 0.3)

        BuildingClass.RELIGIOUS -> mapOf(WallMaterial.BRICK to 0.6, WallMaterial.CONCRETE to 0.4)

        BuildingClass.CIVIC ->
            mapOf(WallMaterial.REINFORCED_CONCRETE to 0.5, WallMaterial.BRICK to 0.3, WallMaterial.GLASS to 0.2)

        BuildingClass.UNKNOWN -> emptyMap()
    }
}
