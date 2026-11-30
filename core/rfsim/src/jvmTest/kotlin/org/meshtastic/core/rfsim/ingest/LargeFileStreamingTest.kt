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
import okio.Source
import okio.Timeout
import okio.buffer
import kotlin.test.Test
import kotlin.test.assertEquals

/** A million-row file generated on the fly: parsing streams it without ever holding the file or the rows. */
class LargeFileStreamingTest {
    private class GeneratedCsv(private val rows: Int) : Source {
        private var next = -1

        override fun read(sink: Buffer, byteCount: Long): Long {
            if (next >= rows) return -1
            val before = sink.size
            while (sink.size - before < byteCount / 2 && next < rows) {
                if (next < 0) {
                    sink.writeUtf8(RangeTestColumns.NATIVE.joinToString(",") + "\n")
                } else {
                    sink.writeUtf8("${next * 1000L},RECEIVED,${next + 1},-6.2,106.8,5,PHONE,-100,-2.5,0,1000.0\n")
                }
                next++
            }
            return sink.size - before
        }

        override fun timeout(): Timeout = Timeout.NONE

        override fun close() = Unit
    }

    @Test
    fun millionRows() {
        var count = 0L
        var lastSeq = 0L
        val summary =
            RangeTestCsv.parse(GeneratedCsv(1_000_000).buffer()) {
                count++
                lastSeq = it.seq ?: 0
            }
        assertEquals(1_000_000L, count)
        assertEquals(1_000_000L, summary.rowCount)
        assertEquals(1_000_000L, lastSeq)
    }
}
