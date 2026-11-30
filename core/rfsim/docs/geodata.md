# `geodata` — buildings, vegetation, terrain, caching and scene assembly

Package `org.meshtastic.core.rfsim.geodata`. Pure parsing, modelling and assembly; **no HTTP** — the feature layer
fetches bytes (Overpass, Microsoft footprints, DEM tiles), optionally stores them in `DatasetCache`, and hands text,
decoded pixels or `TerrainModel`s to this package.

## Data flow

```
Overpass JSON ──OverpassParser──► OverpassResult(buildings, vegetation, materialPriors, DatasetInfo, stats)
MS GeoJSON(L) ──MsFootprintParser──► MsFootprint ──toBuildings──► Building (EXTERNAL_DATASET / STATISTICAL height)
DEM raster ──GriddedTerrain;  XYZ tiles ──TerrariumDecoder──► DecodedTile ──TileTerrain
TerrainStack(Copernicus GLO-30, SRTM) ─┐
OSM + ML buildings ─BuildingConflation─┼─SceneAssembler──► AssembledScene(Scene, degraded, warnings, SceneSnapshot)
OSM vegetation ────────────────────────┘
```

## OSM (Overpass JSON)

* `OverpassQuery.buildingsAndVegetation(BoundingBox)` emits `[out:json][timeout][maxsize][bbox:s,w,n,e]` and
  `out geom qt` for: `building`, `building:part`, `natural=wood`, `landuse=forest`, `natural=scrub`, `leisure=park`
  (ways and multipolygon relations), `natural=tree_row` ways and `natural=tree` nodes. Coordinates are written with 7
  fixed decimals (never exponent notation). Boxes crossing the antimeridian are rejected.
* Attribution (ODbL 1.0 §4.3): `OverpassQuery.attribution()` → "© OpenStreetMap contributors, Open Database License
  (ODbL) 1.0 — https://www.openstreetmap.org/copyright". Must be shown wherever the scene or derived maps appear.
* `OverpassParser` reads both `out geom` (inline geometry) and `out body` + nodes (geometry resolved from node ids). A
  way with a missing node is dropped and counted (`stats.incompleteWays`), never patched.
* Multipolygon relations: outer and inner member ways are chained into rings (`RingAssembler`, OSM wiki
  "Relation:multipolygon/Algorithm"); each outer ring becomes one `Building` (`relation/<id>#k`) with the inner rings
  it contains as holes. Unclosable chains and orphan inner rings are counted.
* `building:part` (OSM Simple 3D Buildings): an outline whose area contains a part centroid is replaced by its parts.
* Dataset version = `osm3s.timestamp_osm_base`; `Building.dataset = "openstreetmap@<timestamp>"`.

### Vegetation

| OSM | kind | default canopy (assumption) |
| --- | --- | --- |
| `natural=wood` / `landuse=forest` | `wood` / `forest` (+`:leaf_type`) | 15 m |
| `natural=scrub` | `scrub` | 2 m |
| `leisure=park` **with** `leaf_type`/`leaf_cycle`/`trees`/`wood` | `park_trees` | 10 m |
| `natural=tree_row` (line, buffered by crown radius) | `tree_row` | 10 m |
| `natural=tree` (node, 12-gon disc) | `tree` | 8 m |

Tagged `height` → `ValueSource.USER_PROVIDED`; otherwise the default above with `DEFAULT_ASSUMPTION`. Crown radius =
`diameter_crown`/2, else 3 m (assumption). Parks without tree evidence are skipped (most are lawns).
`VegetationArea` has no holes, so multipolygon clearings are dropped and counted (canopy over-stated there; warning
`VEGETATION_HOLES_DROPPED`).

## Building height (priority, with provenance and σ)

| # | Source | Value | σ |
| --- | --- | --- | --- |
| 1 | `height` (`building:height` alias) | parsed length | max(1 m, 0.1·h) — mappers often estimate |
| 2 | `building:levels` | levels × floor height(class) + roof (`roof:height`, else `roof:levels` × floor) | √((n·σ_floor)² + 1 m² + σ_roof²) |
| 3 | `ExternalHeightSource` / per-building `ExternalHeight` | dataset value (GHSL raster via `GriddedHeightSource`, Microsoft ML height) | from the source |
| 4 | statistical | log-normal median(class) × env factor × area factor | median·e^{s²/2}·√(e^{s²}−1) |

Length parsing (`LengthParser`, OSM wiki "Map features/Units"): `12`, `12 m`, `12 metres`, `40 ft`, `40'`, `12'6"`
(1 ft = 0.3048 m). Rejected: words, negatives, exponents, comma decimals, `;` lists, inches ≥ 12, 0 (except
`min_height`), > 1000 m. Rejected values are reported in `HeightEstimate.rejected` and the next priority is used.

`min_height` (or `building:min_level` × floor) must be below the height, else dropped and reported.

Class priors (`BuildingClass`; floor-to-floor / σ_floor / statistical median / log-σ):

| class | floor m | σ m | median m | s | env-scaled |
| --- | --- | --- | --- | --- | --- |
| DETACHED_HOUSE | 3.0 (OSM wiki/S3DB convention) | 0.3 | 6.5 | 0.45 | no |
| RESIDENTIAL_MULTI | 3.1 (CTBUH residential) | 0.3 | 12 | 0.55 | yes |
| COMMERCIAL_OFFICE | 3.9 (CTBUH office) | 0.4 | 12 | 0.6 | yes |
| RETAIL | 4.0* | 0.6 | 6 | 0.5 | no |
| INDUSTRIAL | 5.0* | 1.5 | 8 | 0.5 | no |
| MINOR (garage, shed…) | 2.7* | 0.4 | 3 | 0.4 | no |
| RELIGIOUS | 4.5* | 1.5 | 12 | 0.6 | no |
| CIVIC (school, hospital…) | 3.6* | 0.5 | 10 | 0.55 | yes |
| AGRICULTURAL | 4.0* | 1.0 | 6 | 0.5 | no |
| UNKNOWN (`yes`) | 3.0 | 0.5 | 7 | 0.65 | yes |

`*` = engineering assumption. Medians and s are **priors, not fitted values**; Biljecki, Ledoux & Stoter (2017,
CEUS 64) motivate type + footprint area as predictors. Environment factor (multi-storey classes only): DENSE_URBAN
1.8, URBAN 1.3, SUBURBAN 1.0, RURAL/MOUNTAINOUS/FOREST 0.85, COASTAL/UNKNOWN 1.0; UNKNOWN environment adds 0.1 to s.
Area factor (A/150 m²)^0.1 clamped to 0.75–1.5. The statistical σ is always the largest of the four paths.

## Material

`facade:material`, then `building:material` → P.2040 `WallMaterial` (`USER_PROVIDED`). Values without a faithful P.2040
counterpart (stone, plaster render) are not forced. Else a per-class prior distribution (`INFERRED`, mode reported,
full distribution in `OverpassResult.materialPriors`), else `UNKNOWN`. Priors are region-agnostic assumptions.

## Microsoft Global ML Building Footprints

`MsFootprintParser.parse` accepts a FeatureCollection, a Feature or line-delimited GeoJSON; `Polygon`/`MultiPolygon`;
`height` and `confidence` of −1 → null. Ids are `ms:` + 16 hex of SHA-256 over the geometry (stable across downloads).
ML height σ = max(2 m, 0.25·h) is an **assumption** — pass the dataset's published regional accuracy instead.
Licence ODbL 1.0.

`BuildingConflation` (OSM wins): an ML footprint is dropped when either footprint's vertex centroid lies inside the
other, or IoU ≥ 0.1. Areas are exact (shoelace minus holes); the intersection is sampled on a 32×32 grid over the
bounding-box overlap (error O(1/32) of that box). Computed in a `LocalFrame`, candidates from an STR-tree.

## Terrain

* `GriddedTerrain`: north-up GDAL geotransform, row-major `FloatArray`, `nodata`, datum. Bilinear between sample
  centres (PixelIsArea: cell centre; PixelIsPoint, e.g. SRTM `.hgt`: corner grid). Null outside the raster or whenever
  a sample with non-zero weight is nodata/NaN — holes are never interpolated across. Between the last centre and the
  raster edge the edge sample is used (no extrapolation).
* `TerrariumDecoder`: Terrarium h = R·256 + G + B/256 − 32768 (Tilezen joerd; Mapterhorn, AWS Terrain Tiles);
  Mapbox Terrain-RGB h = −10000 + (R·65536 + G·256 + B)·0.1. Input is unpremultiplied ARGB `IntArray`; alpha 0 → NaN.
  WebP/PNG decoding stays in the feature layer (as `feature:map-terrain`'s `decodeTerrariumTile` does).
* `TileTerrain`: Web-Mercator XYZ at one zoom (Mapterhorn: 512 px tiles, z ≤ 16; default `tileSizePx = 512`), bilinear
  across tile seams, x wraps at the antimeridian, |φ| > 85.0511° → null. Synchronous `TerrainTileProvider`;
  copy-on-write LRU (default 64 tiles; a 512² float tile is 1 MiB).
* `TerrainStack(primary = Copernicus GLO-30, fallback = SRTM GL1)`: first non-null wins; `warnings()` reports
  `TERRAIN_FALLBACK_SRTM` (no primary), `TERRAIN_PARTIAL_FALLBACK_SRTM`, `TERRAIN_MIXED_DATUM` (EGM2008 vs EGM96, no
  conversion applied), `TERRAIN_GAPS`. Counters cover the samples taken so far — the engine should re-read
  `warnings()` after its run.

### Bare earth from a surface model (`BareEarthTerrain`)

`DatasetInfo.surfaceKind` (`TerrainSurfaceKind.DTM / DSM / UNKNOWN`, default UNKNOWN) says what an elevation dataset
measures. Copernicus GLO-30 (X-band radar) and SRTM (C-band) are **DSMs**: roofs and canopy are in the heights
(`GeoDatasets.copernicusGlo30/srtmGl1` set DSM). The scene puts OSM buildings and vegetation *on top* of the terrain
(`surface = terrain + height`), so a DSM counts them twice and bumps the terrain where buildings stand — under an
11 m statistical house the ground itself was already a few metres high, and a receiver beside a building could sit
on a DSM "roof".

`SceneAssembler` therefore wraps a DSM terrain (dataset or model info says DSM, not the flat fallback, buildings
present; `bareEarth = null` switches it off) in `BareEarthTerrain.build(dsm, frame, buildings, vegetation)`:

1. A local grid at the DSM resolution (else 30 m; coarsened to ≤ 4 M cells) over the footprints' extent plus the
   largest search radius; the DSM is sampled at the cell centres.
2. Coverage: fraction of 4×4 sub-points per cell inside any building or vegetation ring; the **window coverage**
   is that smoothed by the tent [¼ ½ ¼]², i.e. a window two cells wide (the cell plus half a cell all round: the
   DSM's own point spread). Cells with window coverage ≤ 0.10 are **ground** (DSM kept).
3. Every other cell: ground cells within the first of 60/120/240/480 m that holds ≥ 8 of them; weighted
   least-squares plane z = a + b·dx + c·dy with w = 1/(r² + cell²) (slope-aware, so hillsides keep their slope);
   residuals beyond 2.5·max(1.4826·MAD, 0.5 m) dropped and the plane refitted once; ground = a, **clamped ≤ DSM**
   (never raised). Too few or collinear cells → weighted mean. No ground cell within 480 m → DSM kept,
   `NO_GROUND_NEARBY`.
4. Per cell: `GroundProvenance` (DSM_GROUND, PLANE_FIT, WEIGHTED_MEAN, NO_GROUND_NEARBY, NO_DATA), coverage, DSM,
   ground, lowering, σ = weighted RMS residual·√(1 + p/n) (p = 3 or 1), clamped flag — `BareEarthTerrain.cell(p)`;
   `stats` summarise the grid.
5. `elevationM(p)` = DSM(p) − bilinear lowering between cell centres (0 outside the grid): ground cells keep the DSM's
   own detail, nothing changes away from footprints, and the result is ≤ DSM everywhere. Its `info` is the DSM's with
   `surfaceKind = DTM` and the version marked "ground estimated". The scene gets a non-degrading
   `TERRAIN_DSM_GROUND_ESTIMATED` warning with the statistics.

Tests (`BareEarthTerrainTest`): a 10 %/4 % hillside with a ±1 m undulation and three blocks of 18–45 m on a DSM is
recovered within 0.6 m inside the blocks (σ < 1 m); a house narrower than two cells is partly lowered and never below
ground; points away from footprints and outside the grid are bit-identical to the DSM; 5 000 random points and a
"pit" DSM are never raised; the assembler applies it to DSM only, and roofs then stand on the estimated ground.

### Vertical datum

DEMs are orthometric (GLO-30: EGM2008; SRTM: EGM96). GPS heights are ellipsoidal (WGS84). `GeoidModel`
(`undulationM` N, `sigmaM`) converts H = h − N via `VerticalDatums.ellipsoidalToOrthometric`. `GriddedGeoid` wraps an
undulation raster supplied by the caller (e.g. EGM2008 2.5′). **Without a geoid** the value is kept unchanged in
`WGS84_ELLIPSOID`, σ grows by 107 m in quadrature (bound on |N| globally: about −106 m to +85 m) and a
`HEIGHT_DATUM_UNCONVERTED` warning is attached. No undulation is ever invented.

## Cache and reproducibility

* `DatasetCache(fileSystem, root)`: blobs at `data/<dataset>/<version>/<sha256(key)>.bin`, manifest
  `manifest.json` with SHA-256, size, retrieval time, licence. Keys: `DatasetKey.tile(dataset, version, z, x, y)` or
  `DatasetKey.bbox(dataset, version, BoundingBox)` (SHA-256 of the fixed-point bbox). Every `get` re-hashes; a
  mismatch deletes the entry and returns null. Atomic temp-file + move writes. Single writer.
* `SceneSnapshot` (`@Serializable`): origin, datasets (name, version, licence, checksum), building and vegetation
  counts + SHA-256 of their canonical JSON sorted by id (order-independent), parameters sorted by key, warnings,
  degraded flag. `toJson`/`fromJson`; `matchesBuildings(list)`.

## Scene assembly and degraded mode

`SceneAssembler.assemble(SceneInputs)` with `DatasetResult.Loaded / Failed / NotRequested` per dataset:

| Situation | Result | Warning (degrading unless noted) |
| --- | --- | --- |
| OSM + ML loaded | conflated (OSM wins) | — |
| OSM failed, ML loaded | ML only | `BUILDINGS_OSM_UNAVAILABLE` |
| no buildings at all | empty list (never synthesized) | `BUILDINGS_UNAVAILABLE` |
| ML requested but failed | OSM only | `BUILDINGS_ML_UNAVAILABLE` |
| OSM failed | no vegetation | `VEGETATION_UNAVAILABLE` |
| GLO-30 failed | `TERRAIN_PRIMARY_FAILED` | + stack warnings |
| no DEM at all | `FlatTerrain(flatAssumptionHeightM)` | `TERRAIN_UNAVAILABLE_FLAT_ASSUMPTION` |
| incomplete OSM ways | dropped | `OSM_GEOMETRY_INCOMPLETE` (informational) |
| vegetation clearings | ignored | `VEGETATION_HOLES_DROPPED` (informational) |
| DEM is a surface model and buildings are present | `BareEarthTerrain` over it | `TERRAIN_DSM_GROUND_ESTIMATED` (informational) |

Plus base `Scene.build`'s `BUILDING_NO_GROUND`. `degraded = any warning in GeoWarnings.DEGRADING`.

## Limitations

* No HTTP, no image decoding, no GeoTIFF reader: callers supply decoded rasters/pixels.
* `VegetationArea` has no holes (base model); clearings are dropped and over-state canopy.
* Ring assembly matches endpoints by exact coordinates; touching-ring and self-intersection repair is not attempted.
* Outline-vs-part replacement uses part centroids; partially covered outlines lose the uncovered remainder.
* Height and material priors are documented assumptions, not fitted; region-specific priors would improve them.
* EGM96↔EGM2008 differences between GLO-30 and SRTM are flagged, not corrected.
* Bare earth: DSM "ground" cells still carry cars, unmapped street trees and radar noise; buildings missing from OSM
  stay in the DSM; a covered area wider than ~1 km keeps its DSM; the lowering is interpolated between cell centres,
  so footprints narrower than two DSM cells are only partly corrected (as the DSM itself only partly resolves them).
* `DatasetCache` is single-writer and has no eviction policy.
