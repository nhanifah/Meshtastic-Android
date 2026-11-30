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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.range_test_meta_direct_link
import org.meshtastic.core.resources.range_test_meta_direct_link_confidence
import org.meshtastic.core.resources.range_test_meta_direct_link_desc
import org.meshtastic.core.resources.range_test_meta_direct_link_reason
import org.meshtastic.core.resources.range_test_meta_direct_link_reason_default
import org.meshtastic.core.resources.range_test_meta_invalid
import org.meshtastic.core.resources.range_test_meta_no
import org.meshtastic.core.resources.range_test_meta_typical_speed_note
import org.meshtastic.core.resources.range_test_meta_unknown_value
import org.meshtastic.core.resources.range_test_meta_yes
import org.meshtastic.core.rfsim.ingest.MeasurementSession
import org.meshtastic.core.rfsim.model.EnvironmentType
import org.meshtastic.core.rfsim.model.ValueSource
import org.meshtastic.feature.rangetest.importer.MetadataEditor
import org.meshtastic.feature.rangetest.importer.MetadataField
import org.meshtastic.feature.rangetest.importer.MetadataFieldKind
import org.meshtastic.feature.rangetest.importer.MetadataFields
import org.meshtastic.feature.rangetest.importer.MetadataFormActions
import org.meshtastic.feature.rangetest.importer.MetadataGroup

/**
 * The session metadata form. Every value starts unknown; each field shows where its value came from (its [ValueSource]
 * and origin) and typing a value marks it user-provided. Nothing is pre-filled except what the file itself states (the
 * KML target position) or a metadata JSON the user loaded.
 */
@Composable
internal fun MetadataForm(
    session: MeasurementSession,
    invalid: Set<String>,
    formVersion: Int,
    actions: MetadataFormActions,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        MetadataGroup.entries.forEach { group ->
            SectionCard(stringResource(groupLabel(group))) {
                MetadataFields.all
                    .filter { it.group == group }
                    .forEach { field ->
                        FieldRow(session, field, field.path in invalid, formVersion, actions)
                    }
            }
        }
        DirectLinkSection(session, actions.onDirectLink)
    }
}

@Composable
private fun FieldRow(
    session: MeasurementSession,
    field: MetadataField,
    invalid: Boolean,
    formVersion: Int,
    actions: MetadataFormActions,
) {
    val current = field.read(session)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        when (field.kind) {
            MetadataFieldKind.BOOLEAN -> BooleanField(field, current, actions.onEdit)
            MetadataFieldKind.ENVIRONMENT -> EnvironmentField(field, current, actions.onEdit)
            else -> TextValueField(field, current, invalid, formVersion, actions.onEdit)
        }
        ProvenanceLine(session, field.path, known = current != null, onSource = actions.onSource)
        if (field.path.endsWith(MetadataFields.TYPICAL_SPEED_SUFFIX)) {
            Text(
                stringResource(Res.string.range_test_meta_typical_speed_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TextValueField(
    field: MetadataField,
    current: String?,
    invalid: Boolean,
    formVersion: Int,
    onEdit: (String, String) -> Unit,
) {
    var text by rememberSaveable(field.path, formVersion) { mutableStateOf(current.orEmpty()) }
    val keyboard =
        when (field.kind) {
            MetadataFieldKind.NUMBER,
            MetadataFieldKind.POSITION,
            -> KeyboardType.Decimal

            MetadataFieldKind.INTEGER -> KeyboardType.Number

            else -> KeyboardType.Text
        }
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            onEdit(field.path, it)
        },
        label = { Text(stringResource(fieldLabel(field.path))) },
        placeholder = { Text(stringResource(Res.string.range_test_meta_unknown_value)) },
        isError = invalid,
        supportingText = { if (invalid) Text(stringResource(Res.string.range_test_meta_invalid)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun BooleanField(field: MetadataField, current: String?, onEdit: (String, String) -> Unit) = Column {
    Text(stringResource(fieldLabel(field.path)), style = MaterialTheme.typography.bodyMedium)
    val options =
        listOf(
            "" to Res.string.range_test_meta_unknown_value,
            "true" to Res.string.range_test_meta_yes,
            "false" to Res.string.range_test_meta_no,
        )
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, (value, label) ->
            SegmentedButton(
                selected = current.orEmpty() == value,
                onClick = { onEdit(field.path, value) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
            ) {
                Text(stringResource(label))
            }
        }
    }
}

@Composable
private fun EnvironmentField(field: MetadataField, current: String?, onEdit: (String, String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(fieldLabel(field.path)), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Box {
            TextButton(onClick = { expanded = true }) {
                Text(
                    current?.let { environmentLabel(EnvironmentType.valueOf(it)) }?.let { stringResource(it) }
                        ?: stringResource(Res.string.range_test_meta_unknown_value),
                )
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                EnvironmentType.entries.forEach { type ->
                    DropdownMenuItem(
                        text = { Text(stringResource(environmentLabel(type))) },
                        onClick = {
                            expanded = false
                            onEdit(field.path, if (type == EnvironmentType.UNKNOWN) "" else type.name)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ProvenanceLine(
    session: MeasurementSession,
    path: String,
    known: Boolean,
    onSource: (String, ValueSource) -> Unit,
    editable: Boolean = true,
) {
    val source = session.provenanceOf(path)
    val origin = MetadataEditor.originOf(session, path)
    var expanded by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        val text =
            if (known) {
                stringResource(sourceLabel(source)) + origin?.let { " · $it" }.orEmpty()
            } else {
                stringResource(sourceLabel(ValueSource.UNKNOWN))
            }
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (known && editable) {
            Box {
                TextButton(onClick = { expanded = true }) { Text(stringResource(sourceLabel(source))) }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    EDITABLE_SOURCES.forEach { s ->
                        DropdownMenuItem(
                            text = { Text(stringResource(sourceLabel(s))) },
                            onClick = {
                                expanded = false
                                onSource(path, s)
                            },
                        )
                    }
                }
            }
        }
    }
}

private val EDITABLE_SOURCES = listOf(ValueSource.MEASURED, ValueSource.USER_PROVIDED, ValueSource.INFERRED)

@Composable
private fun DirectLinkSection(session: MeasurementSession, onDirectLink: (String?) -> Unit) {
    val declaration = session.directLinkDeclaration
    val defaultReason = stringResource(Res.string.range_test_meta_direct_link_reason_default)
    SectionCard(stringResource(Res.string.range_test_meta_direct_link)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(Res.string.range_test_meta_direct_link_desc),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = declaration != null,
                onCheckedChange = { on -> onDirectLink(if (on) defaultReason else null) },
            )
        }
        if (declaration != null) {
            var reason by rememberSaveable { mutableStateOf(declaration.reason) }
            OutlinedTextField(
                value = reason,
                onValueChange = {
                    reason = it
                    if (it.isNotBlank()) onDirectLink(it)
                },
                label = { Text(stringResource(Res.string.range_test_meta_direct_link_reason)) },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                stringResource(
                    Res.string.range_test_meta_direct_link_confidence,
                    number(declaration.confidence, 2).orEmpty(),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ProvenanceLine(
                session,
                MetadataEditor.DIRECT_LINK_PATH,
                known = true,
                onSource = { _, _ -> },
                editable = false,
            )
        }
    }
}
