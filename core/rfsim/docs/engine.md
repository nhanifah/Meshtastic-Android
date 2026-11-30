# `engine` — simulation modes, point prediction, coverage, multi-node and calibration bridge

Package `org.meshtastic.core.rfsim.engine`. It orchestrates the other packages; it implements no propagation formula
of its own except the uncertainty propagation below. Powers add in mW, losses are positive dB.

## Modes (`SimulationMode`)

| Mode | Cells | Physics |
| --- | --- | --- |
| FAST | 100–200 m (150) | `DirectPathModel` fast mode: terrain-only delta-Bullington + P.2108 §3.1 terminal clutter; no buildings, no traced reflections; analytic log-normal quantiles |
| BALANCED | 25–50 m (40) | full `DirectPathModel` (buildings, P.2040 penetration, rooftop delta-Bullington, corner diffraction, P.833 vegetation) + first-order image-source reflections; calibrated residual when a calibration is supplied |
| HIGH_ACCURACY | 5–20 m (10) | BALANCED + selected 2nd-order reflections + Degli-Esposti diffuse scattering + Monte Carlo (Rician × log-normal) fading |

**Grid resolution is not accuracy.** A 10 m grid samples the same model more densely; accuracy is set by the mechanisms,
by the input data (DEM, building heights, antenna patterns) and by calibration against measurements.

FAST's "statistical reflection allowance" is the P.2108 clutter statistic itself: it is fitted to measurements that
already contain reflected and scattered energy, so no separate reflection gain is added (it would double count). Every
FAST path is flagged `statistical`.

`SimulationConfig.reflectionOrder` is capped by the mode (with a warning); a cell size outside the mode's range warns.

## Configuration and reproducibility

`SimulationConfig` (`@Serializable`): `TransmitterConfig` (position, AGL, optional AMSL — wins, with a warning when it
disagrees with AGL by > 2 m — `AntennaProfile`, TX power, cable loss, `aimAt` azimuth auto-target, user-labelled
`assumptions`), `ReceiverTemplate` (AGL, antenna, cable, NF as `Sourced`, chipset, measured sensitivity, own TX power
for the reverse link, `aimAtTransmitter`, `bodyLoss` prior), `ModemConfig` (preset or explicit SF/BW/CR, frequency,
lora `ReceptionModel`), radius, mode, cell size, k-factor, reflection order, environment, seed, interference (dBm, added
in mW), shadowing override, refinement levels, `ResourceBudget`.

`SimulationSnapshot` = config + scene datasets + optional geodata `SceneSnapshot` + calibration version/training time +
`Engine.VERSION`, JSON (special floats allowed: k = ∞ is flat earth).

## Point prediction (`PointPredictor`)

Two stages, shared with the coverage raster so a point and its cell agree:

1. **Physics** (`LinkTracer` → `PhysicsSummary`) at 0 dBm conducted, patterns applied: the direct-family alternatives,
   reflections, diffuse paths, `MultipathAggregator.incoherent` (strongest direct path + Σ others in mW).
2. **Link** (`LinkEvaluator` → `LinkLayers`):
   * mean RSSI = Pt − Lcable,tx − Lcable,rx − Lbody,prior + path gain (+ calibration correction + kriged residual);
   * quantiles: FAST/BALANCED analytic log-normal, P10/P90 = median ∓ 1.2816σ; HIGH_ACCURACY `FadingModel` Monte Carlo
     with a per-sample seed (SplitMix64 of run seed and sample identity);
   * SINR = S/(N + I) in mW on the median; margin = SINR − (sensitivity − N), sensitivity from `LoraPhy.sensitivity`
     (measured → datasheet → model);
   * reception: a calibrated sigmoid when the calibration has one (its width already contains the shadowing), else the
     lora reception model averaged over the location σ, E[P(SINR + σZ)] (41-node trapezoid on ±5σ).

Uncertainty (1σ, RSS of independent terms): location σ (kriging σ where supported, else calibrated shadow σ, else
config override, else the environment default — an assumption), calibration-parameter σ √Σ(sd_k·x_k)², building-height
σ, penetration-mixture σ, body-loss σ, and in HIGH_ACCURACY the Monte Carlo small-scale spread. Building-height σ is the
first-order (GUM) propagation through the knife edge: v = √2·h/F1 (P.526-15 eq. 26), dJ/dv = (20/ln10)/√((v−0.1)²+1)
from eq. 31, times Bullington's correction derivative 1 + e^(−Luc/6)(10 + 0.02·d_km)/6 (eq. 33), with σ_h the largest
height σ of the buildings at the two horizon points and F1 at the equivalent edge. Terrain edges add nothing (no DEM σ).

`predictBidirectional`: the median path gain is reciprocal and is passed to `LinkBudget` as the propagation loss with
0 dBi node gains; needs `ReceiverTemplate.txPowerDbm`; ACK reliability and the asymmetry warning come from `LinkBudget`.
The TX's receive NF is taken equal to the template's (reported as an assumption).

`inspect`: terrain and surface profile, LOS line (bulge removed), F1 along the path, Earth bulge, interaction points,
Bullington edges, and one loss breakdown per path with the path the aggregator keeps marked.

Provenance lists the scene datasets and every assumption (antenna pattern sources and inferred beamwidths, NF,
shadowing σ, reception width, implementation loss, no interference, k = 4/3, unknown environment, flat terrain, AGL-only
TX height, user-labelled TX assumptions).

## Coverage (`CoverageSimulation`)

* `CoverageGrid`: square cells on the ENU tangent plane of the centre (a planar grid, not lat/lon), row 0 south,
  side divisible by 2^levels. `bounds` gives the WGS84 box.
* Coarse pass on 2^L-cell blocks reaching into the radius, then level-by-level refinement of blocks within ±6 dB of the
  sensitivity edge, with a ≥ 6 dB RSSI step to a neighbour, a LOS/building-shadow flag change, buildings inside, or a
  no-data neighbour (`RefinementPolicy`). Children are sampled at their own centres: refinement only adds samples.
  `maxCells` stops refinement, most urgent (smallest |margin|) first, and `stats.budgetExhausted` says so.
* No smoothing: a fine cell takes the value of the finest sample covering it (`SAMPLE_SIZE_M` layer says which), so a
  building shadow is never blurred. NaN = outside the radius, no DEM data, or not computed.
* Parallel chunks (`async` on the caller's dispatcher), `ensureActive()` per sample, `Tile` + `Progress` events, merged
  in submission order (deterministic).
* Incremental: `run(dispatcher, previous)` — when `ChangeImpact.between` finds only link inputs changed (TX power,
  cable losses, modem, NF, chipset, sensitivity, interference, seed, shadowing override, body loss, calibration), every
  stored sample is re-evaluated by the link stage only, then refinement continues where the edge moved. Anything else
  re-traces all samples.
* Reflection pruning: the excess-path ellipse and facade cap of the image-source tracer (`maxExcessPathM`,
  `maxReflectionFacades`), plus an optional skip in severe terrain shadow (Bullington v ≥ 3 on the terrain-only profile),
  counted in `stats.reflectionPrunedSamples` because it can drop a valid reflection.

Layers (`RasterLayer`): median/P10/P90 RSSI, SNR, SINR, reception probability, link margin, LOS, Fresnel clearance
ratio (c/F1; < 0.6 = obstructed), building shadow, reflection-assisted gain, diffraction-assisted, uncertainty, training
support (kriging), dominant mechanism (PathType ordinal), path gain, sample size. `layer(name)` returns a `FloatArray`.

## Multi-node (`MultiNodeCoverage`)

One coverage per node on a common grid (no refinement, same cell centres); per cell `MeshCoverage.evaluateCell` gives
the strongest node (probability, then RSSI), reachable count, redundancy, overlap and RF coverage 1 − Π(1 − Pₙ). The
node-to-node matrix comes from `PointPredictor` with each node's own antenna and height at both ends and feeds
`FloodSimulator`. Network delivery per cell uses the uplink (device → node, reciprocal path gain at the device TX power)
and the flood's node → gateway delivery (independence approximation). RF coverage and network delivery stay separate.

## Calibration bridge (`CalibrationBridge`)

`Observation` (position, RSSI?, received?, scope, session, route, time, weight, RX height) → `CalibrationSample` with
BALANCED physics and `PhysicsFeatures`; four uncalibrated variants are stored as features `rssi:/sinr:` `fspl`
(P.525 3D + straight-ray pattern gains), `terrain` (FAST), `buildings` (BALANCED, no reflections), `balanced`.
`compare` runs `ModelComparison` with spatial block CV (500 m, 5 folds) on those plus `calibrated-hybrid`, and block
bootstrap verdicts of the hybrid against each; `improvementClaimed` only for IMPROVED against `balanced`. `fit` gives an
`EngineCalibration` (robust terms, separate direct/network sigmoids on calibrated SINR, kriging field).

`IngestObservations.from(measurements, session)` adapts the ingest package: TRACK/positionless/QC-rejected rows dropped;
RECEIVED is DIRECT_LINK only for direct candidates (hops 0 or the user's no-relay declaration); MISSED is a DIRECT_LINK
label only under that declaration; without timestamps the record index stands in for time (no temporal folds then).
A session whose receiver antenna was aimed by hand at a pointing target (`receiver.antennaPointingTarget` set and
`mounting` mentioning "by hand") is a `SessionRole.POINTING_EXPERIMENT`: its per-sample RX gain is unknown, so its rows
get weight 0 and never enter the RSSI/propagation calibration (override `role` only with your own per-sample RX-gain
model). Every observation carries its `receiverGroup` (RX profile id / antenna model) and `CalibrationBridge.samples`
refuses to mix groups with positive weight, so a whip and a Yagi never share one RX-gain offset.

**Physical plausibility (`PhysicalBoundCheck`, pre-registered).** No path can deliver more than free space along the
shortest possible separation, so every received RSSI is compared with
RSSI_max = Pt + G_tx,max + G_rx,max − FSPL(d_min) + 6 dB, d_min = max(1 m, d − k·σ_GPS), d the horizontal geodesic
distance (a lower bound on the antenna separation whatever the uncertain heights are). Upper priors
(`PhysicalBoundConfig`, fixed before the rule was applied to any data): Yagi ≤ 13 dBi, whip/dipole ≤ 3 dBi, other types
stated gain + 3 dB (never below the stated gain), 0 dB cable/body/penetration loss, tolerance 6 dB (the two-ray
constructive-interference ceiling |1 + Γ| ≤ 2, which also absorbs a few dB of RSSI reporting error), k = 2, σ_GPS =
the fix's reported accuracy (`Observation.gpsAccuracyM`) or 20 m. Above it: `IMPLAUSIBLE_ABOVE_FREE_SPACE` (likely a
position or setup error). The bridge always records `qc:boundExcessDb` and `qc:implausibleAboveFreeSpace` in the
sample's features and, by default (`excludeImplausible`), gives the sample weight 0: it never enters the fit, the
kriging field or the sigmoid, but held-out metrics still score it. There is no distance cut-off.

**Outdoor receivers.** `ReceiverTemplate.placement = OUTDOOR` (see `docs/prop.md`) declares a rider or vehicle: a fix
inside a footprint is then a position error, not an indoor receiver with P.2109 entry loss.

**Body-worn receivers and unknown gains.** `BodyLoss.DEFAULT` = 6 ± 6 dB, an order-of-magnitude assumption from the
portable-radio body-loss literature (e.g. Toftgård, Hornsleth & Andersen, IEEE TAP 41(6), 1993), not a table value.
The prior mean is in the physics (`ReceiverTemplate.bodyLoss`), its σ in the uncertainty. In calibration only the
constant part is identifiable, and it is indistinguishable from cable, antenna-gain and RSSI-reporting offsets, so
`CalibrationPriors.terms(bodyLoss, txGainSigmaDb, rxGainSigmaDb)` widens the hardware-offset prior to
√(4² + σ_body² + σ_txGain² + σ_rxGain²) (term `constantOffsetDb`, the EIRP + RX-gain + body offset) instead of adding
collinear terms. Unknown antenna gains enter only there, as prior σ. Direction-dependent body shadowing is not identifiable without heading and stays in
the shadowing σ.

**Unmeasured 7-element Yagi.** `YagiPrior.sevenElement(f, azimuth)`: 11 dBi ± 2.5 dB (DEFAULT_ASSUMPTION) from Viezbicke,
NBS TN 688 (1976): optimized 9.2 dBd at 0.8 λ and 10.2 dBd at 1.2 λ boom; 7 elements ≈ 1.0–1.5 λ; commercial antennas
state less. Beamwidths/FBR stay unknown (inferred by the antenna package from the gain, noted). The azimuth is a
parameter; "toward Kemanggisan" is not geocoded. Pass `txGainSigmaDb = YagiPrior.GAIN_SIGMA_DB` to `CalibrationPriors`.

## Validation (tests)

* Free-space budget against P.525 by hand; P90 − P10 = 2·1.2816·8 dB; noise floor −174 + 10·log10(BW) + NF;
  interference equal to the noise lowers SINR by 3.01 dB; bidirectional margins differ by the TX-power difference and
  flag asymmetry; body-loss prior shifts RSSI by its mean and widens σ.
* Determinism (identical rasters with the same seed in HIGH_ACCURACY, different P10 with another seed); NaN outside the
  radius and where the DEM has no data; refinement only adds samples and every refined sample has its parent;
  cancellation stops within 2 s; link-only change re-traces nothing and shifts RSSI by exactly ΔP, TX height re-traces
  all; multi-node strongest node is the near one.
* `CityloftsScenario` (synthetic flat scene, real TX parameters, target from a cited Nominatim response): WGS84
  distance/azimuth cross-checked with a haversine; EIRP 32 dBm and compliance warnings (unverified Indonesian row, user
  limit); auto-aim gain, sideways and untilted comparisons; a tall building shadows the street behind it; reflections
  are longer, lossy and on the wall, and never remove power; margin ordering SHORT_FAST < LONG_FAST < LONG_SLOW;
  rooftop beats street level.
* `PhysicalBoundCheck`: bound by hand (22 + 13 + 3 + 6 − FSPL(500 m) = −41.73 dBm at 540 m with σ_GPS 20 m), the
  reported accuracy replaces the default, a 1 m floor near the TX; the bridge flags and zero-weights an implausible
  sample, keeps a plausible one, and only reports when `excludeImplausible = false`.
* Calibration bridge on synthetic truth: a −6 dB offset is recovered within 3 posterior sd and IMPROVED is claimed;
  with exact physics no improvement is claimed.

## Limitations

* No radial terrain-profile cache: `DirectPathModel` builds each profile itself and its builder is not injectable
  (a prop-package change would be needed).
* Ground reflection (`GroundReflection`) is not used: on a DEM the plane-earth assumption is weak.
* Monte Carlo reception is approximated by a normal in dB with the sample spread.
* Refinement criteria are heuristics; `refinementLevels = 0` is the reference uniform grid.
* The body-loss prior and its citation are an order of magnitude, not a measured or tabulated value.
