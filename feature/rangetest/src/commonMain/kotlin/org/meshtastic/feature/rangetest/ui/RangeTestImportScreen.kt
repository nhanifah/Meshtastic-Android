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
package org.meshtastic.feature.rangetest.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.jetbrains.compose.resources.stringResource
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.range_test_import_analyzing
import org.meshtastic.core.resources.range_test_import_confirm
import org.meshtastic.core.resources.range_test_import_duplicate
import org.meshtastic.core.resources.range_test_import_duplicate_open
import org.meshtastic.core.resources.range_test_import_duplicate_relink
import org.meshtastic.core.resources.range_test_import_failed
import org.meshtastic.core.resources.range_test_import_file
import org.meshtastic.core.resources.range_test_import_file_details
import org.meshtastic.core.resources.range_test_import_issues
import org.meshtastic.core.resources.range_test_import_load_metadata
import org.meshtastic.core.resources.range_test_import_malformed
import org.meshtastic.core.resources.range_test_import_metadata
import org.meshtastic.core.resources.range_test_import_metadata_invalid
import org.meshtastic.core.resources.range_test_import_private
import org.meshtastic.core.resources.range_test_import_rows
import org.meshtastic.core.resources.range_test_import_title
import org.meshtastic.core.resources.range_test_import_untimed
import org.meshtastic.core.ui.util.rememberOpenFileLauncher
import org.meshtastic.feature.rangetest.importer.ImportPhase
import org.meshtastic.feature.rangetest.importer.ImportUiState
import org.meshtastic.feature.rangetest.importer.MetadataFormActions
import org.meshtastic.feature.rangetest.importer.RangeTestImportViewModel

private val IMPORT_MAX_WIDTH = 720.dp

/** Preview of a picked range-test file: what was read, what is wrong or missing, the PDR, and the metadata form. */
@Composable
fun RangeTestImportScreen(
    viewModel: RangeTestImportViewModel,
    onNavigateUp: () -> Unit,
    onShowImportedSession: (Long) -> Unit,
    onOpenSession: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val showSession by rememberUpdatedState(onShowImportedSession)
    // Navigation must fire once per finished import, not on every recomposition as a SideEffect would.
    @Suppress("UnnecessaryLaunchedEffect")
    LaunchedEffect(state.phase, state.roomSessionId) {
        val id = state.roomSessionId
        if (state.phase == ImportPhase.DONE && id != null) showSession(id)
    }
    val pickMetadata = rememberOpenFileLauncher { uri -> uri?.let(viewModel::loadMetadataFile) }
    Scaffold(
        modifier = modifier,
        topBar = { BackTopBar(stringResource(Res.string.range_test_import_title), onNavigateUp) },
    ) { padding ->
        when (state.phase) {
            ImportPhase.READING,
            ImportPhase.SAVING,
            ImportPhase.DONE,
            ->
                Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }

            ImportPhase.DUPLICATE ->
                DuplicateContent(state, viewModel::relinkDuplicate, onOpenSession, Modifier.padding(padding))

            ImportPhase.FAILED ->
                Box(Modifier.fillMaxSize().padding(padding).padding(16.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(Res.string.range_test_import_failed, state.fileName))
                }

            ImportPhase.PREVIEW ->
                PreviewContent(
                    state = state,
                    actions =
                    MetadataFormActions(viewModel::editField, viewModel::setSource, viewModel::declareDirectLink),
                    onLoadMetadata = { pickMetadata("application/json") },
                    onConfirm = viewModel::confirm,
                    modifier = Modifier.padding(padding),
                )
        }
    }
}

@Composable
private fun DuplicateContent(
    state: ImportUiState,
    onRelink: () -> Unit,
    onOpenSession: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
        androidx.compose.foundation.layout.Column(
            Modifier.widthIn(max = IMPORT_MAX_WIDTH),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val storeId = state.duplicateStoreId.orEmpty()
            Text(stringResource(Res.string.range_test_import_duplicate, state.fileName, storeId))
            val linked = state.duplicateSessionId
            if (linked != null) {
                Button(onClick = { onOpenSession(linked) }) {
                    Text(stringResource(Res.string.range_test_import_duplicate_open))
                }
            } else {
                Button(onClick = onRelink) { Text(stringResource(Res.string.range_test_import_duplicate_relink)) }
            }
        }
    }
}

@Composable
private fun PreviewContent(
    state: ImportUiState,
    actions: MetadataFormActions,
    onLoadMetadata: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val itemModifier = Modifier.widthIn(max = IMPORT_MAX_WIDTH).fillMaxWidth()
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item { FileCard(state, itemModifier) }
        item { RowsCard(state, itemModifier) }
        if (state.issues.isNotEmpty()) item { IssuesCard(state, itemModifier) }
        val analysis = state.analysis
        if (analysis == null) {
            item { Text(stringResource(Res.string.range_test_import_analyzing), modifier = itemModifier) }
        } else {
            item { PdrCard(analysis.summary.pdr, itemModifier) }
            item { MetadataGapsCard(analysis.completeness, itemModifier) }
            item { QcFlagsCard(analysis.qcFlagCounts, analysis.qcRejected, itemModifier) }
        }
        item {
            androidx.compose.foundation.layout.Column(itemModifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(Res.string.range_test_import_metadata), style = MaterialTheme.typography.titleLarge)
                OutlinedButton(onClick = onLoadMetadata) {
                    Text(stringResource(Res.string.range_test_import_load_metadata))
                }
                if (state.metadataJsonInvalid) {
                    Text(
                        stringResource(Res.string.range_test_import_metadata_invalid),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
        state.metadata?.let { meta ->
            item { MetadataForm(meta, state.invalidFields, state.formVersion, actions, itemModifier) }
        }
        item {
            Button(onClick = onConfirm, modifier = itemModifier.heightIn(min = 56.dp)) {
                Text(stringResource(Res.string.range_test_import_confirm))
            }
        }
    }
}

@Composable
private fun FileCard(state: ImportUiState, modifier: Modifier = Modifier) {
    SectionCard(stringResource(Res.string.range_test_import_file), modifier) {
        Text(state.fileName, style = MaterialTheme.typography.bodyLarge)
        Text(
            stringResource(
                Res.string.range_test_import_file_details,
                state.format?.name.orEmpty(),
                state.sizeBytes.toString(),
                state.sha256?.take(SHA_SHOWN).orEmpty(),
            ),
            style = MaterialTheme.typography.bodySmall,
        )
        Text(stringResource(Res.string.range_test_import_private), style = MaterialTheme.typography.bodySmall)
        if (!state.timestampsAvailable) {
            Text(
                stringResource(Res.string.range_test_import_untimed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.tertiary,
            )
        }
    }
}

private const val SHA_SHOWN = 16

@Composable
private fun RowsCard(state: ImportUiState, modifier: Modifier = Modifier) {
    val summary = state.parseSummary ?: return
    SectionCard(stringResource(Res.string.range_test_import_rows, summary.rowCount.toString()), modifier) {
        summary.kindCounts.entries
            .sortedBy { it.key.ordinal }
            .forEach { (kind, n) ->
                KeyValue(stringResource(kindLabel(kind)), n.toString())
            }
        KeyValue(stringResource(Res.string.range_test_import_malformed), summary.malformedCount.toString())
    }
}

@Composable
private fun IssuesCard(state: ImportUiState, modifier: Modifier = Modifier) {
    SectionCard(stringResource(Res.string.range_test_import_issues, state.issueCount.toString()), modifier) {
        state.issues.forEach { issue ->
            Text(
                "${humanize(issue.severity.name)} · ${issue.lineNumber}: ${issue.message}",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
