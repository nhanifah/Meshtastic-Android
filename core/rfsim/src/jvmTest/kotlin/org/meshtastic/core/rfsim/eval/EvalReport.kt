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
package org.meshtastic.core.rfsim.eval

import org.meshtastic.core.rfsim.calib.CalibrationSample
import org.meshtastic.core.rfsim.calib.FeatureKeys
import org.meshtastic.core.rfsim.calib.ModelReport
import org.meshtastic.core.rfsim.calib.SampleScope
import org.meshtastic.core.rfsim.model.HeightSource
import kotlin.math.abs

/**
 * Markdown tables of aggregate results only: no coordinate of any receiver point is ever written (the bbox and bearings
 * are aggregates).
 */
internal class EvalReport {
    private val sb = StringBuilder()

    fun line(text: String = "") {
        sb.append(text).append('\n')
        println("EVAL $text")
    }

    fun scene(s: EvalScene) {
        val a = s.assembled
        val b = a.scene.buildings.map { it.source }
        line("## Scene")
        line("bbox (S,W,N,E) = ${s.box.overpassString()}; build ${s.buildMs} ms; degraded=${a.degraded}")
        line(
            "OSM version ${s.osmVersion}, retrieved ${s.osmRetrievedAt}; " +
                "terrain tiles ${s.terrainTiles} at ${s.terrainRetrievedAt}",
        )
        line("buildings ${b.size}; vegetation areas ${a.scene.vegetation.size}")
        line("height sources: " + HeightSource.entries.joinToString { h -> "$h=${b.count { it.heightSource == h }}" })
        line(
            "material sources: " +
                b.groupingBy { it.materialSource }.eachCount().entries.joinToString { "${it.key}=${it.value}" },
        )
        line("materials: " + b.groupingBy { it.material }.eachCount().entries.joinToString { "${it.key}=${it.value}" })
        line(
            "vegetation kinds: " +
                a.scene.vegetation
                    .groupingBy { it.source.kind }
                    .eachCount()
                    .entries
                    .joinToString { "${it.key}=${it.value}" },
        )
        val heights = b.map { it.heightM }.sorted()
        if (heights.isNotEmpty()) {
            line(
                "building height median ${f(
                    heights[heights.size / 2],
                )} m, P90 ${f(heights[heights.size * 9 / 10])} m, max ${f(heights.last())} m",
            )
        }
        a.warnings.forEach { line("warning ${it.code}: ${it.message}") }
        s.failures.forEach { line("FAILURE $it") }
    }

    fun rssi(results: List<SchemeResult>) {
        line("## RSSI (held-out, DIRECT_LINK received)")
        line("| scheme | predictor | n | MAE | RMSE | bias | MedAE | P90AE | 90% PI cov | PI width |")
        line("|---|---|---|---|---|---|---|---|---|---|")
        for (r in results) {
            for (m in r.report.models) {
                val x = m.pooledRssi
                val i = m.pooledInterval
                line(
                    "| ${r.scheme.label} | ${m.name} | ${x.n} | ${f(
                        x.maeDb,
                    )} | ${f(x.rmseDb)} | ${f(x.meanBiasDb)} | " +
                        "${f(x.medianAeDb)} | ${f(x.p90AeDb)} | ${f(i.coverage, 3)} | ${f(i.meanWidthDb)} |",
                )
            }
        }
    }

    fun pdr(results: List<SchemeResult>) {
        line("## Reception (held-out, RECEIVED/MISSED labels)")
        line("| scheme | predictor | n | received | Brier | log loss | ROC-AUC | PR-AUC |")
        line("|---|---|---|---|---|---|---|---|")
        for (r in results) {
            for (m in r.report.models) {
                val p = m.pooledPdr ?: continue
                line(
                    "| ${r.scheme.label} | ${m.name} | ${p.n} | ${p.positives} | ${f(
                        p.brier,
                        4,
                    )} | ${f(p.logLoss, 4)} | " +
                        "${p.rocAuc?.let { f(it, 3) }} | ${p.prAuc?.let { f(it, 3) }} |",
                )
            }
        }
    }

    fun reliability(r: SchemeResult, names: List<String>) {
        for (name in names) {
            val m: ModelReport = r.report.model(name)
            line(
                "reliability ${r.scheme.label} $name: " +
                    m.pooledPdr?.reliability.orEmpty().joinToString {
                        "[${f(it.lower, 1)},${f(it.upper, 1)}) n=${it.n} " +
                            "p̂=${f(it.meanPredicted, 2)} obs=${f(it.observedRate, 2)}"
                    },
            )
        }
    }

    fun verdicts(r: SchemeResult) {
        line(
            "## Verdicts ${r.scheme.label} (candidate ${EvalRunner.HYBRID}; " +
                "Δ = candidate − baseline, 95% block-bootstrap CI)",
        )
        line("| metric | baseline | Δ mean | CI low | CI high | pairs | blocks | outcome |")
        line("|---|---|---|---|---|---|---|---|")
        for (v in r.verdicts) {
            line(
                "| ${v.metric} | ${v.baseline} | ${f(
                    v.meanDifference,
                    4,
                )} | ${f(v.ciLower, 4)} | ${f(v.ciUpper, 4)} | " +
                    "${v.pairedSamples} | ${v.blocks} | ${v.outcome} |",
            )
        }
    }

    fun fit(fit: FullFit) {
        val c = fit.rssi
        line(
            "## Full-data fit (n=${c.sampleCount}, ESS ${f(c.effectiveSampleSize, 1)}, bins ${c.spatialBinCount}, " +
                "max free ${c.maxFreeParameters}, shadow σ ${f(c.shadowSigmaDb)} dB, ${c.loss}, ${c.iterations} it)",
        )
        line("| term | prior mean ± sd | value | posterior sd | sd ratio | status | at bound |")
        line("|---|---|---|---|---|---|---|")
        for (p in c.parameters) {
            line(
                "| ${p.name} | ${f(p.term.priorMean)} ± ${f(p.term.priorSd)} ${p.term.unit} | ${f(p.value, 3)} | " +
                    "${f(p.posteriorSd, 3)} | ${f(p.posteriorSd / p.term.priorSd, 3)} | ${p.status} | ${p.atBound} |",
            )
        }
        fit.reception?.let {
            line(
                "reception sigmoid on calibrated SINR: threshold ${f(it.thresholdDb)} ± ${f(it.thresholdSdDb)} dB, " +
                    "width ${f(it.widthDb)} dB, n=${it.n}, received=${it.positives}",
            )
        }
    }

    /** Held-out RSSI MAE / bias per TX–RX distance band (post-hoc stratification of the same predictions). */
    fun strata(r: SchemeResult, samples: List<CalibrationSample>, edgesM: List<Double>) {
        val byId = samples.associateBy { it.id }
        line("## Distance strata, ${r.scheme.label} (MAE / bias dB, n)")
        val bands = edgesM.zipWithNext()
        line("| predictor | " + bands.joinToString(" | ") { "${(it.first / 1000)}–${(it.second / 1000)} km" } + " |")
        line("|---|" + bands.joinToString("") { "---|" })
        for (m in r.report.models) {
            val cells = bands.map { (lo, hi) ->
                val e =
                    m.predictions.mapNotNull { h ->
                        val s = byId.getValue(h.sampleId)
                        val d = s.features[FeatureKeys.DISTANCE_M] ?: return@mapNotNull null
                        val p = h.prediction.rssiDbm
                        val obs = s.measuredRssiDbm
                        if (s.scope == SampleScope.DIRECT_LINK && obs != null && p != null && d >= lo && d < hi) {
                            p - obs
                        } else {
                            null
                        }
                    }
                if (e.isEmpty()) "—" else "${f(e.map { abs(it) }.average(), 1)} / ${f(e.average(), 1)} (${e.size})"
            }
            line("| ${m.name} | " + cells.joinToString(" | ") + " |")
        }
    }

    fun text(): String = sb.toString()

    companion object {
        fun f(v: Double, digits: Int = 2): String = if (v.isFinite()) "%.${digits}f".format(v) else "n/a"
    }
}
