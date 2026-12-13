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
package org.meshtastic.feature.rangetest.ui.survey

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.jetbrains.compose.resources.stringResource
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.site_survey_save_spot
import org.meshtastic.core.resources.site_survey_save_spot_title
import org.meshtastic.core.resources.site_survey_spot_default_name
import org.meshtastic.core.resources.site_survey_stop
import org.meshtastic.core.resources.site_survey_tab_live
import org.meshtastic.core.resources.site_survey_tab_scan
import org.meshtastic.core.resources.site_survey_tab_spots
import org.meshtastic.core.resources.site_survey_title
import org.meshtastic.core.ui.icon.Add
import org.meshtastic.core.ui.icon.MeshtasticIcons
import org.meshtastic.core.ui.icon.Stop
import org.meshtastic.feature.rangetest.survey.SiteSurveyViewModel
import org.meshtastic.feature.rangetest.ui.BackTopBar

private const val TAB_LIVE = 0
private const val TAB_SCAN = 1
private const val TAB_SPOTS = 2

/**
 * Site Survey: find the best place for a node, for example near a cell tower. Live measures the link to a fixed beacon,
 * Channel scan compares the noise on every frequency slot, and Spots ranks the places measured so far.
 */
@Composable
fun SiteSurveyScreen(viewModel: SiteSurveyViewModel, onNavigateUp: () -> Unit, modifier: Modifier = Modifier) {
    val live by viewModel.live.collectAsStateWithLifecycle()
    val summary by viewModel.summary.collectAsStateWithLifecycle()
    val picker by viewModel.picker.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val showAll by viewModel.showAll.collectAsStateWithLifecycle()
    val scan by viewModel.scan.collectAsStateWithLifecycle()
    val plan by viewModel.radioPlan.collectAsStateWithLifecycle()
    val spots by viewModel.spots.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(TAB_LIVE) }
    var saving by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        modifier = modifier,
        topBar = { SurveyTopBar(live.isRunning, onNavigateUp, viewModel::stop) },
        floatingActionButton = { if (tab == TAB_LIVE && live.isRunning) SaveSpotButton { saving = true } },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            SurveyTabs(tab) { tab = it }
            when (tab) {
                TAB_LIVE ->
                    LiveTab(
                        live = live,
                        summary = summary,
                        picker = picker,
                        query = query,
                        showAll = showAll,
                        onQueryChange = viewModel::setQuery,
                        onShowAllChange = viewModel::setShowAll,
                        onPickBeacon = viewModel::selectBeacon,
                        onChangeBeacon = viewModel::stop,
                        onReset = viewModel::resetReadings,
                    )

                TAB_SCAN ->
                    ScanTab(
                        scan = scan,
                        plan = plan,
                        onStart = viewModel::startScan,
                        onStop = viewModel::cancelScan,
                        onUseSlot = viewModel::useSlot,
                    )

                TAB_SPOTS -> SpotsTab(spots = spots, onRename = viewModel::renameSpot, onDelete = viewModel::deleteSpot)

                else -> Unit
            }
        }
    }

    if (saving) {
        NameDialog(
            title = stringResource(Res.string.site_survey_save_spot_title),
            initial = stringResource(Res.string.site_survey_spot_default_name, spots.size + 1),
            onDismiss = { saving = false },
            onConfirm = { name ->
                saving = false
                viewModel.saveSpot(name)
            },
        )
    }
}

@Composable
private fun SurveyTopBar(running: Boolean, onNavigateUp: () -> Unit, onStop: () -> Unit) {
    BackTopBar(stringResource(Res.string.site_survey_title), onNavigateUp) {
        if (running) {
            IconButton(onClick = onStop) {
                Icon(MeshtasticIcons.Stop, contentDescription = stringResource(Res.string.site_survey_stop))
            }
        }
    }
}

@Composable
private fun SaveSpotButton(onClick: () -> Unit) {
    ExtendedFloatingActionButton(
        onClick = onClick,
        icon = { Icon(MeshtasticIcons.Add, contentDescription = null) },
        text = { Text(stringResource(Res.string.site_survey_save_spot)) },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SurveyTabs(selected: Int, onSelect: (Int) -> Unit) {
    PrimaryTabRow(selectedTabIndex = selected) {
        listOf(Res.string.site_survey_tab_live, Res.string.site_survey_tab_scan, Res.string.site_survey_tab_spots)
            .forEachIndexed { index, label ->
                Tab(selected = selected == index, onClick = { onSelect(index) }, text = { Text(stringResource(label)) })
            }
    }
}
