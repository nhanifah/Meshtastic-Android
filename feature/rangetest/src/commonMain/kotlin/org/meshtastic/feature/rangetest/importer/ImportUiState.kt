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

import org.meshtastic.core.rfsim.ingest.MeasurementSession
import org.meshtastic.core.rfsim.ingest.MetadataCompleteness
import org.meshtastic.core.rfsim.ingest.ParseIssue
import org.meshtastic.core.rfsim.ingest.ParseSummary
import org.meshtastic.core.rfsim.ingest.QcFlag
import org.meshtastic.core.rfsim.model.ValueSource
import org.meshtastic.feature.rangetest.analysis.AnalysisSummary

/** Callbacks of the metadata form, bundled to keep the composables' parameter lists short. */
class MetadataFormActions(
    val onEdit: (path: String, text: String) -> Unit,
    val onSource: (path: String, source: ValueSource) -> Unit,
    val onDirectLink: (reason: String?) -> Unit,
)

enum class ImportPhase {
    READING,
    PREVIEW,
    SAVING,
    DONE,
    DUPLICATE,
    FAILED,
}

/** What the preview shows for the current metadata: QC outcome, metadata gaps, PDR and statistics. */
data class ImportAnalysis(
    val qcFlagCounts: Map<QcFlag, Int>,
    val qcRejected: Int,
    val calibrationEligible: Int,
    val completeness: MetadataCompleteness,
    val summary: AnalysisSummary,
)

data class ImportUiState(
    val phase: ImportPhase = ImportPhase.READING,
    val fileName: String = "",
    val format: ImportFormat? = null,
    val sizeBytes: Long = 0,
    val sha256: String? = null,
    val parseSummary: ParseSummary? = null,
    val issues: List<ParseIssue> = emptyList(),
    val issueCount: Int = 0,
    val metadata: MeasurementSession? = null,
    val invalidFields: Set<String> = emptySet(),
    val metadataJsonInvalid: Boolean = false,
    /** Bumped when the whole form is replaced (metadata JSON loaded), so the text fields re-read their values. */
    val formVersion: Int = 0,
    val analysis: ImportAnalysis? = null,
    val roomSessionId: Long? = null,
    val duplicateStoreId: String? = null,
    val duplicateSessionId: Long? = null,
    val failure: ImportFailure? = null,
) {
    /** KML carries no times: duration, speeds and time bins are not available, and the UI says so. */
    val timestampsAvailable: Boolean
        get() = format != ImportFormat.KML

    companion object {
        private const val MAX_SHOWN_ISSUES = 50

        fun preview(staged: StagedImport, metadata: MeasurementSession) = ImportUiState(
            phase = ImportPhase.PREVIEW,
            fileName = staged.fileName,
            format = staged.format,
            sizeBytes = staged.sizeBytes,
            sha256 = staged.sha256,
            parseSummary = staged.parsed.summary,
            issues = staged.parsed.issues.take(MAX_SHOWN_ISSUES),
            issueCount = staged.parsed.issues.size,
            metadata = metadata,
        )
    }
}
