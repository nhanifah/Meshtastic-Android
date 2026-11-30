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
package org.meshtastic.core.rfsim.ingest

import kotlinx.serialization.Serializable
import kotlin.math.floor

/** Distribution summary of a set of values. Quantiles are Hyndman & Fan (1996) type 7 (R's default). */
@Serializable
data class SummaryStats(
    val count: Int,
    val min: Double,
    val max: Double,
    val mean: Double,
    val median: Double,
    val p05: Double,
    val p25: Double,
    val p75: Double,
    val p95: Double,
) {
    companion object {
        private const val P05 = 0.05
        private const val P25 = 0.25
        private const val P50 = 0.5
        private const val P75 = 0.75
        private const val P95 = 0.95

        /** Null for an empty input. */
        fun of(values: Collection<Double>): SummaryStats? {
            if (values.isEmpty()) return null
            val sorted = values.sorted()
            return SummaryStats(
                count = sorted.size,
                min = sorted.first(),
                max = sorted.last(),
                mean = sorted.average(),
                median = quantile(sorted, P50),
                p05 = quantile(sorted, P05),
                p25 = quantile(sorted, P25),
                p75 = quantile(sorted, P75),
                p95 = quantile(sorted, P95),
            )
        }

        /** Type-7 quantile of ascending [sorted]: h = (n − 1)p, linear between the neighbouring order statistics. */
        fun quantile(sorted: List<Double>, p: Double): Double {
            require(sorted.isNotEmpty())
            val h = (sorted.size - 1) * p.coerceIn(0.0, 1.0)
            val lo = floor(h).toInt()
            val hi = minOf(lo + 1, sorted.size - 1)
            return sorted[lo] + (h - lo) * (sorted[hi] - sorted[lo])
        }
    }
}
