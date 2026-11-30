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

import okio.Buffer
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.model.ValueSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RangeTestKmlTest {
    /** Same shape as `RangeTestExport.writeKml`. */
    private val kml =
        """<?xml version="1.0" encoding="UTF-8"?>
<kml xmlns="http://www.opengis.net/kml/2.2"><Document>
<name>Range test – Tower &amp; Co</name>
<Style id="MISSED"><IconStyle><color>ff424242</color></IconStyle></Style>
<Placemark><name>Tower &amp; Co</name><Point><coordinates>106.8,-6.2</coordinates></Point></Placemark>
<Placemark><name>Route</name><LineString><tessellate>1</tessellate><coordinates>106.801,-6.2 106.802,-6.2 106.803,-6.2</coordinates></LineString></Placemark>
<Placemark><name>seq 5 snr 6.5 rssi -64 hops ?</name><styleUrl>#STRONG</styleUrl><Point><coordinates>106.801,-6.2</coordinates></Point></Placemark>
<Placemark><name>missed seq 6</name><styleUrl>#MISSED</styleUrl><Point><coordinates>106.802,-6.2</coordinates></Point></Placemark>
<Placemark><name>seq 7 snr -9.25 rssi -113 hops 1</name><styleUrl>#WEAK</styleUrl><Point><coordinates>106.803,-6.2</coordinates></Point></Placemark>
<Placemark><name>mystery</name><Point><coordinates>106.803,-6.2</coordinates></Point></Placemark>
</Document></kml>
"""

    private fun parsed() = RangeTestKml.read(Buffer().writeUtf8(kml))

    @Test
    fun readsTargetRouteAndBeacons() {
        val r = parsed()
        assertEquals(KmlTarget("Tower & Co", LatLon(-6.2, 106.8)), r.target)
        assertEquals(3L, r.summary.kindCounts[RowKind.TRACK])
        assertEquals(2L, r.summary.kindCounts[RowKind.RECEIVED])
        assertEquals(1L, r.summary.kindCounts[RowKind.MISSED])
        assertEquals(1L, r.summary.kindCounts[RowKind.UNKNOWN])
        assertTrue(r.rows.all { it.timeMillis == null && it.accuracyM == null && it.distanceM == null })
        val r5 = r.rows.single { it.seq == 5L }
        assertEquals(6.5, r5.snrDb)
        assertEquals(-64.0, r5.rssiDbm)
        assertNull(r5.hops)
        assertEquals("STRONG", r5.rawRow["style_url"])
        assertEquals(1, r.rows.single { it.seq == 7L }.hops)
        assertTrue(r.issues.any { it.code == IssueCode.UNKNOWN_PLACEMARK })
    }

    @Test
    fun noTimesAreInventedAndPdrStillWorks() {
        val r = parsed()
        val session = RangeTestKml.session(r, "k")
        assertEquals(ValueSource.MEASURED, session.provenanceOf(MetadataPaths.TX_POSITION))
        assertEquals(RangeTestKml.ORIGIN_KML_TARGET, session.metadataOrigin[MetadataPaths.TX_POSITION])
        val ms = MeasurementQc.run(RangeTestNormalizer.normalize(r.rows, session), QcConfig(), session).measurements
        assertTrue(ms.all { it.timestampMs == null && QcFlag.NO_TIMESTAMP in it.qcFlags })
        assertFalse(ms.single { it.kind == RowKind.MISSED }.timestampInferred)
        assertTrue(ms.single { it.kind == RowKind.MISSED }.positionInferred)
        assertEquals(LinkAttribution.UNKNOWN, ms.single { it.seq == 5L }.linkAttribution)
        assertEquals(110.672, assertNotNull(ms.single { it.seq == 5L }.calculatedDistanceM), 0.005)
        val pdr = PdrCalculator.compute(ms)
        assertEquals(2, pdr.overall.received)
        assertEquals(3, pdr.overall.total)
        assertTrue(pdr.byTime.isEmpty())
        val stats = SessionStatistics.of(ms)
        assertNull(stats.durationS)
        assertFalse(stats.timestampsAvailable)
        assertEquals(2 * 110.672, stats.routeDistanceM, 0.01, "route length needs order, not time")
    }

    @Test
    fun userDeclaredDirectLink() {
        val r = parsed()
        val declared =
            RangeTestKml.session(r, "k").copy(directLinkDeclaration = DirectLinkDeclaration("single sender, no relays"))
        val ms = MeasurementQc.run(RangeTestNormalizer.normalize(r.rows, declared), QcConfig(), declared).measurements
        val r5 = ms.single { it.seq == 5L }
        assertEquals(LinkAttribution.DIRECT_CANDIDATE, r5.linkAttribution)
        assertTrue(QcFlag.DIRECT_BY_DECLARATION in r5.qcFlags)
        assertEquals(0.5, r5.observationConfidence)
        assertTrue(r5.calibrationEligible)
        assertEquals(LinkAttribution.RELAYED_CANDIDATE, ms.single { it.seq == 7L }.linkAttribution, "explicit hops win")
        val withoutRelayed = ms.filter { it.seq != 7L }
        assertTrue(PdrCalculator.compute(withoutRelayed, sessions = listOf(declared)).directLink.identifiable)
        val plain = RangeTestNormalizer.normalize(r.rows, RangeTestKml.session(r, "k"))
        assertEquals(LinkAttribution.UNKNOWN, plain.single { it.seq == 5L }.linkAttribution, "off by default")
    }
}
