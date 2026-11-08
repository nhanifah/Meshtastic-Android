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
package org.meshtastic.core.data.manager

import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import dev.mokkery.MockMode
import dev.mokkery.answering.returns
import dev.mokkery.every
import dev.mokkery.matcher.any
import dev.mokkery.mock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.encodeUtf8
import org.meshtastic.core.common.di.asServiceScope
import org.meshtastic.core.data.datasource.NodeInfoReadDataSource
import org.meshtastic.core.data.repository.MeshLogRepositoryImpl
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.core.model.ConnectionLifecycle
import org.meshtastic.core.model.ConnectionState
import org.meshtastic.core.model.MeshLog
import org.meshtastic.core.repository.MeshLogRepository
import org.meshtastic.core.repository.PacketRepository
import org.meshtastic.core.repository.RadioInterfaceService
import org.meshtastic.core.repository.ServiceRepository
import org.meshtastic.core.testing.FakeDatabaseProvider
import org.meshtastic.core.testing.FakeMeshLogPrefs
import org.meshtastic.proto.Data
import org.meshtastic.proto.MeshPacket
import org.meshtastic.proto.PortNum
import org.meshtastic.proto.ToRadio
import java.lang.management.ManagementFactory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.measureTime

/**
 * TR-07: every outgoing (and incoming) mesh packet is logged to `log`. The log row used to carry a full
 * `MeshPacket.toString()` next to the same packet's proto bytes. Sends [PACKETS] text packets through
 * [PacketHandlerImpl] and inserts the resulting rows into a real (in-memory) Room database, printing the allocation and
 * time per packet for building the row and for inserting it.
 */
class PacketMeshLogBenchmarkTest {
    private val testDispatcher = StandardTestDispatcher()
    private val dispatchers = CoroutineDispatchers(main = testDispatcher, io = testDispatcher, default = testDispatcher)
    private val threadBean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    private val dbProvider = FakeDatabaseProvider()

    @AfterTest
    fun tearDown() {
        Logger.setMinSeverity(Severity.Verbose)
        dbProvider.close()
    }

    @Test
    fun `logging an outgoing packet does not render the packet as text`() = runTest(testDispatcher) {
        val serviceRepository: ServiceRepository = mock(MockMode.autofill)
        every { serviceRepository.connectionState } returns MutableStateFlow(ConnectionState.Connected)
        every { serviceRepository.connectionLifecycle } returns
            MutableStateFlow(ConnectionLifecycle(state = ConnectionState.Connected))
        val radio: RadioInterfaceService = mock(MockMode.autofill)
        every { radio.trySendToRadio(any()) } returns true
        val prefs = FakeMeshLogPrefs().apply { setLoggingEnabled(true) }
        val nodeInfo: NodeInfoReadDataSource = mock(MockMode.autofill)
        every { nodeInfo.myNodeInfoFlow() } returns MutableStateFlow(null)
        val repository = MeshLogRepositoryImpl(dbProvider, dispatchers, prefs, nodeInfo)
        val captured = ArrayList<MeshLog>(PACKETS * 2)
        val capturing =
            object : MeshLogRepository by repository {
                override suspend fun insert(log: MeshLog) {
                    captured += log
                }
            }
        val packetRepository: PacketRepository = mock(MockMode.autofill)
        val handler =
            PacketHandlerImpl(
                lazy { packetRepository },
                radio,
                lazy { capturing },
                serviceRepository,
                backgroundScope.asServiceScope(),
            )
        // Measure the work itself, not test-console logging (release builds do not print debug logs).
        Logger.setMinSeverity(Severity.Warn)

        // Warm-up: class loading, Room statement compilation and JIT, discarded.
        repeat(PACKETS) {
            handler.sendToRadio(toRadio(it))
            runCurrent()
        }
        captured.forEach { repository.insert(it) }
        captured.clear()

        val thread = Thread.currentThread().id
        var dispatchBytes = 0L
        var dispatchTime = Duration.ZERO
        repeat(PACKETS) { i ->
            val packet = toRadio(PACKETS + i)
            val before = threadBean.getThreadAllocatedBytes(thread)
            dispatchTime += measureTime {
                handler.sendToRadio(packet)
                runCurrent() // The log row is built and handed over on the service scope.
            }
            dispatchBytes += threadBean.getThreadAllocatedBytes(thread) - before
        }
        assertEquals(PACKETS, captured.size)

        val beforeInsert = threadBean.getThreadAllocatedBytes(thread)
        val insertTime = measureTime { captured.forEach { repository.insert(it) } }
        val insertBytes = threadBean.getThreadAllocatedBytes(thread) - beforeInsert
        val rawChars = captured.sumOf { it.raw_message.length }

        println(
            "TR-07 benchmark: $PACKETS outgoing text packets: dispatch+log ${dispatchBytes / PACKETS} B and " +
                "${dispatchTime / PACKETS} per packet; insert ${insertBytes / PACKETS} B and ${insertTime / PACKETS} " +
                "per row; raw_message ${rawChars / PACKETS} chars per row",
        )
        assertTrue(captured.all { it.raw_message.isEmpty() }, "a packet row is rendered from its proto when viewed")
        assertTrue(captured.all { it.meshPacket != null }, "the proto stays stored for the debug view")
    }

    private fun toRadio(id: Int): ToRadio {
        val packet =
            MeshPacket.Builder()
                .also { wb ->
                    wb.id = id + 1
                    wb.from = 0x1234_5678
                    wb.to = -1
                    wb.channel = 0
                    wb.hop_limit = 3
                    wb.want_ack = true
                    wb.decoded =
                        Data.Builder()
                            .also { d ->
                                d.portnum = PortNum.TEXT_MESSAGE_APP
                                d.payload = "message $id: the quick brown fox jumps over the lazy dog".encodeUtf8()
                            }
                            .build()
                }
                .build()
        return ToRadio.Builder().also { wb -> wb.packet = packet }.build()
    }

    private companion object {
        const val PACKETS = 300
    }
}
