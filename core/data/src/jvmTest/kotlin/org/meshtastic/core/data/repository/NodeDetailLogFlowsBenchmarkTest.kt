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
package org.meshtastic.core.data.repository

import dev.mokkery.MockMode
import dev.mokkery.answering.returns
import dev.mokkery.every
import dev.mokkery.mock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.ByteString.Companion.toByteString
import org.meshtastic.core.data.datasource.NodeInfoReadDataSource
import org.meshtastic.core.database.entity.asEntity
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.core.model.MeshLog
import org.meshtastic.core.testing.FakeMeshLogPrefs
import org.meshtastic.proto.Data
import org.meshtastic.proto.DeviceMetrics
import org.meshtastic.proto.FromRadio
import org.meshtastic.proto.MeshPacket
import org.meshtastic.proto.MyNodeInfo
import org.meshtastic.proto.PortNum
import org.meshtastic.proto.Telemetry
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The node detail screen keeps seven log Flows open (CommonGetNodeDetailsUseCase), and every row written to `log` — one
 * per received packet — invalidates all of them. Seeds [LOG_COUNT] logs, opens those Flows for one node, then writes
 * [FOREIGN_INSERTS] logs from other nodes and [OWN_INSERTS] telemetry logs from the viewed node, one at a time as
 * packets arrive, and prints how many query re-runs and decoded rows that cost.
 */
class NodeDetailLogFlowsBenchmarkTest {
    private val dbProvider = CountingDatabaseProvider()
    private val dispatchers =
        CoroutineDispatchers(main = Dispatchers.Default, io = Dispatchers.Default, default = Dispatchers.Default)
    private val nodeInfoReadDataSource: NodeInfoReadDataSource = mock(MockMode.autofill)
    private val prefs = FakeMeshLogPrefs().apply { setLoggingEnabled(true) }
    private val repository: MeshLogRepositoryImpl

    init {
        every { nodeInfoReadDataSource.myNodeInfoFlow() } returns MutableStateFlow(null)
        repository = MeshLogRepositoryImpl(dbProvider, dispatchers, prefs, nodeInfoReadDataSource)
    }

    @AfterTest
    fun tearDown() {
        dbProvider.close()
    }

    @Test
    fun `log inserts from other nodes do not re-decode the viewed node's history`() = runBlocking {
        seedLogs()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val downstream = AtomicInteger()
        val telemetrySize = AtomicInteger()
        nodeDetailFlows().forEach { flow -> scope.launch { flow.collect { downstream.incrementAndGet() } } }
        scope.launch { repository.getTelemetryFrom(VIEWED_NODE).collect { telemetrySize.set(it.size) } }
        awaitQuiet()
        assertEquals(VIEWED_TELEMETRY, telemetrySize.get())

        dbProvider.reset()
        downstream.set(0)
        val start = TimeSource.Monotonic.markNow()
        repeat(FOREIGN_INSERTS) { index ->
            repository.insert(telemetryLog("foreign-$index", fromNum = OTHER_NODE + index % 10, time = NOW + index))
            delay(INSERT_INTERVAL_MS)
        }
        repeat(OWN_INSERTS) { index ->
            repository.insert(telemetryLog("own-$index", fromNum = VIEWED_NODE, time = NOW + FOREIGN_INSERTS + index))
            delay(INSERT_INTERVAL_MS)
        }
        awaitQuiet()
        val elapsed = start.elapsedNow()

        println(
            "DB-01 benchmark: $LOG_COUNT logs, ${FOREIGN_INSERTS + OWN_INSERTS} inserts " +
                "($FOREIGN_INSERTS foreign, $OWN_INSERTS own) with 8 node-detail flows open: " +
                "${dbProvider.totalEmissions()} DAO emissions, ${dbProvider.totalRows()} rows decoded, " +
                "${downstream.get()} downstream emissions, $elapsed. Per flow: " +
                dbProvider.counters.entries
                    .sortedBy { it.key }
                    .joinToString { (name, c) -> "$name=${c.emissions.get()}/${c.rows.get()}" },
        )
        assertEquals(VIEWED_TELEMETRY + OWN_INSERTS, telemetrySize.get())
        scope.cancel()
    }

    private fun nodeDetailFlows(): List<Flow<*>> = listOf(
        repository.getTelemetryFrom(VIEWED_NODE),
        repository.getMeshPacketsFrom(VIEWED_NODE),
        repository.getMeshPacketsFrom(VIEWED_NODE, PortNum.POSITION_APP.value),
        repository.getLogsFrom(VIEWED_NODE, PortNum.PAXCOUNTER_APP.value),
        repository.getLogsFrom(VIEWED_NODE, PortNum.TRACEROUTE_APP.value),
        repository.getLogsFrom(VIEWED_NODE, PortNum.NEIGHBORINFO_APP.value),
        repository.getMyNodeInfo(),
    )

    /** Waits until no database Flow has re-run for [QUIET_PERIOD_MS]. */
    private suspend fun awaitQuiet() = withTimeout(60.seconds) {
        var last = -1L
        while (true) {
            delay(QUIET_PERIOD_MS)
            val now = dbProvider.totalEmissions()
            if (now == last) return@withTimeout
            last = now
        }
    }

    private suspend fun seedLogs() {
        val dao = dbProvider.currentDb.value.meshLogDao()
        dao.insert(myInfoLog().asEntity())
        for (index in 0 until LOG_COUNT - 1) {
            val log =
                when {
                    index < VIEWED_TELEMETRY -> telemetryLog("seed-own-$index", VIEWED_NODE, index.toLong())

                    index < VIEWED_TELEMETRY + LOCAL_CONFIG_LOGS ->
                        MeshLog(
                            uuid = "seed-local-$index",
                            message_type = "Config",
                            received_date = index.toLong(),
                            raw_message = "",
                        )

                    else -> telemetryLog("seed-other-$index", OTHER_NODE + index % 40, index.toLong())
                }
            dao.insert(log.asEntity())
        }
    }

    private fun myInfoLog() = MeshLog(
        uuid = "my-info",
        message_type = "MyInfo",
        received_date = 0,
        raw_message = "",
        fromRadio =
        FromRadio.Builder()
            .also { it.my_info = MyNodeInfo.Builder().also { b -> b.my_node_num = 1 }.build() }
            .build(),
    )

    private fun telemetryLog(uuid: String, fromNum: Int, time: Long): MeshLog {
        val metrics = DeviceMetrics.Builder().also { it.voltage = 4.1f }.build()
        val telemetry =
            Telemetry.Builder()
                .also {
                    it.time = (time / 1000).toInt()
                    it.device_metrics = metrics
                }
                .build()
        val data =
            Data.Builder()
                .also {
                    it.portnum = PortNum.TELEMETRY_APP
                    it.payload = telemetry.encode().toByteString()
                }
                .build()
        val packet =
            MeshPacket.Builder()
                .also {
                    it.from = fromNum
                    it.decoded = data
                }
                .build()
        return MeshLog(
            uuid = uuid,
            message_type = "Packet",
            received_date = time,
            raw_message = "",
            fromNum = fromNum,
            portNum = PortNum.TELEMETRY_APP.value,
            fromRadio = FromRadio.Builder().also { it.packet = packet }.build(),
        )
    }

    private companion object {
        const val LOG_COUNT = 50_000
        const val VIEWED_NODE = 1234
        const val OTHER_NODE = 5000
        const val VIEWED_TELEMETRY = 2_000
        const val LOCAL_CONFIG_LOGS = 3_000
        const val FOREIGN_INSERTS = 90
        const val OWN_INSERTS = 10
        const val INSERT_INTERVAL_MS = 10L
        const val QUIET_PERIOD_MS = 500L
        const val NOW = 10_000_000L
    }
}
