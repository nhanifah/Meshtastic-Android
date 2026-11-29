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

/**
 * Synthetic file in the native exporter schema (plus an extra `note` column): UTF-8 BOM, CRLF, a quoted field with a
 * comma, empties, TRACK/RECEIVED/MISSED, hops 0/1/null, a duplicate, a late (reordered) arrival conflicting with a
 * MISSED row, a MISSED row written out of time order, an unknown kind, a malformed time, a seq reset.
 *
 * Run 1 (segment 0): seq 21 R, 22 R(hops 1), 23 M then late R, 24 R(hops null) twice, 25 M → 4 of 5 delivered. Run 2
 * (segment 1): seq 1 R, 2 M → 1 of 2. Overall 5 of 7. TRACK fixes step 0.001° east every 30 s at lat −6.2.
 */
object SyntheticFixture {
    val TX = LatLon(-6.2, 106.8)
    const val TX_ID = "!a1b2c3d4"

    private val lines =
        listOf(
            "time_millis,kind,seq,latitude,longitude,accuracy_m,location_source,rssi,snr,hops,distance_m,note",
            "1000,TRACK,,-6.2000,106.8010,5.0,PHONE,,,,,start",
            "2000,RECEIVED,21,-6.2000,106.8010,5.0,PHONE,-90,7.5,0,110.7,\"quoted, note\"",
            "31000,TRACK,,-6.2000,106.8020,5.0,PHONE,,,,,",
            "32000,RECEIVED,22,-6.2000,106.8020,6.0,PHONE,-95,5.25,1,221.3,",
            "61000,TRACK,,-6.2000,106.8030,5.0,PHONE,,,,,",
            "47000,MISSED,23,-6.2000,106.8020,6.0,PHONE,,,,221.3,",
            "62000,RECEIVED,24,-6.2000,106.8030,5.0,PHONE,-100,,,332.0,",
            "62500,RECEIVED,24,-6.2000,106.8030,5.0,PHONE,-101,-1.5,,332.0,",
            "63000,RECEIVED,23,-6.2000,106.8030,5.0,PHONE,-99,1,0,332.0,",
            "70000,BEACON,9,-6.2000,106.8030,5.0,PHONE,,,,,",
            "75000,MISSED,25,-6.2000,106.8030,5.0,PHONE,,,,332.0,",
            "91000,TRACK,,-6.2000,106.8040,5.0,PHONE,,,,,",
            "92000,RECEIVED,1,-6.2000,106.8040,4.0,RADIO,-102,-3,0,442.7,",
            "bad,RECEIVED,2,-6.2000,106.8040,4.0,PHONE,-102,-3,0,442.7,",
            "93000,MISSED,2,-6.2000,106.8040,4.0,PHONE,,,,442.7,",
            "121000,TRACK,,-6.2000,106.8050,5.0,PHONE,,,,,",
        )

    val text: String = "" + lines.joinToString("\r\n") + "\r\n"

    fun buffer(): Buffer = Buffer().writeUtf8(text)

    fun session(hopLimit: Int? = 3): MeasurementSession = MeasurementSession(
        sessionId = "fixture",
        transmitter = StationInfo(nodeId = TX_ID, position = TX),
        receiver = StationInfo(nodeId = "!00000001"),
        modem = ModemInfo(presetName = "LONG_FAST", hopLimit = hopLimit),
    )

    fun rows(): List<MeshtasticRangeTestRow> = RangeTestCsv.read(buffer()).rows

    fun measurements(session: MeasurementSession? = session()): List<RFMeasurement> =
        RangeTestNormalizer.normalize(rows(), session)

    fun qc(session: MeasurementSession = session()): QcResult =
        MeasurementQc.run(measurements(session), QcConfig(), session)
}
