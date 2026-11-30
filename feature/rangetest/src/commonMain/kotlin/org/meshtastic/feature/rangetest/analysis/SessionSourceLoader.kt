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

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.meshtastic.core.database.dao.RangeTestDao
import org.meshtastic.core.database.entity.RangeTestSessionEntity
import org.meshtastic.feature.rangetest.importer.RangeTestImportRepository

/**
 * The rfsim measurements and metadata of one Room session: imported sessions read the stored rfsim measurements (so a
 * KML session stays untimed); sessions recorded in the app are normalized and QC'd from their Room samples. Null when
 * an imported session's stored file or metadata is gone.
 */
internal suspend fun loadSessionSource(
    entity: RangeTestSessionEntity,
    dao: RangeTestDao,
    repository: RangeTestImportRepository,
    dispatcher: CoroutineDispatcher,
): DashboardSource? = withContext(dispatcher) {
    val importId = entity.importId
    if (importId == null) {
        val meta = RangeTestAnalysis.recordedSession(entity)
        val rows = RangeTestAnalysis.recordedRows(dao.getSamplesSnapshot(entity.id))
        DashboardSource(entity, null, meta, RangeTestAnalysis.qc(rows, meta).measurements)
    } else {
        val meta = repository.metadata(importId)
        val measurements = repository.measurements(importId)
        if (meta == null || measurements.isEmpty()) {
            null
        } else {
            DashboardSource(entity, repository.record(importId), meta, measurements)
        }
    }
}
