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

import okio.FileSystem
import okio.Path.Companion.toPath
import okio.buffer
import org.meshtastic.core.rfsim.model.ValueSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The user's own metadata for the three real KML sessions (git-ignored `*.meta.json`, written from their chat answers
 * of 2026-11-30): relaying deliberately impossible, 22 dBm, LONG_FAST on MY_919 at 922.875 MHz, TX at 96 m (datum
 * unknown), Heltec V3 with a whip carried body-worn on a motorcycle. Checks that the declaration — and only it — turns
 * hops-unknown receptions into direct candidates, and that unknowns stay unknown.
 */
class RealSessionMetadataTest {
    private val dir = "src/jvmTest/resources"
    private val sessions =
        listOf(
            "daf70077-rangetest-buntut-tikus" to 773,
            "220890cb-rangetest-buntuttikus-day2" to 458,
            "d8a2cd14-rangetest-yagi" to 302,
        )

    @Test
    fun userMetadataMakesReceptionsDirectCandidatesWithoutInventingValues() {
        val fs = FileSystem.SYSTEM
        for ((name, received) in sessions) {
            val kml = "$dir/$name.kml".toPath()
            val meta = "$dir/$name.meta.json".toPath()
            if (!fs.exists(kml) || !fs.exists(meta)) {
                println("PENDING: $name.kml / .meta.json not in workspace")
                continue
            }
            val parsed = fs.source(kml).buffer().use { RangeTestKml.read(it) }
            val fromKml = RangeTestKml.session(parsed, name)
            val user = SessionMetadata.fromJson(fs.read(meta) { readUtf8() })
            val session =
                user.copy(
                    transmitter = user.transmitter.copy(position = fromKml.transmitter.position),
                    metadataProvenance = fromKml.metadataProvenance + user.metadataProvenance,
                )

            val withoutDeclaration =
                RangeTestNormalizer.normalize(parsed.rows, session.copy(directLinkDeclaration = null))
            assertEquals(0, withoutDeclaration.count { it.linkAttribution == LinkAttribution.DIRECT_CANDIDATE }, name)

            val m = RangeTestNormalizer.normalize(parsed.rows, session)
            val rec = m.filter { it.packetReceived == true }
            assertEquals(received, rec.size, name)
            assertTrue(rec.all { it.linkAttribution == LinkAttribution.DIRECT_CANDIDATE }, name)
            assertTrue(rec.all { it.hops == null }, "hops stay unknown: $name")
            val missed = m.filter { it.packetReceived == false }
            assertTrue(missed.all { it.rssiDbm == null && it.snrDb == null && !it.calibrationEligible }, name)
            assertTrue(m.all { it.timestampMs == null }, "no invented times: $name")

            assertEquals(ValueSource.USER_PROVIDED, session.provenanceOf("directLinkDeclaration"))
            assertEquals(ValueSource.UNKNOWN, session.provenanceOf("transmitter.profile.cableLossDb"))
            assertNull(session.transmitter.profile?.cableLossDb)
            assertNull(session.receiver.profile?.antennaGainDbi)
            if (name.contains("buntut")) {
                assertEquals(true, session.receiver.bodyWorn)
            } else {
                assertNull(session.receiver.bodyWorn)
            }
        }
    }
}
