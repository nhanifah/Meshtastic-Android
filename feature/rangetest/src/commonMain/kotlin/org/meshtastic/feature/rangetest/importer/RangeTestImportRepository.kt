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

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okio.BufferedSource
import okio.FileSystem
import okio.HashingSink
import okio.Path
import okio.buffer
import okio.use
import org.meshtastic.core.database.dao.RangeTestDao
import org.meshtastic.core.rfsim.ingest.ImportOutcome
import org.meshtastic.core.rfsim.ingest.MeasurementSession
import org.meshtastic.core.rfsim.ingest.ParseResult
import org.meshtastic.core.rfsim.ingest.RFMeasurement
import org.meshtastic.core.rfsim.ingest.RangeTestCsv
import org.meshtastic.core.rfsim.ingest.RangeTestKml
import org.meshtastic.core.rfsim.ingest.ValidationReport
import org.meshtastic.feature.rangetest.analysis.RangeTestAnalysis

/**
 * Imports native range-test CSV and the app's KML export: stage (copy + SHA-256, duplicates refused), preview, then
 * confirm into the store and the existing Room tables. Imports are private: they live in app storage only, and deleting
 * the session deletes the raw file with it.
 */
@Suppress("TooManyFunctions")
class RangeTestImportRepository
internal constructor(
    private val stores: ImportStores,
    private val dao: RangeTestDao,
    private val now: () -> Long,
    private val io: CoroutineDispatcher,
) {
    constructor(
        fileSystem: FileSystem,
        root: Path,
        dao: RangeTestDao,
        now: () -> Long,
        io: CoroutineDispatcher,
    ) : this(ImportStores(fileSystem, root), dao, now, io)

    private val fs = stores.fileSystem
    private val room = ImportRoomWriter(dao)
    private var stagingCounter = 0L

    /** Copies [source] into staging while hashing it, refuses a known checksum, and parses the file. */
    suspend fun stage(source: BufferedSource, fileName: String): StageOutcome = withContext(io) {
        fs.createDirectories(stores.stagingDir)
        val tmp = stores.stagingDir / "${now()}-${stagingCounter++}.part"
        val hashing = HashingSink.sha256(fs.sink(tmp))
        val size = hashing.buffer().use { it.writeAll(source) }
        val sha = hashing.hash.hex()
        val id = sha.take(STORE_ID_HEX_DIGITS)
        if (stores.exists(id)) {
            fs.delete(tmp)
            return@withContext StageOutcome.Duplicate(id, sha, dao.getSessionsByImportId(id).firstOrNull()?.id)
        }
        val format = fs.read(tmp) { ImportFormat.sniff(peek().readUtf8(minOf(size, SNIFF_BYTES))) }
        val parsed = fs.read(tmp) { parse(format, this) }
        if (parsed.summary.fatal || parsed.rows.isEmpty()) {
            fs.delete(tmp)
            StageOutcome.Failed(ImportFailure.NOT_A_RANGE_TEST_FILE)
        } else {
            StageOutcome.Staged(StagedImport(tmp, sha, size, fileName, format, parsed))
        }
    }

    /** The metadata a new import starts from: unknown everywhere, except what the file itself states (KML target). */
    fun initialMetadata(staged: StagedImport): MeasurementSession = when (staged.format) {
        ImportFormat.KML -> RangeTestKml.session(staged.parsed, staged.storeId)
        ImportFormat.CSV -> MeasurementSession(sessionId = staged.storeId)
    }

    /** Stores the staged file with [metadata] and inserts its RECEIVER session into Room. */
    suspend fun confirm(staged: StagedImport, metadata: MeasurementSession): ConfirmOutcome = withContext(io) {
        val id = staged.storeId
        val session = metadata.copy(sessionId = id)
        val importedAt = now()
        val stored =
            when (staged.format) {
                ImportFormat.CSV -> storeCsv(staged, session, importedAt)

                ImportFormat.KML -> {
                    val qc = RangeTestAnalysis.qc(staged.parsed.rows, session)
                    stores.kml.save(staged, staged.parsed, qc, session, importedAt)
                    null
                }
            }
        if (stored != null) return@withContext stored
        val measurements = stores.measurements(id)
        val record =
            ImportRecord(
                storeId = id,
                format = staged.format,
                fileName = staged.fileName,
                sha256 = staged.sha256,
                importedAtMs = importedAt,
                timestampsAvailable = staged.format == ImportFormat.CSV,
                roomRowsSkipped = ImportRoomMapper.skipped(measurements),
            )
        stores.writeRecord(record)
        ConfirmOutcome.Imported(room.insert(record, session, measurements), record)
    }

    /** Deletes a staged file the user did not confirm. */
    fun discard(staged: StagedImport) = fs.delete(staged.stagingPath, mustExist = false)

    /** Re-creates this database's Room session for a stored import (e.g. after switching to another radio's DB). */
    suspend fun relink(storeId: String): Long? = withContext(io) {
        val record = stores.record(storeId) ?: return@withContext null
        val session = stores.metadata(storeId) ?: MeasurementSession(sessionId = storeId)
        room.insert(record, session, stores.measurements(storeId))
    }

    /** Deletes a Room session; an imported one also loses its stored raw file once no session here refers to it. */
    suspend fun deleteSession(roomSessionId: Long) = withContext(io) {
        val importId = dao.getSession(roomSessionId)?.importId
        dao.deleteSession(roomSessionId)
        if (importId != null && dao.getSessionsByImportId(importId).isEmpty()) stores.delete(importId)
    }

    suspend fun record(storeId: String): ImportRecord? = withContext(io) { stores.record(storeId) }

    suspend fun measurements(storeId: String): List<RFMeasurement> = withContext(io) { stores.measurements(storeId) }

    suspend fun metadata(storeId: String): MeasurementSession? = withContext(io) { stores.metadata(storeId) }

    suspend fun report(storeId: String): ValidationReport? = withContext(io) { stores.report(storeId) }

    private fun storeCsv(staged: StagedImport, session: MeasurementSession, importedAt: Long): ConfirmOutcome? {
        val outcome =
            fs.source(staged.stagingPath).use { src ->
                stores.csv.import(src, staged.fileName, importedAt, session)
            }
        fs.delete(staged.stagingPath, mustExist = false)
        return when (outcome) {
            is ImportOutcome.Imported -> null
            is ImportOutcome.Duplicate -> ConfirmOutcome.Duplicate(outcome.existingSessionId)
            is ImportOutcome.Rejected -> ConfirmOutcome.Failed(ImportFailure.NOT_A_RANGE_TEST_FILE)
        }
    }

    private fun parse(format: ImportFormat, source: BufferedSource): ParseResult = when (format) {
        ImportFormat.CSV -> RangeTestCsv.read(source)
        ImportFormat.KML -> RangeTestKml.read(source)
    }

    private companion object {
        const val STORE_ID_HEX_DIGITS = 16
        const val SNIFF_BYTES = 512L
    }
}
