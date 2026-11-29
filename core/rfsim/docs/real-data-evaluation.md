# Real-data evaluation — Citylofts Yagi → motorcycle receiver, Jakarta (2026-11-30)

Test: `core/rfsim/src/jvmTest/kotlin/org/meshtastic/core/rfsim/eval/RealDataEvaluationTest.kt`. This page reports the
run of 2026-11-30 (engine of `feat/rf-sim` at the time of the commit that adds this file). Every number below comes
from that run's `results.md`. Receiver positions are never written here; the request box and bearings are aggregates.

**Bottom line.** On the pre-specified analysis (all samples) **no model is acceptable** (held-out RSSI MAE 32–49 dB)
and the calibrated hybrid's verdict against its own physics is **INCONCLUSIVE** (250 m blocks, session holdout) or
**WORSE** (500 m blocks). The cause is in the data, not the fit: 742 of the 1231 received packets lie within 500 m of the
transmitter, and 178 of them are stronger than line-of-sight free space with generous antenna gains allows for the
stated geometry (RX 1 m above ground, TX 96 m up). In a **post-hoc** analysis restricted to receivers ≥ 500 m from the
TX (489 RSSI samples), the calibrated hybrid reaches MAE 7.1–8.7 dB and is IMPROVED over the uncalibrated BALANCED
physics under both spatial-block schemes, INCONCLUSIVE under the session holdout, and INCONCLUSIVE against the much
simpler terrain-only (FAST) model in every scheme. Because the subset was chosen after looking at the data, it is a
sensitivity analysis, not a confirmed improvement.

## Data

| Session | Role | Observations | Received / missed | Observed PDR | Σ QC weight |
| --- | --- | --- | --- | --- | --- |
| `daf70077-rangetest-buntut-tikus` (day 1) | calibration | 1382 | 773 / 609 | 0.559 | 95.8 |
| `220890cb-rangetest-buntuttikus-day2` (day 2) | calibration | 943 | 458 / 485 | 0.486 | 18.9 |
| `d8a2cd14-rangetest-yagi` | hand-aimed pointing test | 864 | 302 / 562 | 0.350 | 0 (**excluded**, never pooled) |

The user's metadata (`*.meta.json`, USER_PROVIDED): TX 7-element Yagi on Citylofts Sudirman, 22 dBm, LONG_FAST
922.875 MHz (MY_919), 96 m altitude with unknown datum, aimed "toward Kemanggisan"; RX Heltec V3 (SX1262) with its
whip in a sling bag beside the rider's stomach on a motorcycle; relaying deliberately impossible. KML exports carry no
timestamps, so the record index stands in for time (no temporal folds). Both sessions share the TX position (0.00 m
apart) and one receiver group (`heltec-v3-whip`), so they are pooled. QC rejected no row; QC weights (25 m cell
de-duplication × position-uncertainty factor) are small, so the full-data Kish ESS is 397 of 1231 RSSI samples.
RSSI spans −128…−24 dBm in both sessions.

The pointing session is not evaluated: its receiver gain varies per sample with an unknown aim error
(`SessionRole.POINTING_EXPERIMENT`, weight 0). Only its counts above are reported.

## Geodata (only the box leaves the machine)

Request box = all observation positions of the two sessions and the TX, grown by 1 km and rounded outward to 0.01°:
**S −6.22, W 106.78, N −6.17, E 106.83**. User-Agent `meshtastic-rfsim-eval/0.1`. Raw payloads are cached in the
git-ignored `core/rfsim/src/jvmTest/resources/geo-cache/` (`DatasetCache`, SHA-256 manifest).

| Dataset | Source | Retrieved (UTC) | Version | SHA-256 |
| --- | --- | --- | --- | --- |
| OSM buildings + vegetation | `https://overpass-api.de/api/interpreter`, `OverpassQuery.buildingsAndVegetation` | 2026-11-29T18:11:32Z | `timestamp_osm_base` 2026-11-29T18:10:05Z | `0391ca8f…f170` (46.1 MB) |
| Terrain | `https://tiles.mapterhorn.com/12/{3262,3263}/2118.webp` | 2026-11-29T18:11:34Z | z12 | `c61e578a…bafd`, `92150201…aefc` |
| Kemanggisan | Nominatim search (below) | 2026-11-29T18:11:36Z | jsonv2 | `eaa58b7a…f3c0` |

* **OSM**: © OpenStreetMap contributors, Open Database License (ODbL) 1.0 — https://www.openstreetmap.org/copyright.
* **Terrain**: "Terrain data © Mapterhorn" (https://mapterhorn.com/attribution/). Zoom 12 is the app's default
  (`MapterhornElevation.DEFAULT_ZOOM`); 512 px Terrarium WebP, ~19.1 m pixels, 0.5 m vertical quantization (Mapterhorn
  pipeline README). Decoded with `javax.imageio` through the TwelveMonkeys WebP plugin (jvmTest-only dependency) →
  `TerrariumDecoder` → `TileTerrain`.
* **Vertical datum**: Mapterhorn's documentation (mapterhorn.com, data-access, FAQ, GitHub `mapterhorn/mapterhorn` at
  `eca1938`) states **no** vertical datum, and its pipeline applies no geoid conversion. The only catalogue source over
  Jakarta is Copernicus GLO-30, whose heights are EGM2008 orthometric; the terrain is therefore declared
  `VerticalDatum.EGM2008`. GLO-30 is an X-band radar **surface** model: in Jakarta it partly contains buildings and
  trees, which the scene also models from OSM (see Findings).

## Yagi azimuth

`https://nominatim.openstreetmap.org/search?q=Kemanggisan%2C+Jakarta+Barat&format=jsonv2&limit=5`, first result:
OSM **relation 5802279**, boundary/administrative (village) "Kemanggisan, Palmerah, Jakarta Barat, …", centre
−6.1896703, 106.7908831. From the TX: **azimuth 304.85°**, 3725 m. Used as the boresight (0° tilt).

Sanity check, bearing from the TX to the centroid of received points: unweighted 312.8°, weighted by dB above
−130 dBm 319.9°, weighted by linear power 87.0°. The linear-power centroid is dominated by the very strong packets near
the TX (see Findings) and says nothing about the beam; the other two agree with Nominatim within 8–15°.

## Scene

| Item | Value |
| --- | --- |
| Buildings | 77 195 (median 11.75 m, P90 13.10 m, max 383 m) |
| Height source | statistical 75 168 (97.4 %), `building:levels` 1 689, explicit `height` 338, external 0 |
| Material source | unknown 75 557, inferred (class prior) 1 619, OSM-tagged 19 |
| Vegetation areas | 1 261 (1 090 single trees, 62 + 9 tree rows, 79 wood/forest, 4 scrub, 1 park) |
| Warnings / degraded | none / no |
| TX ground (DEM) | 13.1 m; antenna 96 m above it (assumption: the user's 96 m read as AGL); OSM footprint under the TX: `way/120827484`, `height` 30.3 m (roof 43.8 m), so the antenna is outdoors above the mapped roof |

Almost every building height is a class-prior guess, and almost every material is unknown: building penetration and
rooftop diffraction rest on priors in this city.

## Link setup and assumptions

| Item | Value | Source |
| --- | --- | --- |
| TX power | 22 dBm | USER |
| TX antenna | `YagiPrior.sevenElement`: 11 ± 2.5 dBi, NBS TN 688 prior, beam inferred from gain | assumption |
| TX height | 96 m above DEM; cable loss 0 dB | USER value, datum assumed; cable unknown |
| RX antenna | omni 2.15 dBi ± 3 dB (whip, unmeasured), 1.0 m AGL, cable 0 dB | assumption |
| Body loss | `BodyLoss.DEFAULT` 6 ± 6 dB | assumption |
| Modem | LONG_FAST 922.875 MHz, SX1262 | USER |
| Environment | DENSE_URBAN | USER description |
| Offset prior | `constantOffsetDb` 0 ± 8.20 dB = √(4² + 6² + 2.5² + 3²) | `CalibrationPriors.terms` |

Predictors (all on the same folds, `ModelComparison`): `fspl` (P.525 + straight-ray patterns), `p1812-app` (the app's
`feature/coverage` model: kp1812 0.2.0 ITU-R P.1812 over the same DEM, 0.1 km profile step, 1 m clutter, zone 4,
50 % time — same link budget and pattern gains as `fspl`, called from jvmTest), `terrain` (FAST), `buildings`
(BALANCED, no reflections), `balanced` (BALANCED + first-order reflections), `calibrated-no-kriging`,
`calibrated-hybrid` (robust calibration + residual kriging + sigmoid). Uncalibrated models get only a per-fold residual
σ (interval) and a per-fold reception sigmoid on their own SINR.

## Results — all samples (pre-specified)

Held-out RSSI (dB; n = 1231 received packets with RSSI; bias = predicted − measured):

| Predictor | MAE 250 m | MAE 500 m | MAE session | RMSE 500 m | Bias 500 m | MedAE 500 m | P90AE 500 m | 90 % PI cover / width 500 m |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| fspl | 32.97 | 32.97 | 32.97 | 36.15 | +1.91 | 38.15 | 46.68 | 0.53 / 82.7 |
| p1812-app | 32.25 | 32.25 | 32.25 | 35.44 | +1.24 | 37.02 | 46.55 | 0.55 / 83.5 |
| terrain | 32.80 | 32.80 | 32.80 | 42.50 | −27.11 | 20.42 | 70.55 | 0.48 / 81.2 |
| buildings | 41.73 | 41.73 | 41.73 | 56.28 | −40.00 | 23.97 | 97.84 | 0.52 / 67.6 |
| balanced | 41.26 | 41.26 | 41.26 | 55.70 | −39.01 | 23.36 | 97.84 | 0.52 / 71.2 |
| calibrated-no-kriging | 36.47 | 39.13 | 36.41 | 54.98 | −33.24 | 16.59 | 103.22 | 0.50 / 65.8 |
| calibrated-hybrid | 36.91 | 48.91 | 34.28 | 59.02 | −22.47 | 41.17 | 103.22 | 0.51 / 75.7 |

Verdict of `calibrated-hybrid` vs `balanced` (RSSI absolute error, Δ = hybrid − balanced, 95 % spatial block bootstrap,
500 m blocks, 2000 resamples): 250 m CV −4.35 dB [−12.56, +20.36] INCONCLUSIVE; 500 m CV +7.65 [+2.34, +22.17]
**WORSE**; session holdout −6.98 [−12.60, +6.54] INCONCLUSIVE. **No improvement is claimed.**

Distance strata of the 500 m CV (MAE / bias, n) show where it fails:

| Predictor | 0–0.2 km (665) | 0.2–0.5 km (77) | 0.5–1 km (36) | 1–2 km (99) | 2–3 km (112) | 3–5 km (242) |
| --- | --- | --- | --- | --- | --- | --- |
| fspl | 31.3 / −26.1 | 14.4 / +14.2 | 33.4 / +33.4 | 31.8 / +31.8 | 37.0 / +37.0 | 42.0 / +42.0 |
| terrain | 52.5 / −51.5 | 14.2 / −11.2 | 10.5 / +8.0 | 10.4 / +5.7 | 6.5 / +1.6 | 9.2 / +3.0 |
| balanced | 63.6 / −61.5 | 25.1 / −24.9 | 10.5 / −6.1 | 13.4 / −5.5 | 9.1 / −7.0 | 15.8 / −15.2 |
| calibrated-hybrid | 64.0 / −61.8 | 25.1 / −13.0 | 20.9 / +14.1 | 26.7 / +23.7 | 36.6 / +35.0 | 33.9 / +31.7 |

The fitted offset is pulled up by the near-TX cluster and then over-predicts everything far away.

Full-data fit (Huber, n = 1231, ESS 396.7, 73 spatial bins): `constantOffsetDb` +8.25 ± 5.69 dB (sd ratio 0.69,
IDENTIFIED), `diffractionScale` 0.82 ± 0.16 (IDENTIFIED), building penetration and clutter NOT_IDENTIFIABLE, vegetation
NO_DATA, shadow σ 31.8 dB. Reception sigmoid on calibrated SINR: threshold 31.0 ± 12.5 dB, width 45.8 dB — not a
physical receiver curve.

## Results — receivers ≥ 500 m from the TX (post-hoc sensitivity analysis)

1401 labels, 489 RSSI samples. Same folds logic, refitted on the subset.

| Predictor | MAE 250 m | MAE 500 m | MAE session | RMSE 500 m | Bias 500 m | MedAE 500 m | P90AE 500 m | 90 % PI cover / width 500 m |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| fspl | 38.13 | 38.13 | 38.13 | 39.07 | +38.13 | 39.37 | 47.91 | 0.01 / 22.6 |
| p1812-app | 36.36 | 36.36 | 36.36 | 37.44 | +36.36 | 36.92 | 47.65 | 0.01 / 25.6 |
| terrain | 8.90 | 8.90 | 8.90 | 10.65 | +3.60 | 8.17 | 16.07 | 0.86 / 29.7 |
| buildings | 13.39 | 13.39 | 13.39 | 16.14 | −10.71 | 11.96 | 27.51 | 0.70 / 33.0 |
| balanced | 13.39 | 13.39 | 13.39 | 16.14 | −10.71 | 11.96 | 27.51 | 0.70 / 33.0 |
| calibrated-no-kriging | 7.17 | 7.44 | 8.41 | 9.87 | −1.10 | 5.56 | 15.12 | 0.84 / 27.8 |
| calibrated-hybrid | **7.07** | 7.61 | 8.71 | 10.06 | −0.37 | 5.94 | 14.99 | 0.85 / 28.1 |

Verdicts of `calibrated-hybrid` (RSSI absolute error, Δ dB [95 % CI]):

| Baseline | 250 m blocks | 500 m blocks | Session holdout |
| --- | --- | --- | --- |
| fspl | −31.06 [−34.93, −24.28] IMPROVED | −30.52 [−34.40, −23.30] IMPROVED | −29.42 [−34.03, −21.79] IMPROVED |
| p1812-app | −29.28 [−33.34, −23.01] IMPROVED | −28.75 [−32.82, −21.88] IMPROVED | −27.65 [−32.53, −20.30] IMPROVED |
| terrain | −1.83 [−2.94, +0.07] INCONCLUSIVE | −1.29 [−2.49, +1.14] INCONCLUSIVE | −0.19 [−1.96, +2.65] INCONCLUSIVE |
| balanced | −6.31 [−8.61, −2.32] IMPROVED | −5.78 [−8.13, −1.43] IMPROVED | −4.68 [−7.84, +0.38] INCONCLUSIVE |
| calibrated-no-kriging | −0.09 [−0.36, +0.42] INCONCLUSIVE | +0.17 [−0.13, +0.73] INCONCLUSIVE | +0.30 [−0.26, +0.96] INCONCLUSIVE |

Full-data fit on the subset (n = 489, ESS 178.9, 61 bins, at most 8 free terms): `constantOffsetDb` **−14.49 ± 4.68 dB**
(sd ratio 0.57, IDENTIFIED), `diffractionScale` **0.48 ± 0.11** (sd ratio 0.37, IDENTIFIED), penetration and clutter
NOT_IDENTIFIABLE (prior kept), vegetation NO_DATA, shadow σ 8.33 dB. The offset is the sum of everything constant —
RSSI reporting, both cable losses, the Yagi's real gain and aim, the whip's gain and the body loss of a bag against a
rider — and none of these can be separated with this data: −14.5 dB says the link is that much weaker than the priors
(11 dBi Yagi, 2.15 dBi whip, 6 dB body) on average, not which part is wrong. A diffraction scale of 0.48 means the
rooftop/terrain diffraction stack predicts about twice the loss the data support (see Findings).

Kriging adds nothing measurable (hybrid vs no-kriging INCONCLUSIVE, |Δ| ≤ 0.3 dB).

## Reception (PDR) model

Labels are RECEIVED / MISSED. With relaying impossible (user declaration) the observed network PDR is the direct-link
PDR, so MISSED rows are DIRECT_LINK labels. Held-out, all samples, 500 m blocks: Brier 0.283–0.433, ROC-AUC
0.33–0.47 — **worse than chance ranking** for every model. On the ≥ 500 m subset: Brier 0.231–0.237, log loss
0.654–0.674, ROC-AUC 0.50–0.54, PR-AUC 0.35–0.36 (base rate 0.35): **no model discriminates receptions from misses**
beyond 500 m. Reliability bins (≥ 500 m, 500 m blocks, hybrid): predicted 0.16 → observed 0.53, 0.26 → 0.32,
0.33 → 0.36, 0.42 → 0.26. The PDR verdicts are INCONCLUSIVE everywhere on the subset. Observed PDR is ≈ 0.35–0.45 from
1 km to 4 km with no clear distance trend, while the median RSSI falls from −100 to −115 dBm: misses here are driven by
something the propagation features do not see (body/bag shadowing as the rider turns, packet collisions, the receiver's
own state). MISSED positions are inferred (nearest fix), and RSSI exists only for received packets, so the RSSI fits
are biased high near sensitivity (selection bias).

## Azimuth sensitivity (±20°, full re-trace, 500 m blocks)

| Azimuth | Set | fspl MAE | balanced MAE / bias | hybrid MAE / bias |
| --- | --- | --- | --- | --- |
| 284.8° (−20°) | all | 31.55 | 42.17 / −40.51 | 45.93 / −18.56 |
| 304.8° (Nominatim) | all | 32.97 | 41.26 / −39.01 | 48.91 / −22.47 |
| 324.8° (+20°) | all | 33.30 | 41.09 / −38.56 | 47.65 / −22.01 |
| 284.8° (−20°) | ≥ 500 m | 35.51 | 15.39 / −13.30 | 8.00 / −0.21 |
| 304.8° (Nominatim) | ≥ 500 m | 38.13 | 13.39 / −10.71 | 7.61 / −0.37 |
| 324.8° (+20°) | ≥ 500 m | 37.85 | 13.74 / −11.02 | 7.30 / −0.19 |

Uncalibrated physics moves by up to 2 dB of MAE (−20° is worse), the calibrated hybrid by ≤ 0.7 dB: the azimuth is
weakly constrained by this data, and the result does not hinge on the Nominatim choice.

## Timing (10 threads, Apple Silicon, 16 GB)

| Step | Wall time |
| --- | --- |
| Scene build (parse 46 MB Overpass JSON, 77 k buildings, STR-trees, 2 DEM tiles) | 83.1 s first run incl. download; 2.4–2.6 s from cache |
| Engine samples (FAST + BALANCED w/o reflections + BALANCED with reflections + FSPL) | 64 ms wall per observation on 10 threads (2325 obs: 2.5 min) |
| P.1812 feature (2325 samples) | 21–77 ms |
| Full CV, 7 predictors, all samples | 1.3 s (250 m), 0.6–0.7 s (500 m), 0.4–0.6 s (session) |

The sample stage is time-boxed and cached (`SampleCache`, git-ignored; it holds positions) because the module's
JUnit default is 2 min per test and Gradle's test task ceiling is 15 min.

## Findings

1. **Near-TX data are not street-level propagation measurements.** Within 200 m of the TX, 665 received packets
   have median RSSI −29 to −66 dBm per 50–100 m band and PDR 0.56–1.0; 178 packets exceed the line-of-sight free-space bound
   (Pt + 13.5 dBi + 5.15 dBi − FSPL(horizontal distance), no body loss). With the antenna 96 m up and the receiver at
   1 m, the receiver is 27–60° below the Yagi's boresight and the physics predicts −100 to −128 dBm there. The likely
   explanation is a receiver inside or near the TX building during setup with indoor phone-GPS error; the data cannot
   confirm it. A session note marking setup periods (or timestamps to cut them) would fix this at the source.
2. **First-order reflections never contributed beyond 500 m** (`balanced` == `buildings` on all 1401 far samples; on a
   41-sample re-trace with the severe-terrain-shadow pruning switched off, still 0 valid reflections). Near the TX 133
   samples had one. Every far image-source path is blocked; whether that is physical in this street canyon or an
   artefact of testing reflection legs against a DSM-based terrain is not established here.
3. **Diffraction is over-predicted by about ×2** (diffractionScale 0.48 ± 0.11) and the uncalibrated BALANCED model is
   10.7 dB too pessimistic on average beyond 500 m. A plausible cause, not demonstrated: Copernicus GLO-30 is a
   surface model that already includes building mass, and the OSM buildings are stacked on top of it, so obstacles are
   counted twice. The terrain-only FAST model (DSM + P.2108 clutter, no OSM) is the best uncalibrated model (MAE 8.9 dB)
   and the hybrid's advantage over it is INCONCLUSIVE.
4. The app's P.1812 baseline (and FSPL) is 36–38 dB too optimistic beyond 500 m: 1 m clutter on a 922 MHz urban link
   ignores the city.

## Limitations

* Phone GPS in a bag; no fix accuracy in KML; no timestamps (no interpolation, no temporal CV).
* RSSI only from received packets (selection bias); MISSED positions inferred.
* All antenna gains, the body loss, the TX height datum and cable losses are priors; only their sum is identified.
* 97 % statistical building heights, 98 % unknown materials; the DEM is a DSM (EGM2008 assumed, undocumented).
* Metrics are unweighted means over held-out samples (calibration itself uses QC weights), so dense clusters weigh
  more in MAE than in the fit.
* The ≥ 500 m subset was defined after seeing the data; it needs confirmation on a new session.
* Kriging and the reception sigmoid add nothing on this data; the PDR models do not discriminate.

## Reproduce

```bash
# the git-ignored real sessions (*.kml + *.meta.json) must be in core/rfsim/src/jvmTest/resources/
./gradlew :core:rfsim:jvmTest --tests '*RealDataEvaluationTest*'
```

The first run downloads the box's geodata into `src/jvmTest/resources/geo-cache/` and computes engine samples for
up to 9 min; if it reports PENDING, run it again (progress is cached). `RFSIM_OFFLINE=1` uses the cache only,
`RFSIM_AZ_SWEEP=0` skips the ±20° re-traces, `RFSIM_OUT` sets the output directory (default `~/.rfsim-tools/eval`:
`results.md`, `pred_vs_measured[_ge500m].png`, `residual_vs_distance[_ge500m].png`). Without fixtures, or when a
geodata fetch fails, the test reports PENDING / degraded and asserts no physics.
