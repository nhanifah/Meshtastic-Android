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

import kotlinx.serialization.Serializable

/**
 * The `kind` column of the native Meshtastic range-test CSV (`feature/rangetest` `RangeTestSampleKind`). A value the
 * exporter never writes is kept as [UNKNOWN] with the original text in [MeshtasticRangeTestRow.rawKind].
 */
@Serializable
enum class RowKind {
    RECEIVED,
    MISSED,
    TRACK,
    UNKNOWN,
    ;

    val isPacketEvent: Boolean
        get() = this == RECEIVED || this == MISSED

    companion object {
        fun of(raw: String): RowKind =
            entries.firstOrNull { it != UNKNOWN && it.name == raw.trim().uppercase() } ?: UNKNOWN
    }
}

/** Column names written by `RangeTestExport.writeCsv`; the parser maps them by name, never by position. */
object RangeTestColumns {
    const val TIME_MILLIS = "time_millis"
    const val KIND = "kind"
    const val SEQ = "seq"
    const val LATITUDE = "latitude"
    const val LONGITUDE = "longitude"
    const val ACCURACY_M = "accuracy_m"
    const val LOCATION_SOURCE = "location_source"
    const val RSSI = "rssi"
    const val SNR = "snr"
    const val HOPS = "hops"
    const val DISTANCE_M = "distance_m"

    val NATIVE: List<String> =
        listOf(TIME_MILLIS, KIND, SEQ, LATITUDE, LONGITUDE, ACCURACY_M, LOCATION_SOURCE, RSSI, SNR, HOPS, DISTANCE_M)
    val REQUIRED: List<String> = listOf(TIME_MILLIS, KIND)
}

/**
 * One row of the native range-test CSV, exactly as exported: an empty field is null (never 0) and every column of the
 * file, including ones this parser does not know, is kept verbatim in [rawRow].
 *
 * Semantics (audited from `feature/rangetest`): `hops` is `hop_start − hop_limit` and null when the sender's firmware
 * does not report `hop_start`; `rssi`/`snr` of a relayed packet are those of the last hop; `distance_m` is a spherical
 * haversine (R = 6 371 km) to the target's last known node-DB position, rounded to 0.1 m. MISSED rows are declared by
 * the app, not observed: their time is when the beacon was due and their position the closest receiver fix.
 */
@Serializable
data class MeshtasticRangeTestRow(
    /** 1-based physical line in the file where this record starts (the header is line 1). */
    val lineNumber: Long,
    /** 0-based index among data records, in file order. */
    val recordIndex: Long,
    /** Null when the source has no timestamps at all (the app's KML export); never replaced by a guess. */
    val timeMillis: Long?,
    val kind: RowKind,
    val rawKind: String,
    val seq: Long?,
    val latitude: Double?,
    val longitude: Double?,
    val accuracyM: Double?,
    val locationSource: String?,
    val rssiDbm: Double?,
    val snrDb: Double?,
    val hops: Int?,
    val distanceM: Double?,
    val rawRow: Map<String, String?>,
)

@Serializable
enum class IssueSeverity {
    INFO,
    WARNING,

    /** The record could not be turned into a row; it is reported and skipped, the parse continues. */
    ERROR,

    /** The file cannot be parsed at all (no header, required column missing). */
    FATAL,
}

@Serializable
enum class IssueCode {
    EMPTY_FILE,
    MISSING_REQUIRED_COLUMN,
    MISSING_OPTIONAL_COLUMN,
    DUPLICATE_COLUMN,
    EXTRA_COLUMN,
    EXTRA_FIELDS,
    MISSING_FIELDS,
    UNPARSEABLE_NUMBER,
    OUT_OF_RANGE,
    UNKNOWN_KIND,
    MISSING_TIME,
    UNTERMINATED_QUOTE,
    UNEXPECTED_FIELD_FOR_KIND,
    MISSING_FIELD_FOR_KIND,
    BLANK_LINE,
    UNKNOWN_PLACEMARK,
    MISSING_COORDINATES,
}

/** A problem found while reading the file. [lineNumber] is 1-based; 0 means the whole file. */
@Serializable
data class ParseIssue(
    val lineNumber: Long,
    val severity: IssueSeverity,
    val code: IssueCode,
    val message: String,
    val column: String? = null,
)

/** Counters of a streaming parse; everything the dashboard needs without keeping the rows. */
@Serializable
data class ParseSummary(
    val header: List<String>,
    val columnCount: Int,
    /** Data records seen (blank lines excluded). */
    val recordCount: Long,
    /** Records turned into rows (records minus malformed ones). */
    val rowCount: Long,
    val malformedCount: Long,
    val kindCounts: Map<RowKind, Long>,
    val issueCounts: Map<IssueCode, Long>,
    val fatal: Boolean,
)

/** Everything parsed from a file, held in memory: use [RangeTestCsv.parse] with a callback for very large files. */
@Serializable
data class ParseResult(
    val summary: ParseSummary,
    val rows: List<MeshtasticRangeTestRow>,
    val issues: List<ParseIssue>,
    /** The transmitter placemark of a KML export (its node-DB position at export time); null for CSV. */
    val target: KmlTarget? = null,
)

/** Target (transmitter) placemark of a KML export. */
@Serializable data class KmlTarget(val name: String, val position: org.meshtastic.core.rfsim.geo.LatLon?)
