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
package org.meshtastic.feature.wifiprovision.domain

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.meshtastic.core.ble.BleCharacteristic
import org.meshtastic.core.ble.BleConnectionFactory
import org.meshtastic.core.ble.BleConnectionState
import org.meshtastic.core.ble.BleScanner
import org.meshtastic.core.ble.BleWriteType
import org.meshtastic.core.model.util.anonymize
import org.meshtastic.feature.wifiprovision.NymeaBleConstants
import org.meshtastic.feature.wifiprovision.NymeaBleConstants.CMD_CONNECT
import org.meshtastic.feature.wifiprovision.NymeaBleConstants.CMD_CONNECT_HIDDEN
import org.meshtastic.feature.wifiprovision.NymeaBleConstants.CMD_GET_CONNECTION
import org.meshtastic.feature.wifiprovision.NymeaBleConstants.CMD_GET_NETWORKS
import org.meshtastic.feature.wifiprovision.NymeaBleConstants.CMD_SCAN
import org.meshtastic.feature.wifiprovision.NymeaBleConstants.COMMANDER_RESPONSE_UUID
import org.meshtastic.feature.wifiprovision.NymeaBleConstants.CONNECTION_INFO_TIMEOUT
import org.meshtastic.feature.wifiprovision.NymeaBleConstants.RESPONSE_BUFFER_CAPACITY
import org.meshtastic.feature.wifiprovision.NymeaBleConstants.RESPONSE_SUCCESS
import org.meshtastic.feature.wifiprovision.NymeaBleConstants.RESPONSE_TIMEOUT
import org.meshtastic.feature.wifiprovision.NymeaBleConstants.SCAN_TIMEOUT
import org.meshtastic.feature.wifiprovision.NymeaBleConstants.SUBSCRIPTION_SETTLE
import org.meshtastic.feature.wifiprovision.NymeaBleConstants.WIRELESS_COMMANDER_UUID
import org.meshtastic.feature.wifiprovision.NymeaBleConstants.WIRELESS_SERVICE_UUID
import org.meshtastic.feature.wifiprovision.model.ProvisionResult
import org.meshtastic.feature.wifiprovision.model.WifiNetwork
import kotlin.time.Duration

/**
 * GATT client for the nymea-networkmanager WiFi provisioning profile.
 *
 * Responsibilities:
 * - Scan for a device advertising [WIRELESS_SERVICE_UUID].
 * - Connect and subscribe to the Commander Response characteristic.
 * - Send JSON commands (chunked into ≤20-byte BLE packets) via the Wireless Commander characteristic.
 * - Reassemble newline-terminated JSON responses from notification packets.
 * - Parse the nymea JSON protocol into typed Kotlin results.
 *
 * Lifecycle: create once per provisioning session, call [connect], use [scanNetworks] / [provision], then [close].
 */
class NymeaWifiService(
    private val scanner: BleScanner,
    connectionFactory: BleConnectionFactory,
    dispatcher: CoroutineDispatcher,
) {
    private val serviceScope = CoroutineScope(SupervisorJob() + dispatcher)
    private val bleConnection = connectionFactory.create(serviceScope, TAG)

    private val commanderChar = BleCharacteristic(WIRELESS_COMMANDER_UUID)
    private val responseChar = BleCharacteristic(COMMANDER_RESPONSE_UUID)

    /**
     * The observer coroutine feeds complete JSON strings here. Bounded because the input comes from the device: a
     * peripheral that floods notifications drops its oldest replies rather than growing memory.
     */
    private val responseChannel =
        Channel<String>(capacity = RESPONSE_BUFFER_CAPACITY, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val reassembler = NymeaPacketCodec.Reassembler()

    // region Public API

    /**
     * Scan for a device advertising the nymea wireless service and connect to it.
     *
     * @param address Optional MAC address filter. If null, the first advertising device is used.
     * @return The discovered device's advertised name on success.
     * @throws IllegalStateException if no device is found within [SCAN_TIMEOUT].
     */
    suspend fun connect(address: String? = null): Result<String> = nymeaCatching {
        Logger.i { "$TAG: Scanning for nymea-networkmanager device (address=${address.anonymize()})…" }

        val device =
            withTimeoutOrNull(SCAN_TIMEOUT) {
                scanner.scan(timeout = SCAN_TIMEOUT, serviceUuid = WIRELESS_SERVICE_UUID, address = address).first()
            } ?: throw NymeaTimeoutException("No nymea device found within $SCAN_TIMEOUT")

        val deviceName = device.name ?: device.address
        Logger.i { "$TAG: Found device @ ${device.address.anonymize()}" }

        val state = bleConnection.connectAndAwait(device, SCAN_TIMEOUT)
        check(state is BleConnectionState.Connected) {
            "Failed to connect to ${device.address.anonymize()} — final state: $state"
        }

        Logger.i { "$TAG: Connected. Discovering wireless service…" }

        bleConnection.profile(WIRELESS_SERVICE_UUID) { service ->
            val subscribed = CompletableDeferred<Unit>()

            service
                .observe(responseChar)
                .onEach { bytes ->
                    val message = reassembler.feed(bytes)
                    if (message != null) {
                        Logger.d { "$TAG: ← response (${message.length} chars)" }
                        responseChannel.trySend(message)
                    }
                    if (!subscribed.isCompleted) subscribed.complete(Unit)
                }
                .catch { e ->
                    Logger.e(e) { "$TAG: Error in response characteristic subscription" }
                    if (!subscribed.isCompleted) subscribed.completeExceptionally(e)
                }
                .launchIn(this)

            delay(SUBSCRIPTION_SETTLE)
            if (!subscribed.isCompleted) subscribed.complete(Unit)
            subscribed.await()

            Logger.i { "$TAG: Wireless service ready" }
        }

        deviceName
    }

    /**
     * Trigger a fresh WiFi scan on the device, then return the list of visible networks.
     *
     * Sends: CMD_SCAN (4), waits for ack, then CMD_GET_NETWORKS (0).
     */
    suspend fun scanNetworks(): Result<List<WifiNetwork>> = nymeaCatching {
        // Trigger scan
        sendCommand(CMD_SCAN, NymeaJson.encodeToString(NymeaSimpleCommand(CMD_SCAN)))
        val scanAck = NymeaJson.decodeFromString<NymeaResponse>(waitForResponse(CMD_SCAN))
        if (scanAck.responseCode != RESPONSE_SUCCESS) {
            error("Scan command failed: ${nymeaErrorMessage(scanAck.responseCode)}")
        }

        // Fetch results
        sendCommand(CMD_GET_NETWORKS, NymeaJson.encodeToString(NymeaSimpleCommand(CMD_GET_NETWORKS)))
        val networksResponse = NymeaJson.decodeFromString<NymeaNetworksResponse>(waitForResponse(CMD_GET_NETWORKS))
        if (networksResponse.responseCode != RESPONSE_SUCCESS) {
            error("GetNetworks failed: ${nymeaErrorMessage(networksResponse.responseCode)}")
        }

        networksResponse.networks.map { entry ->
            WifiNetwork(
                ssid = entry.ssid,
                bssid = entry.bssid,
                signalStrength = entry.signalStrength,
                isProtected = entry.protection != 0,
            )
        }
    }

    /**
     * Provision the device with the given WiFi credentials.
     *
     * Sends CMD_CONNECT (1) or CMD_CONNECT_HIDDEN (2) with the SSID and password. The response error code is mapped to
     * a [ProvisionResult].
     *
     * @param ssid The target network SSID.
     * @param password The network password. Pass an empty string for open networks.
     * @param hidden Set to `true` to target a hidden (non-broadcasting) network.
     */
    suspend fun provision(ssid: String, password: String, hidden: Boolean = false): ProvisionResult {
        val cmd = if (hidden) CMD_CONNECT_HIDDEN else CMD_CONNECT
        val json =
            NymeaJson.encodeToString(
                NymeaConnectCommand(command = cmd, params = NymeaConnectParams(ssid = ssid, password = password)),
            )

        return nymeaCatching {
            sendCommand(cmd, json)
            val response = NymeaJson.decodeFromString<NymeaResponse>(waitForResponse(cmd))
            if (response.responseCode == RESPONSE_SUCCESS) {
                val ipAddress =
                    response.connectionInfo?.ipAddress?.takeIf { it.isNotBlank() } ?: fetchConnectionIpAddress()
                ProvisionResult.Success(ipAddress = ipAddress)
            } else {
                ProvisionResult.Failure(response.responseCode, nymeaErrorMessage(response.responseCode))
            }
        }
            .getOrElse { e ->
                Logger.e(e) { "$TAG: Provision failed" }
                ProvisionResult.Failure(-1, e.message ?: "Unknown error")
            }
    }

    /** Disconnect, which releases the BLE peripheral, then cancel the service scope. */
    suspend fun close() {
        try {
            bleConnection.disconnect()
        } finally {
            reassembler.reset()
            serviceScope.cancel()
        }
    }

    // endregion

    // region Internal helpers

    /**
     * Encode [json] into ≤20-byte packets and write each one WITH_RESPONSE to the commander characteristic. Only the
     * [command] code is logged: a Connect payload carries the WiFi password, and even its length gives away the SSID
     * and password lengths.
     */
    private suspend fun sendCommand(command: Int, json: String) {
        Logger.d { "$TAG: → command=$command" }
        val packets = NymeaPacketCodec.encode(json)
        bleConnection.profile(WIRELESS_SERVICE_UUID) { service ->
            for (packet in packets) {
                service.write(commanderChar, packet, BleWriteType.WITH_RESPONSE)
            }
        }
    }

    /**
     * Wait up to [timeout] for the reply to [command]. Replies echoing a different command code are late answers to an
     * earlier command that gave up waiting; they are skipped so they are never read as this command's answer. A reply
     * without a command code (`-1`) is accepted, since the echo is optional.
     *
     * @throws NymeaTimeoutException if no matching reply arrives in time. This is a plain exception, not a
     *   [TimeoutCancellationException], so callers' [nymeaCatching] turns it into a failure instead of cancelling.
     */
    private suspend fun waitForResponse(command: Int, timeout: Duration = RESPONSE_TIMEOUT): String =
        withTimeoutOrNull(timeout) {
            var reply: String
            do {
                reply = responseChannel.receive()
                val echoed = NymeaJson.decodeFromString<NymeaCommandEcho>(reply).command
                val matches = echoed == command || echoed == NO_COMMAND_ECHO
                if (!matches) Logger.w { "$TAG: Skipping late reply to command=$echoed while awaiting $command" }
            } while (!matches)
            reply
        } ?: throw NymeaTimeoutException("No reply to command $command within $timeout")

    /**
     * Best-effort query for current connection info (`CMD_GET_CONNECTION`), returning the reported IP address.
     *
     * Uses a short timeout because this is an optional enrichment for UX, not a provisioning success criterion.
     */
    private suspend fun fetchConnectionIpAddress(): String? = nymeaCatching {
        sendCommand(CMD_GET_CONNECTION, NymeaJson.encodeToString(NymeaSimpleCommand(CMD_GET_CONNECTION)))
        val response =
            NymeaJson.decodeFromString<NymeaResponse>(
                waitForResponse(CMD_GET_CONNECTION, timeout = CONNECTION_INFO_TIMEOUT),
            )
        if (response.responseCode == RESPONSE_SUCCESS) {
            response.connectionInfo?.ipAddress?.takeIf { it.isNotBlank() }
        } else {
            null
        }
    }
        .onFailure { e -> Logger.w { "$TAG: Optional IP lookup failed: ${e.message}" } }
        .getOrNull()

    private fun nymeaErrorMessage(code: Int): String = when (code) {
        NymeaBleConstants.RESPONSE_INVALID_COMMAND -> "Invalid command"
        NymeaBleConstants.RESPONSE_INVALID_PARAMETER -> "Invalid parameter"
        NymeaBleConstants.RESPONSE_NETWORK_MANAGER_UNAVAILABLE -> "NetworkManager not available"
        NymeaBleConstants.RESPONSE_WIRELESS_UNAVAILABLE -> "Wireless adapter not available"
        NymeaBleConstants.RESPONSE_NETWORKING_DISABLED -> "Networking disabled"
        NymeaBleConstants.RESPONSE_WIRELESS_DISABLED -> "Wireless disabled"
        else -> "Unknown error (code $code)"
    }

    // endregion

    companion object {
        private const val TAG = "NymeaWifiService"

        /** [NymeaResponse.command] value when the device omitted the command echo. */
        private const val NO_COMMAND_ECHO = -1
    }
}

/** A nymea scan, BLE operation or command reply did not complete in time. */
internal class NymeaTimeoutException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Like `safeCatching`, but a [TimeoutCancellationException] thrown by a timeout *inside* [block] (ours, or the BLE
 * layer's `profile` timeout) becomes a [NymeaTimeoutException] failure instead of being rethrown as cancellation —
 * which would end the caller's coroutine silently and leave the UI on its spinner. [ensureActive] keeps a timeout or
 * cancellation of the *caller's* scope propagating.
 */
@Suppress("TooGenericExceptionCaught")
private suspend inline fun <T> nymeaCatching(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: TimeoutCancellationException) {
    currentCoroutineContext().ensureActive()
    Result.failure(NymeaTimeoutException(e.message ?: "Timed out", e))
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}
