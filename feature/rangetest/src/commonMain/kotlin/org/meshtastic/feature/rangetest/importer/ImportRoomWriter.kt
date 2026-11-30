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

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.meshtastic.core.database.dao.RangeTestDao
import org.meshtastic.core.rfsim.ingest.MeasurementSession
import org.meshtastic.core.rfsim.ingest.RFMeasurement

/** Writes an import's session and samples into Room, in bounded chunks; a failed write leaves no half session. */
internal class ImportRoomWriter(private val dao: RangeTestDao) {
    suspend fun insert(record: ImportRecord, session: MeasurementSession, measurements: List<RFMeasurement>): Long {
        val id = dao.insertSession(ImportRoomMapper.session(record, session, measurements))
        var complete = false
        try {
            ImportRoomMapper.samples(id, measurements, record.timestampsAvailable).chunked(CHUNK).forEach {
                dao.insertSamples(it)
            }
            complete = true
        } finally {
            if (!complete) withContext(NonCancellable) { dao.deleteSession(id) }
        }
        return id
    }

    private companion object {
        const val CHUNK = 500
    }
}
