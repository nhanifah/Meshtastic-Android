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

import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.ingest.DirectLinkDeclaration
import org.meshtastic.core.rfsim.ingest.MeasurementSession
import org.meshtastic.core.rfsim.ingest.MetadataPaths
import org.meshtastic.core.rfsim.model.EnvironmentType
import org.meshtastic.core.rfsim.model.ValueSource

internal val EnvironmentField =
    MetadataField(
        path = MetadataPaths.ENVIRONMENT,
        group = MetadataGroup.ENVIRONMENT,
        kind = MetadataFieldKind.ENVIRONMENT,
        read = { s -> s.environment.type.takeIf { it != EnvironmentType.UNKNOWN }?.name },
        write = { s, v ->
            s.copy(environment = s.environment.copy(type = (v as EnvironmentType?) ?: EnvironmentType.UNKNOWN))
        },
    )

/**
 * Edits session metadata from the form while keeping provenance honest:
 * - a value the user types is [ValueSource.USER_PROVIDED] with origin [ORIGIN_FORM]; no confidence number is invented
 *   (the session's confidence map is left without an entry, which reads as 0 = not stated);
 * - clearing a value removes it together with its provenance, so it reads as unknown again;
 * - values from the file itself (KML target) or a loaded metadata JSON keep the provenance they came with.
 */
object MetadataEditor {
    const val ORIGIN_FORM = "import form"
    const val DIRECT_LINK_PATH = "directLinkDeclaration"
    private const val MAX_LAT = 90.0
    private const val MAX_LON = 180.0

    /** Applies [text] to [field]; returns null when the text does not parse for the field's kind. */
    fun edit(session: MeasurementSession, field: MetadataField, text: String): MeasurementSession? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return forget(field.write(session, null), field.path)
        return parse(field.kind, trimmed)?.let {
            field.write(session, it).stated(field.path, ValueSource.USER_PROVIDED)
        }
    }

    /** Lets the user re-label how a known value was obtained (e.g. read from the radio = measured). */
    fun setSource(session: MeasurementSession, path: String, source: ValueSource): MeasurementSession =
        session.stated(path, source)

    /** The user's statement that every reception was direct; null (or a blank reason) withdraws it. */
    fun declareDirectLink(session: MeasurementSession, reason: String?): MeasurementSession =
        if (reason.isNullOrBlank()) {
            forget(session.copy(directLinkDeclaration = null), DIRECT_LINK_PATH)
        } else {
            session
                .copy(directLinkDeclaration = DirectLinkDeclaration(reason = reason.trim()))
                .stated(DIRECT_LINK_PATH, ValueSource.USER_PROVIDED)
        }

    /**
     * A loaded metadata JSON over what the file itself states: the JSON wins wherever it has a value, but the file's
     * own facts survive where the JSON is silent — the KML target position (with its provenance), the target name and
     * the file's hop semantics (a JSON cannot say "not given" for it, so the file's statement is kept).
     */
    fun mergeLoaded(fromFile: MeasurementSession, loaded: MeasurementSession): MeasurementSession {
        val tx = loaded.transmitter
        val keepPosition = tx.position == null && fromFile.transmitter.position != null
        val merged =
            loaded.copy(
                name = loaded.name ?: fromFile.name,
                hopSemantics = fromFile.hopSemantics,
                transmitter =
                tx.copy(
                    nodeName = tx.nodeName ?: fromFile.transmitter.nodeName,
                    position = tx.position ?: fromFile.transmitter.position,
                ),
            )
        if (!keepPosition) return merged
        val path = MetadataPaths.TX_POSITION
        return merged.copy(
            metadataProvenance = merged.metadataProvenance + (path to fromFile.provenanceOf(path)),
            metadataConfidence = merged.metadataConfidence + (path to fromFile.confidenceOf(path)),
            metadataOrigin = merged.metadataOrigin + listOfNotNull(fromFile.metadataOrigin[path]?.let { path to it }),
        )
    }

    /** Where a value came from, for display: the path's own origin, else the file-wide `*` origin. */
    fun originOf(session: MeasurementSession, path: String): String? =
        session.metadataOrigin[path] ?: session.metadataOrigin[WILDCARD]

    internal fun parse(kind: MetadataFieldKind, text: String): Any? = when (kind) {
        MetadataFieldKind.TEXT -> text
        MetadataFieldKind.NUMBER -> text.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
        MetadataFieldKind.INTEGER -> text.toIntOrNull()
        MetadataFieldKind.BOOLEAN -> text.toBooleanStrictOrNull()
        MetadataFieldKind.ENVIRONMENT -> EnvironmentType.entries.firstOrNull { it.name == text }
        MetadataFieldKind.POSITION -> position(text)
    }

    private fun position(text: String): LatLon? {
        val parts = text.split(',', ' ', ';').filter { it.isNotBlank() }
        val lat = parts.getOrNull(0)?.toDoubleOrNull()?.takeIf { it in -MAX_LAT..MAX_LAT }
        val lon = parts.getOrNull(1)?.toDoubleOrNull()?.takeIf { it in -MAX_LON..MAX_LON }
        return if (parts.size == 2 && lat != null && lon != null) LatLon(lat, lon) else null
    }

    private fun MeasurementSession.stated(path: String, source: ValueSource): MeasurementSession = copy(
        metadataProvenance = metadataProvenance + (path to source),
        metadataOrigin = metadataOrigin + (path to ORIGIN_FORM),
    )

    private fun forget(session: MeasurementSession, path: String): MeasurementSession = session.copy(
        metadataProvenance = session.metadataProvenance - path,
        metadataConfidence = session.metadataConfidence - path,
        metadataOrigin = session.metadataOrigin - path,
    )

    private const val WILDCARD = "*"
}
