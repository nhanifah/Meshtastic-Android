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
package org.meshtastic.feature.firmware

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.close
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.meshtastic.core.network.configureDefaultRetry
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

/**
 * Proves [BaseFirmwareFileHandler.downloadFile] streams the body to disk (MF-01): the bytes reach the file while the
 * server is still sending, a failed or cancelled transfer leaves no partial file behind, and the call is neither
 * retried nor cut off by the shared client's whole-request timeout.
 *
 * Every test uses `runTest(timeout = …)`: the handler works on real IO threads, so the wall-clock timeout is what turns
 * a buffering implementation (which deadlocks against the handshake below) into a failure instead of a hang.
 */
class FirmwareDownloadStreamingTest {
    private val clients = mutableListOf<HttpClient>()
    private val tempDir = File(System.getProperty("java.io.tmpdir"), "meshtastic/firmware_update")

    @AfterTest fun tearDown() = clients.forEach { it.close() }

    private fun handlerFor(
        install: io.ktor.client.HttpClientConfig<*>.() -> Unit = {},
        respond: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ): JvmFirmwareFileHandler {
        val client = HttpClient(MockEngine { respond(it) }) { install() }
        clients += client
        return JvmFirmwareFileHandler(client)
    }

    private fun MockRequestHandleScope.streaming(channel: ByteChannel, contentLength: Long?): HttpResponseData =
        respond(
            content = channel,
            status = HttpStatusCode.OK,
            headers = contentLength?.let { headersOf(HttpHeaders.ContentLength, it.toString()) } ?: headersOf(),
        )

    @Test
    fun `the body reaches disk while the server is still sending`() = runTest(timeout = 10.seconds) {
        val chunk = ByteArray(CHUNK) { 7 }
        val firstHalfOnDisk = CompletableDeferred<Unit>()
        val body = ByteChannel()
        // The second half is only sent once the first half has been reported, so an implementation that buffers the
        // whole body before writing anything never sees it and the test times out.
        backgroundScope.launch(Dispatchers.IO) {
            body.writeFully(chunk)
            body.flush()
            firstHalfOnDisk.await()
            body.writeFully(chunk)
            body.flushAndClose()
        }
        val handler = handlerFor { streaming(body, contentLength = 2L * CHUNK) }

        val artifact =
            handler.downloadFile(URL, "streaming-test.bin") { progress ->
                if (progress >= HALF) firstHalfOnDisk.complete(Unit)
            }

        assertNotNull(artifact)
        assertEquals(2L * CHUNK, File(tempDir, "streaming-test.bin").length())
        handler.deleteFile(artifact)
    }

    @Test
    fun `a body that breaks mid-transfer leaves no partial file`() = runTest(timeout = 10.seconds) {
        val body = ByteChannel()
        backgroundScope.launch(Dispatchers.IO) {
            body.writeFully(ByteArray(CHUNK) { 1 })
            body.flush()
            body.close(IOException("connection reset"))
        }
        // No Content-Length: a broken chunked/close-delimited body has to be caught from the stream itself.
        val handler = handlerFor { streaming(body, contentLength = null) }

        val artifact = handler.downloadFile(URL, "broken-test.bin") {}

        assertNull(artifact)
        assertFalse(File(tempDir, "broken-test.bin").exists(), "a broken download must not leave a partial file")
    }

    @Test
    fun `a body shorter than its Content-Length leaves no partial file`() = runTest(timeout = 10.seconds) {
        val body = ByteChannel()
        backgroundScope.launch(Dispatchers.IO) {
            body.writeFully(ByteArray(CHUNK) { 1 })
            body.flushAndClose()
        }
        val handler = handlerFor { streaming(body, contentLength = 2L * CHUNK) }

        val artifact = handler.downloadFile(URL, "short-test.bin") {}

        assertNull(artifact)
        assertFalse(File(tempDir, "short-test.bin").exists(), "a truncated download must not leave a partial file")
    }

    @Test
    fun `cancelling a download deletes the partial file`() = runTest(timeout = 10.seconds) {
        val body = ByteChannel()
        val started = CompletableDeferred<Unit>()
        backgroundScope.launch(Dispatchers.IO) {
            body.writeFully(ByteArray(CHUNK) { 1 })
            body.flush()
            // Never finishes: the download can only end by being cancelled.
        }
        val handler = handlerFor { streaming(body, contentLength = 2L * CHUNK) }

        val download =
            async(Dispatchers.IO) { handler.downloadFile(URL, "cancel-test.bin") { started.complete(Unit) } }
        started.await()
        download.cancel()
        download.join()

        assertFalse(File(tempDir, "cancel-test.bin").exists(), "a cancelled download must not leave a partial file")
    }

    @Test
    fun `a failed download is not retried by the shared client policy`() = runTest(timeout = 10.seconds) {
        val calls = AtomicInteger()
        val handler =
            handlerFor(install = { install(HttpRequestRetry) { configureDefaultRetry() } }) {
                calls.incrementAndGet()
                throw IOException("connection reset")
            }

        assertNull(handler.downloadFile(URL, "retry-test.bin") {})
        // A retried download restarts the whole image from byte 0; the retriever's own fallbacks handle failure.
        assertEquals(1, calls.get())
    }

    @Test
    fun `a slow download outlives the shared whole-request timeout`() = runTest(timeout = 10.seconds) {
        val body = ByteChannel()
        backgroundScope.launch(Dispatchers.IO) {
            repeat(SLOW_CHUNKS) {
                body.writeFully(ByteArray(CHUNK) { 3 })
                body.flush()
                delay(SLOW_CHUNK_DELAY_MS)
            }
            body.flushAndClose()
        }
        val handler =
            handlerFor(install = { install(HttpTimeout) { requestTimeoutMillis = SHORT_REQUEST_TIMEOUT_MS } }) {
                streaming(body, contentLength = SLOW_CHUNKS.toLong() * CHUNK)
            }

        val artifact = handler.downloadFile(URL, "slow-test.bin") {}

        assertNotNull(artifact, "a large image on a slow link must not be cut off by the API request timeout")
        handler.deleteFile(artifact)
    }

    private companion object {
        const val URL = "https://example.invalid/firmware.bin"
        const val CHUNK = 64 * 1024
        const val HALF = 0.5f
        const val SLOW_CHUNKS = 6
        const val SLOW_CHUNK_DELAY_MS = 100L
        const val SHORT_REQUEST_TIMEOUT_MS = 200L
    }
}
