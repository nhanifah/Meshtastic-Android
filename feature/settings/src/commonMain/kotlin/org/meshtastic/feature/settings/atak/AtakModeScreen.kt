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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import org.meshtastic.core.repository.TakPrefs
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.atak_mode_atak_missing
import org.meshtastic.core.resources.atak_mode_connection
import org.meshtastic.core.resources.atak_mode_intro
import org.meshtastic.core.resources.atak_mode_open_atak
import org.meshtastic.core.resources.atak_mode_role
import org.meshtastic.core.resources.atak_mode_role_summary
import org.meshtastic.core.resources.atak_mode_saved
import org.meshtastic.core.resources.atak_mode_setup
import org.meshtastic.core.resources.atak_mode_setup_summary
import org.meshtastic.core.resources.atak_mode_status_off
import org.meshtastic.core.resources.atak_mode_status_running
import org.meshtastic.core.resources.atak_mode_tactical
import org.meshtastic.core.resources.atak_mode_tactical_summary
import org.meshtastic.core.resources.atak_mode_title
import org.meshtastic.core.resources.tak_server_export_failed
import org.meshtastic.core.takserver.TAKDataPackageGenerator
import org.meshtastic.core.takserver.TAKServerManager
import org.meshtastic.core.takserver.TakCertificateProvider
import org.meshtastic.core.ui.component.ListItem
import org.meshtastic.core.ui.component.MainAppBar
import org.meshtastic.core.ui.component.SwitchPreference
import org.meshtastic.core.ui.util.SnackbarManager
import org.meshtastic.feature.settings.component.ExpressiveSection
import org.meshtastic.feature.settings.tak.rememberDataPackageExporter

/** The connection package's file name, which the import hint names too. */
private const val PACKAGE_FILE_NAME = "Meshtastic_TAK_Server.zip"

/**
 * ATAK mode: one tap readies the built-in TAK server for ATAK and hands it the connection package, and a switch turns
 * the main map into ATAK's tactical view.
 */
@Composable
fun AtakModeScreen(onNavigateUp: () -> Unit, onOpenDeviceConfig: () -> Unit, modifier: Modifier = Modifier) {
    val atakModePrefs: AtakModePrefs = koinInject()
    val takPrefs: TakPrefs = koinInject()
    val takServerManager: TAKServerManager = koinInject()
    val takCertificates: TakCertificateProvider = koinInject()
    val snackbarManager: SnackbarManager = koinInject()

    val tacticalMap by atakModePrefs.tacticalMap.collectAsStateWithLifecycle()
    val isServerRunning by takServerManager.isRunning.collectAsStateWithLifecycle()
    val clientCount by takServerManager.connectionCount.collectAsStateWithLifecycle()
    val openAtak = rememberAtakLauncher()

    val savedText = stringResource(Res.string.atak_mode_saved)
    val missingText = stringResource(Res.string.atak_mode_atak_missing)
    val failedText = stringResource(Res.string.tak_server_export_failed)
    val exportPackage =
        rememberDataPackageExporter(
            dataPackageProvider = {
                takCertificates.dataPackageCredentials()?.let { TAKDataPackageGenerator.generateDataPackage(it) }
            },
            onResult = { exported ->
                when {
                    !exported -> snackbarManager.showSnackbar(failedText)

                    // Saved: straight on to ATAK, where the package is imported.
                    !openAtak() -> snackbarManager.showSnackbar(missingText)

                    else -> snackbarManager.showSnackbar(savedText)
                }
            },
        )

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

            AtakConnectionSection(
                isServerRunning = isServerRunning,
                clientCount = clientCount,
                onSetUp = {
                    takPrefs.setTakServerEnabled(true)
                    takPrefs.setMeshToCotEnabled(true)
                    exportPackage(PACKAGE_FILE_NAME)
                },
                onOpenAtak = { if (!openAtak()) snackbarManager.showSnackbar(missingText) },
                onOpenDeviceConfig = onOpenDeviceConfig,
            )

            ExpressiveSection(title = stringResource(Res.string.atak_mode_tactical)) {
                SwitchPreference(
                    title = stringResource(Res.string.atak_mode_tactical),
                    summary = stringResource(Res.string.atak_mode_tactical_summary),
                    checked = tacticalMap,
                    enabled = true,
                    onCheckedChange = atakModePrefs::setTacticalMap,
                )
            }
        }
    }
}

@Composable
private fun AtakConnectionSection(
    isServerRunning: Boolean,
    clientCount: Int,
    onSetUp: () -> Unit,
    onOpenAtak: () -> Unit,
    onOpenDeviceConfig: () -> Unit,
) {
    ExpressiveSection(title = stringResource(Res.string.atak_mode_connection)) {
        Text(
            text =
            if (isServerRunning) {
                stringResource(Res.string.atak_mode_status_running, clientCount)
            } else {
                stringResource(Res.string.atak_mode_status_off)
            },
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        Text(
            text = stringResource(Res.string.atak_mode_setup_summary),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Button(onClick = onSetUp, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(stringResource(Res.string.atak_mode_setup))
        }
        OutlinedButton(onClick = onOpenAtak, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Text(stringResource(Res.string.atak_mode_open_atak))
        }
        ListItem(
            text = stringResource(Res.string.atak_mode_role),
            supportingText = stringResource(Res.string.atak_mode_role_summary),
            onClick = onOpenDeviceConfig,
        )
    }
}
