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

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.koin.core.annotation.InjectedParam
import org.koin.core.annotation.KoinViewModel
import org.meshtastic.core.common.util.CommonUri
import org.meshtastic.core.database.dao.RangeTestDao
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.core.repository.FileService
import org.meshtastic.core.rfsim.ingest.MeasurementFilter
import org.meshtastic.core.rfsim.ingest.Redaction
import org.meshtastic.core.ui.viewmodel.safeLaunch
import org.meshtastic.feature.rangetest.RangeTestExportResult
import org.meshtastic.feature.rangetest.importer.RangeTestImportRepository

/**
 * Session dashboard: every number comes from `core:rfsim` ([AnalysisSummary] = PdrReport + SessionStatistics) over the
 * measurements that pass the current [MeasurementFilter]. Imported sessions read the stored rfsim measurements (so a
 * KML session stays untimed); sessions recorded in the app are normalized from their Room samples.
 */
@KoinViewModel
class RangeTestDashboardViewModel(
    @InjectedParam private val sessionId: Long,
    private val dao: RangeTestDao,
    private val repository: RangeTestImportRepository,
    private val fileService: FileService,
    private val dispatchers: CoroutineDispatchers,
) : ViewModel() {
    private val loaded = MutableStateFlow<DashboardSource?>(null)
    private val filter = MutableStateFlow(MeasurementFilter())
    private val stateFlow = MutableStateFlow(DashboardUiState())
    val state: StateFlow<DashboardUiState> = stateFlow.asStateFlow()

    private val exportEvents = MutableSharedFlow<RangeTestExportResult>(extraBufferCapacity = 1)
    val exportResults: SharedFlow<RangeTestExportResult> = exportEvents.asSharedFlow()

    init {
        safeLaunch(tag = "rangeTestDashboardLoad") { load() }
        safeLaunch(tag = "rangeTestDashboardCompute") { compute() }
    }

    fun setFilter(value: MeasurementFilter) {
        filter.value = value
    }

    fun exportReproducibility(uri: CommonUri) {
        val source = loaded.value ?: return
        val value = SessionReproducibility(source.metadata, source.record, filter = filter.value)
        safeLaunch(tag = "rangeTestExportMetadata") {
            report(fileService.write(uri) { MeasurementExport.writeReproducibility(it, value) })
        }
    }

    /** Exports the measurements passing the current filter, protected by [choice]. */
    fun exportMeasurements(uri: CommonUri, choice: RedactionChoice) {
        val source = loaded.value ?: return
        val current = filter.value
        safeLaunch(tag = "rangeTestExportMeasurements") {
            val export =
                withContext(dispatchers.default) {
                    Redaction.apply(current.apply(source.measurements, listOf(source.metadata)), choice.mode)
                }
            val ok =
                fileService.write(uri) { sink ->
                    if (choice.isCsv) {
                        MeasurementExport.writeCsv(sink, export.measurements)
                    } else {
                        MeasurementExport.writeGrid(sink, export)
                    }
                }
            report(ok)
        }
    }

    private suspend fun load() {
        val entity = dao.getSession(sessionId)
        val importId = entity?.importId
        val source =
            withContext(dispatchers.default) {
                when {
                    entity == null -> null

                    importId == null -> {
                        val meta = RangeTestAnalysis.recordedSession(entity)
                        val rows = RangeTestAnalysis.recordedRows(dao.getSamplesSnapshot(sessionId))
                        DashboardSource(entity, null, meta, RangeTestAnalysis.qc(rows, meta).measurements)
                    }

                    else -> {
                        val meta = repository.metadata(importId)
                        val measurements = repository.measurements(importId)
                        if (meta == null || measurements.isEmpty()) {
                            null
                        } else {
                            DashboardSource(entity, repository.record(importId), meta, measurements)
                        }
                    }
                }
            }
        stateFlow.update { it.copy(loading = false, session = entity, sourceMissing = source == null) }
        loaded.value = source
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun compute() {
        combine(loaded.filterNotNull(), filter) { source, f -> source to f }
            .mapLatest { (source, f) -> withContext(dispatchers.default) { DashboardUiState.from(source, f) } }
            .collect { computed -> stateFlow.update { computed.copy(session = it.session) } }
    }

    private fun report(ok: Boolean) {
        exportEvents.tryEmit(if (ok) RangeTestExportResult.SUCCESS else RangeTestExportResult.FAILURE)
    }
}
