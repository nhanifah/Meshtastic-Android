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
package org.meshtastic.feature.rangetest.importer

import kotlinx.serialization.KSerializer
import okio.FileSystem
import okio.Path
import org.meshtastic.core.rfsim.ingest.MeasurementSession
import org.meshtastic.core.rfsim.ingest.ParseResult
import org.meshtastic.core.rfsim.ingest.QcResult
import org.meshtastic.core.rfsim.ingest.RFMeasurement
import org.meshtastic.core.rfsim.ingest.SessionMetadata
import org.meshtastic.core.rfsim.ingest.StoredSessionManifest
import org.meshtastic.core.rfsim.ingest.ValidationReport

/**
 * Store for KML imports, mirroring what `RangeTestStore` keeps for CSV (raw bytes, measurements, validation report,
 * metadata, manifest written last; private by default). It exists because `RangeTestStore.import` parses CSV only; the
 * KML parse, normalization and QC still come from `core:rfsim`.
 */
internal class KmlSessionStore(private val fileSystem: FileSystem, root: Path) {
    private val sessionsDir = root / "sessions"

    fun manifests(): List<StoredSessionManifest> = if (fileSystem.exists(sessionsDir)) {
        fileSystem.list(sessionsDir).mapNotNull { read(it / MANIFEST, StoredSessionManifest.serializer()) }
    } else {
        emptyList()
    }

    fun exists(id: String): Boolean = fileSystem.exists(sessionsDir / id / MANIFEST)

    /**
     * Moves the staged raw file in and writes the derived files; the manifest goes last so a crash leaves no session.
     */
    @Suppress("LongParameterList")
    fun save(staged: StagedImport, parsed: ParseResult, qc: QcResult, session: MeasurementSession, importedAtMs: Long) {
        val dir = sessionsDir / staged.storeId
        fileSystem.deleteRecursively(dir)
        fileSystem.createDirectories(dir)
        fileSystem.atomicMove(staged.stagingPath, dir / RAW)
        fileSystem.write(dir / MEASUREMENTS) {
            qc.measurements.forEach {
                writeUtf8(LINE_JSON.encodeToString(RFMeasurement.serializer(), it)).writeUtf8("\n")
            }
        }
        val report =
            ValidationReport(
                summary = parsed.summary,
                issues = parsed.issues.take(MAX_ISSUES),
                issuesTruncated = parsed.issues.size > MAX_ISSUES,
                qcFlagCounts = qc.flagCounts,
                qcRejected = qc.rejectedCount,
                calibrationEligible = qc.calibrationEligibleCount,
                segments = qc.segments,
                metadata = qc.metadata,
            )
        write(dir / REPORT, ValidationReport.serializer(), report)
        write(dir / METADATA, MeasurementSession.serializer(), session)
        val manifest =
            StoredSessionManifest(
                sessionId = staged.storeId,
                sha256 = staged.sha256,
                originalFileName = staged.fileName,
                sizeBytes = staged.sizeBytes,
                importedAtMs = importedAtMs,
                rowCount = parsed.summary.rowCount,
            )
        write(dir / MANIFEST, StoredSessionManifest.serializer(), manifest)
    }

    fun measurements(id: String): List<RFMeasurement> {
        val path = sessionsDir / id / MEASUREMENTS
        if (!fileSystem.exists(path)) return emptyList()
        return fileSystem.read(path) {
            generateSequence { readUtf8Line() }
                .filter { it.isNotBlank() }
                .map { LINE_JSON.decodeFromString(RFMeasurement.serializer(), it) }
                .toList()
        }
    }

    fun metadata(id: String): MeasurementSession? = read(sessionsDir / id / METADATA, MeasurementSession.serializer())

    fun writeMetadata(id: String, session: MeasurementSession) =
        write(sessionsDir / id / METADATA, MeasurementSession.serializer(), session)

    fun report(id: String): ValidationReport? = read(sessionsDir / id / REPORT, ValidationReport.serializer())

    fun delete(id: String): Boolean {
        val dir = sessionsDir / id
        val existed = fileSystem.exists(dir)
        if (existed) fileSystem.deleteRecursively(dir)
        return existed
    }

    private fun <T> write(path: Path, serializer: KSerializer<T>, value: T) {
        fileSystem.write(path) { writeUtf8(SessionMetadata.json.encodeToString(serializer, value)) }
    }

    private fun <T> read(path: Path, serializer: KSerializer<T>): T? = if (fileSystem.exists(path)) {
        fileSystem.read(path) { SessionMetadata.json.decodeFromString(serializer, readUtf8()) }
    } else {
        null
    }

    private companion object {
        const val RAW = "raw.kml"
        const val MEASUREMENTS = "measurements.jsonl"
        const val REPORT = "report.json"
        const val METADATA = "metadata.json"
        const val MANIFEST = "manifest.json"
        const val MAX_ISSUES = 1000
        val LINE_JSON =
            kotlinx.serialization.json.Json {
                encodeDefaults = false
                ignoreUnknownKeys = true
            }
    }
}
