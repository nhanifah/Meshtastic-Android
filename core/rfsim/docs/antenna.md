# `antenna` — antenna profiles and 3D radiation patterns

Package `org.meshtastic.core.rfsim.antenna`. Pure common Kotlin.

## Profile

`AntennaProfile` is `@Serializable` with the product-spec field names (snake_case on the wire):
`id, name, type, frequency_mhz, gain_dbi, horizontal_hpbw_deg, vertical_hpbw_deg, azimuth_deg,
mechanical_tilt_deg, electrical_tilt_deg, polarization, front_to_back_ratio_db, maximum_attenuation_db,
measured_pattern, pattern_source`.

* Types: `OMNI, YAGI_UDA, DIPOLE, GROUND_PLANE, COLLINEAR, SECTOR, PATCH, CUSTOM_MEASURED`.
* Angles in degrees. `azimuth_deg` is the compass bearing of boresight. Both tilts are positive **downward**.
* Unknown beamwidths, FBR and Am stay `null`. Polarization defaults to `UNKNOWN`.
* `pattern_source`: `MEASURED, DATASHEET, SIMULATED, USER_PROVIDED, DEFAULT_ASSUMPTION`.

## Orientation (world ENU → antenna frame)

`AntennaOrientation(azimuthDeg, downtiltDeg)` is a real rotation: yaw = azimuth, then pitch = mechanical
downtilt about the antenna's horizontal right axis, with no roll.

    f = (sin a·cos t, cos a·cos t, −sin t)    r = (cos a, −sin a, 0)    u = r × f
    local = (d·f, d·r, d·u);  φ = atan2(d·r, d·f) (clockwise),  θ = atan2(d·u, |(d·f, d·r)|)

So a downtilted sector sees the horizon at local elevation 0 when you look 90° to its side. A model that only
subtracted the tilt from the elevation would get +tilt there. **Electrical tilt** is applied in the antenna frame
as a conical offset, θ' = θ + tilt_e. An electrically tilted collinear therefore tilts down in every azimuth. For a
measured pattern, electrical tilt is applied only when `includes_electrical_tilt = false`.

The patterns take a world ENU direction at the antenna's own location. `AntennaOrientation.direction(az, el)`
builds that vector.

## Pattern models (`AntennaPattern.of(profile): RadiationPattern`)

| Case | Model | Source |
| --- | --- | --- |
| Directional (Yagi, sector, patch, …) | AH = 12(φ/φ3dB)², AV = 12(θ/θ3dB)², A = min(AH+AV, Am), G = Gpeak − A. No cutoff at ±HPBW/2, which sits exactly at −3 dB | 3GPP TR 36.814 Table A.2.1.1-2 (as in ITU-R M.2412) |
| Am | `maximum_attenuation_db`, else `front_to_back_ratio_db`, else 25 dB (noted as a default) | 3GPP TR 36.814 |
| OMNI / COLLINEAR / GROUND_PLANE | horizontally omni, AV only, from the vertical HPBW | same form |
| DIPOLE (no vertical HPBW given) | exact half-wave pattern cos(π/2·cosψ)/sinψ: 2.15 dBi, 78° HPBW. Nulls floored at 40 dB below peak (numerical only) | Balanis, *Antenna Theory*, §4.6 |
| Measured grid | az × el table, bilinear, azimuth wraps; side and back lobes kept as given | — |
| Measured cuts (H + V) | summing method G = Gpeak + Hn(φ) + Vn(θ), optional floor −Am | 3GPP TR 36.814; Gil et al., IEEE APM 43(2) 2001 |

When a beamwidth is missing it is **inferred from the gain** and recorded in `AntennaPattern.notes`:

* omni: McDonald, D ≈ 101/(HPBW − 0.0027·HPBW²) (Balanis eq. 2-33a);
* directional: Kraus, D ≈ 41253/(θh·θv) (Balanis eq. 2-26), with equal beamwidths when both are unknown.

Gain is taken as directivity, i.e. 100 % efficiency.

## Importers (`PatternImport`)

* `parseCsvCut`: `angle,gain` rows. `,` `;` and tab separators, `#` comments and a header line are accepted.
* `decodeProfile` / `encodeProfile` / `decodePattern`: JSON, ignoring unknown keys.
* `parseNecRadiationPattern`: reads the NEC2 `RADIATION PATTERNS` table (THETA PHI VERT HOR **TOTAL** …) into a
  full grid. The NEC model must have boresight +X and Z up. Conversion: elevation = 90° − θ and local azimuth = −φ,
  because NEC φ is counter-clockwise. NEC's −999.99 entries are floored 60 dB below the peak so interpolation stays
  finite. The table must be a complete θ × φ product.

## Tests (`AntennaPatternTest`, `PatternImportTest`)

* Boresight equals the peak, ±HPBW/2 is −3 dB, and the back is −FBR.
* Mechanical and electrical tilt move the peak; collinear electrical tilt is conical.
* Rotation at az 135° / tilt 10°: the boresight vector is checked exactly, side incidence lands at local elevation
  0, and a round trip returns the input.
* The dipole gives −3.0 dB at ±39° and −4.04 dB at 45°, and McDonald's formula returns 78° for 2.15 dBi.
* NEC sample: axes, floor and bilinear values.
* CSV-cut synthesis keeps the back lobe.
* JSON uses the snake_case names and round-trips.

## Limitations

* The summing synthesis is exact only on the two cuts. Use a full grid when the off-cut shape matters.
* NEC grids that cover only part of φ (symmetry-reduced runs) wrap across the gap linearly.
* Polarization mismatch loss is not modelled here. The propagation code reads the configured wave polarization.
