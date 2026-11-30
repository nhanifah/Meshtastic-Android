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
import okio.HashingSource
import okio.Path
import okio.Source
import okio.buffer
import okio.use

/**
 * File store for imported range-test CSVs under [root]: one directory per session holding the raw file byte for byte
 * (`raw.csv`), normalized measurements (`measurements.jsonl`, one JSON object per line), the validation report
 * (`report.json`), session metadata (`metadata.json`) and the manifest (`manifest.json`, written last, so a directory
 * without it is an interrupted import and is ignored). The session id is the first 16 hex digits of the SHA-256 of the
 * raw bytes; importing the same bytes again is refused. Sessions are private by default. Not thread-safe: serialize
 * calls per root.
 */
class RangeTestStore(private val fileSystem: FileSystem, private val root: Path) {
    private val sessionsDir = root / "sessions"

    /** Imports [source] (consumed fully), normalizes and QCs it with [session] metadata. */
    @Suppress("ReturnCount")
    fun import(
        source: Source,
        fileName: String,
        importedAtMs: Long,
        session: MeasurementSession? = null,
        qcConfig: QcConfig = QcConfig(),
    ): ImportOutcome {
        fileSystem.createDirectories(sessionsDir)
        val tmp = root / "incoming.tmp"
        val (sha, size) = StoreIo.hashCopy(fileSystem, source, tmp)
        val existing = list().firstOrNull { it.sha256 == sha }
        if (existing != null) {
            fileSystem.delete(tmp)
            return ImportOutcome.Duplicate(existing.sessionId, sha)
        }
        val parsed = fileSystem.source(tmp).buffer().use { RangeTestCsv.read(it) }
        if (parsed.summary.fatal) {
            fileSystem.delete(tmp)
            return ImportOutcome.Rejected(sha, StoreIo.report(parsed, null))
        }
        val id = sha.take(ID_HEX_DIGITS)
        val dir = sessionsDir / id
        fileSystem.deleteRecursively(dir)
        fileSystem.createDirectories(dir)
        fileSystem.atomicMove(tmp, dir / StoreIo.RAW)
        val meta = (session ?: MeasurementSession(sessionId = id)).copy(sessionId = id)
        val qc = MeasurementQc.run(RangeTestNormalizer.normalize(parsed.rows, meta), qcConfig, meta)
        val report = StoreIo.report(parsed, qc)
        StoreIo.writeMeasurements(fileSystem, dir / StoreIo.MEASUREMENTS, qc.measurements)
        StoreIo.write(fileSystem, dir / StoreIo.REPORT, ValidationReport.serializer(), report)
        StoreIo.write(fileSystem, dir / StoreIo.METADATA, MeasurementSession.serializer(), meta)
        val manifest = StoredSessionManifest(id, sha, fileName, size, importedAtMs, parsed.summary.rowCount)
        StoreIo.write(fileSystem, dir / StoreIo.MANIFEST, StoredSessionManifest.serializer(), manifest)
        return ImportOutcome.Imported(manifest, report)
    }

    /** First [maxRows] rows and the full validation report of [source]; nothing is written. */
    fun preview(source: Source, maxRows: Int): ImportPreview {
        val hashing = HashingSource.sha256(source)
        val rows = ArrayList<MeshtasticRangeTestRow>()
        val issues = ArrayList<ParseIssue>()
        val summary =
            hashing.buffer().use { buffered ->
                RangeTestCsv.parse(
                    buffered,
                    onIssue = { if (issues.size <= StoreIo.MAX_STORED_ISSUES) issues += it },
                    onRow = { if (rows.size < maxRows) rows += it },
                )
            }
        return ImportPreview(hashing.hash.hex(), rows, StoreIo.report(ParseResult(summary, emptyList(), issues), null))
    }

    /** Completed imports, by import time. */
    fun list(): List<StoredSessionManifest> = if (fileSystem.exists(sessionsDir)) {
        fileSystem
            .list(sessionsDir)
            .mapNotNull { StoreIo.read(fileSystem, it / StoreIo.MANIFEST, StoredSessionManifest.serializer()) }
            .sortedBy { it.importedAtMs }
    } else {
        emptyList()
    }

    fun manifest(sessionId: String): StoredSessionManifest? =
        StoreIo.read(fileSystem, sessionsDir / sessionId / StoreIo.MANIFEST, StoredSessionManifest.serializer())

    /** Path of the preserved raw file, or null when the session does not exist. */
    fun rawPath(sessionId: String): Path? =
        (sessionsDir / sessionId / StoreIo.RAW).takeIf { manifest(sessionId) != null }

    /** Streams the stored measurements line by line. */
    fun forEachMeasurement(sessionId: String, block: (RFMeasurement) -> Unit) {
        val path = sessionsDir / sessionId / StoreIo.MEASUREMENTS
        if (!fileSystem.exists(path)) return
        fileSystem.read(path) {
            var line = readUtf8Line()
            while (line != null) {
                if (line.isNotBlank()) block(StoreIo.lineJson.decodeFromString(RFMeasurement.serializer(), line))
                line = readUtf8Line()
            }
        }
    }

    fun readMeasurements(sessionId: String): List<RFMeasurement> =
        ArrayList<RFMeasurement>().also { list -> forEachMeasurement(sessionId) { list += it } }

    fun readMetadata(sessionId: String): MeasurementSession? =
        StoreIo.read(fileSystem, sessionsDir / sessionId / StoreIo.METADATA, MeasurementSession.serializer())

    fun readReport(sessionId: String): ValidationReport? =
        StoreIo.read(fileSystem, sessionsDir / sessionId / StoreIo.REPORT, ValidationReport.serializer())

    /** Deletes the session and everything stored for it, raw file included. Returns false if it did not exist. */
    fun delete(sessionId: String): Boolean {
        val dir = sessionsDir / sessionId
        val existed = fileSystem.exists(dir)
        if (existed) fileSystem.deleteRecursively(dir)
        return existed
    }

    private companion object {
        const val ID_HEX_DIGITS = 16
    }
}
