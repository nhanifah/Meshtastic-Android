# `mesh` — Meshtastic managed-flooding simulation and mesh coverage

Package `org.meshtastic.core.rfsim.mesh`. Inputs are plain numbers: nodes (`MeshNode`: id, `MeshRole`, hop limit,
rebroadcast enabled), a `LinkMatrix` of per-pair reception probability and mean SNR ([tx][rx], NaN SNR = inaudible), the
packet airtime and the slot time. RF coverage (who hears whom) and end-to-end delivery (what the flood achieves) are
reported separately. Delivery is never computed by shortest-path routing.

## Firmware behaviour modelled (meshtastic/firmware `master`, read 2026-11-29)

| Firmware | Model |
| --- | --- |
| `FloodingRouter::isRebroadcaster`: not CLIENT_MUTE and `rebroadcast_mode != NONE` | `MeshNode.isRebroadcaster` |
| rebroadcast only if received `hop_limit > 0`, sent with `hop_limit − 1` | same; hops taken = hop_start − hop_limit |
| `wasSeenRecently` duplicate suppression | each node handles the first copy only |
| `roleAllowsCancelingDupe`: ROUTER and ROUTER_LATE never cancel | `MeshRole.cancelsOnDuplicate` |
| `perhapsCancelDupe` → ROUTER_LATE `clampToLateRebroadcastWindow` | `lateOnDuplicate`: pending moved to now + worst delay |
| `shouldRebroadcastEarlyLikeRouter`: ROUTER only | `MeshRole.earlyWindow` (also REPEATER/ROUTER_CLIENT, legacy) |
| `getCWsize = map(snr, −20, 10, CWmin=3, CWmax=8)` | `ContentionWindow.cwSize` (Arduino integer `map`) |
| router delay `random(0, 2·CW)·slot`; client `2·CWmax·slot + random(0, 2^CW)·slot` | `rebroadcastDelayMs` |
| `getTxDelayMsecWeightedWorst = (2·CWmax + 2^CW)·slot` | `worstClientDelayMs` |
| `slotTimeMsec = max(2.25, 2 + 0.5)·2^SF/BW + 0.2 + 0.4 + 7` (uint32) | `slotTimeMs` (LongFast: 28 ms) |
| CAD channel busy → `setTransmitDelay` → `random(0, 2^map(util, 0, 100, 3, 8))·slot` | `channelBusyDelayMs` |

A weaker SNR gives a smaller CW and so an earlier slot: far receivers rebroadcast first, and nearer ones then hear
the duplicate and cancel.

Version assumptions and deviations:

* REPEATER is gone from current firmware. It is modelled as its last documented behaviour (≤ 2.6: router window,
  never cancels). ROUTER_CLIENT (deprecated in 2.3.15) is modelled like ROUTER.
* CLIENT_BASE never cancels for packets from or to favourites in firmware. Favourites are not modelled, so it behaves
  as CLIENT. The favourite-router "don't decrement hop_limit" rule is not modelled either.
* The `hop_limit` upgrade path (a duplicate arriving with a higher hop limit) is not modelled.
* CW is clamped to 3..8. Firmware `map` does not clamp, so an SNR above 10 dB would give CW > 8 there.
* A NaN SNR at the first reception is treated as −20 dB (the smallest window).
* Next-hop routing of direct messages (2.6+ `NextHopRouter`) is out of scope: this simulates broadcasts.

## Simulation — `FloodSimulator`

Discrete events per flood (one broadcast per trial): the source transmits at t = 0. For each transmission, each
receiver's link success is drawn once (Bernoulli with P[tx][rx]). At the end of the transmission a receiver decodes it
when:

* its link draw succeeded,
* it was not transmitting during the packet (half duplex), and
* every overlapping transmission audible at it (SNR ≥ `interfererMinSnrDb`, default −20 dB) leaves the desired SIR,
  SNR_d − 10·log10 Σ 10^(SNR_i/10), at or above `captureThresholdDb` (default 6 dB: co-SF capture, Croce et al. 2018,
  IEEE Commun. Lett. 22(4)). Overlap timing (preamble capture) is ignored.

Before starting, a node whose channel carries an audible transmission (CAD) re-draws a delay. Events are ordered by
time with END before START at the same instant. Everything is driven by one `Random(seed)`, so runs are
deterministic.

`FloodResult`: per-pair delivery probability, hop distribution P(hops = h | delivered), expected hops, mean
transmissions and airtime per flood, and `channelUtilizationPct(rate) = Σ_src rate·E[airtime]/3.6e6·100`. That last
figure is mesh-wide, so it is an upper bound on what one node hears.

## Graph — `MeshGraph`

The direct graph (P ≥ threshold, default 0.5). It also gives relay-assisted reachability (BFS through rebroadcasters
within hop_limit + 1 links), candidate relay paths (simple paths with link-probability products, an upper bound that
ignores contention), redundancy (number of rebroadcasting nodes with a direct link into a node) and isolated nodes.
These describe RF structure only.

## Cell helpers — `MeshCoverage`

`evaluateCell(pDirect, nodes, threshold, flood?, gatewayId?)` returns:

* strongest node, reachable count (P ≥ threshold), redundancy (reachable rebroadcasters) and overlap (≥ 2 reachable);
* RF coverage 1 − Π(1 − P_n);
* estimated hops to the gateway (Meshtastic hops-away at the gateway: 0 = heard directly, else 1 + E[hops n→gw] for
  the best reachable n);
* an independence approximation of delivery, 1 − Π(1 − P_n·D(n→gw)).

`simulateCellDelivery` adds the device as a CLIENT_MUTE source to the link matrix and runs the flood. Use it for the
flood-faithful network-level delivery probability.

## Tests (`commonTest/.../mesh`)

Slot time 28 ms for LongFast and the CW mapping (−20 → 3, 10 → 8, −5 → 5); a line A–B–C with A–C out of range delivers
via B with 1 hop and 3 transmissions; CLIENT_MUTE and rebroadcast NONE do not relay; hop limit 0 stops relaying, and
hop limit 2 bounds a chain; clients cancel duplicates (2 transmissions) while ROUTER and ROUTER_LATE do not (3);
hidden-terminal relays collide at equal power and are captured at 10 dB; the same seed gives identical results and a
lossy relay lifts A→C above its direct 0.2; channel utilization arithmetic; graph redundancy, isolation, reachability
and paths; cell coverage, hops to gateway and simulated cell delivery.
