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
import okio.Path
import okio.Path.Companion.toPath
import okio.buffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Regression against a real exported session (`rangetest-8.csv`, a real GPS track: never committed, see
 * `core/rfsim/.gitignore`). Looked up in `src/jvmTest/resources/` or the `RFSIM_RANGETEST_8` environment variable.
 */
class RangeTest8RegressionTest {
    private fun locate(): Path? {
        val candidates =
            listOfNotNull(System.getenv("RFSIM_RANGETEST_8"), "src/jvmTest/resources/rangetest-8.csv").map {
                it.toPath()
            }
        return candidates.firstOrNull { FileSystem.SYSTEM.exists(it) }
    }

    @Test
    fun realSessionMatchesIndependentCounts() {
        val path = locate()
        if (path == null) {
            println("PENDING: rangetest-8.csv not in workspace")
            return
        }
        val parsed = FileSystem.SYSTEM.source(path).buffer().use { RangeTestCsv.read(it) }
        assertEquals(965L, parsed.summary.rowCount)
        assertEquals(11, parsed.summary.columnCount)
        assertEquals(0L, parsed.summary.malformedCount)
        val ms = MeasurementQc.run(RangeTestNormalizer.normalize(parsed.rows, null)).measurements
        val stats = SessionStatistics.of(ms)
        assertEquals(180, stats.kindCounts[RowKind.RECEIVED])
        assertEquals(199, stats.kindCounts[RowKind.MISSED])
        assertEquals(586, stats.kindCounts[RowKind.TRACK])
        assertEquals(379, stats.packetEvents)
        assertEquals(1L, stats.minSeq)
        assertEquals(379L, stats.maxSeq)
        assertEquals(379, stats.observedPdr.total, "TRACK rows are not in the denominator")
        assertEquals(47.4934, assertNotNull(stats.observedPdr.pdr) * 100, 1e-3)
        assertEquals(mapOf(0 to 114, 1 to 66), stats.receivedHops)
        val rssi = assertNotNull(stats.rssiDbm)
        assertEquals(180, rssi.count)
        assertEquals(-128.0, rssi.min)
        assertEquals(-31.0, rssi.max)
        assertEquals(-105.5, rssi.median)
        val snr = assertNotNull(stats.snrDb)
        assertEquals(-18.0, snr.min)
        assertEquals(8.0, snr.max)
        assertEquals(3950.3, assertNotNull(stats.reportedDistanceM).max)
        assertEquals(965, stats.locationSources["PHONE"])
        assertEquals(3780.846, assertNotNull(stats.durationS), 1e-9)

        ms.filter { it.kind == RowKind.MISSED }
            .forEach {
                assertNull(it.rssiDbm)
                assertNull(it.snrDb)
                assertNull(it.hops)
            }
        ms.filter { it.hops == 1 }.forEach { assertFalse(it.calibrationEligible) }
        val native = parsed.rows.associateBy { it.recordIndex }
        ms.forEach { m ->
            val row = checkNotNull(native[m.recordIndex])
            assertEquals(row.rawRow, m.rawRow)
            assertEquals(row.timeMillis, m.timestampMs)
            assertEquals(row.distanceM, m.reportedDistanceM)
            if (m.kind == RowKind.RECEIVED) assertEquals(row.rssiDbm, m.rssiDbm)
        }
        assertTrue(PdrCalculator.compute(ms).directLink.identifiable.not())
    }
}
