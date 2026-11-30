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

import kotlinx.serialization.Serializable
import okio.Path
import org.meshtastic.core.rfsim.ingest.ParseResult

/** Which file the user picked: the app's native range-test CSV or its KML export. */
@Serializable
enum class ImportFormat {
    CSV,
    KML,
    ;

    companion object {
        private const val SNIFF_BYTES = 512
        private val BOM = Char(0xFEFF)

        /** By content, not by name (Android content URIs often have no extension): XML/KML starts with `<`. */
        fun sniff(head: String): ImportFormat {
            val text = head.take(SNIFF_BYTES).trimStart(BOM, ' ', '\t', '\r', '\n')
            return if (text.startsWith("<")) KML else CSV
        }
    }
}

/**
 * App-side facts about one stored import, beside the rfsim store's own manifest. [timestampsAvailable] is false for KML
 * (the export has no times): Room then holds a synthetic recording-order key in `time_millis`, and every screen and
 * export must treat those values as order only, never as times.
 */
@Serializable
data class ImportRecord(
    val storeId: String,
    val format: ImportFormat,
    val fileName: String,
    val sha256: String,
    val importedAtMs: Long,
    val timestampsAvailable: Boolean,
    /**
     * Measurements without a native position: kept in the store, but not in Room (its position columns are required).
     */
    val roomRowsSkipped: Int = 0,
)

/** A picked file copied into the store's staging area and parsed, awaiting the user's confirmation. */
class StagedImport(
    val stagingPath: Path,
    val sha256: String,
    val sizeBytes: Long,
    val fileName: String,
    val format: ImportFormat,
    val parsed: ParseResult,
) {
    /** The id the session will get in the store: the first 16 hex digits of the checksum, as RangeTestStore uses. */
    val storeId: String
        get() = sha256.take(STORE_ID_HEX_DIGITS)

    private companion object {
        const val STORE_ID_HEX_DIGITS = 16
    }
}

sealed interface StageOutcome {
    data class Staged(val staged: StagedImport) : StageOutcome

    /** The same bytes (SHA-256) were imported before; [linkedSessionId] is this database's session for it, if any. */
    data class Duplicate(val storeId: String, val sha256: String, val linkedSessionId: Long?) : StageOutcome

    /** The file could not be read, or has no usable header / placemarks; nothing was kept. */
    data class Failed(val reason: ImportFailure, val detail: String? = null) : StageOutcome
}

enum class ImportFailure {
    READ_FAILED,
    NOT_A_RANGE_TEST_FILE,
    STORE_FAILED,
}

sealed interface ConfirmOutcome {
    data class Imported(val roomSessionId: Long, val record: ImportRecord) : ConfirmOutcome

    data class Duplicate(val storeId: String) : ConfirmOutcome

    data class Failed(val reason: ImportFailure, val detail: String? = null) : ConfirmOutcome
}
