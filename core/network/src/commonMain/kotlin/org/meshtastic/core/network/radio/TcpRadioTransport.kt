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
package org.meshtastic.core.network.radio

import co.touchlab.kermit.Logger
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.core.model.util.anonymizePublicHost
import org.meshtastic.core.network.transport.StreamFrameCodec
import org.meshtastic.core.network.transport.TcpTransport
import org.meshtastic.core.repository.RadioTransport
import org.meshtastic.core.repository.RadioTransportCallback
import kotlin.time.Duration.Companion.seconds

/** Minimal TCP connection surface used by [TcpRadioTransport] to coordinate admission and teardown. */
internal interface TcpRadioConnection {
    val isConnected: Boolean

    fun start(address: String)

    fun stop()

    suspend fun sendPacket(payload: ByteArray)

    suspend fun sendHeartbeat()
}

private class TcpRadioConnectionImpl(private val delegate: TcpTransport) : TcpRadioConnection {
    override val isConnected: Boolean
        get() = delegate.isConnected

    override fun start(address: String) = delegate.start(address)

    override fun stop() = delegate.stop()

    override suspend fun sendPacket(payload: ByteArray) = delegate.sendPacket(payload)

    override suspend fun sendHeartbeat() = delegate.sendHeartbeat()
}

/**
 * TCP radio transport — thin adapter over the shared [TcpTransport] from `core:network`.
 *
 * Implements [RadioTransport] directly via composition over [TcpTransport], delegating send/receive to the transport
 * and calling [RadioTransportCallback] for lifecycle events. This avoids the previous inheritance from
 * [StreamTransport] which created a dead [StreamFrameCodec] and required overriding `sendBytes` as a no-op.
 */
open class TcpRadioTransport
internal constructor(
    private val callback: RadioTransportCallback,
    private val scope: CoroutineScope,
    private val address: String,
    connectionFactory: (TcpTransport.Listener) -> TcpRadioConnection,
) : RadioTransport {

    constructor(
        callback: RadioTransportCallback,
        scope: CoroutineScope,
        dispatchers: CoroutineDispatchers,
        address: String,
    ) : this(
        callback = callback,
        scope = scope,
        address = address,
        connectionFactory = { listener ->
            TcpRadioConnectionImpl(
                TcpTransport(
                    dispatchers = dispatchers,
                    scope = scope,
                    listener = listener,
                    logTag = "TcpRadioTransport[${address.anonymizePublicHost()}]",
                ),
            )
        },
    )

    companion object {
        const val SERVICE_PORT = StreamFrameCodec.DEFAULT_TCP_PORT
        internal val OPERATION_TIMEOUT = 10.seconds
    }

    private val lifecycle = TransportLifecycleGate("TCP", operationDrainTimeout = OPERATION_TIMEOUT * 2)
    private val transportStopped = atomic(false)

    /** Advanced on every stall reconnect; operations admitted for an older socket are skipped, never written. */
    private val socketGeneration = atomic(0L)
    private val queueFullReport = RateLimitedReport()

    private class ConnectionOperation(
        val name: String,
        val socketGeneration: Long,
        val block: suspend () -> Unit,
        val lease: TransportLifecycleGate.OperationLease,
    )

    // One FIFO worker for every send and heartbeat (TR-05): frames reach the socket in admission order, and the
    // backlog is bounded instead of one coroutine per send.
    private val operations =
        SerialSendQueue<ConnectionOperation>(
            scope = scope,
            capacity = StreamTransport.MAX_PENDING_SENDS,
            label = "TcpRadioTransport[${address.anonymizePublicHost()}]",
            send = { runOperation(it) },
            onFinished = { it.lease.release() },
        )

    private val transport =
        connectionFactory(
            object : TcpTransport.Listener {
                override fun onConnected() {
                    lifecycle.runIfOpen { callback.onConnect() }
                }

                override fun onDisconnected() {
                    // close() first closes admission, suppressing the transient callback caused by transport.stop().
                    lifecycle.runIfOpen { callback.onDisconnect(isPermanent = false) }
                }

                override fun onPacketReceived(bytes: ByteArray) {
                    lifecycle.runIfOpen { callback.handleFromRadio(bytes) }
                }
            },
        )

    override fun start() {
        lifecycle.runIfOpen {
            if (transportStopped.value) {
                Logger.w {
                    "[${address.anonymizePublicHost()}] Ignoring start on a stopped TCP transport; " +
                        "a fresh transport is required"
                }
            } else {
                transport.start(address)
            }
        }
    }

    override suspend fun close() {
        Logger.d { "[${address.anonymizePublicHost()}] Closing TCP transport" }
        val completed =
            lifecycle.close(
                teardown = {
                    stopTransport()
                    cancelOutstandingOperations()
                },
            )
        if (!completed) {
            Logger.w { "[${address.anonymizePublicHost()}] TCP teardown did not complete within its lifecycle bounds" }
        }
        // Do NOT emit onDisconnect(isPermanent = true) here. The explicit-disconnect signal is the service layer's
        // responsibility (SharedRadioInterfaceService.stopTransportLocked); emitting it here causes a double-disconnect
        // and prevents the auto-reconnect loop from owning its transient lifecycle.
    }

    override fun keepAlive() {
        Logger.d { "[${address.anonymizePublicHost()}] TCP keepAlive" }
        launchConnectionOperation("heartbeat") { transport.sendHeartbeat() }
    }

    override fun handleSendToRadio(p: ByteArray): Boolean =
        launchConnectionOperation("send") { transport.sendPacket(p) }

    /**
     * Queues one operation behind every operation admitted before it, while the current transport is connected.
     *
     * The Boolean reports lifecycle admission and successful queueing only; the operation runs asynchronously and may
     * still fail or time out after this method returns `true`. A full queue refuses the operation (rate-limited
     * warning) so the caller sees the backpressure instead of an unbounded backlog.
     */
    private fun launchConnectionOperation(operation: String, block: suspend () -> Unit): Boolean {
        val lease = lifecycle.tryAcquire() ?: return false
        val admitted =
            transport.isConnected &&
                operations.trySend(
                    ConnectionOperation(operation, socketGeneration.value, block, lease),
                ).also { accepted ->
                    if (!accepted) reportQueueFull(operation)
                }
        if (!admitted) lease.release()
        return admitted
    }

    private fun reportQueueFull(operation: String) {
        queueFullReport.record()?.let { earlier ->
            Logger.w {
                "[${address.anonymizePublicHost()}] TCP send queue is full, refusing $operation " +
                    "($earlier more refused since the last report)"
            }
        }
    }

    private suspend fun runOperation(operation: ConnectionOperation) {
        if (operation.socketGeneration != socketGeneration.value || !transport.isConnected) {
            Logger.d { "[${address.anonymizePublicHost()}] Skipping TCP ${operation.name} for a replaced socket" }
            return
        }
        val completed = withTimeoutOrNull(OPERATION_TIMEOUT) { operation.block() } != null
        if (!completed) {
            Logger.w { "[${address.anonymizePublicHost()}] TCP ${operation.name} timed out after $OPERATION_TIMEOUT" }
            reconnectAfterStall()
        }
    }

    /**
     * Recovers from a stalled operation by dropping the socket and re-entering [TcpTransport]'s connection retry loop.
     *
     * Cancellation may have left a framed write partially emitted, so the stream cannot be reused; a fresh socket
     * restarts framing cleanly. Stopping the transport instead would leave it dead for good: nothing in the service
     * recreates a TCP transport after a transient disconnect (TR-01). Operations still queued for the dead socket are
     * skipped (their socket generation is stale), so none of them is written onto the new one ahead of its handshake. A
     * transport that is closing or already stopped is left alone.
     */
    private fun reconnectAfterStall() {
        lifecycle.runIfOpen {
            if (!transportStopped.value) {
                socketGeneration.incrementAndGet()
                Logger.i { "[${address.anonymizePublicHost()}] Reconnecting TCP after a stalled operation" }
                transport.start(address)
            }
        }
    }

    private suspend fun cancelOutstandingOperations() {
        operations.close()
        operations.cancel()
        val joined = withTimeoutOrNull(OPERATION_TIMEOUT) { operations.join() } != null
        if (!joined) {
            Logger.w { "[${address.anonymizePublicHost()}] TCP send worker did not stop after transport teardown" }
        }
    }

    private fun stopTransport() {
        if (transportStopped.compareAndSet(expect = false, update = true)) transport.stop()
    }
}
