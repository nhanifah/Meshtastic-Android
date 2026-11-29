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
package org.meshtastic.core.repository

import kotlinx.coroutines.flow.StateFlow

/**
 * ATAK mode, inside Meshtastic with no ATAK app: the map drawn the way ATAK draws it (TAK units in team colours, a
 * centre crosshair, MGRS grid references, range and bearing) and, if chosen, our own position sent as a TAK unit. Off
 * by default.
 */
interface AtakModePrefs {
    /** Whether the main map shows ATAK's tactical readouts. */
    val tacticalMap: StateFlow<Boolean>

    fun setTacticalMap(enabled: Boolean)

    /** Whether our position is sent to the mesh as a TAK unit, with the radio's TAK team and role. Costs airtime. */
    val broadcastUnit: StateFlow<Boolean>

    fun setBroadcastUnit(enabled: Boolean)
}
