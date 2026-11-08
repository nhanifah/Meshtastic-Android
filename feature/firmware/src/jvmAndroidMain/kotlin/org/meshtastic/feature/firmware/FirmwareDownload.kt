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

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.contentLength
import io.ktor.utils.io.readAvailable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

private const val DOWNLOAD_BUFFER_SIZE = 8192

/**
 * Copies [response]'s body into [targetFile] as it arrives, reporting fractional progress via [onProgress].
 *
 * Shared by the Android and desktop JVM [FirmwareFileHandler] implementations so the two byte-copy loops (and their
 * cancellation/completeness checks) cannot drift apart — see [extractZipEntriesBounded] for the same rationale on the
 * zip-extraction side.
 *
 * This only streams when [response] is still unread, i.e. inside `client.prepareGet(url).execute { response -> … }`. A
 * response returned by `client.get(url)` has already been read into memory in full, whatever `bodyAsChannel()` suggests
 * — for a release zip that is tens of MB on the heap.
 *
 * The caller owns [targetFile] on failure: a partial file is left for it to delete.
 *
 * @throws IOException if the body ends early: shorter than its declared `Content-Length`, empty, or broken off by the
 *   transport (a truncated chunked body surfaces here as the channel's close cause).
 * @throws kotlinx.coroutines.CancellationException if the calling coroutine is cancelled mid-transfer.
 */
internal suspend fun downloadResponseToFile(response: HttpResponse, targetFile: File, onProgress: (Float) -> Unit) {
    val body = response.bodyAsChannel()
    val contentLength = response.contentLength() ?: -1L
    var totalBytesRead = 0L

    FileOutputStream(targetFile).use { output ->
        val buffer = ByteArray(DOWNLOAD_BUFFER_SIZE)
        while (true) {
            // Suspends cancellably until bytes arrive, and rethrows the channel's close cause if the transfer broke.
            val bytesRead = body.readAvailable(buffer, 0, buffer.size)
            if (bytesRead == -1) break
            output.write(buffer, 0, bytesRead)
            totalBytesRead += bytesRead
            if (contentLength > 0) onProgress(totalBytesRead.toFloat() / contentLength)
        }
    }
    if (contentLength != -1L && totalBytesRead != contentLength) {
        throw IOException("Incomplete download: expected $contentLength bytes, got $totalBytesRead")
    }
    if (totalBytesRead == 0L) throw IOException("Empty download")
}
