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
package org.meshtastic.feature.rangetest.survey

/** How a node reaches us, which decides whether it can serve as a survey beacon. */
enum class BeaconLink {
    /** Heard straight over our radio: its packets carry its own RSSI and SNR. */
    DIRECT,

    /** Heard through relays: RSSI and SNR describe the last relay, not this node. */
    RELAYED,

    /** Heard over the internet (MQTT): no radio reading at all. */
    MQTT,
}

/** One row of the beacon picker. */
data class BeaconCandidate(
    val num: Int,
    val name: String,
    val shortName: String,
    val lastHeardSec: Int,
    val snr: Float?,
    val rssi: Int?,
    val hopsAway: Int,
    val link: BeaconLink,
    val isFavorite: Boolean,
    /** We heard it send Range Test beacons while this screen was open: the ideal survey beacon. */
    val sendsBeacons: Boolean,
) {
    /** Node id as shown elsewhere in the app, e.g. `!a1b2c3d4`. */
    val id: String
        get() = "!" + num.toUInt().toString(HEX_RADIX).padStart(NODE_ID_DIGITS, '0')

    val usable: Boolean
        get() = link == BeaconLink.DIRECT

    fun matches(query: String): Boolean {
        val q = query.trim().removePrefix("!")
        return q.isEmpty() ||
            name.contains(q, ignoreCase = true) ||
            shortName.contains(q, ignoreCase = true) ||
            id.contains(q, ignoreCase = true)
    }

    private companion object {
        const val HEX_RADIX = 16
        const val NODE_ID_DIGITS = 8
    }
}

/** What the picker shows for the current search: the rows, and how many matches the "direct only" filter hides. */
data class BeaconPickerList(val rows: List<BeaconCandidate>, val hiddenMatches: Int)

object BeaconCandidates {
    /**
     * How a node reaches us. MQTT wins over the hop count, because a node heard both ways reports the MQTT path last;
     * an unknown hop count (-1, old firmware) counts as relayed, so it is never offered as a sure beacon.
     */
    fun link(viaMqtt: Boolean, hopsAway: Int): BeaconLink = when {
        viaMqtt -> BeaconLink.MQTT
        hopsAway == 0 -> BeaconLink.DIRECT
        else -> BeaconLink.RELAYED
    }

    /**
     * Filters [all] by [query] and, unless [showAll], to direct nodes only. Order: nodes sending Range Test beacons,
     * then favourites, then direct before relayed before MQTT, then most recently heard.
     */
    fun pick(all: List<BeaconCandidate>, query: String, showAll: Boolean): BeaconPickerList {
        val matching = all.filter { it.matches(query) }
        val shown = if (showAll) matching else matching.filter { it.usable }
        val order =
            compareByDescending<BeaconCandidate> { it.sendsBeacons }
                .thenByDescending { it.isFavorite }
                .thenBy { it.link.ordinal }
                .thenByDescending { it.lastHeardSec }
        return BeaconPickerList(shown.sortedWith(order), hiddenMatches = matching.size - shown.size)
    }
}
