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
package org.meshtastic.feature.node.metrics

/**
 * LazyColumn keys for a newest-first metrics log, one per sample, built from the sample's time and never its index.
 *
 * An index in the key shifted every key below a new sample arriving at the top, so the list re-created every row
 * instead of inserting one. Time alone is not unique — a resent packet or two sensors reporting in the same second
 * share one — so repeats get an occurrence suffix, counted from the oldest end: a newer sample never renumbers older
 * ones.
 */
internal fun <T> List<T>.timeKeys(time: (T) -> Long): List<String> {
    val occurrences = HashMap<Long, Int>(size)
    val keys = MutableList(size) { "" }
    for (index in indices.reversed()) {
        val sampleTime = time(this[index])
        val occurrence = occurrences[sampleTime] ?: 0
        occurrences[sampleTime] = occurrence + 1
        keys[index] = if (occurrence == 0) "$sampleTime" else "$sampleTime#$occurrence"
    }
    return keys
}
