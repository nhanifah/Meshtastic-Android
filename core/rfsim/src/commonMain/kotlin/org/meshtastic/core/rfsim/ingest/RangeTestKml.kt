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
import okio.ByteString.Companion.encodeUtf8
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.model.ValueSource

/**
 * Reader for the app's own KML export (`feature/rangetest` `RangeTestExport.writeKml`): an optional first Point
 * placemark for the target (transmitter, its node-DB position), a `Route` LineString of the TRACK fixes in order, then
 * one placemark per beacon in recording order, named `seq N snr X rssi Y hops Z` (RECEIVED, `?` = unknown) or `missed
 * seq N` (MISSED).
 *
 * The export has **no timestamps, accuracy, location source or distance**: those stay null, rows get the NO_TIMESTAMP
 * flag downstream, and ordering follows the placemark order ([MeshtasticRangeTestRow.recordIndex]; `placemark_order` in
 * `rawRow`). Times are never reconstructed from an assumed speed. Placemarks are read one at a time from the source.
 */
object RangeTestKml {
    const val ORIGIN_KML_TARGET = "kml-target (exporter node-DB position)"
    private const val TARGET_CONFIDENCE = 0.8
    private val COLUMNS = listOf("placemark_order", "route_index", "name", "style_url", "latitude", "longitude")
    private val END = "</Placemark>".encodeUtf8()
    private val RECEIVED = Regex("""^seq (\S+) snr (\S+) rssi (\S+) hops (\S+)$""")
    private val MISSED = Regex("""^missed seq (\S+)$""")

    fun read(source: BufferedSource): ParseResult {
        val state = KmlState()
        var ordinal = 0L
        while (true) {
            val i = source.indexOf(END)
            if (i < 0) break
            val chunk = source.readUtf8(i + END.size)
            ordinal++
            placemark(chunk.substring(chunk.lastIndexOf("<Placemark>").coerceAtLeast(0)), ordinal, state)
        }
        if (ordinal == 0L) state.issue(0, IssueSeverity.FATAL, IssueCode.EMPTY_FILE, "no placemarks")
        val summary =
            ParseSummary(
                header = COLUMNS,
                columnCount = COLUMNS.size,
                recordCount = state.rows.size.toLong() + state.malformed,
                rowCount = state.rows.size.toLong(),
                malformedCount = state.malformed,
                kindCounts = state.rows.groupingBy { it.kind }.eachCount().mapValues { it.value.toLong() },
                issueCounts = state.issues.groupingBy { it.code }.eachCount().mapValues { it.value.toLong() },
                fatal = ordinal == 0L,
            )
        return ParseResult(summary, state.rows, state.issues, state.target)
    }

    /**
     * Session metadata from a KML read: the target position becomes the transmitter position, marked MEASURED with
     * origin [ORIGIN_KML_TARGET] (it is what the app's node DB held at export time, not a surveyed antenna position).
     */
    fun session(result: ParseResult, sessionId: String): MeasurementSession {
        val target = result.target
        val base =
            MeasurementSession(
                sessionId = sessionId,
                name = target?.name,
                transmitter = StationInfo(nodeName = target?.name, position = target?.position),
                hopSemantics = HopSemantics.UNKNOWN,
            )
        return if (target?.position == null) {
            base
        } else {
            base.withProvenance(MetadataPaths.TX_POSITION, ValueSource.MEASURED, TARGET_CONFIDENCE, ORIGIN_KML_TARGET)
        }
    }

    private fun placemark(text: String, ordinal: Long, state: KmlState) {
        val name = tag(text, "name")?.let(::unescape)?.trim().orEmpty()
        val style = tag(text, "styleUrl")?.trim()?.removePrefix("#")
        val coordinates = tag(text, "coordinates")?.let(::coordinates).orEmpty()
        val line = text.contains("<LineString>")
        when {
            ordinal == 1L && !line && !RECEIVED.matches(name) && !MISSED.matches(name) ->
                state.target = KmlTarget(name, coordinates.firstOrNull())

            line ->
                coordinates.forEachIndexed { i, p ->
                    state.add(ordinal, RowKind.TRACK, "TRACK", null, p, Signal(), name, style, i)
                }

            else -> beacon(name, style, coordinates.firstOrNull(), ordinal, state)
        }
    }

    private fun beacon(name: String, style: String?, p: LatLon?, ordinal: Long, state: KmlState) {
        if (p == null) {
            state.issue(ordinal, IssueSeverity.WARNING, IssueCode.MISSING_COORDINATES, "'$name' has no point")
        }
        val received = RECEIVED.matchEntire(name)
        val missed = MISSED.matchEntire(name)
        when {
            received != null -> {
                val (seq, snr, rssi) = received.destructured
                val hops = received.groupValues.last()
                val signal =
                    Signal(number(snr, ordinal, state), number(rssi, ordinal, state), integer(hops, ordinal, state))
                state.add(ordinal, RowKind.RECEIVED, "RECEIVED", integer(seq, ordinal, state), p, signal, name, style)
            }

            missed != null -> {
                val seq = integer(missed.groupValues[1], ordinal, state)
                state.add(ordinal, RowKind.MISSED, "MISSED", seq, p, Signal(), name, style)
            }

            else -> {
                val message = "unknown placemark '$name' kept"
                state.issue(ordinal, IssueSeverity.WARNING, IssueCode.UNKNOWN_PLACEMARK, message)
                state.add(ordinal, RowKind.UNKNOWN, name, null, p, Signal(), name, style)
            }
        }
    }

    private fun number(text: String, ordinal: Long, state: KmlState): Double? {
        val value = text.toDoubleOrNull()?.takeIf { it.isFinite() }
        if (value == null && text != "?") {
            state.issue(ordinal, IssueSeverity.WARNING, IssueCode.UNPARSEABLE_NUMBER, "'$text'")
        }
        return value
    }

    private fun integer(text: String, ordinal: Long, state: KmlState): Long? =
        number(text, ordinal, state)?.takeIf { it == kotlin.math.floor(it) }?.toLong()

    private fun tag(text: String, name: String): String? {
        val open = "<$name>"
        val start = text.indexOf(open)
        val end = if (start < 0) -1 else text.indexOf("</$name>", start)
        return if (end < 0) null else text.substring(start + open.length, end)
    }

    /** KML `lon,lat[,alt]` tuples separated by whitespace; the altitude is ignored (the exporter writes none). */
    private fun coordinates(text: String): List<LatLon> = text.trim().split(Regex("\\s+")).mapNotNull { tuple ->
        val parts = tuple.split(',')
        val lon = parts.getOrNull(0)?.toDoubleOrNull()
        val lat = parts.getOrNull(1)?.toDoubleOrNull()
        if (lon == null || lat == null) null else LatLon(lat, lon)
    }

    private fun unescape(text: String): String = text
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")
}

/** RSSI/SNR/hops parsed from a beacon placemark name. */
internal data class Signal(val snrDb: Double? = null, val rssiDbm: Double? = null, val hops: Long? = null)

/** Accumulated rows and issues of one KML read. */
internal class KmlState {
    val rows = ArrayList<MeshtasticRangeTestRow>()
    val issues = ArrayList<ParseIssue>()
    var target: KmlTarget? = null
    var malformed = 0L

    fun issue(ordinal: Long, severity: IssueSeverity, code: IssueCode, message: String) {
        issues += ParseIssue(ordinal, severity, code, message)
    }

    @Suppress("LongParameterList")
    fun add(
        ordinal: Long,
        kind: RowKind,
        rawKind: String,
        seq: Long?,
        p: LatLon?,
        signal: Signal,
        name: String,
        style: String?,
        routeIndex: Int? = null,
    ) {
        rows +=
            MeshtasticRangeTestRow(
                lineNumber = ordinal,
                recordIndex = rows.size.toLong(),
                timeMillis = null,
                kind = kind,
                rawKind = rawKind,
                seq = seq,
                latitude = p?.latitude,
                longitude = p?.longitude,
                accuracyM = null,
                locationSource = null,
                rssiDbm = signal.rssiDbm,
                snrDb = signal.snrDb,
                hops = signal.hops?.toInt(),
                distanceM = null,
                rawRow =
                mapOf(
                    "placemark_order" to ordinal.toString(),
                    "route_index" to routeIndex?.toString(),
                    "name" to name,
                    "style_url" to style,
                    "latitude" to p?.latitude?.toString(),
                    "longitude" to p?.longitude?.toString(),
                ),
            )
    }
}
