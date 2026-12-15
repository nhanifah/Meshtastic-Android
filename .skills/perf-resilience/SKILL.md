---
name: perf-resilience
description: Performance and resilience rules for Meshtastic-Android - timeouts and cancellation, reconnect and backoff, bounded queues and backpressure, Room query shape, Flow and Compose efficiency, data safety, and the evidence a perf or resilience change must carry. Use this whenever you touch a transport, a long-lived collector, a DAO or repository Flow, a hot packet path, a list screen, a download, or any code that retries, times out, buffers, caches or deletes data, and before claiming a change is "faster" or "more robust".
---

# Skill: Performance & Resilience

These rules come from a repo-wide audit (2026-11). Each one names the defect it prevents, so you can judge edge cases instead of following the letter. The compiler, `detekt` and `spotless` catch almost none of these today; §Enforcement lists the guardrails that will.

**The two questions to ask of every change:** *What happens when this hangs, throws, or is cancelled?* and *How often does this run, and how much does it touch each time?*

## 1. Timeouts & cancellation

`withTimeout` throws `TimeoutCancellationException`, which **is a** `CancellationException`. Everything that correctly rethrows cancellation — `safeCatching`, `catch (e: CancellationException) { throw e }`, `safeLaunch` — also rethrows *your own* timeout. The coroutine then ends silently: no error, no state update, UI stuck on a spinner.

- [ ] **R1.1** Never put a bare `withTimeout` inside `safeCatching`/`runCatching` or a plain `launch`. Use `withTimeoutOrNull` and turn `null` into a domain failure, or catch the TCE locally and map it.
- [ ] **R1.2** Any `catch (e: TimeoutCancellationException)` starts with `currentCoroutineContext().ensureActive()`, so a timeout from an *outer* `withTimeout` still propagates.
- [ ] **R1.3** Never catch `Throwable` in retry loops — that retries `OutOfMemoryError`. Catch `Exception`.
- [ ] **R1.4** `catch (_: Exception)` in suspend code still swallows cancellation. Name it, and rethrow CE first (or use `safeCatching`).
- [ ] **R1.5** Every network, GATT, socket, or device round-trip has an explicit timeout, defined as a named constant that tests can override.
- [ ] **R1.6** A best-effort step (e.g. IP lookup after provisioning) must never turn an overall success into a failure or a hang.

## 2. Long-lived collectors & recovery

- [ ] **R2.1** A watcher that must live for the process (Bluetooth state, network availability, USB, location) catches errors **inside** `onEach`/`collect`, not with a terminal `.catch {}` — `.catch` ends the flow, and recovery is gone until restart.
- [ ] **R2.2** A component that stops itself on error (one-shot transport) must have a named owner that recreates it. Write a test that proves the recreation happens; a comment saying "the service will reconnect" is not proof.
- [ ] **R2.3** State shared between a lock-holding writer and lock-free readers (`serviceScope`, `isStarted`, ids) is `@Volatile`/atomic or read under the lock. Launching on a stale, cancelled scope is a silent no-op.
- [ ] **R2.4** Check-then-act on singletons (`if (job == null) job = launch …`) happens under a lock or via an atomic swap. Duplicate collectors mean duplicate radio traffic.

## 3. Reconnect & backoff

- [ ] **R3.1** Backoff is exponential **with jitter**, capped at about 60 s. No uncapped or 5-minute caps on user-facing links; no jitter-free retries against shared servers (public MQTT broker).
- [ ] **R3.2** "Stable session" means *the handshake completed* or *a long uptime* (≈60 s) — not a few seconds. Never reset the failure counter on a session that ended with an internal failure.
- [ ] **R3.3** The first, user-initiated attempt skips settle delays meant for reconnects.
- [ ] **R3.4** Keep the cause. `ConnectionFailed` carries the throwable; permission/security failures are permanent and surfaced to the user, not retried forever.

## 4. Bounded queues, backpressure & ordering

- [ ] **R4.1** Every queue, `Channel`, buffer and cache has a bound. `mutableListOf` used as a queue, `Channel.UNLIMITED` on external input, and caches with no eviction all need a stated limit and an overflow policy.
- [ ] **R4.2** An ignored `tryEmit`/`trySend` result is a silent drop. Either check it and count/log (rate-limited), or use a suspending send. If the KDoc says "never dropped", the code must make it so.
- [ ] **R4.3** One-shot UI events (errors, navigation) use `Channel(BUFFERED).receiveAsFlow()`, not `MutableSharedFlow(extraBufferCapacity = 1)` — the latter loses events while the UI is not collecting.
- [ ] **R4.4** Writes to one device go through **one FIFO worker** (the `StreamTransport` design). Launching a coroutine per write on a multi-threaded dispatcher does not preserve order, and a sleep to "let the heartbeat go first" is a symptom.
- [ ] **R4.5** Fire-and-forget traffic (MQTT downlink, input events, mirror) cannot exceed what the transport accepts; give it backpressure, not drops plus two warnings each.
- [ ] **R4.6** A slow consumer (TAK client, remote shell) cannot make the producer grow memory: single writer + bounded channel + stall watchdog that disconnects.

## 5. Room & data access

- [ ] **R5.1** No always-on Flow returns an unbounded `SELECT *` with blobs. Use `LIMIT`, paging, or a narrow projection. To read one field, query one row.
- [ ] **R5.2** Filter and aggregate in SQL. If you filter on a value inside a blob (`status`, a hash prefix), add a column and index it, with a migration that backfills.
- [ ] **R5.3** Composite indexes match `WHERE` + `ORDER BY`. Avoid `(:p = -1 OR col = :p)` — it defeats the index; write two queries. New hot queries get an `EXPLAIN QUERY PLAN` test asserting no `USE TEMP B-TREE`/`SCAN` on large tables.
- [ ] **R5.4** No N+1: per-row queries inside a `map`/`combine` lambda or a paging transform become one joined or grouped query, or a per-page batch.
- [ ] **R5.5** Multi-row writes are batched inside one transaction; huge copies (merge, export) are paged by key, never loaded into one list.
- [ ] **R5.6** A Flow that maps every row (`toModel()`) on every table change reuses unchanged objects or is served from an in-memory index; heavy mapping runs with `flowOn(Default)`.
- [ ] **R5.7** Schema change = version bump + migration + exported schema + migration test. Never widen `fallbackToDestructiveMigration`; prefer failing loudly plus a backup over silently wiping.

## 6. Flows & ViewModels

- [ ] **R6.1** `distinctUntilChanged()` before every `flatMapLatest`/expensive `map` whose inputs include a broad source (a whole table, a settings map). A draft save must not rebuild a `Pager`.
- [ ] **R6.2** Subscribe once: one upstream shared with `shareIn`/`stateIn`, then derive. Two `stateIn`s calling the same use case run every query twice.
- [ ] **R6.3** ViewModels use `SharingStarted.WhileSubscribed(5_000)`. `Eagerly` needs a written reason (the code reads `.value` synchronously).
- [ ] **R6.4** Text input that drives a query is debounced (~200 ms).
- [ ] **R6.5** Never return a new cold Flow from a function called during composition; expose a `val` from the ViewModel.
- [ ] **R6.6** A "default before load" `StateFlow` (`stateIn(Eagerly, default)`) must not gate privacy or data-retention decisions; read the persisted value instead.
- [ ] **R6.7** Dispatchers come from injected `CoroutineDispatchers`, not `Dispatchers.X` and not the global `ioDispatcher`. Room DAOs are already main-safe — do not wrap them in `withContext(IO)`.

## 7. Compose

- [ ] **R7.1** Lazy lists use a stable `key` that does **not** include the index, plus `contentType` for mixed rows.
- [ ] **R7.2** Animated or scroll-driven values are read in a deferred lambda (`graphicsLayer {}`, `drawBehind {}`, `Modifier.offset {}`), never in the composable body. Keep the modifier chain constant across frames.
- [ ] **R7.3** No regex, markdown parsing, sorting, filtering, formatting or bitmap/QR generation in composition. Move it to the ViewModel (off Main) or `produceState` on `Default`. `remember` keys are exactly the inputs — not a lambda that changes identity every recomposition.
- [ ] **R7.4** Rows receive the minimal stable parameters they render (`isSelected: Boolean`, not the whole selection set; a name/colour map, not `List<Node>`). Hoisted handler objects are `remember`ed.
- [ ] **R7.5** No state writes during composition; use `LaunchedEffect` or navigation arguments.
- [ ] **R7.6** Use `collectAsStateWithLifecycle()` everywhere outside Glance.
- [ ] **R7.7** Don't declare stability by wildcard. Annotate or list classes explicitly, and check skippability with compose compiler reports when touching a hot list.

## 8. Hot paths (per packet / per frame)

- [ ] **R8.1** Code that runs per packet does no full `toString()` of protos, no per-call `Uuid`/wrapper allocations it can avoid, and no unconditional DB insert of a duplicated representation.
- [ ] **R8.2** Logging on hot paths is level-appropriate and rate-limited; a warning per dropped packet floods Datadog/Crashlytics.
- [ ] **R8.3** Never log PII, positions, or keys (AGENTS.md *Privacy First*).

## 9. Network, downloads & files

- [ ] **R9.1** One shared, DI-provided Ktor `HttpClient` with `HttpTimeout` and retry. No bare `HttpClient()`.
- [ ] **R9.2** Large downloads stream to disk with `prepareGet(...).execute { }`. `client.get()` buffers the whole body in memory, whatever `bodyAsChannel()` suggests.
- [ ] **R9.3** Tune timeout and retry per request: big downloads get no total-request timeout and no automatic retry; probes of mirrors fail fast.
- [ ] **R9.4** Verify integrity (size + hash) before use. If a manifest exists and verification fails, abort — never fall back to an unverified copy of the same file.
- [ ] **R9.5** Replace user data atomically: download into staging, swap on success. Never delete the working copy before the new one is complete.
- [ ] **R9.6** Caches live in cache directories or have a size cap and eviction.

## 10. Data safety & process lifecycle

- [ ] **R10.1** Cache eviction never deletes user content (chat history, regions). Evicting means closing a pool, not deleting files — unless the user confirmed.
- [ ] **R10.2** Operations longer than a few seconds that the user would hate to lose (OTA/DFU, imports) run in a foreground service and persist enough state to offer a resume.
- [ ] **R10.3** Desktop: close the database on exit, hold a single-instance lock, install an uncaught-exception handler that writes a local log.
- [ ] **R10.4** Crash reporting and analytics initialise off the main thread and early enough to cover UI-less processes (service, widget).

## 11. Evidence — a change is not done without it

| Change type | Required evidence (put numbers in the PR) |
|---|---|
| Resilience fix | A failure-injection test that **fails before** the fix: a fake that hangs, throws once, disconnects, or never replies — run with virtual time |
| Query / data perf | Rows decoded or queries issued per emission, or `EXPLAIN QUERY PLAN`, or a jvmTest timing on a seeded DB (state the size) |
| Compose perf | Recomposition counts (Layout Inspector or a counter in a compose test), compose compiler skippability, or a Macrobenchmark `FrameTimingMetric` |
| Startup | `StartupBenchmark` or Perfetto trace before/after |
| Memory | Peak heap under a capped `-Xmx` in jvmTest |

If you cannot measure on a device, say so in the PR and give the closest host-side evidence. Never claim "faster" or "more robust" without one of these.

## Enforcement (current and planned)

Already enforced: detekt `SuspendFunSwallowedCancellation`, `InjectDispatcher`, `UnsafeCallOnNullableType`; Konsist `CoroutineScopeConstructionTest` (pinned allowlist), kotlinx `CancellationException` spelling, no `java.*`/`android.*` in `commonMain`.

Planned (workstream WS-13 of the perf-resilience program):
- detekt: `GlobalCoroutineUsage` on; `ForbiddenMethodCall` for `runBlocking`/`Thread.sleep`; `ForbiddenImport` for the global `ioDispatcher`; drop `_` from `TooGenericExceptionCaught.allowedExceptionNameRegex`.
- Konsist: `WithTimeoutHandledTest` (R1.1), `TimeoutCatchEnsureActiveTest` (R1.2), `ViewModelEagerSharingTest` (R6.3), `TryEmitResultTest` (R4.2), `NoGlobalIoDispatcherTest` (R6.7).
- Android lint `abortOnError = true` with baselines; scheduled compose-compiler-report diff (R7.7).

Until a rule is enforced, reviewers check it by hand — see `code-review` for the review flow.

## Reference examples in this repo

- Cancellation-safe wrapper: `safeCatching` — `core/common/.../util/Exceptions.kt` (note R1.1)
- Timeout mapped to a domain failure: `receiveWithin` — `feature/firmware/.../BleScanSupport.kt`; `WifiOtaTransport.kt`
- Error-tolerant long-lived watcher: `observeUsbRecoveryTriggers` — `core/service/.../SharedRadioInterfaceService.kt`
- FIFO single-worker send pipeline: `StreamTransport.kt` — `core/network/.../radio/`
- Read-decide-write in one transaction: `NotificationPrefsImpl.setGeofenceAlertOptIn` (see `code-review` §B)
- Grouped contacts query to reuse: `getContactKeysPaged` — `core/database/.../dao/PacketDao.kt`
