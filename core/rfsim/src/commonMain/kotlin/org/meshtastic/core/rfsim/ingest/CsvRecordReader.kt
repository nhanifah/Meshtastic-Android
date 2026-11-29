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

import okio.BufferedSource

/** One CSV record: its fields and the 1-based line it starts on. */
internal class CsvRecord(val lineNumber: Long, val fields: List<String>, val unterminatedQuote: Boolean)

/**
 * RFC 4180 record reader over an okio [BufferedSource], one record at a time, so a file of any size streams in constant
 * memory. Accepts LF and CRLF line ends, strips a leading UTF-8 byte-order mark, and lets a quoted field span lines (a
 * line break inside quotes is kept as `\n`). `""` inside quotes is a literal quote.
 */
internal class CsvRecordReader(private val source: BufferedSource) {
    private var line = 0L
    private var first = true

    /** The next record, or null at end of input. A quote still open at end of input is flagged, never thrown. */
    fun next(): CsvRecord? {
        val start = readLine() ?: return null
        val startLine = line
        val text = StringBuilder(start)
        var open = oddQuotes(start)
        var unterminated = false
        while (open) {
            val more = readLine()
            if (more == null) {
                unterminated = true
                open = false
            } else {
                text.append('\n').append(more)
                open = open xor oddQuotes(more)
            }
        }
        return CsvRecord(startLine, split(text), unterminated)
    }

    private fun readLine(): String? {
        val raw = source.readUtf8Line() ?: return null
        line++
        val text = if (first && raw.startsWith(BOM)) raw.substring(1) else raw
        first = false
        return text
    }

    private fun oddQuotes(text: String): Boolean = text.count { it == '"' } % 2 == 1

    companion object {
        private const val BOM = '﻿'

        /** Splits one record into fields (RFC 4180 §2 rules 4–7). */
        fun split(record: CharSequence): List<String> {
            val fields = ArrayList<String>(NATIVE_FIELD_COUNT)
            val field = StringBuilder()
            var inQuotes = false
            var i = 0
            while (i < record.length) {
                val c = record[i]
                when {
                    inQuotes && c == '"' && i + 1 < record.length && record[i + 1] == '"' -> {
                        field.append('"')
                        i++
                    }

                    inQuotes && c == '"' -> inQuotes = false

                    inQuotes -> field.append(c)

                    c == ',' -> {
                        fields += field.toString()
                        field.clear()
                    }

                    c == '"' && field.isEmpty() -> inQuotes = true

                    else -> field.append(c)
                }
                i++
            }
            fields += field.toString()
            return fields
        }

        private const val NATIVE_FIELD_COUNT = 11
    }
}
