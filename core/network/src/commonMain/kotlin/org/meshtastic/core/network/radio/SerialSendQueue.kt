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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import org.meshtastic.core.common.util.handledLaunch

/**
 * Bounded FIFO send pipeline drained by exactly one worker coroutine.
 *
 * Writes to one device must reach it in the order they were sent. Launching a coroutine per write on a multi-threaded
 * dispatcher does not do that: the writes reach the device lock in whatever order the threads win it. Every transport
 * therefore admits its sends here and lets this one worker run them one at a time.
 *
 * [trySend] never blocks: it returns `false` when the queue is full or the worker has stopped, so callers keep their
 * own non-suspending admission contract and decide how to report the refusal. [onFinished] runs exactly once for every
 * admitted item — after it was sent, after its send failed, or when the worker stopped before reaching it — so callers
 * can tie a lease or completion callback to an item.
 *
 * The worker starts on the first admission. A failing send is logged and the worker moves on; only cancellation of the
 * worker itself (or an [Error]) stops it.
 */
internal class SerialSendQueue<T : Any>(
    scope: CoroutineScope,
    capacity: Int,
    private val label: String,
    private val send: suspend (T) -> Unit,
    private val onFinished: (T) -> Unit = {},
) {
    private val queue = Channel<T>(capacity)

    // A send's failure is inspected below: the worker's own cancellation is rethrown, a stray one only logged.
    @Suppress("SuspendFunSwallowedCancellation")
    private val worker: Job =
        scope
            .handledLaunch(start = CoroutineStart.LAZY) {
                for (item in queue) {
                    try {
                        val failure = runCatching { send(item) }.exceptionOrNull()
                        when (failure) {
                            null -> Unit

                            is CancellationException ->
                                if (!currentCoroutineContext().isActive) {
                                    throw failure
                                } else {
                                    Logger.w(failure) { "$label: send cancelled" }
                                }

                            is Error -> throw failure

                            else -> Logger.w(failure) { "$label: send failed" }
                        }
                    } finally {
                        finish(item)
                    }
                }
            }
            .also { job -> job.invokeOnCompletion { drainAbandoned() } }

    /** True until the worker has stopped; a queue whose worker never started is still active. */
    val isActive: Boolean
        get() = !worker.isCompleted && !worker.isCancelled

    /**
     * Admits [item] behind every item admitted before it. Returns `false`, without calling [onFinished], when the queue
     * is full, closed, or its worker has stopped.
     */
    fun trySend(item: T): Boolean {
        worker.start()
        return worker.isActive && queue.trySend(item).isSuccess
    }

    /** Stops admission. Items already admitted are still sent; the worker ends after the last one. */
    fun close() {
        queue.close()
    }

    /** Waits for the worker to end. Call [close] (or [cancel]) first, or this waits for the next admission forever. */
    suspend fun join() {
        worker.join()
    }

    /** Stops the worker now. Items it had not reached are finished without being sent. */
    fun cancel() {
        worker.cancel()
    }

    private fun drainAbandoned() {
        queue.close()
        while (true) {
            val abandoned = queue.tryReceive().getOrNull() ?: break
            finish(abandoned)
        }
    }

    private fun finish(item: T) {
        val failure = runCatching { onFinished(item) }.exceptionOrNull()
        when (failure) {
            null -> Unit
            is Error -> throw failure
            else -> Logger.e(failure) { "$label: send completion failed" }
        }
    }
}
