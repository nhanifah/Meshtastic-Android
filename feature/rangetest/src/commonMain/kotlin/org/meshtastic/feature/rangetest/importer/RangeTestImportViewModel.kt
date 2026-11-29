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

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.koin.core.annotation.InjectedParam
import org.koin.core.annotation.KoinViewModel
import org.meshtastic.core.common.util.CommonUri
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.core.repository.FileService
import org.meshtastic.core.rfsim.ingest.MeasurementSession
import org.meshtastic.core.rfsim.ingest.SessionMetadata
import org.meshtastic.core.rfsim.model.ValueSource
import org.meshtastic.core.ui.viewmodel.safeLaunch
import org.meshtastic.feature.rangetest.analysis.RangeTestAnalysis

/**
 * Import flow: the picked file is staged (checksum, duplicates refused) and parsed, the preview is recomputed whenever
 * the metadata changes (transmitter position and direct-link declaration change distances and attribution), and
 * confirming stores it and creates the Room session.
 */
@KoinViewModel
@Suppress("TooManyFunctions")
class RangeTestImportViewModel(
    @InjectedParam private val uri: String,
    private val repository: RangeTestImportRepository,
    private val fileService: FileService,
    private val dispatchers: CoroutineDispatchers,
) : ViewModel() {
    private val stateFlow = MutableStateFlow(ImportUiState())
    val state: StateFlow<ImportUiState> = stateFlow.asStateFlow()

    private var staged: StagedImport? = null
    private var confirmed = false

    init {
        safeLaunch(tag = "rangeTestImportStage") { stage() }
        safeLaunch(tag = "rangeTestImportAnalyze") { analyzeOnChange() }
    }

    fun editField(path: String, text: String) {
        val field = MetadataFields.byPath(path) ?: return
        stateFlow.update { s ->
            val meta = s.metadata ?: return@update s
            val edited = MetadataEditor.edit(meta, field, text)
            if (edited == null) {
                s.copy(invalidFields = s.invalidFields + path)
            } else {
                s.copy(metadata = edited, invalidFields = s.invalidFields - path)
            }
        }
    }

    fun setSource(path: String, source: ValueSource) = updateMetadata { MetadataEditor.setSource(it, path, source) }

    fun declareDirectLink(reason: String?) = updateMetadata { MetadataEditor.declareDirectLink(it, reason) }

    /**
     * Replaces the form with a saved metadata JSON (e.g. one exported from an earlier session), provenance included.
     */
    fun loadMetadataJson(text: String) {
        val current = staged ?: return
        val fromFile = repository.initialMetadata(current)
        val loaded = runCatching {
            MetadataEditor.mergeLoaded(fromFile, SessionMetadata.fromJson(text).copy(sessionId = current.storeId))
        }
            .getOrNull()
        stateFlow.update { s ->
            if (loaded == null) {
                s.copy(metadataJsonInvalid = true)
            } else {
                s.copy(metadata = loaded, metadataJsonInvalid = false, formVersion = s.formVersion + 1)
            }
        }
    }

    fun loadMetadataFile(file: CommonUri) {
        safeLaunch(tag = "rangeTestImportMetadataFile") {
            var text: String? = null
            fileService.read(file) { text = it.readUtf8() }
            text?.let(::loadMetadataJson) ?: stateFlow.update { it.copy(metadataJsonInvalid = true) }
        }
    }

    fun confirm() {
        val current = staged ?: return
        val meta = stateFlow.value.metadata ?: return
        stateFlow.update { it.copy(phase = ImportPhase.SAVING) }
        safeLaunch(tag = "rangeTestImportConfirm") {
            when (val outcome = repository.confirm(current, meta)) {
                is ConfirmOutcome.Imported -> {
                    confirmed = true
                    stateFlow.update { it.copy(phase = ImportPhase.DONE, roomSessionId = outcome.roomSessionId) }
                }

                is ConfirmOutcome.Duplicate ->
                    stateFlow.update { it.copy(phase = ImportPhase.DUPLICATE, duplicateStoreId = outcome.storeId) }

                is ConfirmOutcome.Failed ->
                    stateFlow.update { it.copy(phase = ImportPhase.FAILED, failure = outcome.reason) }
            }
        }
    }

    /** For a duplicate whose session is missing from this database (another radio's DB): add it here. */
    fun relinkDuplicate() {
        val id = stateFlow.value.duplicateStoreId ?: return
        safeLaunch(tag = "rangeTestImportRelink") {
            val roomId = repository.relink(id)
            stateFlow.update { it.copy(phase = ImportPhase.DONE, roomSessionId = roomId) }
        }
    }

    override fun onCleared() {
        if (!confirmed) staged?.let(repository::discard)
        super.onCleared()
    }

    private suspend fun stage() {
        val name = CommonUri.parse(uri).lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: DEFAULT_NAME
        var outcome: StageOutcome? = null
        val read = fileService.read(CommonUri.parse(uri)) { source -> outcome = repository.stage(source, name) }
        when (val result = outcome) {
            is StageOutcome.Staged -> {
                staged = result.staged
                stateFlow.value = ImportUiState.preview(result.staged, repository.initialMetadata(result.staged))
            }

            is StageOutcome.Duplicate ->
                stateFlow.value =
                    ImportUiState(
                        phase = ImportPhase.DUPLICATE,
                        fileName = name,
                        duplicateStoreId = result.storeId,
                        duplicateSessionId = result.linkedSessionId,
                    )

            is StageOutcome.Failed -> stateFlow.value = ImportUiState(ImportPhase.FAILED, name, failure = result.reason)

            null ->
                stateFlow.value =
                    ImportUiState(ImportPhase.FAILED, name, failure = if (read) null else ImportFailure.READ_FAILED)
        }
    }

    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    private suspend fun analyzeOnChange() {
        stateFlow
            .map { it.metadata }
            .filterNotNull()
            .distinctUntilChanged()
            .debounce(ANALYSIS_DEBOUNCE_MS)
            .mapLatest { meta -> meta to analyze(meta) }
            .collect { (meta, preview) ->
                stateFlow.update { s -> if (s.metadata == meta) s.copy(analysis = preview) else s }
            }
    }

    private suspend fun analyze(meta: MeasurementSession): ImportAnalysis? {
        val rows = staged?.parsed?.rows ?: return null
        return withContext(dispatchers.default) {
            val qc = RangeTestAnalysis.qc(rows, meta)
            ImportAnalysis(
                qc.flagCounts,
                qc.rejectedCount,
                qc.calibrationEligibleCount,
                qc.metadata,
                RangeTestAnalysis.summarize(qc.measurements, meta),
            )
        }
    }

    private fun updateMetadata(block: (MeasurementSession) -> MeasurementSession) {
        stateFlow.update { s -> s.metadata?.let { s.copy(metadata = block(it)) } ?: s }
    }

    private companion object {
        const val ANALYSIS_DEBOUNCE_MS = 300L
        const val DEFAULT_NAME = "range-test-import"
    }
}
