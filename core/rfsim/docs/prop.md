# `prop` — direct-path propagation over terrain and buildings

Package `org.meshtastic.core.rfsim.prop`. Losses are positive dB. Heights are orthometric meters in the terrain
datum. Distances are meters unless a name says otherwise.

## Main API

```kotlin
val model = DirectPathModel(scene, DirectPathConfig())
val r: DirectPathResult = model.analyze(tx: Endpoint, rx: Endpoint, frequencyMHz, txPattern, rxPattern, txPowerDbm = 0.0)
model.analyzeOrNull(...)  // null when the DEM has no data at an endpoint (no exception in grid loops)
```

`Endpoint(position: LatLon, heightAglM)`. The antenna height above the datum is the terrain elevation plus
`heightAglM`.

`DirectPathResult` holds:

* `geometry`: geodesic distance, bearing and reverse bearing, elevation angle, 3D distance, terrain and antenna
  elevations, and indoor flags;
* `fresnel`: `LosClass`, minimum clearance ratio c/F1, where it occurs, and the maximum v;
* `obstructingBuildingCount`;
* `losses`: every mechanism, kept separate;
* `paths`: the **alternative** direct-family `PropagationPath`s, each with its own departure and arrival angles and
  its own pattern gains;
* `dominant`: the strongest of those paths;
* `profile`: a `SurfaceProfile` for the inspection UI;
* `diffractionEdges` and `warnings`.

The paths are **never summed in dB**. The multipath aggregator combines them in linear power.

Arrival angles point from the receiver back toward where the wave arrives from, which is the direction the RX
pattern is looked up with.

## Profile (`SurfaceProfile`, `ProfileBuilder`)

* Terrain is sampled at the DEM resolution (`DatasetInfo.resolutionM`, else 30 m) with at least 8 segments.
  Intervals whose ends differ by more than 5 m are bisected up to 2 times. Positions interpolate lat/lon linearly,
  which stays sub-meter from the geodesic at scene scale. DEM gaps are interpolated and counted in `terrainGapCount`.
* Every building the R-tree returns for the segment is intersected exactly (`Polygons.segmentCrossings`). Each wall
  becomes a foot point and a top point at the same distance, so a 5 m building appears on a 30 m DEM.
  `surface = building ground + building height` (`LocalBuilding.roofM`) on the footprint and terrain elsewhere.
* Earth curvature is not baked into the heights. It is the bulge d1·d2/(2kR) (`SceneRay.bulgeM`); k defaults to
  4/3, and k = ∞ means flat earth.
* An endpoint inside a building's prism is **indoor**. Its host building is excluded from the profile and from the
  ray crossings, and its P.2109 entry loss is applied instead.
* `DirectPathConfig.rxPlacement` (`TerminalPlacement`, from `ReceiverTemplate.placement`): `AUTO` is the rule above.
  `OUTDOOR` is a user declaration (a rider, a vehicle): a fix that falls inside a footprint is a position error, so the
  footprint is still excluded (the receiver is beside it, side unknown) but no entry loss is applied, and the result
  carries a warning. On the Jakarta sessions 241 of the 742 near-TX fixes fell inside footprints and received 19–31 dB
  of P.2109 entry loss (its elevation term grows to +19 dB at 88°) although the receiver was on a motorcycle.

## Fresnel clearance and LOS class

The Fresnel radius is F1 = √(λ·d1·d2/(d1+d2)) (P.526-15 §2). Clearance is c = ray − surface, checked at every
interior sample; samples within 1 m of a terminal are skipped. The Fresnel–Kirchhoff parameter is v = −√2·c/F1
(P.526-15 eq. 26).

| Class | max v | Meaning |
| --- | --- | --- |
| CLEAR_LOS | ≤ −0.85 | ≥ 60 % of F1 clear |
| PARTIAL_FRESNEL | (−0.85, 0) | ray clear, zone intruded (J ≤ 6 dB) |
| OBSTRUCTED_LOS | [0, 1) | ray just blocked (6–14 dB) |
| NLOS | [1, 3) | 14–22.5 dB |
| SEVERE_NLOS | ≥ 3 | > 22.5 dB from the worst edge alone |

## Diffraction

* **P.525 free space**: 20·log10(4πd/λ) over the **3D** distance.
* **Knife edge** (P.526-15 §4.1 eq. 31): J(v) = 6.9 + 20·log10(√((v−0.1)²+1) + v − 0.1) for v > −0.78, else 0.
* **Bullington** (P.526-15 §4.5.1, the same as P.452-17 §4.2.1). Stim, Str and Srim are computed over the whole
  surface profile. On a LOS path the loss is J(vmax); otherwise it is J(vb) at the Bullington point. Then
  Lb = Luc + (1 − e^(−Luc/6))·(10 + 0.02·d_km). The whole profile is replaced by one equivalent edge; knife edges
  are never summed.
* **Diffraction parameter on steep paths** (`FresnelParameter.exact`). The recommendation writes v with the edge
  height measured vertically and the distances horizontally (P.526-15 eq. 26; P.452 eqs. 14/18), a small-angle form.
  Every v in Bullington (vmax and vb) is computed instead from the exact excess path Δ = r1 + r2 − d of the ray bent
  over the edge: v = ±√(4Δ/λ). It is the same quantity — the Fresnel ellipsoid of P.526 §2 is Δ = n·λ/2 and v² = 2n
  on it — and equals eq. 26 to O(θ²) at low elevation (tested to < 1 % on random paths below 3°, and on the
  P.526 hand calculation, vb = 2.0007). It matters near a high antenna: on the Jakarta data (antenna 96 m up,
  receivers 2–500 m away, elevation −11° to −89°) eq. 26 over-stated v by 1/cos^1.5θ for mid-path edges and by up to
  ×4 for a wall right in front of the receiver (v 37 → 8.7 on a 186 m link at −28°), i.e. 10–15 dB of spurious loss.
* **Delta-Bullington** (P.526-15 §4.5, P.452-17 §4.2.3): Ld = Lbulla + max(Ldsph − Lbulls, 0).
  * The terminal heights are taken above the least-squares smooth surface (P.452 §5.1.6.2–3), floored at 1 m as
    a numerical guard.
  * Ldsph is the spherical-earth loss of P.452 §4.2.2, built on the P.526 §3.2 first-term residue series.
  * Ground constants are land 22 / 0.003 S/m and sea 80 / 5 S/m, weighted by the sea fraction ω. Polarization comes
    from the config (default vertical).
* **Over-rooftop diffraction** is delta-Bullington over terrain + buildings. It is the `DIFFRACTED` path whose
  interaction point is the Bullington point.
* **Corner (lateral) diffraction** is an alternative `DIFFRACTED` path TX → vertical building edge → RX.
  * For each side of the ray, the obstructing buildings' vertices between the terminals form a lateral profile, in
    which the offset from the ray plays the role of height.
  * Bullington's construction (flat, both terminals at 0) gives one equivalent edge, the corner, with vb and Lb.
    This applies the same rule as the rooftop path: no summed knife edges and the same edge correction.
  * The horizon rays touch the vertices, so the bent path clears them by construction. Both legs are then checked
    against all other buildings (exact `SceneRay.crossings`), and a blocked side is dropped.
  * The cheaper side wins.
  * Free-space loss uses the direct distance; the delay uses the bent length.

## Penetration (P.2040 / P.2109)

* **Per wall**: the P.2040-3 §3 single-layer slab, T = (1 − R′²)e^(−jq)/(1 − R′²e^(−j2q)) with
  q = (2πd/λ)√(η − sin²θ). It includes the internal reflections.
  * η comes from the base `P2040` table.
  * θ is measured between the 3D ray and the footprint edge's normal.
  * Vertical polarization is taken as TE at a vertical wall.
* **Uncertainty**: wall thickness, extra loss and indoor attenuation are equally weighted alternatives. Defaults
  (`PenetrationConfig`, all `DEFAULT_ASSUMPTION`):
  * concrete and brick 0.10 / 0.20 / 0.30 m;
  * glass 6 / 12 / 24 mm;
  * wood 2 / 5 / 10 cm;
  * plasterboard 12.5 / 25 / 50 mm;
  * reinforced concrete +0 / 5 / 10 dB per wall (rebar mesh);
  * metal-coated glass +15 / 25 / 35 dB;
  * indoor attenuation 0.3 / 0.6 / 0.9 dB/m, on the order of the COST 231 linear-attenuation model.
* **Unknown material** is a mixture: brick 0.30, concrete 0.25, reinforced concrete 0.20, wood 0.10, glass 0.10,
  metal-coated glass 0.05.
* **Combining**: a building's walls share one scenario. Buildings are independent and are convolved on a 0.5 dB
  grid. The result (`LossStatistics`) gives the exact mean and σ plus P10, median and P90.
* The penetration path's `penetrationLossDb` is that mean. The P.2040 fits start at 1 GHz, so sub-GHz use is
  extrapolation and is flagged.
* The penetration path exists only while the terrain leaves the straight ray open. It carries the terrain-only
  delta-Bullington loss and **no building diffraction**: penetration and building diffraction are never summed on
  one path.
* **Building entry** (P.2109-1 §3, eqs. 1–10, Table 1, traditional or thermally efficient) applies to indoor
  terminals. θ is the path elevation. The median is added to the `penetrationLossDb` of every path, because an
  indoor terminal needs it on all of them; P10 and P90 are reported.

## Vegetation (P.833-10 §2.1)

A = Am·[1 − exp(−d·γ/Am)], where d is the length of the straight ray inside canopy volumes (`Scene.vegetationIndex`,
between ground and canopy top).

* γ defaults to 0.2 dB/m, an order-of-magnitude reading of P.833 Fig. 2 at 300 MHz–1 GHz.
* Am defaults to eq. 2 with the recommendation's example coefficients, A1 = 0.18 and α = 0.752 (f in MHz).
* Both are defaults and should be overridden.
* The loss applies to the LOS/terrain path and the penetration path, not to the rooftop or corner paths.

## Fast mode

`DirectPathConfig(fastMode = true)` builds a terrain-only profile with no building tracing and runs
delta-Bullington on it. It adds the P.2108-1 §3.1 terminal clutter allowance at both ends, with representative
heights of 10, 15 or 20 m. The urban, trees and forest classes use J(ν) − 6.03; the open and suburban classes use
−Kh2·log10(h/R). The path is flagged `statistical = true`. An `UNKNOWN` environment adds no allowance and produces a
warning.

## Performance

* The profile uses primitive `DoubleArray`s, and the Bullington and Fresnel loops do not allocate.
* The scene's R-trees are reused for buildings, legs and vegetation.
* `DirectPathModel` holds no per-call state, so it can be shared across threads.

## Validations (tests)

* **Steep-path v** (`SteepPathDiffractionTest`): eq. 26 recovered at low elevation (P.526 hand case and 200 random
  paths); an edge on the first Fresnel ellipsoid of a −47° path has |v| = √2 exactly; on a −45° path the exact v equals
  eq. 26 evaluated in the ray's own frame, and the vertical form is 1/cos^1.5(45°) = 1.68× too large; a real-data
  wall-in-front geometry by hand (v = 8.68, eq. 26 gives 34.85).
* **Outdoor-declared receiver** in a footprint: no P.2109 entry, footprint excluded, warning.

* **FSPL**: 92.45 dB at 1 km / 1 GHz.
* **Knife edge**: J(0) = 6.02 ± 0.02 dB, J(−0.78) ≈ 0, J(1) = 13.9 dB.
* **Bullington, two edges**: matches a hand calculation in the test (Lb = 28.819 dB), and is less than the naive
  knife-edge sum.
* **P.2109**: hand-computed from the equations — 14.313, 31.011 and 25.356 dB.
* **Inverse normal**: matches tables.
* **Behaviour on scenes**: a shadow behind a building and none beside it, LOS over a low building, partial Fresnel
  (ratio 0.275), the corner path cheaper than the rooftop for a narrow tower, penetration that grows with wall
  count, unknown-material spread, a 5.89 m bulge at 20 km against flat earth, antenna tilt, indoor P.2109, exact
  narrow-building edges, and fast mode.

## Limitations

* The Bullington edge correction (1 − e^(−Luc/6))·(10 + 0.02·d_km) of P.526 §4.5.1 is applied to rooftop and corner
  paths as well as terrain; it was derived for terrain profiles and adds up to 10 dB to an isolated building edge. It
  is kept because it is the recommendation's method; the real-data calibration's `diffractionScale` 0.48 ± 0.11 beyond
  500 m (docs/real-data-evaluation.md) is consistent with, but does not prove, an over-statement here.
* Near a high transmitter the knife-edge model itself is stretched: turning angles above ~60° (a tower roof between a
  balcony antenna and a street 80 m away) are outside the paraxial Fresnel–Kirchhoff theory; the exact Δ keeps the
  geometry right, not the theory.

* Building holes (courtyards) are ignored, as in `SceneRay`.
* A roof is flat at the footprint-centroid ground plus the building height.
* The corner path uses one lateral edge and neglects the terrain's Fresnel intrusion.
* Vegetation is not part of the diffraction profile; canopy diffraction is not modelled.
* Penetration and entry defaults are typical-construction assumptions, not data.
