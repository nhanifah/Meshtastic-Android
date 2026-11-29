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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import org.meshtastic.core.common.util.MeasurementSystem
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.range_test_dashboard_source_missing
import org.meshtastic.core.resources.range_test_dashboard_title
import org.meshtastic.core.resources.range_test_export_done
import org.meshtastic.core.resources.range_test_export_exact
import org.meshtastic.core.resources.range_test_export_failed
import org.meshtastic.core.resources.range_test_export_grid
import org.meshtastic.core.resources.range_test_export_metadata
import org.meshtastic.core.resources.range_test_export_rounded
import org.meshtastic.core.resources.range_test_export_zone
import org.meshtastic.core.resources.range_test_open_map
import org.meshtastic.core.ui.icon.FileDownload
import org.meshtastic.core.ui.icon.Map
import org.meshtastic.core.ui.icon.MeshtasticIcons
import org.meshtastic.core.ui.util.rememberSaveFileLauncher
import org.meshtastic.feature.rangetest.RangeTestExportResult
import org.meshtastic.feature.rangetest.analysis.DashboardUiState
import org.meshtastic.feature.rangetest.analysis.RangeTestDashboardViewModel
import org.meshtastic.feature.rangetest.analysis.RedactionChoice

private val DASHBOARD_MAX_WIDTH = 720.dp

/** Statistics, PDR, charts, QC and metadata warnings of one session, with filters and exports. */
@Composable
fun RangeTestDashboardScreen(
    viewModel: RangeTestDashboardViewModel,
    units: MeasurementSystem,
    onNavigateUp: () -> Unit,
    onOpenMap: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(viewModel) {
        viewModel.exportResults.collect { r ->
            val text =
                if (r == RangeTestExportResult.SUCCESS) {
                    Res.string.range_test_export_done
                } else {
                    Res.string.range_test_export_failed
                }
            snackbar.showSnackbar(getString(text))
        }
    }
    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            BackTopBar(stringResource(Res.string.range_test_dashboard_title), onNavigateUp) {
                state.session?.let { s ->
                    IconButton(onClick = { onOpenMap(s.id) }) {
                        Icon(MeshtasticIcons.Map, contentDescription = stringResource(Res.string.range_test_open_map))
                    }
                    DashboardExportMenu(
                        baseName = "rangetest-${s.importId ?: s.id}",
                        onMetadata = viewModel::exportReproducibility,
                        onMeasurements = viewModel::exportMeasurements,
                    )
                }
            }
        },
    ) { padding ->
        when {
            state.loading ->
                Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }

            state.sourceMissing ->
                Box(Modifier.fillMaxSize().padding(padding).padding(16.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(Res.string.range_test_dashboard_source_missing))
                }

            else -> DashboardContent(state, units, viewModel::setFilter, Modifier.padding(padding))
        }
    }
}

@Composable
private fun DashboardContent(
    state: DashboardUiState,
    units: MeasurementSystem,
    onFilter: (org.meshtastic.core.rfsim.ingest.MeasurementFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    val item = Modifier.widthIn(max = DASHBOARD_MAX_WIDTH).fillMaxWidth()
    val summary = state.summary
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item { SourceCard(state, item) }
        item { DashboardFilters(state.filter, state.bounds, state.signalFilterActive, onFilter, item) }
        if (summary == null) {
            item { CircularProgressIndicator() }
        } else {
            item { PdrCard(summary.pdr, item) }
            item { CountsCard(summary.statistics, state.attribution, item) }
            item { SignalCard(summary.statistics, units, item) }
            item { TimeCard(summary.statistics, units, item) }
            item { ChartsCard(summary.statistics, state.scatter, units, item) }
        }
        state.completeness?.let { c -> item { MetadataGapsCard(c, item) } }
        item { QcFlagsCard(state.qcFlagCounts, state.qcRejected, item) }
    }
}

@Composable
private fun DashboardExportMenu(
    baseName: String,
    onMetadata: (org.meshtastic.core.common.util.CommonUri) -> Unit,
    onMeasurements: (org.meshtastic.core.common.util.CommonUri, RedactionChoice) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf(RedactionChoice.EXACT) }
    val saveMetadata = rememberSaveFileLauncher(onMetadata)
    val saveMeasurements = rememberSaveFileLauncher { uri -> onMeasurements(uri, pending) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(
                MeshtasticIcons.FileDownload,
                contentDescription = stringResource(Res.string.range_test_export_metadata),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.range_test_export_metadata)) },
                onClick = {
                    expanded = false
                    saveMetadata("$baseName-metadata.json", "application/json")
                },
            )
            RedactionChoice.entries.forEach { choice ->
                DropdownMenuItem(
                    text = { Text(stringResource(redactionLabel(choice))) },
                    onClick = {
                        expanded = false
                        pending = choice
                        val suffix = choice.name.lowercase()
                        if (choice.isCsv) {
                            saveMeasurements("$baseName-$suffix.csv", "text/csv")
                        } else {
                            saveMeasurements("$baseName-$suffix.json", "application/json")
                        }
                    },
                )
            }
        }
    }
}

private fun redactionLabel(choice: RedactionChoice) = when (choice) {
    RedactionChoice.EXACT -> Res.string.range_test_export_exact
    RedactionChoice.ROUNDED -> Res.string.range_test_export_rounded
    RedactionChoice.GRID -> Res.string.range_test_export_grid
    RedactionChoice.PRIVACY_ZONE -> Res.string.range_test_export_zone
}

@Composable
internal fun MutedText(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
