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
import org.meshtastic.core.rfsim.engine.IngestObservations
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class QcSiteDwellTest {
    /**
     * TX at 106.8,-6.2; 0.001° of longitude ≈ 110 m. Packets: 2 at the site, away, back near (200 m), away, 1 at site.
     */
    private val kml =
        """<?xml version="1.0" encoding="UTF-8"?>
<kml xmlns="http://www.opengis.net/kml/2.2"><Document>
<name>Range test – Tower</name>
<Placemark><name>Tower</name><Point><coordinates>106.8,-6.2</coordinates></Point></Placemark>
<Placemark><name>Route</name><LineString><tessellate>1</tessellate><coordinates>106.81,-6.2 106.8001,-6.2</coordinates></LineString></Placemark>
<Placemark><name>seq 1 snr 6.0 rssi -30 hops ?</name><Point><coordinates>106.8001,-6.2</coordinates></Point></Placemark>
<Placemark><name>missed seq 2</name><Point><coordinates>106.8015,-6.2</coordinates></Point></Placemark>
<Placemark><name>seq 3 snr 1.0 rssi -90 hops ?</name><Point><coordinates>106.81,-6.2</coordinates></Point></Placemark>
<Placemark><name>seq 4 snr 3.0 rssi -80 hops ?</name><Point><coordinates>106.8018,-6.2</coordinates></Point></Placemark>
<Placemark><name>seq 5 snr -5.0 rssi -110 hops ?</name><Point><coordinates>106.82,-6.2</coordinates></Point></Placemark>
<Placemark><name>seq 6 snr 6.0 rssi -35 hops ?</name><Point><coordinates>106.8003,-6.2</coordinates></Point></Placemark>
</Document></kml>
"""

    private fun qc(declared: Boolean?): Pair<MeasurementSession, List<RFMeasurement>> {
        val r = RangeTestKml.read(Buffer().writeUtf8(kml))
        val base = RangeTestKml.session(r, "k")
        val session =
            base.copy(
                receiver = base.receiver.copy(startsOrEndsAtTransmitterSite = declared),
                directLinkDeclaration = DirectLinkDeclaration("single sender, no relays"),
            )
        return session to
            MeasurementQc.run(RangeTestNormalizer.normalize(r.rows, session), QcConfig(), session).measurements
    }

    private fun flaggedSeqs(ms: List<RFMeasurement>) =
        ms.filter { QcFlag.AT_TRANSMITTER_SITE in it.qcFlags }.map { it.seqUnwrapped }.toSet()

    @Test
    fun flagsOnlyLeadingAndTrailingRunsWhenDeclared() {
        val (session, ms) = qc(true)
        assertEquals(setOf(1L, 2L, 6L), flaggedSeqs(ms))
        assertTrue(ms.filter { QcFlag.AT_TRANSMITTER_SITE in it.qcFlags }.none { it.calibrationEligible })
        assertTrue(ms.none { it.kind == RowKind.TRACK && QcFlag.AT_TRANSMITTER_SITE in it.qcFlags })
        // Rows stay in the output (statistics), but never become propagation observations.
        assertEquals(setOf(3L, 4L, 5L), IngestObservations.from(ms, session).map { obsSeq(ms, it.id) }.toSet())
    }

    @Test
    fun nothingFlaggedWithoutDeclaration() {
        assertTrue(flaggedSeqs(qc(null).second).isEmpty())
        assertTrue(flaggedSeqs(qc(false).second).isEmpty())
    }

    private fun obsSeq(ms: List<RFMeasurement>, id: String) = ms.single { it.measurementId == id }.seqUnwrapped
}
