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
package org.meshtastic.feature.settings.debugging

import dev.mokkery.MockMode
import dev.mokkery.mock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.core.domain.usecase.settings.SetMeshLogSettingsUseCase
import org.meshtastic.core.model.MeshLog
import org.meshtastic.core.repository.MeshLogRepository
import org.meshtastic.core.testing.FakeApplicationCoroutineScope
import org.meshtastic.core.testing.FakeMeshLogPrefs
import org.meshtastic.core.testing.FakeMeshLogRepository
import org.meshtastic.core.testing.FakeNodeRepository
import org.meshtastic.proto.FromRadio
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Exporting the debug log must not hold the whole log in memory (DB-10). [LOG_ROWS] rows are generated lazily, so the
 * only thing that can grow the heap is the export itself; retained heap is sampled after a GC every [SAMPLE_EVERY]
 * rows.
 */
class DebugLogExportHeapTest {
    private val dispatchers = CoroutineDispatchers(Dispatchers.Default, Dispatchers.Default, Dispatchers.Default)

    /** Serves [LOG_ROWS] logs one at a time and refuses the unbounded list the export used to load. */
    private class LargeLogRepository(private val onRow: (Int) -> Unit) : MeshLogRepository by FakeMeshLogRepository() {
        override fun readAllLogsInReceiveOrder(): Flow<MeshLog> = flow {
            repeat(LOG_ROWS) { i ->
                onRow(i)
                emit(
                    MeshLog(
                        uuid = "log-$i",
                        message_type = "Packet",
                        received_date = i.toLong(),
                        raw_message = PAYLOAD,
                        fromRadio = FromRadio.Builder().build(),
                    ),
                )
            }
        }

        override fun getAllLogsUnbounded(): Flow<List<MeshLog>> = error("export must stream, not load every log")
    }

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun exportingHalfAMillionLogsKeepsRetainedHeapFlat() = runBlocking {
        val baseline = retainedHeapBytes()
        var peakGrowth = 0L
        val repository = LargeLogRepository { row ->
            if (row > 0 && row % SAMPLE_EVERY == 0) {
                peakGrowth = maxOf(peakGrowth, retainedHeapBytes() - baseline)
            }
        }
        val viewModel = newViewModel(repository)
        val sink = CountingSink()

        viewModel.exportLogsTo(sink)

        println("DB-10 export of $LOG_ROWS logs: ${sink.chars} chars, peak retained growth ${peakGrowth / MIB} MiB")
        assertEquals(LOG_ROWS, sink.rows)
        assertTrue(peakGrowth < MAX_RETAINED_GROWTH, "retained heap grew by ${peakGrowth / MIB} MiB")
    }

    private fun newViewModel(repository: MeshLogRepository): DebugViewModel {
        val prefs = FakeMeshLogPrefs()
        return DebugViewModel(
            meshLogRepository = repository,
            nodeRepository = FakeNodeRepository(),
            meshLogPrefs = prefs,
            setMeshLogSettingsUseCase =
            SetMeshLogSettingsUseCase(repository, prefs, FakeApplicationCoroutineScope(Dispatchers.Unconfined)),
            alertManager = mock(MockMode.autofill),
            dispatchers = dispatchers,
        )
    }

    /** Discards the export, counting characters and rows (each row starts with its `[Packet]` header line). */
    private class CountingSink : Appendable {
        var chars = 0L
        var rows = 0

        override fun append(csq: CharSequence?): Appendable = apply {
            val text = csq ?: "null"
            chars += text.length
            if (text.endsWith("[Packet]\n")) rows++
        }

        override fun append(csq: CharSequence?, start: Int, end: Int): Appendable =
            append((csq ?: "null").subSequence(start, end))

        override fun append(c: Char): Appendable = apply { chars++ }
    }

    private companion object {
        const val LOG_ROWS = 500_000
        const val SAMPLE_EVERY = 50_000
        const val MIB = 1_048_576L
        const val MAX_RETAINED_GROWTH = 32 * MIB
        val PAYLOAD = "p".repeat(200)

        fun retainedHeapBytes(): Long {
            val runtime = Runtime.getRuntime()
            System.gc()
            return runtime.totalMemory() - runtime.freeMemory()
        }
    }
}
