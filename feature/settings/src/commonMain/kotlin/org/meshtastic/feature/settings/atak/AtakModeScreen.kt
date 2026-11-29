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
package org.meshtastic.feature.settings.atak

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.meshtastic.core.repository.AtakModePrefs
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.atak_mode_broadcast
import org.meshtastic.core.resources.atak_mode_broadcast_summary
import org.meshtastic.core.resources.atak_mode_intro
import org.meshtastic.core.resources.atak_mode_tactical
import org.meshtastic.core.resources.atak_mode_tactical_summary
import org.meshtastic.core.resources.atak_mode_team_role
import org.meshtastic.core.resources.atak_mode_team_role_summary
import org.meshtastic.core.resources.atak_mode_title
import org.meshtastic.core.resources.atak_mode_unit
import org.meshtastic.core.ui.component.ListItem
import org.meshtastic.core.ui.component.MainAppBar
import org.meshtastic.core.ui.component.SwitchPreference
import org.meshtastic.feature.settings.component.ExpressiveSection

/**
 * ATAK mode, run by Meshtastic itself: the tactical map, and our own position sent as a TAK unit under the team and
 * role set in the radio's TAK settings. Nothing here needs the ATAK app.
 */
@Composable
fun AtakModeScreen(onNavigateUp: () -> Unit, onOpenTakConfig: () -> Unit, modifier: Modifier = Modifier) {
    val atakModePrefs: AtakModePrefs = koinInject()
    val tacticalMap by atakModePrefs.tacticalMap.collectAsStateWithLifecycle()
    val broadcastUnit by atakModePrefs.broadcastUnit.collectAsStateWithLifecycle()

    Scaffold(
        modifier = modifier,
        topBar = {
            MainAppBar(
                title = stringResource(Res.string.atak_mode_title),
                canNavigateUp = true,
                onNavigateUp = onNavigateUp,
                ourNode = null,
                showNodeChip = false,
                actions = {},
                onClickChip = {},
            )
        },
    ) { paddingValues ->
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(paddingValues).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(text = stringResource(Res.string.atak_mode_intro), style = MaterialTheme.typography.bodyMedium)

            ExpressiveSection(title = stringResource(Res.string.atak_mode_tactical)) {
                SwitchPreference(
                    title = stringResource(Res.string.atak_mode_tactical),
                    summary = stringResource(Res.string.atak_mode_tactical_summary),
                    checked = tacticalMap,
                    enabled = true,
                    onCheckedChange = atakModePrefs::setTacticalMap,
                )
            }

            ExpressiveSection(title = stringResource(Res.string.atak_mode_unit)) {
                SwitchPreference(
                    title = stringResource(Res.string.atak_mode_broadcast),
                    summary = stringResource(Res.string.atak_mode_broadcast_summary),
                    checked = broadcastUnit,
                    enabled = true,
                    onCheckedChange = atakModePrefs::setBroadcastUnit,
                )
                ListItem(
                    text = stringResource(Res.string.atak_mode_team_role),
                    supportingText = stringResource(Res.string.atak_mode_team_role_summary),
                    onClick = onOpenTakConfig,
                )
            }
        }
    }
}
