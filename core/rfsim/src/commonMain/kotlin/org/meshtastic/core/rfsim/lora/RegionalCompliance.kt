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

@Serializable
enum class ComplianceSeverity {
    INFO,
    WARNING,
}

@Serializable data class ComplianceWarning(val code: String, val severity: ComplianceSeverity, val message: String)

/** A transmitter configuration to check. [dutyCyclePercent] null when the traffic pattern is unknown. */
@Serializable
data class TransmitterSetup(
    val txPowerDbm: Double,
    val antennaGainDbi: Double,
    val cableLossDb: Double,
    val centerFrequencyMhz: Double,
    val bandwidthKhz: Double,
    val dutyCyclePercent: Double? = null,
)

@Serializable
data class ComplianceReport(
    val limit: RegulatoryLimit,
    val eirpDbm: Double,
    val erpDbm: Double,
    val warnings: List<ComplianceWarning>,
)

/**
 * EIRP/ERP and regional compliance warnings against a configurable limits table ([RegulatoryLimits.DEFAULT] unless the
 * user supplies one). Warnings only: this is not a certification tool, and the numbers carry their [LimitStatus].
 *
 * EIRP = Pt + G(dBi) − Lcable; ERP = EIRP − 2.15 dB (gain of a lossless half-wave dipole over isotropic, 1.64 linear).
 */
class RegionalCompliance(val limits: List<RegulatoryLimit> = RegulatoryLimits.DEFAULT) {
    fun limit(id: String): RegulatoryLimit? = limits.firstOrNull { it.id == id }

    /** Returns a copy of this table with [limit] added or replacing the entry with the same id. */
    fun withLimit(limit: RegulatoryLimit): RegionalCompliance =
        RegionalCompliance(limits.filter { it.id != limit.id } + limit)

    fun check(limit: RegulatoryLimit, tx: TransmitterSetup): ComplianceReport {
        val eirp = eirpDbm(tx.txPowerDbm, tx.antennaGainDbi, tx.cableLossDb)
        val erp = erpFromEirpDbm(eirp)
        val warnings = buildList {
            addAll(statusWarnings(limit))
            val lo = tx.centerFrequencyMhz - tx.bandwidthKhz / 2_000
            val hi = tx.centerFrequencyMhz + tx.bandwidthKhz / 2_000
            if (lo < limit.freqStartMhz - FREQ_EPS_MHZ || hi > limit.freqEndMhz + FREQ_EPS_MHZ) {
                add(
                    warn(
                        "OUT_OF_BAND",
                        "Occupied band $lo–$hi MHz leaves ${limit.freqStartMhz}–${limit.freqEndMhz} MHz",
                    ),
                )
            }
            powerWarning(limit, tx.txPowerDbm, eirp, erp)?.let { add(it) }
            val maxBw = limit.maxBandwidthKhz
            if (maxBw != null && tx.bandwidthKhz > maxBw) {
                add(warn("BANDWIDTH", "Bandwidth ${tx.bandwidthKhz} kHz exceeds $maxBw kHz"))
            }
            val duty = tx.dutyCyclePercent
            val maxDuty = limit.dutyCyclePercent
            if (duty != null && maxDuty != null && duty > maxDuty) {
                add(warn("DUTY_CYCLE", "Duty cycle $duty % exceeds $maxDuty %"))
            }
        }
        return ComplianceReport(limit, eirp, erp, warnings)
    }

    private fun statusWarnings(limit: RegulatoryLimit): List<ComplianceWarning> = buildList {
        when (limit.status) {
            LimitStatus.UNVERIFIED_DEFAULT ->
                add(warn("LIMIT_UNVERIFIED", "Limits for ${limit.id} are unverified; configure them: ${limit.source}"))

            LimitStatus.FIRMWARE_TABLE ->
                add(info("FIRMWARE_CAP", "${limit.id} is a firmware software cap, not the regulation"))

            LimitStatus.REGULATION_CITED,
            LimitStatus.USER_PROVIDED,
            -> Unit
        }
        if (limit.maxPowerDbm == null) add(warn("POWER_LIMIT_UNKNOWN", "No power limit known for ${limit.id}"))
    }

    private fun powerWarning(limit: RegulatoryLimit, conducted: Double, eirp: Double, erp: Double): ComplianceWarning? {
        val max = limit.maxPowerDbm ?: return null
        val (value, label) =
            when (limit.reference) {
                PowerReference.CONDUCTED -> conducted to "conducted power"
                PowerReference.EIRP -> eirp to "EIRP"
                PowerReference.ERP -> erp to "ERP"
                PowerReference.UNSPECIFIED -> conducted to "configured TX power (limit reference unspecified)"
            }
        return if (value > max) warn("POWER", "$label ${round1(value)} dBm exceeds $max dBm (${limit.id})") else null
    }

    companion object {
        /** Gain of a lossless half-wave dipole over isotropic, dB. */
        const val DIPOLE_GAIN_DBI = 2.15

        /** Rounding tolerance for band-edge comparisons (1 Hz). */
        private const val FREQ_EPS_MHZ = 1e-6

        fun eirpDbm(txPowerDbm: Double, antennaGainDbi: Double, cableLossDb: Double): Double =
            txPowerDbm + antennaGainDbi - cableLossDb

        fun erpFromEirpDbm(eirpDbm: Double): Double = eirpDbm - DIPOLE_GAIN_DBI

        /** Duty cycle in % for [packetsPerHour] packets of [airtimeMs] each. */
        fun dutyCyclePercent(airtimeMs: Double, packetsPerHour: Double): Double = airtimeMs * packetsPerHour / 36_000.0

        private fun warn(code: String, msg: String) = ComplianceWarning(code, ComplianceSeverity.WARNING, msg)

        private fun info(code: String, msg: String) = ComplianceWarning(code, ComplianceSeverity.INFO, msg)

        private fun round1(v: Double) = kotlin.math.round(v * 10) / 10
    }
}
