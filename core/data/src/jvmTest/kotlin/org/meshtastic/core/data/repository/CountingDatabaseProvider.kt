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

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach
import org.meshtastic.core.database.DatabaseProvider
import org.meshtastic.core.database.MeshtasticDatabase
import org.meshtastic.core.testing.FakeDatabaseProvider
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * A [FakeDatabaseProvider] that counts what each named database Flow hands the repository: one emission per re-run of
 * the query, and the rows (list or map entries) in it. Rows delivered are rows Room decoded, so this is the
 * per-emission decode cost a repository Flow pays, measured from the outside.
 */
class CountingDatabaseProvider(private val delegate: FakeDatabaseProvider = FakeDatabaseProvider()) :
    DatabaseProvider by delegate {

    class Counter {
        val emissions = AtomicLong()
        val rows = AtomicLong()
    }

    val counters = ConcurrentHashMap<String, Counter>()

    /** One-shot reads through [withReadDb]; each is at least one query. */
    val oneShotReads = AtomicLong()

    override suspend fun <T> withReadDb(block: suspend (MeshtasticDatabase) -> T): T {
        oneShotReads.incrementAndGet()
        return delegate.withReadDb(block)
    }

    override fun <T> observeCurrentDb(name: String?, query: (MeshtasticDatabase) -> Flow<T>): Flow<T> =
        delegate.observeCurrentDb(name) { db ->
            query(db).onEach { value ->
                val counter = counters.getOrPut(name ?: "unnamed") { Counter() }
                counter.emissions.incrementAndGet()
                counter.rows.addAndGet(rowsIn(value))
            }
        }

    fun totalEmissions(): Long = counters.values.sumOf { it.emissions.get() }

    fun totalRows(): Long = counters.values.sumOf { it.rows.get() }

    fun reset() {
        counters.clear()
        oneShotReads.set(0)
    }

    fun close() = delegate.close()

    private fun rowsIn(value: Any?): Long = when (value) {
        is Collection<*> -> value.size.toLong()
        is Map<*, *> -> value.size.toLong()
        is Pair<*, *> -> rowsIn(value.second)
        null -> 0
        else -> 1
    }
}
