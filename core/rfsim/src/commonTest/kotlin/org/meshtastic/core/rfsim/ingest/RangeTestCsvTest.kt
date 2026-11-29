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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RangeTestCsvTest {
    private fun read(text: String) = RangeTestCsv.read(Buffer().writeUtf8(text))

    @Test
    fun fixtureCountsBomAndExtraColumn() {
        val r = RangeTestCsv.read(SyntheticFixture.buffer())
        assertEquals("time_millis", r.summary.header.first())
        assertEquals(12, r.summary.columnCount)
        assertEquals(16, r.summary.recordCount)
        assertEquals(15, r.summary.rowCount)
        assertEquals(1, r.summary.malformedCount)
        assertEquals(5L, r.summary.kindCounts[RowKind.TRACK])
        assertEquals(6L, r.summary.kindCounts[RowKind.RECEIVED])
        assertEquals(3L, r.summary.kindCounts[RowKind.MISSED])
        assertEquals(1L, r.summary.kindCounts[RowKind.UNKNOWN])
        assertEquals("quoted, note", r.rows[1].rawRow["note"])
        assertTrue(r.issues.any { it.code == IssueCode.EXTRA_COLUMN && it.column == "note" })
    }

    @Test
    fun emptyIsNullNeverZeroAndDecimalsParse() {
        val rows = SyntheticFixture.rows()
        val track = rows.first()
        assertNull(track.seq)
        assertNull(track.rssiDbm)
        assertNull(track.hops)
        assertNull(track.distanceM)
        assertEquals(5.25, rows[3].snrDb)
        val r24 = rows.first { it.seq == 24L }
        assertNull(r24.snrDb)
        assertNull(r24.hops)
        assertEquals(-100.0, r24.rssiDbm)
        assertNull(r24.rawRow["snr"])
    }

    @Test
    fun malformedAndUnknownRowsAreReportedNotThrown() {
        val r = RangeTestCsv.read(SyntheticFixture.buffer())
        val bad = r.issues.single { it.code == IssueCode.MISSING_TIME }
        assertEquals(15, bad.lineNumber)
        assertEquals(IssueSeverity.ERROR, bad.severity)
        val unknown = r.rows.single { it.kind == RowKind.UNKNOWN }
        assertEquals("BEACON", unknown.rawKind)
        assertTrue(r.issues.any { it.code == IssueCode.UNKNOWN_KIND && it.lineNumber == unknown.lineNumber })
    }

    @Test
    fun columnOrderIndependentAndLf() {
        val r = read("rssi,kind,time_millis,seq,latitude,longitude\n-80,RECEIVED,5,7,1.5,2.5\n")
        val row = r.rows.single()
        assertEquals(-80.0, row.rssiDbm)
        assertEquals(5L, row.timeMillis)
        assertEquals(7L, row.seq)
        assertEquals(1.5, row.latitude)
        assertTrue(r.issues.any { it.code == IssueCode.MISSING_OPTIONAL_COLUMN && it.column == "snr" })
    }

    @Test
    fun rfc4180QuotesEscapesAndEmbeddedNewline() {
        val r = read("time_millis,kind,note\r\n1,TRACK,\"a \"\"b\"\"\r\nc\"\r\n2,TRACK,x\r\n")
        assertEquals(2, r.rows.size)
        assertEquals("a \"b\"\nc", r.rows[0].rawRow["note"])
        assertEquals(4, r.rows[1].lineNumber)
    }

    @Test
    fun unterminatedQuoteMissingColumnAndBadNumbers() {
        val r = read("time_millis,kind,seq,latitude\n1,RECEIVED,x,95\n2,TRACK,\"open\n")
        assertEquals(2, r.rows.size)
        assertNull(r.rows[0].seq)
        assertNull(r.rows[0].latitude)
        assertTrue(r.issues.any { it.code == IssueCode.UNPARSEABLE_NUMBER })
        assertTrue(r.issues.any { it.code == IssueCode.OUT_OF_RANGE })
        assertTrue(r.issues.any { it.code == IssueCode.UNTERMINATED_QUOTE })
        val fatal = read("kind,seq\nTRACK,1\n")
        assertTrue(fatal.summary.fatal)
        assertEquals(0, fatal.rows.size)
        assertTrue(read("").summary.fatal)
    }

    @Test
    fun streamingParseRetainsNothing() {
        var count = 0
        val summary = RangeTestCsv.parse(SyntheticFixture.buffer()) { count++ }
        assertEquals(15, count)
        assertEquals(15L, summary.rowCount)
    }
}
