# core:rfsim — site-specific LoRa propagation, range-test ingestion and calibration

Pure Kotlin Multiplatform (commonMain only, no Android, no project dependencies). Everything here is unit
tested on the JVM (`./gradlew :core:rfsim:jvmTest`). Feature modules (`feature:rangetest`,
`feature:coverage`, the maps) consume it; they own UI, persistence wiring and network fetching.

## Audit of the existing app (2026-11-29)

| Area | What exists | Gap |
| --- | --- | --- |
| Range test recording | `feature/rangetest` `RangeTestRecorder` records RECEIVED/MISSED/TRACK into Room `range_test_session` / `range_test_sample` | No import of CSV files; no metadata; no QC |
| CSV export | `RangeTestExport.writeCsv` — the native `time_millis,kind,seq,...,distance_m` format | — |
| MISSED semantics | `BeaconTracker` declares a beacon missed **live** once it is overdue (needs the sender interval, app beacons only) or on a sequence gap. `time_millis` = the time it was **due** (inferred), position = receiver fix **closest in time** among the last 720 fixes (inferred). A late arrival deletes the MISSED row. Firmware beacons without interval: gaps > 30 untimed seqs are not declared. | MISSED is therefore an *inferred* observation: `timestamp_inferred = true`, `position_inferred = true` |
| hops | `hop_start - hop_limit`; null when firmware predates `hop_start` (hop_start == 0) | hops=0 → direct candidate, >0 relayed (RSSI/SNR are the **last hop**), null unknown |
| distance_m | Spherical haversine (R = 6 371 km, `latLongToMeter`) from the receiver fix to the **target's last known node-DB position**, rounded to 0.1 m | Not ground truth: re-computed here on WGS84 and compared |
| location_source | `RADIO` (own radio GPS < 60 s old, accuracy null) else `PHONE` | PHONE position ≠ radio antenna position |
| Coverage | `feature/coverage`: ITU-R P.1812 (kp1812) over Mapterhorn DEM, polar sweep → iso-band GeoJSON on all map engines | Terrain only: no buildings, no antenna pattern, no reflection, no calibration |
| Map | Range-test map seam (Google / MapLibre / desktop) draws samples coloured by SNR/RSSI + route | No residual/prediction comparison layers |
| Database | Room KMP; range-test tables above | Imported sessions reuse the same tables (no migration); raw file + normalized JSONL + metadata JSON live in a file store beside them |

## Packages and owners

| Package | Content |
| --- | --- |
| `geo` (base) | WGS84 Vincenty inverse/direct, ENU `LocalFrame`, `Vec2/Vec3`, polygons, `StrTree`, `SceneRay` (exact building-prism crossings with k-factor bulge) |
| `model` (base) | `ValueSource`/`Sourced`, `DatasetInfo`, `VerticalDatum`, `Building`/`LocalBuilding`, `VegetationArea`, `TerrainModel`, `Scene`, `PropagationPath`, `RadiationPattern` |
| `ingest` | native CSV streaming parser, normalization, session metadata, QC + weights, TRACK interpolation, PDR + Wilson, dashboard statistics, file store (raw/normalized/checksum), JSON export, privacy redaction |
| `antenna` | `AntennaProfile`, 3D pattern (measured or main-lobe model), orientation transform, CSV/JSON/NEC import |
| `prop` | P.525 FSPL, terrain profile, Fresnel along the path, LOS classes, P.526 knife-edge / Bullington / delta-Bullington, rooftop+corner diffraction, P.2040 materials, penetration, P.2109 statistics, P.833 vegetation |
| `geodata` | OSM (Overpass JSON) and Microsoft footprint (GeoJSON) parsing, building-height priority + uncertainty, land cover → vegetation, gridded `TerrainModel`, dataset versioning, snapshots, degraded mode |
| `multipath` | image-source reflection (1st order, selected 2nd), Fresnel coefficients with complex permittivity, diffuse scattering, incoherent/coherent aggregation, Monte Carlo fading, percentiles |
| `lora` | Meshtastic presets by firmware, noise floor, sensitivity, SINR (linear), airtime, PER/reception probability, bidirectional links, EIRP / regional compliance |
| `calib` | Huber/robust RSSI residual calibration with priors and bounds, logistic packet-reception model, joint objective, spatial residual model with support limits, spatial-block / session / route CV, metrics |
| `mesh` | managed-flooding simulation (SNR-weighted rebroadcast windows, hop limit, duplicate suppression), connectivity graph, redundancy, isolation |
| `engine` | simulation modes (Fast/Balanced/High), coarse-to-fine grid, point inspection, path inspection, cancellation/progress, raster output, model/parameter snapshots |

## Conventions

* Units in names: `...Db`, `...Dbm`, `...M`, `...Deg`, `...Hz`, `...Ms`. Losses are positive dB.
* Never fabricate: unknown stays `null` or `Sourced.unknown()`. Defaults are `ValueSource.DEFAULT_ASSUMPTION`.
* Power sums in linear mW (`10^(dBm/10)`), never in dB.
* Each formula cites its source (ITU-R recommendation and section) in KDoc, with units and applicability.
* Detekt: physics files may use `@file:Suppress("MagicNumber")` when coefficients come from a cited table.
  ≤ 11 functions per file/class, ≤ 7 constructor params without defaults.
* No `java.*` / `android.*` in commonMain/commonTest. JVM-only fixture loading goes in `jvmTest`.

## Model documentation

Each package appends its formulas, units, assumptions and applicability below.
