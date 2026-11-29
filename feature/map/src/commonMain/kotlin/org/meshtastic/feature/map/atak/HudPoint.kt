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
package org.meshtastic.feature.map.atak

import org.meshtastic.core.model.Node

/** A point on the map, for the tactical HUD. */
data class HudPoint(val latitude: Double, val longitude: Double)

/** Our own position for the HUD, or null while the node has no valid fix. */
fun Node?.hudPoint(): HudPoint? = this?.takeIf { it.validPosition != null }?.let { HudPoint(it.latitude, it.longitude) }
