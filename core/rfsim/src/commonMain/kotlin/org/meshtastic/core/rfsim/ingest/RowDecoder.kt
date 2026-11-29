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

import org.meshtastic.core.rfsim.ingest.RangeTestColumns as C

private const val MAX_LAT_DEG = 90.0
private const val MAX_LON_DEG = 180.0

/**
 * Turns one CSV record into a [MeshtasticRangeTestRow] by column name. An unparseable or out-of-range optional value
 * becomes null with a warning; only a record without a usable `time_millis` is malformed (ERROR, skipped).
 */
internal class RowDecoder(header: List<String>, private val report: (ParseIssue) -> Unit) {
    /** Unique column keys for [MeshtasticRangeTestRow.rawRow]; a repeated header name gets a `#n` suffix. */
    val columnNames: List<String>
    private val index: Map<String, Int>

    init {
        val seen = HashMap<String, Int>()
        columnNames = header.map { name ->
            val count = (seen[name] ?: 0) + 1
            seen[name] = count
            if (count == 1) name else "$name#$count"
        }
        index = columnNames.withIndex().associate { (i, name) -> name.lowercase() to i }.filterKeys { it in C.NATIVE }
    }

    fun decode(record: CsvRecord, recordIndex: Long): MeshtasticRangeTestRow? {
        val line = record.lineNumber
        val raw = rawRow(record)
        val time = longValue(record, C.TIME_MILLIS)
        if (time == null) {
            val message = "no usable time_millis"
            report(ParseIssue(line, IssueSeverity.ERROR, IssueCode.MISSING_TIME, message, C.TIME_MILLIS))
            return null
        }
        val rawKind = text(record, C.KIND).orEmpty()
        val row =
            MeshtasticRangeTestRow(
                lineNumber = line,
                recordIndex = recordIndex,
                timeMillis = time,
                kind = RowKind.of(rawKind),
                rawKind = rawKind,
                seq = longValue(record, C.SEQ),
                latitude = doubleValue(record, C.LATITUDE)?.let { inRange(it, MAX_LAT_DEG, line, C.LATITUDE) },
                longitude = doubleValue(record, C.LONGITUDE)?.let { inRange(it, MAX_LON_DEG, line, C.LONGITUDE) },
                accuracyM = doubleValue(record, C.ACCURACY_M)?.let { nonNegative(it, line, C.ACCURACY_M) },
                locationSource = text(record, C.LOCATION_SOURCE),
                rssiDbm = doubleValue(record, C.RSSI),
                snrDb = doubleValue(record, C.SNR),
                hops = longValue(record, C.HOPS)?.let { nonNegative(it.toDouble(), line, C.HOPS)?.toInt() },
                distanceM = doubleValue(record, C.DISTANCE_M)?.let { nonNegative(it, line, C.DISTANCE_M) },
                rawRow = raw,
            )
        checkKind(row)
        return row
    }

    private fun rawRow(record: CsvRecord): Map<String, String?> {
        val fields = record.fields
        if (fields.size < columnNames.size) {
            warn(record.lineNumber, IssueCode.MISSING_FIELDS, "${columnNames.size - fields.size} field(s) missing")
        } else if (fields.size > columnNames.size) {
            warn(record.lineNumber, IssueCode.EXTRA_FIELDS, "${fields.size - columnNames.size} extra field(s) kept")
        }
        val map = LinkedHashMap<String, String?>(maxOf(fields.size, columnNames.size))
        columnNames.forEachIndexed { i, name -> map[name] = fields.getOrNull(i)?.ifEmpty { null } }
        for (i in columnNames.size until fields.size) map["_extra_${i + 1}"] = fields[i].ifEmpty { null }
        return map
    }

    private fun text(record: CsvRecord, column: String): String? =
        index[column]?.let { record.fields.getOrNull(it) }?.trim()?.ifEmpty { null }

    private fun doubleValue(record: CsvRecord, column: String): Double? {
        val text = text(record, column) ?: return null
        val value = text.toDoubleOrNull()?.takeIf { it.isFinite() }
        if (value == null) warn(record.lineNumber, IssueCode.UNPARSEABLE_NUMBER, "'$text' is not a number", column)
        return value
    }

    private fun longValue(record: CsvRecord, column: String): Long? {
        val text = text(record, column) ?: return null
        val value =
            text.toLongOrNull()
                ?: text.toDoubleOrNull()?.takeIf { it.isFinite() && it == kotlin.math.floor(it) }?.toLong()
        if (value == null) warn(record.lineNumber, IssueCode.UNPARSEABLE_NUMBER, "'$text' is not an integer", column)
        return value
    }

    private fun inRange(value: Double, limit: Double, line: Long, column: String): Double? =
        value.takeIf { it in -limit..limit } ?: null.also { warn(line, IssueCode.OUT_OF_RANGE, "$value", column) }

    private fun nonNegative(value: Double, line: Long, column: String): Double? =
        value.takeIf { it >= 0.0 } ?: null.also { warn(line, IssueCode.OUT_OF_RANGE, "$value < 0", column) }

    private fun checkKind(row: MeshtasticRangeTestRow) {
        val line = row.lineNumber
        when (row.kind) {
            RowKind.UNKNOWN -> warn(line, IssueCode.UNKNOWN_KIND, "unknown kind '${row.rawKind}' kept", C.KIND)

            RowKind.RECEIVED ->
                if (row.rssiDbm == null && row.snrDb == null) {
                    warn(line, IssueCode.MISSING_FIELD_FOR_KIND, "RECEIVED without rssi and snr")
                }

            RowKind.MISSED ->
                if (row.rssiDbm != null || row.snrDb != null || row.hops != null) {
                    warn(line, IssueCode.UNEXPECTED_FIELD_FOR_KIND, "MISSED carries rssi/snr/hops; kept, not used")
                }

            RowKind.TRACK ->
                if (row.seq != null) warn(line, IssueCode.UNEXPECTED_FIELD_FOR_KIND, "TRACK carries a seq", C.SEQ)
        }
        if (row.kind.isPacketEvent && row.seq == null) {
            warn(line, IssueCode.MISSING_FIELD_FOR_KIND, "${row.kind} without seq", C.SEQ)
        }
    }

    private fun warn(line: Long, code: IssueCode, message: String, column: String? = null) =
        report(ParseIssue(line, IssueSeverity.WARNING, code, message, column))
}
