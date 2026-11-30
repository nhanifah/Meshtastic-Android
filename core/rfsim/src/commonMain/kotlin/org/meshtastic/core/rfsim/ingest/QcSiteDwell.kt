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
package org.meshtastic.core.rfsim.ingest

import org.meshtastic.core.rfsim.geo.Wgs84

/**
 * Flags the records a receiver logged at the transmitter's site, when the session declares it
 * ([StationInfo.startsOrEndsAtTransmitterSite]): the leading run of packet events, in record order, up to the first fix
 * farther than [QcConfig.transmitterSiteRadiusM] from the transmitter, and the trailing run after the last such fix.
 * Packet events without a position inside a run belong to it; TRACK rows are never flagged. Without the declaration or
 * a TX position nothing is flagged: a receiver near the transmitter is otherwise a valid sample.
 */
internal object QcSiteDwell {
    fun run(work: List<QcWork>, config: QcConfig, session: MeasurementSession?) {
        if (session?.receiver?.startsOrEndsAtTransmitterSite != true) return
        val tx = session.transmitter.position ?: return
        val ordered = work.filter { it.m.kind.isPacketEvent }.sortedBy { it.m.recordIndex }
        val away = { w: QcWork -> w.position?.let { Wgs84.inverse(tx, it).distanceM > config.transmitterSiteRadiusM } }
        val first = ordered.indexOfFirst { away(it) == true }
        val last = ordered.indexOfLast { away(it) == true }
        val site = if (first < 0) ordered else ordered.take(first) + ordered.drop(last + 1)
        site.forEach { it.flags += QcFlag.AT_TRANSMITTER_SITE }
    }
}
