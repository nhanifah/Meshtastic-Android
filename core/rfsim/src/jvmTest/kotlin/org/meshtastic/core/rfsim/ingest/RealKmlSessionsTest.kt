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

import okio.FileSystem
import okio.Path.Companion.toPath
import okio.buffer
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Three real sessions exported as KML by the app (real GPS tracks: git-ignored, see `core/rfsim/.gitignore`). Expected
 * values were counted independently from the raw KML with a separate script (regex over placemarks, haversine on R = 6
 * 371 km for the distance cross-check).
 */
class RealKmlSessionsTest {
    private class Expected(
        val file: String,
        val track: Int,
        val received: Int,
        val missed: Int,
        val firstSeq: Long,
        val lastSeq: Long,
        val rssi: Triple<Double, Double, Double>,
        val snr: Triple<Double, Double, Double>,
        val maxHaversineM: Double,
    )

    private val cases =
        listOf(
            Expected(
                "220890cb-rangetest-buntuttikus-day2.kml",
                60,
                458,
                485,
                1,
                943,
                Triple(-128.0, -24.0, -82.0),
                Triple(-19.5, 7.5, 4.75),
                3893.454,
            ),
            Expected(
                "daf70077-rangetest-buntut-tikus.kml",
                334,
                773,
                609,
                1,
                1382,
                Triple(-128.0, -24.0, -79.0),
                Triple(-19.25, 8.0, 5.5),
                3890.930,
            ),
            Expected(
                "d8a2cd14-rangetest-yagi.kml",
                276,
                302,
                562,
                393,
                1256,
                Triple(-128.0, -57.0, -92.0),
                Triple(-19.75, 7.0, 1.25),
                3858.550,
            ),
        )

    @Test
    fun realKmlSessions() {
        cases.forEach { e ->
            val path = "src/jvmTest/resources/${e.file}".toPath()
            if (!FileSystem.SYSTEM.exists(path)) {
                println("PENDING: ${e.file} not in workspace")
                return@forEach
            }
            check(e, FileSystem.SYSTEM.source(path).buffer().use { RangeTestKml.read(it) })
        }
    }

    private fun check(e: Expected, parsed: ParseResult) {
        val target = assertNotNull(assertNotNull(parsed.target).position)
        val session = RangeTestKml.session(parsed, e.file.take(8))
        assertEquals(target, session.transmitter.position)
        val ms =
            MeasurementQc.run(RangeTestNormalizer.normalize(parsed.rows, session), QcConfig(), session).measurements
        val stats = SessionStatistics.of(ms)
        assertEquals(e.track, stats.kindCounts[RowKind.TRACK])
        assertEquals(e.received, stats.kindCounts[RowKind.RECEIVED])
        assertEquals(e.missed, stats.kindCounts[RowKind.MISSED])
        assertEquals(e.firstSeq, stats.minSeq)
        assertEquals(e.lastSeq, stats.maxSeq)
        assertEquals(e.lastSeq - e.firstSeq + 1, stats.observedPdr.total.toLong())
        assertEquals(e.received, stats.observedPdr.received)
        val rssi = assertNotNull(stats.rssiDbm)
        val snr = assertNotNull(stats.snrDb)
        assertEquals(e.rssi, Triple(rssi.min, rssi.max, rssi.median))
        assertEquals(e.snr, Triple(snr.min, snr.max, snr.median))
        val maxDistance =
            assertNotNull(ms.filter { it.kind.isPacketEvent }.mapNotNull { it.calculatedDistanceM }.maxOrNull())
        assertTrue(abs(maxDistance - e.maxHaversineM) / e.maxHaversineM < 0.006, "WGS84 vs sphere ≤ 0.56 %")

        // Nothing time-based is fabricated.
        assertTrue(ms.all { it.timestampMs == null && !it.timestampInferred && QcFlag.NO_TIMESTAMP in it.qcFlags })
        assertTrue(ms.all { it.interpolatedPosition == null && it.speedMps == null })
        assertNull(stats.durationS)
        assertNull(stats.speedMps)
        assertTrue(!stats.timestampsAvailable)
        val pdr = PdrCalculator.compute(ms, sessions = listOf(session))
        assertTrue(pdr.byTime.isEmpty())
        assertTrue(!pdr.directLink.identifiable)
        assertTrue(ms.filter { it.kind == RowKind.RECEIVED }.all { it.linkAttribution == LinkAttribution.UNKNOWN })
        assertEquals(0, stats.directCandidates)

        val p = stats.observedPdr
        println(
            "${e.file}: rows ${stats.totalRows} TRACK ${e.track} RECEIVED ${e.received} MISSED ${e.missed} " +
                "seq ${stats.minSeq}..${stats.maxSeq} PDR ${p.received}/${p.total}=${p.pdr} " +
                "Wilson [${p.wilsonLow}, ${p.wilsonHigh}] rho1 ${p.lag1Autocorrelation} " +
                "nEff ${p.effectiveSampleSize} " +
                "effCI [${p.effectiveLow}, ${p.effectiveHigh}] RSSI ${rssi.min}/${rssi.max}/${rssi.median} " +
                "SNR ${snr.min}/${snr.max}/${snr.median} maxDistWGS84 $maxDistance route ${stats.routeDistanceM} " +
                "segments ${stats.segmentCount}",
        )
    }
}
