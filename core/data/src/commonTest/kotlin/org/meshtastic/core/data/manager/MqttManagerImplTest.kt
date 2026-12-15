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
import dev.mokkery.answering.calls
import dev.mokkery.answering.returns
import dev.mokkery.every
import dev.mokkery.matcher.any
import dev.mokkery.mock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.meshtastic.core.common.di.asServiceScope
import org.meshtastic.core.model.MqttConnectionState
import org.meshtastic.core.network.repository.MQTTRepository
import org.meshtastic.core.repository.PacketHandler
import org.meshtastic.core.repository.ServiceStateWriter
import org.meshtastic.core.testing.CapturingLogWriter
import org.meshtastic.core.testing.FakeNodeRepository
import org.meshtastic.mqtt.ConnectionState
import org.meshtastic.mqtt.MqttException
import org.meshtastic.mqtt.ReasonCode
import org.meshtastic.proto.MqttClientProxyMessage
import org.meshtastic.proto.ToRadio
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val BURST = 50

class MqttManagerImplTest {

    @Test
    fun `a connection with every filter granted reads as connected`() = runTest {
        val harness = createHarness()
        harness.manager.startProxy(enabled = true, proxyToClientEnabled = true)
        harness.repository.connectionState.value = ConnectionState.Connected
        runCurrent()

        assertEquals(MqttConnectionState.Connected, harness.manager.mqttConnectionState.value)
    }

    @Test
    fun `a partly refused subscription names the refused filters and how many were granted`() = runTest {
        val harness = createHarness()
        harness.manager.startProxy(enabled = true, proxyToClientEnabled = true)
        harness.repository.connectionState.value = ConnectionState.Connected
        harness.repository.subscriptionRefusal.value =
            refusal(refused = mapOf("msh/2/e/alpha/+" to ReasonCode.NOT_AUTHORIZED), granted = listOf("msh/2/e/PKI/+"))
        runCurrent()

        assertEquals(
            MqttConnectionState.SubscriptionRefused(
                refused = mapOf("msh/2/e/alpha/+" to "NOT_AUTHORIZED"),
                granted = 1,
            ),
            harness.manager.mqttConnectionState.value,
        )
    }

    @Test
    fun `a subscription refused in full reads as zero granted rather than connected`() = runTest {
        val harness = createHarness()
        harness.manager.startProxy(enabled = true, proxyToClientEnabled = true)
        harness.repository.connectionState.value = ConnectionState.Connected
        harness.repository.subscriptionRefusal.value =
            refusal(
                refused =
                mapOf("msh/2/e/alpha/+" to ReasonCode.NOT_AUTHORIZED, "msh/2/e/PKI/+" to ReasonCode.QUOTA_EXCEEDED),
                granted = emptyList(),
            )
        runCurrent()

        val state = harness.manager.mqttConnectionState.value
        assertEquals(
            MqttConnectionState.SubscriptionRefused(
                refused = mapOf("msh/2/e/alpha/+" to "NOT_AUTHORIZED", "msh/2/e/PKI/+" to "QUOTA_EXCEEDED"),
                granted = 0,
            ),
            state,
        )
    }

    @Test
    fun `a refusal is only reported while the connection is up`() = runTest {
        val harness = createHarness()
        harness.manager.startProxy(enabled = true, proxyToClientEnabled = true)
        harness.repository.subscriptionRefusal.value =
            refusal(refused = mapOf("msh/2/e/alpha/+" to ReasonCode.NOT_AUTHORIZED), granted = emptyList())
        harness.repository.connectionState.value = ConnectionState.Reconnecting(attempt = 1, lastError = null)
        runCurrent()

        assertEquals(MqttConnectionState.Reconnecting(attempt = 1), harness.manager.mqttConnectionState.value)
    }

    /**
     * TR-04: MQTT downlink was forwarded fire-and-forget. A burst of retained messages overran the transport's bounded
     * write backlog and every overflow message was dropped with a warning (two in production: packet handler and
     * transport). With a transport that holds 32 writes and drains one per 50 ms, a burst of 50 proxy messages must be
     * delivered in order (or show up in the drop counter), with at most one warning.
     */
    @Test
    fun `a downlink burst larger than the transport backlog is delivered in order without a warning per message`() =
        runTest {
            val upstream = Channel<MqttClientProxyMessage>(Channel.UNLIMITED)
            val transport = BoundedFakeTransport(this)
            val logs = CapturingLogWriter.install()
            try {
                val harness = createHarness(upstream.receiveAsFlow(), transport.packetHandler())
                harness.manager.startProxy(enabled = true, proxyToClientEnabled = true)
                runCurrent()

                repeat(BURST) { index ->
                    upstream.trySend(MqttClientProxyMessage.Builder().also { it.topic = "msh/test/$index" }.build())
                }
                advanceTimeBy(BURST * BoundedFakeTransport.WRITE_LATENCY_MS * 2)
                runCurrent()

                val delivered = transport.delivered.map { it.removePrefix("msh/test/").toInt() }
                assertEquals((0 until BURST).toList().take(delivered.size), delivered, "delivered in order")
                assertEquals(BURST, delivered.size + harness.manager.downlinkDrops, "every message is accounted for")
                assertEquals(BURST, delivered.size, "a backlog that drains is waited for, not dropped")
                assertTrue(
                    logs.messages(Severity.Warn).size <= 1,
                    "at most one warning: ${logs.messages(Severity.Warn)}",
                )
            } finally {
                CapturingLogWriter.uninstall()
                transport.stop()
            }
        }

    @Test
    fun `downlink the radio never accepts is counted and reported once per interval`() = runTest {
        val upstream = Channel<MqttClientProxyMessage>(Channel.UNLIMITED)
        val refusing = mock<PacketHandler>(MockMode.autofill)
        every { refusing.trySendToRadio(any()) } returns false
        val logs = CapturingLogWriter.install()
        try {
            val harness = createHarness(upstream.receiveAsFlow(), refusing)
            harness.manager.startProxy(enabled = true, proxyToClientEnabled = true)
            runCurrent()

            repeat(BURST) { index ->
                upstream.trySend(MqttClientProxyMessage.Builder().also { it.topic = "msh/test/$index" }.build())
            }
            advanceTimeBy(60_000L)
            runCurrent()

            assertEquals(BURST, harness.manager.downlinkDrops)
            assertEquals(1, logs.messages(Severity.Warn).count { "MQTT downlink" in it })
        } finally {
            CapturingLogWriter.uninstall()
        }
    }

    /** A radio transport that holds [CAPACITY] writes and completes one every [WRITE_LATENCY_MS]. */
    private class BoundedFakeTransport(scope: TestScope) {
        private val pending = ArrayDeque<String>()
        val delivered = mutableListOf<String>()
        private val drainer =
            scope.backgroundScope.launch {
                while (true) {
                    delay(WRITE_LATENCY_MS)
                    pending.removeFirstOrNull()?.let { delivered += it }
                }
            }

        fun offer(toRadio: ToRadio): Boolean {
            val topic = toRadio.mqttClientProxyMessage?.topic ?: return true
            if (pending.size >= CAPACITY) return false
            pending.addLast(topic)
            return true
        }

        fun packetHandler(): PacketHandler {
            val handler = mock<PacketHandler>(MockMode.autofill)
            every { handler.trySendToRadio(any()) } calls { offer(it.arg(0)) }
            // Mirrors PacketHandlerImpl.sendToRadio(ToRadio): a refused command is logged and dropped.
            every { handler.sendToRadio(any<ToRadio>()) } calls
                {
                    if (!offer(it.arg(0))) {
                        Logger.w { "sendToRadio dropped: no active transport accepted outbound command" }
                    }
                }
            return handler
        }

        fun stop() {
            drainer.cancel()
        }

        companion object {
            const val CAPACITY = 32
            const val WRITE_LATENCY_MS = 50L
        }
    }

    private fun refusal(refused: Map<String, ReasonCode>, granted: List<String>) = MqttException.SubscriptionRefused(
        reasonCode = refused.values.first(),
        message = "refused",
        refused = refused,
        granted = granted,
    )

    private fun TestScope.createHarness(
        proxyMessages: Flow<MqttClientProxyMessage> = emptyFlow(),
        packetHandler: PacketHandler = mock<PacketHandler>(),
    ): Harness {
        val repository = FakeMqttRepository(proxyMessages)
        val manager =
            MqttManagerImpl(
                mqttRepository = repository,
                packetHandler = packetHandler,
                serviceStateWriter = mock<ServiceStateWriter>(),
                nodeRepository = FakeNodeRepository(),
                scope = CoroutineScope(StandardTestDispatcher(testScheduler)).asServiceScope(),
            )
        return Harness(manager, repository)
    }

    private class Harness(val manager: MqttManagerImpl, val repository: FakeMqttRepository)

    private class FakeMqttRepository(override val proxyMessageFlow: Flow<MqttClientProxyMessage>) : MQTTRepository {
        override val connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected.Idle)
        override val subscriptionRefusal = MutableStateFlow<MqttException.SubscriptionRefused?>(null)

        override fun disconnect() {}

        override fun publish(topic: String, data: ByteArray, retained: Boolean) {}
    }
}
