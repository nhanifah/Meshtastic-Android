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

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import org.meshtastic.core.common.util.CommonUri
import org.meshtastic.core.database.dao.RangeTestDao
import org.meshtastic.core.database.entity.RangeTestSampleEntity
import org.meshtastic.core.database.entity.RangeTestSessionEntity
import org.meshtastic.core.repository.FileService

/** In-memory [RangeTestDao]: enough of Room's behaviour (ids, cascade delete) for the import tests. */
class FakeRangeTestDao : RangeTestDao {
    val sessions = MutableStateFlow<List<RangeTestSessionEntity>>(emptyList())
    val samples = MutableStateFlow<List<RangeTestSampleEntity>>(emptyList())
    private var nextId = 1L

    override suspend fun insertSession(session: RangeTestSessionEntity): Long {
        val id = nextId++
        sessions.value += session.copy(id = id)
        return id
    }

    override suspend fun endSession(sessionId: Long, endedAt: Long) = Unit

    override suspend fun updateTargetPosition(sessionId: Long, latitude: Double, longitude: Double) = Unit

    override fun getSessions(): Flow<List<RangeTestSessionEntity>> = sessions

    override suspend fun getSession(sessionId: Long): RangeTestSessionEntity? =
        sessions.value.firstOrNull { it.id == sessionId }

    override suspend fun getSessionsByImportId(importId: String): List<RangeTestSessionEntity> =
        sessions.value.filter { it.importId == importId }

    override fun getSessionFlow(sessionId: Long): Flow<RangeTestSessionEntity?> = sessions.map { list ->
        list.firstOrNull { it.id == sessionId }
    }

    override suspend fun closeOpenSessions(endedAt: Long) = Unit

    override suspend fun closeOpenSessionsOfRole(endedAt: Long, role: String) = Unit

    override suspend fun updateSenderCounts(sessionId: Long, sent: Int, confirmed: Int, failed: Int) = Unit

    override suspend fun deleteMissed(sessionId: Long, seq: Int) = Unit

    override suspend fun deleteSession(sessionId: Long) {
        sessions.value = sessions.value.filterNot { it.id == sessionId }
        samples.value = samples.value.filterNot { it.sessionId == sessionId }
    }

    override suspend fun insertSamples(samples: List<RangeTestSampleEntity>) {
        this.samples.value += samples
    }

    override fun getSamples(sessionId: Long): Flow<List<RangeTestSampleEntity>> = samples.map { list ->
        list.filter { it.sessionId == sessionId }.sortedBy { it.timeMillis }
    }

    override suspend fun getSamplesSnapshot(sessionId: Long): List<RangeTestSampleEntity> =
        samples.value.filter { it.sessionId == sessionId }.sortedBy { it.timeMillis }
}

/** Serves files from memory by URI string and records what was written. */
class FakeFileService(private val files: Map<String, String>) : FileService {
    val written = mutableMapOf<String, String>()

    override suspend fun write(uri: CommonUri, block: suspend (BufferedSink) -> Unit): Boolean {
        val buffer = Buffer()
        block(buffer)
        written[uri.toString()] = buffer.readUtf8()
        return true
    }

    override suspend fun read(uri: CommonUri, block: suspend (BufferedSource) -> Unit): Boolean {
        val text = files[uri.toString()] ?: return false
        block(Buffer().writeUtf8(text))
        return true
    }
}

object ImportFixtures {
    const val CSV_URI = "file:///tmp/session.csv"
    const val KML_URI = "file:///tmp/session.kml"

    /** Native recorder CSV: 3 RECEIVED (one relayed, one of unknown hops), 1 MISSED, 2 TRACK. */
    val CSV =
        """
        time_millis,kind,seq,latitude,longitude,accuracy_m,location_source,rssi,snr,hops,distance_m
        1794634654209,RECEIVED,1,-6.1864615,106.7914964,20.3,PHONE,-51,6.25,0,6.0
        1794634657512,TRACK,,-6.1864908,106.7914968,12.7,PHONE,,,,
        1794634684209,RECEIVED,2,-6.1874615,106.7924964,10.0,PHONE,-90,-2.5,1,160.4
        1794634714209,MISSED,3,-6.1884615,106.7934964,9.0,PHONE,,,,300.2
        1794634717512,TRACK,,-6.1888908,106.7938968,8.0,PHONE,,,,
        1794634744209,RECEIVED,4,-6.1894615,106.7944964,8.0,RADIO,-101,-8.0,,450.9
        """
            .trimIndent() + "\n"

    /** The app's KML export shape: target, route, two receptions and one loss, no times. */
    val KML =
        """
        <?xml version="1.0" encoding="UTF-8"?>
        <kml xmlns="http://www.opengis.net/kml/2.2"><Document>
        <name>Range test – Tower</name>
        <Placemark><name>Tower</name><Point><coordinates>106.8,-6.2</coordinates></Point></Placemark>
        <Placemark><name>Route</name><LineString><tessellate>1</tessellate><coordinates>106.801,-6.2 106.802,-6.2 106.803,-6.2</coordinates></LineString></Placemark>
        <Placemark><name>seq 5 snr 6.5 rssi -64 hops 0</name><styleUrl>#STRONG</styleUrl><Point><coordinates>106.801,-6.2</coordinates></Point></Placemark>
        <Placemark><name>missed seq 6</name><styleUrl>#MISSED</styleUrl><Point><coordinates>106.802,-6.2</coordinates></Point></Placemark>
        <Placemark><name>seq 7 snr -9.25 rssi -113 hops 1</name><styleUrl>#WEAK</styleUrl><Point><coordinates>106.803,-6.2</coordinates></Point></Placemark>
        </Document></kml>
        """
            .trimIndent() + "\n"
}
