# `ingest` — native range-test CSV ingestion, QC, PDR and statistics

Package `org.meshtastic.core.rfsim.ingest` (commonMain, pure Kotlin + okio + kotlinx.serialization).

## Pipeline

```
RangeTestCsv.parse/read  →  RangeTestNormalizer.normalize  →  MeasurementQc.run  →  PdrCalculator.compute
   (rows, issues)              (RFMeasurement, segments)        (flags, weights)       SessionStatistics.of
                                                                                        MeasurementFilter
RangeTestStore: raw bytes + SHA-256, measurements.jsonl, report.json, metadata.json, manifest.json
Redaction: export-only privacy modes
```

## Input format (audited from `feature/rangetest`)

Header `time_millis,kind,seq,latitude,longitude,accuracy_m,location_source,rssi,snr,hops,distance_m`
(`RangeTestExport.writeCsv`). Empty field = null, never 0.

| Column | Meaning | Unit |
| --- | --- | --- |
| time_millis | RECEIVED: arrival; MISSED: time the beacon was **due** (inferred); TRACK: fix time | ms since epoch |
| kind | RECEIVED / MISSED / TRACK; anything else kept as `UNKNOWN` with a warning | — |
| seq | beacon sequence number (null for TRACK) | — |
| latitude, longitude | receiver fix; MISSED: the fix **closest in time** to the due time (inferred) | deg WGS84 |
| accuracy_m | phone 68 % horizontal accuracy; null for RADIO fixes | m |
| location_source | RADIO (radio GPS < 60 s old) or PHONE | — |
| rssi, snr | last-hop link of the received packet; null for MISSED | dBm, dB |
| hops | hop_start − hop_limit; null when hop_start == 0 (old firmware) and for MISSED | — |
| distance_m | spherical haversine (R = 6 371 km) to the target's last node-DB position, 0.1 m | m |

## KML input (`RangeTestKml`)

The app's KML export (`RangeTestExport.writeKml`) is also readable: first Point placemark = target (transmitter,
its node-DB position at export time → transmitter position, MEASURED, origin `kml-target`), `Route` LineString =
TRACK fixes in order, then one placemark per beacon in recording order (`seq N snr X rssi Y hops Z` /
`missed seq N`). The export has **no timestamps, accuracy, location source or distance**: `timeMillis` /
`timestampMs` stay null (never 0, never derived from an assumed speed), `timestampInferred` is false, every row gets
`NO_TIMESTAMP`, ordering follows the placemark order (`recordIndex`, `placemark_order`). Sequence-based results
(PDR, seq checks, segmentation by seq reset, distances, route length) still work; duration, speeds, interpolation,
out-of-order and time bins report not available (null / empty).

## Direct-link declaration

`MeasurementSession.directLinkDeclaration` (USER_PROVIDED, off by default) records a user's statement that every
reception was direct (single sender, nothing could relay, hop limit 0). RECEIVED rows with unknown hops then become
DIRECT_CANDIDATE with the declaration's confidence (default 0.5) and flag `DIRECT_BY_DECLARATION`; an explicit
hops > 0 stays relayed. A direct-link PDR is then reported, labelled as resting on that assumption.

## Parser

RFC 4180 (quoted fields, `""` escapes, line breaks inside quotes), LF or CRLF, optional UTF-8 BOM, columns by name
(any order, case-insensitive), unknown columns kept in `rawRow`. Streaming: `parse(source, onIssue, onRow)` holds one
record at a time (tested with 1 000 000 generated rows); `read` collects everything. Problems are `ParseIssue`s:
FATAL (no header, `time_millis`/`kind` missing), ERROR (record without usable time: skipped, counted as malformed),
WARNING (unparseable / out-of-range optional value → null; unknown kind; MISSED carrying RSSI; field count mismatch),
INFO (extra column, blank line).

## Normalization (`RFMeasurement`)

* Rows sorted by time (file order breaks ties). Native values preserved; `rawRow` keeps the original text.
* `calculatedDistanceM`, `bearingFromTxDeg`: Vincenty inverse on WGS84 (`geo.Wgs84`) from the session transmitter
  position; null when it is unknown. Reported `distance_m` stays as is.
* `packetReceived`: RECEIVED → true, MISSED → false, TRACK/unknown → null.
* `linkAttribution`: DIRECT_CANDIDATE (hops 0), RELAYED_CANDIDATE (> 0), UNKNOWN (null hops, MISSED), NOT_APPLICABLE
  (TRACK). `lastHopTxId` = transmitter only for direct candidates (the relay id is not in the CSV).
* `timestampInferred` = `positionInferred` = true for MISSED. `observationConfidence`: 1 for RECEIVED/TRACK,
  0.7 for MISSED (documented default assumption, `NormalizerConfig`), 0 for unknown kinds.
* `calibrationEligible` = RECEIVED ∧ hops = 0 ∧ RSSI known ∧ transmitter position known ∧ not QC-rejected.
* `receiverAltitudeM` is always null: the native CSV has no altitude.

## Segmentation

A new segment starts when the time gap between consecutive rows exceeds 30 min, or a seq drops more than 10 below
the highest of the segment (same rule as `BeaconTracker.RESTART_BACKTRACK`). A drop from within 1000 of 2¹⁶ or 2³²
to below 1000 is a counter wraparound: same segment, `seqUnwrapped` adds the modulus. Smaller drops are reordering.

## QC (`MeasurementQc`, `QcConfig`)

Flags never delete; `rejectFlags` (default: position missing, accuracy > 100 m, unrealistic speed, unknown kind)
mark `qcRejected`. Checks: GPS accuracy (warn > 20 m), location source, inferred time/position, rows out of time
order in the file, duplicate seq, RECEIVED/MISSED conflict, reordering, missing seq, reset, wraparound, implied speed
> 70 m/s between measured positions (outlier left out of the track), stationary (< 0.5 m/s) vs moving, reported vs
WGS84 distance (tolerance 25 m + 2·accuracy + 0.6 %·distance; the relative term covers sphere-vs-ellipsoid ≤ 0.56 %),
RSSI ≥ −35 dBm possible saturation (heuristic flag), relayed last hop, unknown hops, metadata gaps, ≥ 5 packet
events in the same ~1 m cell.

**Interpolation.** For every packet event, the receiver position at its time is interpolated between the two TRACK
fixes that bracket it — linearly in time along the WGS84 geodesic (Vincenty inverse, then direct at the time
fraction) — only when the bracket is ≤ 60 s; otherwise `INTERPOLATION_GAP_TOO_LARGE` / `NO_TRACK_BRACKET`.
`bestPosition` uses it for inferred (MISSED) positions.

**Weights.** `w = confidence × 1/(1 + (σ/10 m)²) / n_cell` (unknown σ: factor 0.7), `n_cell` = kept packet events
in the same 25 m ENU cell, so a long stop weighs like one location.

## PDR (`PdrCalculator`)

Named **observed end-to-end PDR** (network level): with managed flooding a beacon counts as delivered whether it
arrived directly or via relays. Per segment each seq counts once, TRACK never; RECEIVED wins over MISSED (conflict
counted). Denominator = all seqs from the first to the last observed one (unobserved seqs count as lost, no
position), or exactly the sender's sent seqs when a `SenderLog` is given (catches losses before the first/after the
last reception).

* Wilson score 95 % interval (Wilson 1927; Newcombe 1998 method 3), validated against Newcombe's Table I.
* Effective sample size: r₁ = lag-1 covariance over variance of the 0/1 outcomes across consecutive seqs,
  n_eff = n(1 − r₁)/(1 + r₁) (Wilks 2011 eq. 5.12), r₁ clamped to [0, 0.999]; Wilson recomputed with n_eff.
* Breakdowns: distance bands, ENU grid cells, bearing sectors from the transmitter, time bins, mobility,
  environment (session metadata).
* **Direct-link PDR** is only reported when identifiable: native MISSED rows have no hops, so a loss cannot be
  attributed to the direct link. It is identifiable only when every session has hop limit 0 and no relayed packet.

## Session metadata

`MeasurementSession` (transmitter, receiver, modem, environment, hop semantics, `metadataProvenance`
(`ValueSource`), `metadataConfidence`, `metadataOrigin`) and reusable `DeviceProfile`, JSON via `SessionMetadata`.
`applyDeviceConfig` maps radio config (region, preset, tx power, hop limit, firmware) as MEASURED with origin
`device-config`; sentinels are not copied (region UNSET, tx_power 0 = regional default, override frequency 0).
`completeness` lists each gap with the analyses it blocks.

## Store and privacy

`RangeTestStore(fileSystem, root)`: SHA-256 while copying the raw bytes (byte-exact), duplicate checksum refused,
id = first 16 hex digits, manifest written last, `private = true` by default, delete removes the raw file too,
`preview` writes nothing. Import holds all rows of one file in memory for QC (streaming applies to parsing).
`Redaction`: exact, coordinate rounding (also in `rawRow`), global-grid aggregation, privacy zones around chosen
points and the start/end. Not applied during normalization.

## Limitations

* No relay node id in the CSV: relayed observations can only be attributed to "a last hop".
* No altitude column; antenna heights must come from metadata.
* Reset detection cannot tell a restarted sender from > 10-seq reordering; a sender log resolves it.
* TRACK fixes recorded before a seq reset belong to the previous segment, so the first packets of a new run may not
  be interpolated.
* Saturation threshold is a heuristic, not a datasheet value.
