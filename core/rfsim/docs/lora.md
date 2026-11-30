# `lora` — presets, sensitivity, SINR, airtime, link budget and compliance

Package `org.meshtastic.core.rfsim.lora`. No dependency on `core:model`: the preset table is copied, with citation.

## Presets — `LoraPresets`, `LoraPreset`

Source: firmware `modemPresetToParams` (`src/mesh/MeshRadio.h`, develop, retrieved 2026-11-29), which matches the
app's `ChannelOption` table (`core/model/.../ChannelOption.kt`).

| Preset | SF | BW kHz (2.4 GHz) | CR | Firmware |
| --- | --- | --- | --- | --- |
| VERY_LONG_SLOW | 12 | 62.5 (—) | 4/8 | removed in 2.6.5 (firmware#6486) |
| LONG_TURBO | 11 | 500 (1625) | 4/8 | from 2.7.17 (firmware#8985) |
| LONG_FAST | 11 | 250 (812.5) | 4/5 | |
| LONG_MODERATE | 11 | 125 (406.25) | 4/8 | |
| LONG_SLOW | 12 | 125 (406.25) | 4/8 | |
| MEDIUM_FAST | 9 | 250 (812.5) | 4/5 | |
| MEDIUM_SLOW | 10 | 250 (812.5) | 4/5 | |
| MEDIUM_TURBO | 9 | 500 (1625) | 4/5 | from 2.8.0 |
| SHORT_FAST | 7 | 250 (812.5) | 4/5 | |
| SHORT_SLOW | 8 | 250 (812.5) | 4/5 | |
| SHORT_TURBO | 7 | 500 (1625) | 4/5 | |
| LITE_FAST / LITE_SLOW | 9 / 10 | 125 (fixed) | 4/5 | from 2.8.0 |
| NARROW_FAST / NARROW_SLOW | 7 / 8 | 62.5 (fixed) | 4/6 | from 2.8.0 |
| TINY_FAST / TINY_SLOW | 7 / 8 | 15.625 (fixed) | 4/5, 4/6 | from 2.8.0 |

Frame: preamble 16 symbols (`preambleLengthDefault`, `src/mesh/RadioInterface.h`; 12 for 2.4 GHz), explicit header,
CRC on. LDRO when Tsym ≥ 16 ms (Semtech mandates it above 16 ms; RadioLib switches it on automatically at ≥ 16 ms):
on for LONG_SLOW (32.8 ms), LONG_MODERATE (16.4 ms) and VERY_LONG_SLOW; off for LONG_FAST (8.2 ms). A `coding_rate`
override applies only when it raises the preset's rate, as in firmware.

## Sensitivity — `LoraPhy.sensitivity`

* Noise floor N = −174 + 10·log10(BW) + NF dBm (kT₀ at 290 K; BW in Hz). NF default 6 dB (assumption).
* Required SNR (demodulator): SF6 −5, SF7 −7.5, SF8 −10, SF9 −12.5, SF10 −15, SF11 −17.5, SF12 −20 dB (SX1276 LoRa
  modem, HopeRF RFM95/96/97/98(W) datasheet §4.1.1.2 Table 59). Used for SX126x as an assumption (same modulation).
* Sensitivity = N + SNRreq + implementation loss (default 1 dB, assumption). Preference order: user-measured
  sensitivity → chipset datasheet table (`ChipsetSensitivity`) → model. Result carries its `SensitivityBasis`.
* Datasheet table: **SX1276** only (RFM95 datasheet Table 56, 862–1020 MHz, LNA boost; 62.5/125/250/500 kHz; "TBC"
  cells omitted). **SX1262, SX1268, LR1110: no table** — their datasheets could not be read and verified here, so they
  use the model until a measured value is supplied. With NF 6 dB + IL 1 dB the model matches the SX1276 table within
  1.5 dB for 125/250 kHz, SF7–SF12 (test).
* LONG_FAST with NF 6 dB: −130.5 dBm. Every preset has a different sensitivity; there is never one value for all.

**RSSI and SNR from packets are not a calibrated noise floor.** `packet RSSI − packet SNR` is often used as a noise
estimate, but SX126x SNR saturates for strong signals (positive SNR values clip), RSSI is estimated by the chip over
the packet and differs between SX127x (offset formula per band, RegPktRssiValue) and SX126x (RssiPkt, SignalRssiPkt),
and neither is calibrated against an external reference. Treat those values as indicators, not as N.

## SINR, margin, reception

* SINR = S / (N + Σ Iᵢ), all in mW (`sinrDb`, `noisePlusInterferenceDbm`). Two equal sources add 3.01 dB.
* Margin = SINR − threshold, threshold = sensitivity − N (= SNRreq + IL with the model).
* Reception probability: a supplied measured PER curve (linear interpolation, clamped; valid for the payload length it
  was measured with) or a logistic 1/(1 + exp(−(SINR − threshold)/width)), width 1 dB — **both defaults are
  assumptions** to be replaced by calibration.

## Airtime — `LoraPhy.airtimeMs`

Semtech AN1200.13 / SX1276 datasheet §4.1.1.7: Tsym = 2^SF/BW; Tpreamble = (Npreamble + 4.25)·Tsym;
Npayload = 8 + max(ceil((8PL − 4SF + 28 + 16CRC − 20IH)/(4(SF − 2DE)))·(CR + 4), 0). Validated: SF7/125 kHz/4/5,
8-symbol preamble, 20 B → 56.576 ms; SF12/125 kHz, 64 B PHY payload (LoRaWAN 51 B DR0 uplink) → 2793.472 ms.

## Link budget — `LinkBudget`

Pr = Pt + Gtx + Grx − Ltx − Lrx − Lprop for A→B (A's TX power and cable, B's receiver NF, chipset and local
interference) and B→A. Lprop is reciprocal (passive linear channel); a different reverse loss can be passed only with
a physical reason and is flagged. Output per direction: RSSI, noise floor, N+I, SNR, SINR, sensitivity, margin,
delivery probability; plus bidirectional probability P→·P←, ACK reliability 1 − (1 − P→P←)^attempts (independent
attempts) and an asymmetric-link warning when margins differ by > 3 dB (assumption). When Lprop comes from the
multipath aggregator with antenna patterns applied, pass antenna gains of 0 dBi.

## EIRP and regional compliance — `RegionalCompliance`

EIRP = Pt + G − Lcable; ERP = EIRP − 2.15 dB. `check(limit, TransmitterSetup)` warns about occupied band outside the
limit, power over the limit (compared as CONDUCTED/EIRP/ERP per the limit), bandwidth and duty cycle
(`dutyCyclePercent(airtimeMs, packetsPerHour)`). The table is configurable (`RegionalCompliance(limits)`,
`withLimit`). Built-in rows and their status:

| Id | Limit | Status / source |
| --- | --- | --- |
| US_FCC_15_247_CONDUCTED | 30 dBm conducted | 47 CFR §15.247(b)(3); whether a preset qualifies under §15.247 is not checked |
| US_FCC_15_247_EIRP | 36 dBm EIRP | §15.247(b)(4) (antenna > 6 dBi reduces power) |
| EU_868_H1_4 | 27 dBm ERP, 10 % | CEPT ERC Rec. 70-03 Annex 1, 869.40–869.65 MHz |
| EU_433 | 10 dBm ERP, 10 % | CEPT ERC Rec. 70-03 Annex 1, 433.05–434.79 MHz |
| AU_LIPD_915 | 30 dBm EIRP | ACMA LIPD Class Licence 2015, 915–928 MHz |
| ID_920_923 | **unknown** | **UNVERIFIED_DEFAULT** — the user must enter the current Indonesian limits |
| FW_* | firmware `powerLimit`, duty | Meshtastic firmware RDEF table: a software cap, reference unspecified |

Regulations change and have conditions not modelled here (hopping, LBT, antenna rules); results are warnings, not a
certification.
