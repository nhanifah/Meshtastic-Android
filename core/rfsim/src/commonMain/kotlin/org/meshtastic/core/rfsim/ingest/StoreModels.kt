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

import kotlinx.serialization.Serializable

/** Validation report stored next to an import (and returned by previews). Issue list capped; counts are complete. */
@Serializable
data class ValidationReport(
    val summary: ParseSummary,
    val issues: List<ParseIssue>,
    val issuesTruncated: Boolean,
    val qcFlagCounts: Map<QcFlag, Int> = emptyMap(),
    val qcRejected: Int = 0,
    val calibrationEligible: Int = 0,
    val segments: List<SegmentInfo> = emptyList(),
    val metadata: MetadataCompleteness? = null,
)

/** What the store knows about an imported file. [private] is true unless the user explicitly shares it. */
@Serializable
data class StoredSessionManifest(
    val sessionId: String,
    val sha256: String,
    val originalFileName: String,
    val sizeBytes: Long,
    val importedAtMs: Long,
    val rowCount: Long,
    val private: Boolean = true,
    val formatVersion: Int = 1,
)

/** Result of [RangeTestStore.import]. */
@Serializable
sealed interface ImportOutcome {
    @Serializable data class Imported(val manifest: StoredSessionManifest, val report: ValidationReport) : ImportOutcome

    /** The same bytes were imported before (same SHA-256); nothing was stored. */
    @Serializable data class Duplicate(val existingSessionId: String, val sha256: String) : ImportOutcome

    /** The file could not be parsed at all (no header / required column); nothing was stored. */
    @Serializable data class Rejected(val sha256: String, val report: ValidationReport) : ImportOutcome
}

/** First rows of a file plus its full validation report, without storing anything. */
@Serializable
data class ImportPreview(val sha256: String, val rows: List<MeshtasticRangeTestRow>, val report: ValidationReport)
