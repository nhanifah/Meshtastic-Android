# `calib` — calibration, reception models and honest validation

Package `org.meshtastic.core.rfsim.calib`. Decoupled from the physics: every observation arrives as a
`CalibrationSample` carrying the physics prediction for that geometry (`physicsRssiDbm`, `physicsSinrDb`) and named
physics terms in `features` (`FeatureKeys`). Position is used only to group samples (CV blocks, spatial bins,
kriging, block bootstrap). It is never a regression input: `FeatureKeys.requireAllowed` rejects `lat`/`lon`/... names.

## RSSI residual calibration — `RssiCalibrator`

Data: `DIRECT_LINK` samples with a finite measured RSSI and weight > 0 (`rssiSamples`). Relayed (`NETWORK`) RSSI is the
last hop only and never enters.

Model, linear in the parameters θ:

    rssi = physicsRssi + Σ_k sign_k · (θ_k − baseline_k) · x_k

| Term (`CalibrationTerms`) | x | sign | baseline | prior (mean ± sd) | bounds |
| --- | --- | --- | --- | --- | --- |
| `hardwareOffsetDb` | 1 | + | 0 | 0 ± 4 dB | −20 … 20 dB |
| `buildingPenetrationScale` | `buildingLossDb` | − | 1 | 1 ± 0.3 | 0 … 3 |
| `diffractionScale` | `diffractionLossDb` | − | 1 | 1 ± 0.3 | 0 … 3 |
| `clutterDbPerKm` | `clutterPathKm` | − | 0 | 0 ± 2 dB/km | 0 … 20 |
| `vegetationScale` | `vegetationLossDb` | − | 1 | 1 ± 0.3 | 0 … 3 |

Priors are `DEFAULT_ASSUMPTION`s (weakly informative: "the physics is right on average"), not measurements. A missing
loss feature counts as 0 (the term does not apply to that sample).

Estimation: MAP M-estimation by IRLS (Holland & Welsch 1977) with the scale re-estimated each iteration as the
normalized MAD (σ̂ = 1.4826·MAD, floor 0.5 dB), the Gaussian prior as a ridge towards the prior mean, and box
constraints by an active-set projection with KKT release (Lawson & Hanson 1974, ch. 23). Losses (`RobustLoss`):
Huber k = 1.345, Tukey bisquare c = 4.685 (started from the Huber fit), squared for comparison.

Posterior covariance = inverse of the final weighted normal matrix (Laplace approximation at the IRLS weights).

Identifiability and capping (`Identifiability`):

* `NO_DATA` — feature absent or zero in every sample → prior kept.
* `CAPPED_BY_SAMPLE_SIZE` — at most `min(⌊ESS/20⌋, ⌊spatialBins/3⌋)` parameters are free (Kish ESS
  `(Σw)²/Σw²`, 100 m ENU bins); terms are freed in `priority` order. One dense session cannot fit everything.
* `NOT_IDENTIFIABLE` — posterior sd > 0.7 × prior sd → reset to the prior mean, the rest refitted.
* `IDENTIFIED` — otherwise; `atBound` flags a parameter pinned at a physical bound.

Shadow-fading σ = 1.4826 · MAD of the calibrated residuals.

## Packet reception — `ReceptionModel`

Labels: `received = true` (RECEIVED) / `false` (MISSED). `received = null` (TRACK) is never a label. Direct-link and
network-level models are fitted separately (`scope`).

* Baseline `SigmoidReception`: P = sigmoid((SINR − threshold)/width), ML logistic fit on (1, SINR) with threshold = −a/b,
  width = 1/b and a delta-method sd of the threshold. Returns null for one class or a non-positive slope.
* `LogisticReception`: L2 logistic regression (Newton–IRLS with step halving, ESL §4.4.1) on standardized features,
  intercept unpenalized, λ = 1 by default. Default features: physics RSSI/SINR, margin, log10 distance, Fresnel
  clearance, obstruction count, diffraction loss, reflection availability, GPS uncertainty, speed, channel utilization
  and one-hot `preset:*` indicators (absent indicator = 0). Constant features are dropped. Other missing values are
  imputed with the training mean. No gradient boosting.

Selection bias: MISSED rows are inferred (sequence gap / overdue beacon), so collisions, a busy receiver or a silent
transmitter look the same as path loss. RSSI exists only for received packets, so near sensitivity the measured RSSI
is biased high.

## Joint objective — `JointCalibrator`

    L = w_rssi·Σ w_i ρ_Huber((m_i − phys_i − c_i(θ))/σ)
      + w_pdr ·Σ w_j BCE(y_j, sigmoid(a + b·(sinr_j + c_j(θ))))
      + w_rssi·Σ_missed −ln Φ((S_j − phys_j − c_j(θ))/σ)      (only if censoringDefensible)
      + w_prior·Σ ½((θ_k − μ_k)/sd_k)²

The correction c(θ) is shared: it shifts SINR one-for-one (noise + interference unchanged). σ comes from an
`RssiCalibrator` pre-fit unless given. Minimized by projected Levenberg-damped Newton (analytic gradient,
central-difference Hessian). The Tobit-style term needs `features["sensitivityDbm"]` and `censoringDefensible = true`
(default **false**: in a mesh a miss is also caused by collisions, interference, duty cycle or a transmitter that did
not send, so censoring would inflate loss parameters). Capping and identifiability as above, with RSSI and label
samples counted together.

## Spatial residuals — `ResidualKriging`, `Variogram`

* Empirical semivariogram (Matheron), equal lag bins up to half the maximum distance; > 400 000 pairs are
  stride-subsampled.
* Exponential or spherical model (`VariogramModel`): nugget and partial sill by non-negative weighted LS (weights =
  pair counts) for each range on a 60-step log grid.
* Ordinary kriging in covariance form with the k = 32 nearest data; the nugget stays on the diagonal (filtered
  estimate). Prediction returns the residual and the kriging variance.
* Support: beyond `supportRadiusM` (default = practical range) of the nearest datum the variance is the total sill, a
  negative residual decays as exp(−(d − R)/range) and a positive residual is set to 0. The residual field never raises
  coverage where there is no measurement.

## Validation — `CrossValidation`, `Metrics`, `ModelComparison`

Fold schemes (`FoldScheme`): spatial blocks (block size m, seeded assignment to k folds), leave-one-session-out,
leave-one-route-out, leave-one-transmitter-out (samples without a route/tx id always train), temporal holdout (latest
fraction), random rows (only to show its optimism; Roberts et al. 2017, Ecography 40:913).

Metrics: RSSI MAE, RMSE, mean bias (pred − obs), median AE, P90 AE (type-7 quantile), n. PDR: Brier, log loss,
precision/recall at 0.5, PR-AUC (average precision, as scikit-learn), ROC-AUC (Mann–Whitney with mid-ranks; null with
one class), reliability bins. Intervals: coverage and mean width.

`ModelComparison.run` fits every `CalibrationPredictor` on the SAME folds and reports per-fold and pooled metrics. Held-out RSSI
metrics score every `DIRECT_LINK` sample with a measured RSSI **whatever its weight** (weights steer training only), so
the metric table and the verdict's block bootstrap grade the same pairs; a QC-flagged (weight-0) sample is not fitted
but is still scored.
Predictors: `FeaturePredictor` (an uncalibrated physics model whose RSSI sits in a feature, e.g. FSPL, P.1812, terrain,
building, reflection + diffraction) and `CalibratedHybridPredictor` (calibration + kriging + sigmoid on calibrated
SINR). `ModelComparison.verdict` runs a spatial block bootstrap (Künsch 1989; 500 m blocks, 2000 resamples) on the
paired per-sample loss difference (candidate − baseline). `IMPROVED` only if the whole 95 % CI is below 0, `WORSE` if
above, otherwise `INCONCLUSIVE`.

## Versioning — `CalibrationModel`

`@Serializable`, `version` (current 1; newer versions are refused), `TrainingProvenance` (session ids, sample/RSSI/
label counts, fold scheme, first/last timestamp, training time), parameters with posterior sd and identifiability,
reception models and the variogram. Residual data are not stored because they would embed positions.

## Tests (`commonTest/.../calib`)

Huber/Tukey vs OLS with 10 % gross outliers; recovery of a 3-parameter truth within 3 posterior sd; a 0.01 dB feature
stays at the prior as NOT_IDENTIFIABLE; a non-physical truth stops at the bound; ESS cap; sigmoid recovers threshold −10
and width 2 with TRACK rows excluded; direct and network curves stay separate; joint fit recovers a shared offset and
the curve; censoring counted only when enabled; spatial-block CV error > 1.2 × random-row error on a correlated field;
kriging variance grows away from data and reaches the sill outside support; exponential variogram recovered from exact
bins; ROC-AUC 0.75, AP 0.8333, Brier 0.158125, log loss and P90 checked against hand computation; Φ(1.96) =
0.9750021; JSON round trip.

## Limitations

* The posterior is a Laplace approximation at the IRLS weights, not a full Bayesian posterior.
* The joint Hessian is numerical. Huber's kink makes it approximate at the transition.
* Kriging is isotropic and stationary, uses the k nearest data, and its O(n²) variogram is meant for up to a few
  thousand samples.
* Bootstrap blocks are square ENU cells, not adaptive to the variogram range.
