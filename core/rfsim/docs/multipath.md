# `multipath` — reflections, diffuse scattering, aggregation and fading

Package `org.meshtastic.core.rfsim.multipath`. Inputs are in scene coordinates: `RayPoint` (planar ENU x/y in meters
plus **orthometric** height), the base `Scene` (buildings behind an STR-tree), one `RadiationPattern` per end (world
frame, orientation baked in), the carrier frequency in Hz and the conducted TX power in dBm. Terrain visibility is
injected as `TerrainClear = (RayPoint, RayPoint) -> Boolean`, because terrain profiles belong to the `prop` package.

All powers are combined in mW. Losses are positive dB. Every path is a base `PropagationPath`, wrapped in
`TracedPath` together with the accumulated reflection phase and the ids of the buildings it touched.

## Specular reflection — `ImageSourceReflector`

`ImageSourceReflector(scene, terrainClear, ReflectorConfig()).trace(tx, rx, frequencyHz, txPowerDbm)`

1. **Candidates** (`Facades.inEllipse`): the bounding box of the planar excess-path ellipse
   |TX−P| + |P−RX| ≤ |TX−RX| + `maxExcessPathM` is queried on `Scene.buildingIndex`; each outer-ring edge of the
   returned buildings is then tested exactly by minimising the (convex) focal sum along the edge. Never all buildings.
   **Pre-filter, then cap** (`firstOrderGeometries`): only walls with both terminals on their outward side and an
   image-source point on the wall between base and roof are kept (cheap planar geometry), shortest unfolded path
   first, and `maxFacades` caps THAT list before the expensive visibility tests. Second order uses the walls facing
   at least one terminal. *Bug fixed (engine 1.1.0):* the cap used to apply to the raw ellipse list sorted by focal
   sum, which on a long urban link is filled by the walls of buildings that straddle the direct ray (focal sum = d) —
   walls the ray separates TX from RX on, where no specular point exists. On 41 far Jakarta links (median 56 546
   walls in the ellipse, 12 with a specular point) none of the specular walls was inside the old 200-wall cap, so
   no reflection could ever be found beyond 500 m; `ReflectionCandidateTest` reproduces it.
2. **Geometry** (`ReflectionChain.solve`, image-source method): images I₀ = TX, Iₖ = mirror(Iₖ₋₁, wallₖ);
   back-trace Pₙ = (Iₙ→RX) ∩ wallₙ, Pₖ = (Iₖ→Pₖ₊₁) ∩ wallₖ. Walls are vertical, so the unfolded path is the straight
   line Iₙ→RX: length √(L₂D² + Δh²), height at Pₖ linear in the cumulative planar length.
3. **Validation** — a ray is rejected unless every Pₖ is inside its facade segment (u ∈ [0, 1]), between the
   building's base and roof, and the points before and after each Pₖ are strictly on the wall's outward side
   (1 mm). Every leg TX→P₁…Pₙ→RX must be clear of buildings (`SceneRay.crossings`) and terrain (`terrainClear`); the
   reflection points are moved 5 cm out of their wall first, which excludes the reflecting building's own crossing at
   P while any other crossing of it (e.g. a concave footprint) still blocks. A property test traces random scenes and
   re-checks every returned ray (on the wall, in the segment, within heights, law of reflection, outward sides, clear
   legs, length).
4. **Power**: Pr = Pt + Gt(departure) + Gr(arrival) − FSPL(L) − Σ Lrefl, FSPL = 20·log10(4πL/λ) (ITU-R P.525).
   Gains are read from the *full* patterns at the actual departure/arrival directions, side and back lobes included.
   Departure = direction TX→P₁; arrival = direction from RX toward Pₙ (angle of arrival). Interaction points are
   stored as (x, y, orthometric height).
5. **Second order** (`ReflectorConfig.highAccuracy`): the K = `secondOrderFacades` best first-order candidates form
   K·(K−1) ordered pairs, solved with the same chain solver; the `maxSecondOrderPaths` strongest are kept.

### Reflection coefficient — `FresnelReflection`

Complex permittivity from the base P.2040 table, η = ε'r − j·17.98·σ/f (ITU-R P.2040-3 eq. 9b; f in GHz).
TE: Γ⊥ = (cosθ − √(η − sin²θ)) / (cosθ + √(η − sin²θ)); TM: Γ∥ = (η·cosθ − √(η − sin²θ)) / (η·cosθ + √(η − sin²θ)),
θ from the surface normal (ITU-R P.2040-3 §2.2; Balanis ch. 5). At normal incidence |Γ| = |(1 − √η)/(1 + √η)|; at
grazing incidence |Γ| → 1.

**Polarisation.** The plane of incidence holds the incident direction k and the wall normal n. A vertical dipole
radiating horizontally at a vertical wall has a vertical E field, perpendicular to that horizontal plane of incidence:
it is **TE**. The same dipole over flat ground is **TM**. In general the transmit polarisation is projected onto
ê⊥ = k × n / |k × n| and the power reflectivity is w⊥|Γ⊥|² + (1 − w⊥)|Γ∥|²; the phase used for the coherent sum is that
of the dominant component. The incident polarisation of a second bounce is approximated by the transmit polarisation
(exact for vertical walls and a vertical dipole).

**Roughness.** Rayleigh/Ament field factor ρ = exp(−8(πσh·cosθ/λ)²), power ρ² (`facadeRoughnessM`, default 0.02 m,
an assumption). **Energy split.** When diffuse scattering also runs, the specular ray keeps (1 − S²) of the energy
(`ReflectorConfig.scatteringS`, same S as `DiffuseConfig`).

Limitations: smooth homogeneous half-space (no wall-thickness slab resonance, no windows); concrete is the reflection
stand-in for unknown materials (confidence × 0.6); P.2040 fits are extrapolated below 1 GHz for several materials;
courtyard (hole) walls are not reflectors; an endpoint inside a building gets no reflections (its legs are blocked —
the penetration path belongs to the direct family); no reflection from roofs; no diffraction-reflection combinations.

### Ground reflection — `GroundReflection`

Optional, LOS links only: returned only if the direct TX→RX ray is clear of buildings and terrain. Plane-earth two-ray
geometry over a locally flat plane at the caller's `groundHeightM` (e.g. terrain at the midpoint), ground material from
P.2040 (dry/medium/wet ground). **Not double counted:** do not add it when the direct-path model already contains a
ground-reflected ray (two-ray, P.1812/P.452-style terrain losses).

## Diffuse scattering — `DiffuseScattering`

Effective-roughness model, Lambertian pattern (Degli-Esposti et al., IEEE TAP 55(1), 2007). Each facade tile
(≤ `tileSizeM`) visible from TX and RX re-radiates S²·|Γ|² of the intercepted power:

Pr = Pt·Gt·Gr·λ²·S²·|Γ|²·dS·cosθi·cosθs / (16·π³·ri²·rs²)

Tiles are summed in mW and reported as one `DIFFUSE_SCATTER` path per facade, `statistical = true`,
`confidence = 0.2`; the interaction point and angles are those of the strongest tile. S defaults to 0.4
(`Sourced.assumed`; measured building values are of the order of 0.2–0.5). This covers street canyons and urban
clutter formed by the building footprints; it does not model vegetation, vehicles or street furniture.

## Aggregation — `MultipathAggregator`

`incoherent(directFamily, scattered)`:

* **Direct family** (LOS, terrain-obstructed, diffracted, penetration, corner diffraction) are *alternative
  descriptions of the same energy* — the wavefront that reaches RX through or around the first obstruction. Summing a
  diffraction estimate and a penetration estimate would count that energy twice, so only the **strongest** is kept.
* **Reflections and diffuse** arrive via other surfaces from other directions and are added:
  P = 10·log10(Σ 10^(Pᵢ/10)). Duplicates (same type, buildings, length and points within 0.1 m) are removed.

`CoherentSum.average` gives the field sum Σ√Pᵢ·exp(j(−2πf·dᵢ/c + φᵢ)) averaged in power over `subBands` frequencies
across the LoRa bandwidth and receiver positions jittered within a sphere (default radius λ); diffuse paths are added
incoherently. It shows small-scale sensitivity and the min/max sample; it is **never** used as the sole prediction.

## Fading — `FadingModel`

Monte Carlo around the incoherent mean, seeded `kotlin.random.Random` (reproducible on every platform):

* Rician small-scale fading, K = P_dominant / (P_total − P_dominant) — the strongest deterministic path is the steady
  component, everything else (other specular paths with uncorrelated phase plus diffuse) the scattered part; capped at
  30 dB when nothing else arrives.
* Log-normal shadowing σ: caller-supplied (measured/calibrated) or `defaultShadowingSigma(environment)` — dense urban
  10, urban/suburban/forest/mountainous/unknown 8, rural/coastal 6 dB — always `DEFAULT_ASSUMPTION` (literature range
  ≈ 4–12 dB).
* Output: mean power (linear average), median, P10, P90, fade margin (median − P10), K, dominant mechanism, prediction
  σ = √(sample σ² + model σ²).

## Validation (tests)

* Image-source point, unfolded length, angles and FSPL against a hand calculation; heights on the unfolded line.
* Reflection point outside the facade, above the roof, endpoint behind the wall, blocked by a building or by terrain:
  rejected. Second-order street-canyon length against the double image (√(40² + 100²) m).
* Random-scene property test: no geometrically invalid ray is ever returned.
* |Γ(0)| = |(1 − √η)/(1 + √η)|; |Γ| → 1 at grazing; TE monotonic, TM pseudo-Brewster minimum; metal loss < 0.01 dB;
  vertical dipole is TE on a wall and TM over ground; Rayleigh factor at σ = λ/10.
* Two equal incoherent paths: +3.0103 dB; direct family keeps the strongest; diffuse single-tile hand calculation.
* P10 < median < P90; lone path with σ = 8 dB gives P10/P90 = median ∓ 10.25 dB (1.2816σ); seeded reproducibility.
