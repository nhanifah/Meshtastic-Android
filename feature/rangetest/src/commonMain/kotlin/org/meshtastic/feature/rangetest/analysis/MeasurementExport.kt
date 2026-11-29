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
package org.meshtastic.feature.rangetest.analysis

import kotlinx.serialization.Serializable
import okio.BufferedSink
import org.meshtastic.core.rfsim.ingest.MeasurementFilter
import org.meshtastic.core.rfsim.ingest.MeasurementSession
import org.meshtastic.core.rfsim.ingest.PdrCalculator
import org.meshtastic.core.rfsim.ingest.PdrConfig
import org.meshtastic.core.rfsim.ingest.QcConfig
import org.meshtastic.core.rfsim.ingest.RFMeasurement
import org.meshtastic.core.rfsim.ingest.RangeTestColumns
import org.meshtastic.core.rfsim.ingest.RedactedExport
import org.meshtastic.core.rfsim.ingest.RedactionMode
import org.meshtastic.core.rfsim.ingest.SessionMetadata
import org.meshtastic.feature.rangetest.importer.ImportRecord

/**
 * Everything needed to reproduce a session's analysis: its metadata with provenance, the source file identity (SHA-256,
 * format, untimed flag), the QC and PDR settings the app used, and the dashboard filter in effect.
 */
@Serializable
data class SessionReproducibility(
    val metadata: MeasurementSession,
    val source: ImportRecord?,
    val pdrMetric: String = PdrCalculator.METRIC_NAME,
    val qcConfig: QcConfig = QcConfig(),
    val pdrConfig: PdrConfig = PdrConfig(),
    val filter: MeasurementFilter = MeasurementFilter(),
)

/** User-facing redaction choices; each maps onto a `core:rfsim` [RedactionMode]. */
enum class RedactionChoice(val mode: RedactionMode) {
    EXACT(RedactionMode.Exact),

    /** 3 decimals ≈ 110 m of latitude. */
    ROUNDED(RedactionMode.RoundCoordinates(decimals = 3)),

    /** No individual points: 250 m cells. */
    GRID(RedactionMode.GridAggregation(cellM = 250.0)),

    /** Drops everything within 500 m of the start and end of the route. */
    PRIVACY_ZONE(RedactionMode.PrivacyZone(centers = emptyList(), radiusM = 500.0, includeStartEnd = true)),
    ;

    /** Grid aggregation has no rows, so it is written as JSON cells; the others as native CSV. */
    val isCsv: Boolean
        get() = this != GRID
}

object MeasurementExport {
    private val NUMBER_CLEAN = Regex("\\.0$")

    fun writeReproducibility(sink: BufferedSink, value: SessionReproducibility) {
        sink.writeUtf8(SessionMetadata.json.encodeToString(SessionReproducibility.serializer(), value))
    }

    fun writeGrid(sink: BufferedSink, export: RedactedExport) {
        sink.writeUtf8(SessionMetadata.json.encodeToString(RedactedExport.serializer(), export))
    }

    /**
     * Native range-test CSV columns from (possibly redacted) measurements. Untimed sessions (KML) keep `time_millis`
     * empty; MISSED rows keep their native, inferred-at-recording position, never the interpolated one.
     */
    fun writeCsv(sink: BufferedSink, measurements: List<RFMeasurement>) {
        sink.writeUtf8(RangeTestColumns.NATIVE.joinToString(",")).writeUtf8("\n")
        measurements.forEach { m ->
            val fields =
                listOf(
                    m.timestampMs,
                    m.rawKind,
                    m.seq,
                    m.receiverPosition?.latitude,
                    m.receiverPosition?.longitude,
                    m.gpsAccuracyM,
                    m.locationSource,
                    m.rssiDbm?.let(::clean),
                    m.snrDb,
                    m.hops,
                    m.reportedDistanceM,
                )
            sink.writeUtf8(fields.joinToString(",") { it?.toString().orEmpty() }).writeUtf8("\n")
        }
    }

    /** Integral RSSI as the app writes it (`-97`, not `-97.0`). */
    private fun clean(value: Double): String = value.toString().replace(NUMBER_CLEAN, "")
}
