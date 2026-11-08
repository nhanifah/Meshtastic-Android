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
package org.meshtastic.core.database.dao

import androidx.room3.useReaderConnection
import kotlinx.coroutines.runBlocking
import org.meshtastic.core.database.MeshtasticDatabase
import org.meshtastic.core.database.getInMemoryDatabaseBuilder
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The node-detail, chart and map screens keep several log Flows open, each re-run on every log insert. Every one of
 * them must walk an index in `received_date` order: a temp B-tree sorts the node's whole history on each re-run, and a
 * `(:portNum = -1 OR port_num = :portNum)` filter defeats the composite index, which is why the DAO splits it in two.
 *
 * The SQL is [MeshLogDao]'s, with its named parameters as `?`.
 */
class MeshLogQueryPlanTest {
    private val db: MeshtasticDatabase = getInMemoryDatabaseBuilder().build()

    @AfterTest
    fun tearDown() {
        db.close()
    }

    private fun plan(sql: String): List<String> = runBlocking {
        db.useReaderConnection { connection ->
            connection.usePrepared("EXPLAIN QUERY PLAN $sql") { statement ->
                buildList { while (statement.step()) add(statement.getText(QUERY_PLAN_DETAIL_COLUMN)) }
            }
        }
    }

    private fun assertIndexedInOrder(sql: String, index: String) {
        val plan = plan(sql)
        assertTrue(plan.any { index in it }, "expected $index: $plan")
        assertTrue(plan.none { "TEMP B-TREE" in it }, "sorts in a temp B-tree: $plan")
    }

    @Test
    fun `logs from one node on one port`() = assertIndexedInOrder(
        "SELECT * FROM log WHERE from_num = 1 AND port_num = 67 ORDER BY received_date DESC LIMIT 5000",
        "index_log_from_num_port_num_received_date",
    )

    @Test
    fun `logs from one node on any port`() = assertIndexedInOrder(
        "SELECT * FROM log WHERE from_num = 1 ORDER BY received_date DESC LIMIT 5000",
        "index_log_from_num_received_date",
    )

    @Test
    fun `logs on one port from every other node`() = assertIndexedInOrder(
        "SELECT * FROM log WHERE port_num = 70 AND from_num != 0 ORDER BY received_date DESC LIMIT 5000",
        "index_log_port_num_received_date",
    )

    @Test
    fun `newest my-info log`() = assertIndexedInOrder(
        "SELECT * FROM log WHERE from_num = 0 AND port_num = 0 AND type IN ('MyInfo', 'MyNodeInfo') " +
            "ORDER BY received_date DESC LIMIT 1",
        "index_log_from_num_port_num_received_date",
    )

    private companion object {
        const val QUERY_PLAN_DETAIL_COLUMN = 3
    }
}
