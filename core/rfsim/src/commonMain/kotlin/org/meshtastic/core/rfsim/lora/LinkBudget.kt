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
@file:Suppress("MagicNumber")

package org.meshtastic.core.rfsim.lora

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.pow

/**
 * One node's radio as the link budget sees it. Gains are toward the other node (from the antenna pattern); losses are
 * positive dB. [localInterferenceDbm] are interferers measured/assumed at this node's receiver input (each summed in
 * mW). [measuredSensitivityDbm] overrides the model for this receiver.
 */
@Serializable
data class LinkNode(
    val name: String,
    val txPowerDbm: Double,
    val antennaGainDbi: Double,
    val cableLossDb: Double = 0.0,
    val noiseFigureDb: Double = LoraPhy.DEFAULT_NOISE_FIGURE_DB.value ?: 6.0,
    val localInterferenceDbm: List<Double> = emptyList(),
    val chipset: Chipset = Chipset.UNKNOWN,
    val measuredSensitivityDbm: Double? = null,
)

/** One direction of a link. */
@Serializable
data class DirectionalLink(
    val from: String,
    val to: String,
    val rssiDbm: Double,
    val noiseFloorDbm: Double,
    val noisePlusInterferenceDbm: Double,
    val snrDb: Double,
    val sinrDb: Double,
    val sensitivity: Sensitivity,
    val marginDb: Double,
    val deliveryProbability: Double,
)

@Serializable
data class BidirectionalLink(
    val forward: DirectionalLink,
    val reverse: DirectionalLink,
    val propagationLossForwardDb: Double,
    val propagationLossReverseDb: Double,
    /** P(forward) · P(reverse): both directions deliver one packet each. */
    val bidirectionalProbability: Double,
    /** Probability that a want-ack exchange succeeds within [attempts] tries (independent attempts). */
    val ackReliability: Double,
    val attempts: Int,
    val asymmetric: Boolean,
    val warnings: List<String>,
)

/**
 * Bidirectional LoRa link budget.
 *
 * Pr = Pt + Gtx + Grx − Ltx − Lrx − Lprop (dBm; losses positive), evaluated A→B with A's power/cable and B's receiver,
 * and B→A with B's. The propagation loss is reciprocal (Lorentz reciprocity of a passive, linear, isotropic channel):
 * the same Lprop is used both ways unless the caller passes a different [propagationLossReverseDb] with a physical
 * reason (e.g. non-reciprocal hardware such as an LNA/PA amplifier in one feed, which belongs in the node, not here).
 *
 * If Lprop comes from the multipath aggregator with the antenna patterns already applied, set the nodes'
 * [LinkNode.antennaGainDbi] to 0 so gains are not counted twice.
 *
 * Margin = SINR − threshold, threshold = sensitivity − noise floor (so with the model it is required SNR +
 * implementation loss, with a datasheet/measured sensitivity the SNR that sensitivity implies). A link is flagged
 * asymmetric when the two margins differ by more than [asymmetryThresholdDb] (default 3 dB, an assumption) — typical
 * for mismatched TX power or local noise.
 */
class LinkBudget(
    private val modulation: LoraModulation,
    private val reception: ReceptionModel = ReceptionModel(),
    private val asymmetryThresholdDb: Double = 3.0,
) {
    fun evaluate(
        a: LinkNode,
        b: LinkNode,
        propagationLossDb: Double,
        propagationLossReverseDb: Double = propagationLossDb,
        attempts: Int = 1,
    ): BidirectionalLink {
        require(attempts >= 1) { "attempts ≥ 1" }
        val fwd = direction(a, b, propagationLossDb)
        val rev = direction(b, a, propagationLossReverseDb)
        val both = fwd.deliveryProbability * rev.deliveryProbability
        val asym = abs(fwd.marginDb - rev.marginDb) > asymmetryThresholdDb
        val warnings = buildList {
            if (asym) {
                val weak = if (fwd.marginDb < rev.marginDb) "${a.name}→${b.name}" else "${b.name}→${a.name}"
                add("Asymmetric link: margins differ by ${fmt(abs(fwd.marginDb - rev.marginDb))} dB; $weak is weaker")
            }
            if (propagationLossReverseDb != propagationLossDb) add("Non-reciprocal propagation loss supplied")
        }
        return BidirectionalLink(
            forward = fwd,
            reverse = rev,
            propagationLossForwardDb = propagationLossDb,
            propagationLossReverseDb = propagationLossReverseDb,
            bidirectionalProbability = both,
            ackReliability = 1 - (1 - both).pow(attempts),
            attempts = attempts,
            asymmetric = asym,
            warnings = warnings,
        )
    }

    /** Received power at [rx] from [tx], dBm. */
    fun receivedPowerDbm(tx: LinkNode, rx: LinkNode, propagationLossDb: Double): Double =
        tx.txPowerDbm + tx.antennaGainDbi + rx.antennaGainDbi - tx.cableLossDb - rx.cableLossDb - propagationLossDb

    private fun direction(tx: LinkNode, rx: LinkNode, lossDb: Double): DirectionalLink {
        val pr = receivedPowerDbm(tx, rx, lossDb)
        val sens =
            LoraPhy.sensitivity(
                modulation,
                noiseFigureDb = rx.noiseFigureDb,
                implementationLossDb = reception.implementationLossDb,
                chipset = rx.chipset,
                measuredDbm = rx.measuredSensitivityDbm,
            )
        val n = sens.noiseFloorDbm
        val sinr = LoraPhy.sinrDb(pr, n, rx.localInterferenceDbm)
        // Effective SNR threshold implied by the sensitivity in use (model, datasheet or measured), unless overridden.
        val threshold = reception.thresholdDb?.value ?: (sens.dbm - n)
        return DirectionalLink(
            from = tx.name,
            to = rx.name,
            rssiDbm = pr,
            noiseFloorDbm = n,
            noisePlusInterferenceDbm = LoraPhy.noisePlusInterferenceDbm(n, rx.localInterferenceDbm),
            snrDb = pr - n,
            sinrDb = sinr,
            sensitivity = sens,
            marginDb = sinr - threshold,
            deliveryProbability = reception.probability(sinr, threshold),
        )
    }

    private fun fmt(v: Double): String = ((v * 10).toLong() / 10.0).toString()
}
