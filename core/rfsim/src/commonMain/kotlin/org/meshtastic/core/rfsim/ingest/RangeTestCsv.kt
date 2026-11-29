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

/**
 * Parser for the native Meshtastic range-test CSV (`time_millis,kind,seq,latitude,longitude,accuracy_m,
 * location_source,rssi,snr,hops,distance_m`, written by `feature/rangetest` `RangeTestExport.writeCsv`).
 *
 * Columns are matched by name (case-insensitive), so order does not matter and unknown columns are carried along in
 * [MeshtasticRangeTestRow.rawRow]. Rows are emitted in file order, which need not be time order. Nothing is thrown for
 * bad input: every problem becomes a [ParseIssue].
 */
object RangeTestCsv {
    /**
     * Streams [source] record by record: [onRow] gets each row as soon as it is decoded and nothing is retained, so
     * memory stays constant for files of millions of rows. [onIssue] gets every problem as it is found.
     */
    fun parse(
        source: BufferedSource,
        onIssue: (ParseIssue) -> Unit = {},
        onRow: (MeshtasticRangeTestRow) -> Unit,
    ): ParseSummary {
        val counter = IssueCounter(onIssue)
        val reader = CsvRecordReader(source)
        val headerRecord = reader.next()
        val header = headerRecord?.fields?.map { it.trim() }.orEmpty()
        val fatal = checkHeader(headerRecord, header, counter)
        val state = State()
        if (!fatal) {
            val decoder = RowDecoder(header, counter::report)
            var record = reader.next()
            while (record != null) {
                state.accept(record, decoder, counter, onRow)
                record = reader.next()
            }
        }
        return ParseSummary(
            header = header,
            columnCount = header.size,
            recordCount = state.records,
            rowCount = state.rows,
            malformedCount = state.records - state.rows,
            kindCounts = state.kinds.toMap(),
            issueCounts = counter.counts.toMap(),
            fatal = fatal,
        )
    }

    /** Parses all of [source] into memory. Convenient for files up to a few hundred thousand rows. */
    fun read(source: BufferedSource): ParseResult {
        val rows = ArrayList<MeshtasticRangeTestRow>()
        val issues = ArrayList<ParseIssue>()
        val summary = parse(source, onIssue = { issues += it }, onRow = { rows += it })
        return ParseResult(summary, rows, issues)
    }

    private fun checkHeader(record: CsvRecord?, header: List<String>, counter: IssueCounter): Boolean {
        if (record == null || header.all { it.isEmpty() }) {
            counter.report(ParseIssue(0, IssueSeverity.FATAL, IssueCode.EMPTY_FILE, "no header row"))
            return true
        }
        val names = header.map { it.lowercase() }
        val missingRequired = RangeTestColumns.REQUIRED.filter { it !in names }
        missingRequired.forEach {
            counter.report(ParseIssue(1, IssueSeverity.FATAL, IssueCode.MISSING_REQUIRED_COLUMN, "missing $it", it))
        }
        (RangeTestColumns.NATIVE - RangeTestColumns.REQUIRED.toSet())
            .filter { it !in names }
            .forEach {
                counter.report(issue(1, IssueCode.MISSING_OPTIONAL_COLUMN, "column $it absent; values are null", it))
            }
        names
            .groupingBy { it }
            .eachCount()
            .filterValues { it > 1 }
            .keys
            .forEach {
                counter.report(issue(1, IssueCode.DUPLICATE_COLUMN, "column $it repeated; first one is used", it))
            }
        names
            .filter { it !in RangeTestColumns.NATIVE }
            .forEach {
                counter.report(ParseIssue(1, IssueSeverity.INFO, IssueCode.EXTRA_COLUMN, "kept in raw_row", it))
            }
        return missingRequired.isNotEmpty()
    }

    private fun issue(line: Long, code: IssueCode, message: String, column: String? = null) =
        ParseIssue(line, IssueSeverity.WARNING, code, message, column)

    private class State {
        val kinds = HashMap<RowKind, Long>()
        var records = 0L
        var rows = 0L

        fun accept(
            record: CsvRecord,
            decoder: RowDecoder,
            counter: IssueCounter,
            onRow: (MeshtasticRangeTestRow) -> Unit,
        ) {
            if (record.fields.size == 1 && record.fields[0].isBlank()) {
                counter.report(ParseIssue(record.lineNumber, IssueSeverity.INFO, IssueCode.BLANK_LINE, "skipped"))
                return
            }
            if (record.unterminatedQuote) {
                counter.report(issue(record.lineNumber, IssueCode.UNTERMINATED_QUOTE, "quote never closed"))
            }
            val row = decoder.decode(record, records)
            records++
            if (row != null) {
                rows++
                kinds[row.kind] = (kinds[row.kind] ?: 0L) + 1
                onRow(row)
            }
        }
    }

    private class IssueCounter(private val sink: (ParseIssue) -> Unit) {
        val counts = HashMap<IssueCode, Long>()

        fun report(issue: ParseIssue) {
            counts[issue.code] = (counts[issue.code] ?: 0L) + 1
            sink(issue)
        }
    }
}
