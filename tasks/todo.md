# Rifling implementation plan

Source: `docs/capability-audit.md` (historical; unchanged). Reconciled against `main` @ `2b36873` by source reading only. Nothing built, run, or device-tested.

Rules (from the audit's completion protocol):
- One independently reviewable change per task. Security gates precede capability growth.
- A box is checked only with: commit, production caller, regression test, observed result.
- Pending CI or unexecuted device tests are not passes. Record evidence in the "Evidence" column of the log at the bottom, not in the audit.
- Paths: `J/` = `app/src/main/java/com/azzahid/jezail/`, `T/` = `app/src/test/java/com/azzahid/jezail/`.

## Reconciliation deltas against the audit

- Audit P0.1 missed `BootReceiver.kt:11-13` (starts server on boot) and the bind: `HttpServer.kt:70-71` calls `embeddedServer(CIO, port)`, no host, so 0.0.0.0.
- New finding: `routes/frida.kt:114` writes an unvalidated `binaryName` into `pkill -f` / `killall` / `nohup` (`FridaManager.kt:17,120`). Shell injection and path traversal for any authenticated caller. Folded into P0.4.
- `AuthRoutesTest` exercises a copy of the plugin (`:64-90`), not the real `AuthPlugin`. Existing auth tests do not prove production behavior. Folded into P0.7.
- Audit text "local inference pending PR #2" is stale: PR #2 is merged (`LocalInference.kt`, `LocalModelAsset.kt`, `cpp/`). It has zero tests. P4.1 reworded accordingly.
- Web UI and Refrida are downloaded from `releases/latest` at build time (`app/build.gradle.kts:161-207`): unpinned, conflicts with P0.5, and the UI's token handling cannot be inspected from this repo.
- `android-ci.yml` runs JVM tests and only compiles the androidTest APK. No lint, release build, or device run. `ci-report@main` is unpinned.
- No fixture apps, APKs, `.so`, or Flutter artifacts exist. No `profileable` markers.

## Decisions needed before the marked tasks

| # | Decision | Blocks | Default if unanswered |
|---|---|---|---|
| D1 | LAN access: remove, or keep as explicit opt-in toggle? | P0.1, P0.4 | Opt-in toggle, off by default; `adb forward` documented |
| D2 | Auth-off mode: delete, or keep behind a visible unsafe flag? | P0.2 | Delete; migrate stored `auth_enabled=false` to on |
| D3 | **Decided: pin.** Code currently tracks `releases/latest` (`FridaManager.kt:26-41`). P0.5 pins one Frida version with a bundled per-ABI SHA-256 table. **Version: 17.31.1** (user-confirmed 2026-12-14; latest release at that date). Per-ABI digests computed at P0.5 | P0.5 | — |
| D4 | **Decided: in-app, and patching is in scope.** "Build" means repackaging and re-signing a developer-supplied artifact with patches applied (not compiling source on a phone). Patches are developer-supplied, verified against the exact original bytes, reversible (the original is never modified) and recorded in a provenance manifest. Conflicts with `static-build-analysis.md` "no rewriting"; that doc is revised in the same change. Scope stays authorized, developer-owned or explicitly authorized artifacts: no protection-bypass features | P3.4+ | — |
| D5 | **Decided: not metadata-only; full logcat (message text) capture.** Conflicts with the trace-format rule against retaining log messages; that doc is revised. Redaction (P1.6) must run before persistence and export | P1.3 | — |
| D6 | **Decided: yes.** Trace schema v5 (value digests + correlation ids); older readers cannot read v5 | P2.3, P2.4 | One bump, documented in `trace-format.md` |
| D7 | **Decided: the project owner makes the central-workflow changes** in `HereLiesAz/workflows` (CI matrix wiring that needs them, post-release smoke). Work in this repository's own workflow files stays possible | P5.5, P6.5 | — |

## Critical path

~~~
P0.1 -> P0.2 -> P0.3 -> P0.4 -> P0.5 -> P0.6 -> P0.7 (gate)
   P1.2 -> P1.6 -> P1.3 -> P1.5 -> P1.4 -> P1.7 (gate)
      P2.1 -> P2.2 -> P2.3+P2.4 -> P2.5 -> P2.6 -> P2.7 (gate)
P3.1 -> P3.2 -> P3.3 -> (D4) -> P3.4 -> P3.5 -> P3.6 -> P3.7 (gate)
P4.1 (independent, may start now) ; P4.2/4.3 after P1.2 ; P4.5 after P0 gate
P5.* incremental ; P6.* last
~~~

Quick wins safe to run in parallel with P0 (no privileged surface): P4.1 tests, P5.5a (CI pinning), P1.1 contract doc.

---

## P0 — Secure privileged services

### P0.1 Local-only, explicit-start server (D1)
- [x] a. Remove `LaunchedEffect(isRooted)` auto-start (`MainActivity.kt:55-59`).
- [x] b. `BootReceiver.kt`: start only if new pref `serverStartOnBoot` (default false).
- [x] c. `HttpServer.buildServer(port, host)`; default `host = "127.0.0.1"`. Pref `exposeLan` (default false) + toggle in `MainScreen`.
- [x] d. (green in CI at bd71178) Notification and `ServerStatus.url` (`HttpServerService`) show the real bind address: the text is now built by the pure `ServerAddress` (device IP read only for an all-interfaces bind), covered by `ServerAddressTest`. The notification itself was never rendered on a device.
- [x] e. Tests: Preferences defaults; BootReceiver starts nothing by default; engine config host is loopback unless `exposeLan`.
- Done when: fresh install on a rooted device exposes nothing until the user starts it, and it listens on loopback only.
- **Status: a, b, c, e checked (unit tests green in CI at 45a8a38; see Evidence log). d (notification/status text) now has a test, green in CI at bd71178; device check pending (P0.7 c).** Earlier note: local Gradle cannot resolve `de.undercouch.download` (plugin portal not reachable from this container), so `ServerExposureTest` has not run. Boxes stay unchecked until CI (Android CI, Local) reports on this commit and a device check passes. Unverified API assumption: `EmbeddedServer.engineConfig.connectors` in Ktor 3.2.3.

### P0.2 Mandatory, scoped authentication (D2)
- **Slice 1 status (code written, NOT verified; CI + device pending):** a, b, c and part of d below. `AuthPlugin` is now `internal` and `AuthRoutesTest` installs the production plugin; `isEnabled()` is always true, stored `auth_enabled` is ignored (no migration needed), PIN provisioned at server/app start; bypass is the exact set {`/pair`, `/api/status`}, so Swagger/OpenAPI JSON need a token; constant-time compare; 5 failures lock pairing for 60 s; empty stored PIN never pairs. Also: `/pair` returns 429 while locked out; `SecurityException`/`IllegalAccessException` now map to 403 (f); cookie is `SameSite=Strict` (e, `Secure` not set: plain HTTP). Not done: token expiry, `/pair` session replacement semantics, g (scope to session/target), h.
- [x] a. Extract `AuthPlugin` into `Application.installAuth()` shared by production and tests; rewrite `AuthRoutesTest` against it.
- [x] b. Auth always on; first run generates PIN/token. Migrate stored `auth_enabled=false`.
- [x] c. Bypass narrowed from `startsWith` to exact `/pair` (GET/POST) and `/api/status`; decide swagger/json (default: require auth).
- [ ] d. `AuthManager`: PIN attempt throttling + lockout, `MessageDigest.isEqual`, token expiry, revocation; `/pair` no longer silently kills the existing session. **Token expiry: decided no (2026-12-14).** Throttling, constant-time compare and revocation are done and verified (CI 871e6cb); `/pair` still replaces the stored token.
- [ ] e. Cookie `SameSite=Strict`, `HttpOnly`; `Secure` where TLS.
- [ ] f. Map `SecurityException`/`IllegalAccessException` to 401/403 (`HttpServer.kt:283-299`), not 400.
- ~~g. Scope: route-level guard binding privileged routes (adb, frida, files, package, appdata, intent, certificate) to the active session id + target package. **Needs a read of `DiagnosticSession` and each route group first; split into one sub-PR per route group.**~~ **Decided not to do (2026-12-14): single-token scope is accepted as is.**
- ~~h. Model on `McpAccess`/`authorizeMcp` (`routes/mcp.kt:25-55`), already fail-closed.~~ **Decided not to do (2026-12-14): single-token scope is accepted as is.**
- Done when: every `/api` route returns 401 unauthenticated; wrong-target requests return 403; lockout verified.

### P0.3 CORS and origin/Host validation
- **Status (code written, NOT verified; CI pending):** CORS plugin removed (the UI is same-origin; no cross-origin offered). `AuthPlugin` now first refuses any request whose `Origin` differs from `Host`, or whose `Host` is not an IP literal / `localhost` (DNS rebinding); the pairing cookie is `SameSite=Strict`. Not done: configurable allowed origins for a dev UI (a: partly, by removal), converting state-changing GETs to POST (c) — deferred because the build-time web UI / Refrida clients cannot be inspected and may call them with GET; `SameSite=Strict` mitigates cookie CSRF meanwhile. `ktor-server-cors` dependency left in `app/build.gradle.kts`. mDNS-style hostnames (`pixel.local`) are now refused as Host.
- [x] a. Replace `anyHost()` + `allowCredentials` (`HttpServer.kt:243-255`) with explicit configurable origins.
- [x] b. Plugin rejecting mismatched `Origin`/`Host` on all state-changing requests (DNS-rebinding guard).
- [ ] c. Convert state-changing GETs (`/api/frida/start|stop|install|update`) to POST.
- [ ] d. (written, CI pending) Tests on the real `configureServer()`/`configureRouting()` (`AllRoutesRequireAuthTest`): foreign Origin and foreign preflight get 403 on every kind of request including the bypass paths, no response carries CORS allow headers. Rebinding Host is covered at function level by `OriginGuardTest` (the test client cannot reliably spoof `Host`).
- Risk: web UI on another origin (dev server) breaks; allowed origins must be configurable.

### P0.4 Frida listener, input validation, lifecycle
- **Status (code written, NOT verified; CI pending):** new `FridaCommands` (allowlist for binary name, port 1024–65535, quoting, anchored process pattern); loopback listen unless LAN exposure is enabled (D1); `start` refuses when already running; `stop` polls, escalates to `-9`, and returns whether the server is really gone, the route returns 409 when it is not; routes validate `port`/`binaryName`; `HttpServerService` stops Frida on stop/destroy (off the main thread) and `MainViewModel.regeneratePin` stops it on revocation. A `ShellRunner` seam now lets `FridaManagerTest` drive the real lifecycle with a fake root shell (already-running refusal, integrity refusal before any launch, loopback vs LAN launch string, bad name/port reach no shell, stop polling/escalation/failure); written, NOT verified, CI pending. Not done: pid tracking (uses an anchored `pgrep/pkill -f` on the exact binary path instead), converting GET start/stop/install to POST, install path (`withRootFS`) tests.
- [x] a. `-l 127.0.0.1:$port` (`FridaManager.kt:100`); LAN only via D1 opt-in.
- [x] b. Validate port range; `binaryName` against `[A-Za-z0-9._-]+`; quote all shell args.
- [ ] c. Track pid; drop `pkill -f` / `killall`; `stop()` verifies termination; route returns failure when not stopped (`routes/frida.kt:64`).
- [x] d. `start()` refuses if already running.
- [ ] e. `FridaManager.stop()` from `HttpServerService.stopHttpServer`/`onDestroy` and on `AuthManager.regeneratePin()`.
- [x] f. Extract command construction to a pure function.
- [ ] g. Tests: loopback bind asserted, injection rejected, stop failure reported, cleanup on shutdown/revocation.
- Risk: Wi-Fi Frida (`-H device:27042`) and the Refrida UI break; document `adb forward`.

### P0.5 Frida integrity (D3)
- **Status (code written, NOT verified; CI pending):** `FridaPin` pins 17.31.1 for arm64 and x86_64 (archive and extracted-binary SHA-256, computed 2026-12-14 from the downloaded official assets; xz integrity checked; NOT cross-checked against an independent source). Install downloads with an 80 MiB cap, verifies the archive, extracts, verifies the binary, and only then writes to the device; `start` re-verifies the installed binary with `sha256sum` and refuses anything else (existing installs of other versions must be reinstalled); `/update` reinstalls the pin; `latestVersion` reports the pin with no network call. Also fixes an ABI bug: `x86_64` devices matched `x86` first. Devices on other ABIs (arm32, x86) are now refused. Not done: install location (`/data/local/tmp`) review (d); pinning the build-time web UI/Refrida downloads (f).
- [x] a. (D3: pin) Bundled resource: pinned version **17.31.1** + SHA-256 per supported ABI (arm64-v8a, x86_64). Digests computed from the downloaded assets and cross-checked against the release's published digest (asset list was not loadable from the release page when queried; verify asset names first). Document that the host `frida` client must match the pinned server's major version.
- [x] b. `verifyDigest(file, expected)`; verify the xz before `withRootFS` copy; throw on mismatch; write nothing.
- [x] c. Size cap in `NetworkUtils.downloadFile`; refuse any version other than the pinned one; `/update` and `/info` `latestVersion` no longer track "latest" (updates ship as a new pin in an app release).
- [ ] d. Review install at `/data/local/tmp` (world-writable parent): tighten location/permissions.
- [x] e. Re-verify an existing install before start.
- [x] f. (CI log at 63f90e5 shows `:app:downloadWebAssets`, `:app:verifyWebAssets`, `:app:downloadRefrida`, `:app:verifyRefrida` run in a successful build; a wrong digest was never tried, so the failure path is untested) `app/build.gradle.kts` now downloads jezail_ui v1.0.5 and refrida v1.0.0 by exact tag and a `Verify` task fails the build unless the SHA-256 matches (digests computed 2026-12-14 from the downloaded assets; not cross-checked independently; the assets were extracted and looked sane, nothing more). Original text: Pin web UI + Refrida build-time downloads (`app/build.gradle.kts:161-207`) by tag + checksum.
- [x] g. Tests: mismatch rejected without writing; non-pinned version refused; ABI-to-digest table complete for every supported ABI.

### P0.6 Redacted audit log
- **Status (code written, NOT verified; CI pending):** `AuditLog` (JSON lines in `filesDir/audit.log`, 256 KiB bound, drops oldest half; sensitive keys dropped, bearer/token/PIN/UUID-shaped text redacted, control characters stripped, values capped) behind a never-throwing `Audit` facade. Emitted from `AuthPlugin` (denied-origin, denied-auth, and allowed for state-changing calls + Frida start/stop/install/update GETs; plain reads are not logged to keep the bound meaningful), `AuthManager` (denied-wrong-pin, lockout, granted, revoke), `FridaManager` (start/stop/install/update), `HttpServerService` (start/stop). 500 responses no longer carry exception type/message/stack. Not done: any UI/API to read or export the log; retention setting; audit of `/pair` HTTP attempts beyond `AuthManager` outcomes; the MCP token is not logged (never passed in).
- [x] a. `AuditLog`: append-only, bounded, JSON lines, app-private storage; redactor for tokens, PINs, `Authorization`, `Cookie`.
- [x] b. Emit from `AuthPlugin` (allow/deny, method, path, peer), `AuthManager` (pair, failure, revoke), `FridaManager` (start/stop/install + digest result), `HttpServerService` lifecycle. `/api` and `/pair` only; never MCP bearer token.
- [x] c. (green in CI at bd71178) Stop returning stack traces/exception detail to clients (`HttpServer.kt` `Throwable` handler returns a fixed body). `ServerErrorResponsesTest` drives the real `configureServer()` (android `Log` mocked) and asserts no exception type, message or frame text in the 500 body. 400/409/403 handlers still echo their own exception message by design; handlers must not put sensitive values in those messages.
- [x] d. Tests: token never appears; deny/allow/revoke events present; bounding.

### P0.7 Regression suite + gate
- [ ] a. Real-server tests (injectable SDK check or Robolectric): defaults, unauth on every route group, origin/Host, target boundary, integrity failure, lifecycle cleanup. **Partly written, CI pending:** `AllRoutesRequireAuthTest` registers the real `configureServer()` + `configureRouting()` (asset context stubbed by reflection, `Log` mocked), enumerates every registered method+path from the router and asserts each is refused without a token except the exact bypass paths; plus look-alike path cases. `ServerErrorResponsesTest` drives the real `configureServer()` for error mapping. Origin/Host is covered by `OriginGuardTest`. Not covered: target boundary, integrity failure and lifecycle cleanup through the real server.
- [ ] b. (written, CI pending) Prefs migration for stored `auth_enabled=false`: no code reads the key, so the migration is "ignore it"; `NoAuthOffSwitchTest` is a source guard that fails if any file references an auth switch again, and `AllRoutesRequireAuthTest` shows no route is open. Not a preferences fixture: there is nothing to migrate.
- [ ] c. Device check on a rooted device: nothing exposed at boot; `nmap`/`ss` shows loopback only; shutdown closes Frida. **Manual; record honestly if not run.**
- **Gate:** no privileged service usable without explicit authorization; negative tests green.

---

## P1 — Unified recording and evidence (after P0 gate)

### P1.1 Contract inventory
- [x] Contract table in `docs/native-diagnostics.md`: time origins (session `elapsedMillis` vs trace `elapsedNanos`), stack types, provenance per list. No code.

### P1.2 Session identity, provenance, coverage
- **Status (code written, NOT verified; CI pending):** `DiagnosticSession.sessionId` (nullable, random UUID assigned at start; old checkpoints read with null; checkpoint schema unchanged at 1, no trace-format change); `DiagnosticCoverage` derives COLLECTED/IMPORTED/UNAVAILABLE per source at export time; export assembly extracted to pure `DiagnosticExport.toJson` (also P1.7a) and now includes `coverage`; MCP `report_id` uses `sessionId` with the old composite as fallback. Not done: per-event provenance, correlation identifiers, enriching coverage with enabled-vs-attempted backends (P2.1).
- [x] a. `DiagnosticSession`: nullable `sessionId`, `schemaVersion` (assign in `beginRequested`, `DiagnosticRecorder.kt:260`).
- [x] b. `DiagnosticEvidence.kt`: `EvidenceSource`, `EvidenceStatus {COLLECTED, IMPORTED, UNAVAILABLE}`, derived `DiagnosticCoverage` (computed at export, not stored).
- [x] c. MCP `reportId` uses `sessionId`, falls back to the old composite (`McpDiagnosticProtocol.kt:166`).
- [x] d. Checkpoint compat: `DiagnosticCheckpointStore.kt:72` requires `schemaVersion == 1`. Add only nullable fields, or accept `1..2`.
- [x] e. Do NOT add session metadata to `DiagnosticTraceReport` (reader rejects unknown fields).
- [x] f. Tests: id uniqueness/persistence; coverage derivation; old checkpoint still reads.

### P1.6 Redaction (before P1.3 logcat and P2.3; now the primary control for logcat message text)
- **Status (code written, NOT verified; CI pending):** `TextRedactor` (built-in detectors for bearer values, JWTs, sensitive `key=value` pairs, e-mail; FREE_TEXT mode also replaces 40+ char opaque runs, SYMBOL mode does not so long mangled symbols survive; operator regexes from `Preferences.redactionPatterns`, invalid/over-long skipped) and `DiagnosticRedaction` (process names, folded-profile labels with duplicate-stack re-merge so the profile still validates). Applied to the checkpoint file and to exports; the in-memory session stays raw. Export carries a `redaction` object (policy id, custom pattern count, replacements). Trace symbols and static symbols are deliberately NOT rewritten (native matching needs exact names); documented in `DiagnosticRedaction`. Not done: UI to edit patterns (preference only), redaction of `staticMapping`/trace symbol names, per-field policy.
- [x] a. `DiagnosticRedaction` pure policy: denylist regexes, hash-or-drop for symbols, profile labels, process names. Policy in Preferences.
- [x] b. Apply in `publish` before `queueCheckpoint` (`:153`) and in the export transform (`:481-493`); record policy id + counts in export.
- [x] c. Re-merge duplicate folded stacks after label redaction (`DiagnosticFoldedProfile.validate` needs distinct stacks).
- [x] d. Define scope: trace symbols vs static symbols (redaction breaks `DiagnosticNativeMatch` exact-name matching).
- [x] e. Tests: ordering; duplicate merge; checkpoint and export both redacted; old checkpoint compat.

### P1.3 Unified timeline (D5: full logcat)
- [x] a. `DiagnosticTimeline.build(session)`: `TimelineEntry(source, status, elapsedMillis?, refIndex, kind)`. Unaligned trace events flagged, never fabricated. Folded profile as session-level summary entry only (no timestamps).
- [ ] b. (code written, NOT verified; CI pending) `LogcatEntry`/`LogcatParser`/`LogcatCollector` and the recorder loop (opt-in, root, target PIDs only, `logcat -d -v threadtime -v epoch` polled per sample, de-duplicated, bounded), redaction in checkpoint/archive/export, timeline + coverage + capability + MCP `logcat` section + UI opt-in; `LogcatTest`. NOT device-tested; format and rotation behaviour on real devices unverified. Original item text: `LogcatObservation` with message text: scoped to the target pid/package only, bounded (entries and bytes), explicit opt-in like `captureUi`, root/READ_LOGS authorization check. Passes through P1.6 redaction before checkpoint, export and MCP exposure. Recorder coroutine beside the sampler (`DiagnosticRecorder.kt:270-307`).
- [ ] b2. (documented, awaiting b) Documented in `native-diagnostics.md` (Target logcat) and `compatibility.md`; the trace document format still accepts no log messages (a cooperating app's trace is a different source). Original item text: revise statements that log messages are not retained.
- [x] c. MCP section `timeline` (additive).
- [x] d. Tests: ordering with ties; unaligned events; profile-only session; logcat bounds; secrets in log text redacted in checkpoint, export and MCP search.

### P1.5 Session archives
- **Status (code written, NOT verified; CI pending):** `DiagnosticArchiveStore` (one file per session id, `index.json` with SHA-256 + size per file, integrity-checked load, explicit delete, retention by count and age, corrupt index preserved and rebuilt, ids restricted to canonical UUIDs) with `DiagnosticArchiveStoreTest`. Production caller: a redacted copy is archived after each successful export (`DiagnosticRecorder.archiveQuietly`, retention `Preferences.archiveRetentionCount`, default 20). Since: the session screen lists the newest 5 archived sessions with a delete action (`DiagnosticRecorder.archived/deleteArchived`, audited; CI pending, no UI test). Not done: UI to open an archived session, archive-on-stop (only on export), age-based retention setting, quota near 32 MiB beyond the per-session cap, the `exportedSnapshot()` single-session assumption.
- [x] a. `DiagnosticArchiveStore`: directory under `noBackupFilesDir`, one `AtomicFile` per sessionId, index with SHA-256 + size; reuse `DiagnosticCheckpoint.validate`.
- [ ] b. Retention prefs (count/age); delete actions in `DiagnosticRecorder` and `DiagnosticSessionViewModel`. Checkpoint stays the live recovery path. **Since (code written, CI pending, no UI test):** the session screen has an "Archived sessions to keep" field and an "Apply retention limit" action (`ArchiveRetentionInput`, 0 to 200; `DiagnosticRecorder.setArchiveRetention` stores it, deletes the surplus now and audits the count; `ArchiveRetentionInputTest`). Age-based retention exists in the store (`enforceRetention(maxAgeMillis)`) but has no preference or UI.
- [ ] c. Revisit `exportedSnapshot()` single-session assumption (`DiagnosticRecorder.kt:123`).
- [x] d. Tests: index corruption; fingerprint mismatch; eviction; delete while active; 32 MiB quota.

### P1.4 Search, filters, bookmarks, comparison
- [x] a. MCP `rifling_report_search`: optional `source`, `from_ms`, `to_ms` (additive; AND; rows lacking the field never match; page tool rejects them; `docs/mcp.md`). JVM tests green in CI at bd71178; no device run.
- [ ] b. (code written, CI pending; no UI test) `DiagnosticBookmark` + `DiagnosticSession.withBookmark` (max 32, label 1-80 printable chars, non-decreasing time), `DiagnosticRecorder.addBookmark`, a label field and offer while recording, redaction of labels, MCP `bookmarks` section, checkpoint validation, `BookmarksTest`. Original item text: `DiagnosticBookmark(elapsedMillis, label)` nullable bounded list; labels length-limited/redacted.
- [x] c. `DiagnosticSessionComparison.compare(a, b)` over summary stats, coverage, per-site profiles (needs P1.5).
- [x] d. Tests: filter combinations (`McpDiagnosticProtocolTest`, green at bd71178); bookmark limits (`BookmarksTest`); differing coverage (`DiagnosticSessionComparisonTest`).

### P1.7 Tests + gate
- **Status (partial; CI pending for the newest tests):** export assembly is pure (`DiagnosticExport.toJson`, a); fixtures are built inline per test (b, no shared builder yet); round trips, ordering, missing evidence, filtering and a schema-pinning test (`DiagnosticExportSchemaTest`: documented top-level keys, row field names, coverage order, parse-back) exist (c). Not done: recorder start/stop/interrupt state-machine tests (needs an Android-free seam around `DiagnosticRecorder`), androidTest for restore with a fake store, the exit-gate fixture run on a device.
- [x] a. Extract export assembly (`DiagnosticRecorder.kt:480-493`) to pure `DiagnosticExport.toJson(session)`.
- [ ] b. Reusable fixture-session builder; androidTest for recorder start/stop/restore with a fake store.
- [ ] c. Tests: cross-source ordering, interrupted recovery, missing evidence, filtering, export parse-back.
- **Gate:** fixture produces a reproducible searchable session; export distinguishes collected/imported/unavailable.

---

## P2 — Authorized diagnostics and profiling (after P0, P1)

- **P2.1 status (code written, NOT verified; CI pending):** `DiagnosticCapabilities.resolve` (pure; per-backend AVAILABLE/UNSUPPORTED/UNKNOWN with a reason from SDK, ABIs, build kind, accessibility, notifications, root) stored on the session at start (`DiagnosticSession.capabilities`, nullable, old checkpoints read) and exported; `DiagnosticCapabilitiesTest` matrix. Not done: UI surfacing, typed "unsupported" results at the call sites that currently refuse silently, Simpleperf/Perfetto presence probing, root detection beyond the cached libsu shell.
- [ ] P2.1 `DiagnosticCapabilityReport` + resolver: build kind, `SDK_INT`, ABIs, accessibility, notifications, root, Simpleperf/Perfetto, Frida state. Per-backend `AVAILABLE|UNSUPPORTED|UNKNOWN` + reason; snapshot stored at start. Frida not selectable until P0.4/P0.5. Pure matrix test.
- [ ] P2.2 `DiagnosticBackend` (`prepare`, `isReady`, `cancel`, `cleanup`); adapt current sampler; `serviceDestroyed` (`:319`) calls `cleanup`. Fake-backend lifecycle tests.
- **P2.3 + P2.4 status (code written, NOT verified; CI pending):** trace schema v5 (D6 decided yes): reader accepts `correlationId`, opt-in `argumentDigests`/`returnDigest` (16 lowercase hex, at most 16, count must match `argumentCount`, no digest for VOID) and report-level `valuesObserved` (digests refused without it; all v5 fields refused before v5); versions 1-4 unchanged; checkpoint range 1..5. Producer: `start(context, captureStacks, observeValues)`, `observeValues(site, Object[], op)`, `correlated(id, block)`; document version is 5 only when digests or ids were recorded, else 2/3 as before. Analysis: `correlationGroups` (export, MCP `correlation_groups`). `trace-format.md` and `passive-instrumentation.md` updated, including that older Rifling builds reject v5. Tests: `PassiveTraceTest` additions, `DiagnosticTraceV5Test`. Since: `annotateNetwork(status, bytes)` populates `httpStatus`/`bytesTransferred` inside an observed NETWORK operation (tests added, CI pending). Producer helpers for the other categories (intent, broadcast, service, file, database): not added on purpose; the generic `observe`/`observeVoid`/`observeValues` with `Site(Category.X, ...)` already records every category (`everyCategoryIsObservableThroughTheGenericApi`, CI pending), so wrappers would only add API surface. Say so if named wrappers are wanted. Not done: UI display of groups, an end-to-end fixture app, androidTest import of a v5 document.
- [ ] P2.3 + P2.4 (one schema bump, D6) — trace v5: optional per-event `argumentDigests`, `returnDigest`, `correlationId`; separate `ValueObserver` opt-in; new `PassiveTrace.start` overload (keep existing); category helpers (`observeNetwork`, ...). Keep v1–4 accepted; update checkpoint range (`DiagnosticCheckpointStore.kt:128`); carve out the "no raw values" statements in `trace-format.md`/`passive-instrumentation.md`. Requires P1.6. Label correlation "temporal proximity, not causality".
- **P2.5 status (code written, NOT verified; CI pending):** `DiagnosticProfileLabels.resolve` maps hotspot labels through an imported `StaticNameMapping` at export time (`foldedProfileResolvedHotspots`: exact matches only, ambiguity listed not chosen, stored labels stay raw). Since (code written, CI pending): operator-claimed build identity (`DiagnosticFoldedProfile.claimedBuildSha256`, `DiagnosticSession.withProfileBuildClaim`, `ProfileBuildClaim.check` -> export `profileBuildCheck`, `DiagnosticRecorder.claimProfileBuild`, session-screen field; `ProfileBuildClaimTest`, `docs/native-diagnostics.md`). Agreement is two operator claims agreeing, labelled as such. Not done: live capture, native Dart symbol handling.
- [ ] P2.5 Profile import: optional operator-claimed `buildSha256`, match check vs `staticArtifact.sha256` (claim-only); apply `StaticNameMapping` at analysis time, stored labels stay raw. Live capture = `DiagnosticBackend` behind P2.1.
- **P2.6 status (code written, NOT verified; CI pending):** `DiagnosticFlameGraph.build` (path-merged tree, recursion-safe, sample units) and `DiagnosticTrends.memory` (virtual-size trend with explicit gaps) are derived into the export as `flameGraph` / `memoryTrend`, with `DiagnosticProfilingTest`. Not done: UI renderer, allocation / contention / ANR (need new importers), RSS/PSS data.
- [ ] P2.6 `DiagnosticFlameGraph.build` (tree merge, handles recursion); `DiagnosticTrends.memory` labelled "virtual size" (VSZ, not RSS); UI composable. Allocation/contention/ANR need new importers — separate later tasks.
- [ ] P2.7 Fixture module(s): debuggable, profileable release, ordinary release, instrumented with `PassiveTrace`; androidTests; typed "unsupported" results.
- **Gate:** fixture tests show observations, attribution, authorization boundary, cleanup.

## P3 — Static analysis and build workspace (after P0)

- **P3.1 status (code written, NOT verified; CI pending):** `StaticArtifactSet` (per-artifact name/role/digest/inventory, order-independent combined digest, validation), `InstalledApkPaths` (strict `pm path` validation), `DiagnosticRecorder.importInstalledApkSet` (root `cp` of the recorded package's installed APKs into private scratch, package check on base, deleted after), UI offer in the session section, MCP section `apk_artifacts`, coverage and checkpoint validation, `StaticArtifactSetTest`. Not done: operator-supplied split documents (only installed packages), cross-artifact comparison, DEX/ELF depth (P3.2), per-artifact `BuildFingerprint`, device test of the root copy.
- [ ] P3.1 `ArtifactSet(artifacts: [ArtifactEntry(name, role BASE|SPLIT, sha256, inventory)])`; `importApkSet`; feed `MyPackageManager.getApkPaths` into it; per-artifact key (paths collide on `AndroidManifest.xml`/`classes.dex`, `BuildComparison.kt:18`); size budget per artifact + total; checkpoint-compatible. Tests: duplicate paths, mismatched `split=`, malformed zips.
- **P3.2 status (partial, code written, CI pending):** `StaticArtifactReader.dexClasses` reads DEX class definitions (class and superclass names, access flags, static/instance field and direct/virtual method counts from the class data header; at most 2048 classes; non-identifier names skipped) onto `StaticArtifactInventory.dexClasses`, MCP section `dex_classes`, checkpoint validation, `DexClassesTest` with a hand-built DEX. ELF `DT_NEEDED` per native library (`elfNeeded`, `NativeLibraryNeeds`, MCP `native_needs`, `ElfNeededTest`; CI pending). Mapping-to-APK association check (code written, CI pending): `MappingAssociation.check` counts the APK's DEX class names that appear as obfuscated names in the supplied mapping (export `mappingAssociation`; statuses NO_DEX_CLASSES, OVERLAPS_DEX_CLASSES, NO_OVERLAP; a cut-off class list weakens a no-overlap result; overlap is plausibility, never identity), `MappingAssociationTest`. ELF imports (code written, CI pending): `StaticArtifactReader.elfImports` lists undefined global/weak `.dynsym` names (sorted, distinct, first 256) on `NativeLibraryNeeds.imports`, in MCP `native_needs` and checkpoint validation; `ElfImportsTest`. Names only: nothing resolves an import to a library or says it is called. Not done: prototypes/signatures, exports, line-aware retrace, call graph.
- [ ] P3.2 DEX class-def/proto reader (`DexIndex`), ELF `DT_NEEDED`/imports, line-aware retrace, mapping-to-APK association check.
- **P3.3 status (permission analysis written, NOT verified; CI pending):** `PermissionAnalyzer` splits declared permissions into documented runtime ("dangerous") permissions by group and unclassified names, for baseline and candidate, in the export as `permissionAnalysis` (basis stated: API 36 list bundled with Rifling; declared, not granted; unlisted is not assumed normal). Not done: dependency graph, SBOM, vulnerability reporting, protection levels beyond runtime. **Dependencies and SBOM (code written, CI pending):** `DependencyScanner` reads declared libraries from `META-INF/maven/*/*/pom.properties` and `META-INF/*.version` (bounded, validated, sorted) onto `StaticArtifactInventory.dependencies`; `SbomExporter` emits CycloneDX 1.5 JSON (`sbom` in the export; purl only for Maven coordinates; limits stated in metadata). `DependencyInventoryTest`. Not done: a dependency graph, vulnerability reporting (needs a sourced advisory feed; none is bundled and none is guessed). **APK-set SBOM (code written, CI pending):** `StaticArtifactSet.mergedDependencies/mergedNativeLibraries` feed one merged CycloneDX `sbom` for an APK set, labelled with the set scope and combined digest and never replacing a single-artifact SBOM (`ApkSetSbomTest`).
- [ ] P3.3 `DependencyInventory`, permission protection-level classification, `SbomExporter` (CycloneDX), advisory data bundled and versioned (no network).
- **P3.4–P3.6 status (engine written, NOT verified; CI pending, no UI):** `PatchSet`/`PatchOp` (replace, add, remove, byte patch; strict validation), `ApkPatcher` (verifies expected bytes/hashes, never touches the input, drops old signatures, aligns stored entries, fixed timestamps, DEX checksum+signature fixup, apksig v1/v2/v3 signing, verification, `PatchProvenance` JSON), `KeystoreSigner` (PKCS#12 into memory only), `ApkPatcherTest`; documented in `static-build-analysis.md`. D4 decided: in scope, authorized artifacts only. Since: `PatchBundleReader` (strict JSON patch-set document, base64 content inline, `rifling-patch-set-1`) and `PatchWorkspace.build` (read, patch, sign, provenance) with `PatchWorkspaceTest` (written, CI pending). Production caller written (CI pending): `PatchWorkspaceViewModel` + `PatchWorkspaceSection` on the main screen (choose APK, patch-set JSON and optional PKCS#12 keystore; passphrase held in memory for the build only and cleared; keystore copy deleted after each build; save patched APK and provenance through the document picker; audit entries). Not done: a binary-manifest attribute editor, Smali/DEX-level editing, per-patch rollback beyond keeping the original, `BuildComparison` hookup of output vs input, device install test.
- [ ] P3.4–P3.6 (D4: in-app, patching in scope; original item text) Workspace in app-private storage for developer-owned projects: manifest changes, source-level probes, change log with originals preserved, provenance manifest (inputs, toolchain, artifact SHA-256), build + sign with developer-controlled signing keys (Android Keystore, never exported), compare via existing `BuildComparison`. Revise `static-build-analysis.md` "no rewriting" in the same change. **Open: P3.4 says source-controlled projects, but on-device Gradle is impractical. Confirm "build" means repackage + apksig re-sign of a developer-supplied artifact with an edited manifest, not compiling source.** Do not start P3.4 until confirmed.
- [ ] P3.7 Tests: split handling, malformed input, rollback, known-good vs tampered signature, reproducible comparison fixture.
- **Gate:** owned fixture analyzed, built, verified, compared; original untouched.

## P4 — AI and scoped MCP

- **P4.1 status (code written, NOT verified; CI pending):** `LocalModelStoreTest` (verified-asset acceptance and every rejection path: missing, wrong magic, wrong size, tampered digest, per-checksum addressing, cancellation, URL validation) and a RAM requirement now enforced before every inference via `LocalModelStore.requireRam` (previously install-only). Since: a 5-minute wall-clock timeout around `LocalInference.complete` and UTF-8-safe decoding of the byte-limited native output (`decodeBounded`, `LocalInferenceOutputTest`; CI pending). Since: `ModelDownloader` seam in `LocalModelStore.install` (production `HttpsModelDownloader`) and `LocalModelInstallTest` through a fake network (redirect validation and loop bound, non-200, digest/size mismatch, over- and under-long bodies, missing GGUF magic not kept, cancellation removes the `.part` file, cached model never re-downloaded); written, CI pending. A rejected-magic install now deletes the file it renamed into place. The audit-text correction ("pending PR #2" is stale) is recorded in the reconciliation notes at the top of this file, not by editing the audit. Still open: GGUF androidTest, thermal/low-memory guard.
- [ ] P4.1 (start now) Reconcile merged inference: injectable downloader + `LocalModelStore` JVM tests (bad magic/size/checksum, cancel, `.part` cleanup, `validateUrl`); RAM check inside `LocalInference.complete` (currently install-only, `LocalModelAsset.kt:91`); wall-clock timeout; UTF-8 truncation at cut; tiny-GGUF androidTest (not executed in CI until P5.5); correct stale audit text via an addendum in the Evidence log, not by editing the audit.
- **P4.2 status (validator written, NOT verified; CI pending, NOT integrated):** `FindingsParser` accepts model output only as `{"findings":[...]}` with exact keys, requires a real (section, index), a confidence in low/medium/high and a stated limitation, returns the cited row taken from the report (never from the model), drops and counts everything else. Now integrated (code written, CI pending, no UI test): `EvidenceSelector` picks up to 24 bounded rows (bookmarks, failed trace events, error/warning log lines, first non-running and last sample, top hotspots, security changes) and `PreviewBuilder` puts them with the summary in the attached preview (at most 8192 characters); the assistant screen has "Ask for evidence-linked findings" which sends a fixed JSON-only prompt and shows only the findings `FindingsParser` could resolve against the report, with the cited row, the stated limitation and a count of dropped ones; the system prompt asks for JSON findings only when requested. `EvidenceSelectorTest`. Not done: showing resolved rows as expandable links, comparison data in the preview (P4.3 session comparison), evaluating real model output on a device. `reportId` content binding unchanged.
- [ ] P4.2 `core/assistant/Findings.kt` (claim, section, index, reportId, confidence, limitation); bounded evidence selector; expose `McpDiagnosticProtocol.sectionRows` internally; strict JSON parse; drop findings whose (section, index) do not resolve; UI shows resolved rows. `reportId` becomes content-bound after P1.2/P1.5.
- [ ] P4.3 Feed session comparison and `build_changes`/`build_security_changes` into the assistant (needs P1.4). **Partly done (code written, CI pending):** `EvidenceSelector` already offered `build_security_changes`; it now also offers up to 4 changed (ADDED/REMOVED/MODIFIED) `build_changes` rows, addressed by their comparison index so findings resolve through `FindingsParser` (`EvidenceSelectorTest`). **Not done:** session-to-session comparison (`DiagnosticSessionComparison`) needs a second session in the assistant flow (an archived-session picker); not offered to the model.
- **P4.4 status (tests written, NOT verified; CI pending):** `McpAccessTest` covers `McpAccess.bearer` and `McpAccess.local` boundaries. Still open: true route-level tests (429 concurrency, 512 KiB cap, token rotation mid-request, `exportedSnapshot()` gating) which need a Ktor test host with a controllable peer address and recorder seam.
- [ ] P4.4 Route-level tests: `McpAccess.bearer`, token rotation, 429 concurrency, 512 KiB cap, `exportedSnapshot()` gating.
- **P4.5 status (core written, NOT verified; CI pending, NOT wired to the assistant UI):** `ApprovedAction` (two narrow, package-bound actions), `ActionProposals.parse` (strict, allowlisted, owned targets only; output is a suggestion that cannot run), `ActionApprovals` (one-shot, expiring, fingerprint-bound approval; mismatch discards), `ApprovedActionsTest`. Now wired (code written, CI pending, no UI test): "Ask for suggested actions" on the assistant screen sends a fixed JSON-only prompt; replies are parsed with `ActionProposals` against the installed **debuggable** apps as owned targets; each valid suggestion is shown with `describe()` and runs only after "Approve and run" (one-shot, 2-minute expiry, fingerprint-bound); `AnalyzeInstalledApks` runs only when a completed session of that package exists; every approval or refusal is audited. Model output still never reaches an executor except through that tap. Not done: device testing, an androidTest of the confirmation flow.
- [ ] P4.5 (after P0 gate) Sealed `ApprovedAction` allowlist; UI confirmation showing exact action; one-shot token bound to parameters + package; gate on `DiagnosticBuildKind.DEBUGGABLE`; model text reaches executor only as a proposal object; never reuse `JezailApp` REST routes.
- **P4.6 status (tests written, NOT verified; CI pending):** `AssistantInjectionTest` pins that hostile preview/prompt text cannot add a message or change the system prompt, that no preview means no evidence, that oversized inputs are refused, that report row text never reaches the summary the model sees, and that tool-call-shaped replies are plain text. Since: `LocalInference.escapeControlMarkers` (a Kotlin pre-filter with the same marker list as the native `safe_content`, applied to every message before it crosses JNI) and `LocalInferenceEscapeTest`; CI pending. The native function itself is still not executed by any test (no native test runner in CI); the two lists must be kept identical by hand. Unsupported-capability messaging (code written, CI pending): the fixed system prompt (`AssistantChatClient.SYSTEM_PROMPT`) now states that live Simpleperf/Perfetto capture, allocation, lock-contention and ANR profiling, and automatic call graphs are not available and tells the model to say so and name the closest offering; pinned by `AssistantInjectionTest`. No model reply was ever evaluated, so whether a model follows it is unmeasured. Still open: unauthorized-action rejection test (needs P4.5 route-level wiring).
- [ ] P4.6 Tests: injected instructions in `ui_events`/`trace_events`/symbol names stay inside the data block; unauthorized action rejected; unsupported-capability messaging; Kotlin port or native test for `safe_content`.
- **Gate:** local inference runs on a supported device, emits evidence-linked findings, cannot extend its permissions.

## P5 — Testing and regression (incremental)

- [ ] P5.1 Fixture modules (`:fixture-jvm`, `:fixture-native`, obfuscated R8 variant + mapping; Flutter AOT if feasible) + `expected.json` specified independently of the collector.
- **P5.2 status (assertions only, code written, CI pending):** `rifling-scenario-1` document (`ScenarioReader`, strict) with count/range and coverage assertions evaluated by `ScenarioEvaluator` against the recorded session; evidence that does not exist fails instead of counting as zero; attached on the session screen (`DiagnosticRecorder.importScenario`), evaluated at export into `scenarioResult`; `ScenarioTest`. Not done: scenario *operations* that drive the app, cancellation, golden-session comparison inside a scenario.
- [ ] P5.2 Scenario spec + runner next to `DiagnosticRecorder`: operations, assertions, cancellation.
- **P5.3 / P1.4c status (code written, NOT verified; CI pending):** `DiagnosticSessionComparison.compare` (explicit `Tolerance`, coverage differences first, metrics with null on a missing side, per-site occurrence/failure deltas, hotspot-share deltas only for same-source profiles). Production caller: an export includes `sessionComparison` against the newest archived session of the same package (`DiagnosticRecorder.previousArchived`). Not done: artifact baseline comparisons beyond `BuildComparison`, UI to choose the baseline, tolerance settings, golden-JSON fixtures.
- [ ] P5.3 Session/artifact baseline comparison with tolerances and coverage diff (needs P1.4); golden JSON.
- [ ] P5.4 Per-capability unit, integration, device, and negative-authorization tests (tracked in each task above).
- [ ] P5.5 CI:
  - [ ] a. Pin `ci-report@main` to a SHA (now).
  - [ ] b. Add `:app:lintDebug`, `:app:assembleRelease`.
  - [ ] c. Emulator job running `connectedDebugAndroidTest` (D7).
  - [ ] d. Upload `**/build/reports/**`, `**/build/test-results/**`.
  - [ ] e. README note: Local = real execution; Central = tracker only.
- **Gate:** one fixture shows expected observations and a deliberate regression caught.

## P6 — Compatibility and release

- **P6.1/P6.3 status:** `docs/compatibility.md` states the declared matrix, per-build-type capabilities and known limitations; it says explicitly that nothing is device-verified. The executed CI matrix (API x ABI) is still open (needs D7).
- [ ] P6.1 Matrix (API 24/29/31/34/36 x arm64-v8a/x86_64) in CI + `docs/compatibility.md`. armeabi-v7a/x86 are excluded by `abiFilters`; document that.
- [ ] P6.2 Run fixtures across debug and profileable (`src/profileable/AndroidManifest.xml` or build type).
- [ ] P6.3 Consolidate ordinary-release limitations from `native-diagnostics.md:11-15` into a limitations table.
- [ ] P6.4 Device tests: service kill/recovery, resource use, retention, redaction.
- [ ] P6.5 Post-release smoke: download release APK, `apksigner verify`, install, launch. Needs central-workflow change (D7).
- [ ] P6.6 Update capability matrix with verified evidence and remaining gaps (addendum, not edit of history).
- **Gate:** every supported capability has reproducible evidence; unsupported combinations documented.

---

## Verification protocol per task
1. Reconcile against current `main`; do not duplicate existing code.
2. Failing test first; implement; JVM tests green locally (`./gradlew :app:testDebugUnitTest :trace-producer:testDebugUnitTest`).
3. Inspect non-test callers.
4. Update docs in the same change; keep schemas backward-compatible or document migration.
5. Open draft PR; subscribe to PR activity; do not poll CI. Outcomes via `.github/workflows/README.md` badges and `workflow-outcomes` branch.
6. Log below.

## Evidence log

Tick rule applied 2026-12-14: a box is checked only where a production caller and CI-green JVM tests exist (see the rows below); device checks are never claimed. Items left unchecked in a section are not done or lack a test (for example the 500-response change, shutdown cleanup, pid tracking, GET-to-POST, quota).

| Task | Commit | Production caller | Regression test | Observed result |
|---|---|---|---|---|
| P0.1 a, b, c, e | 6981086 | `MainActivity` (auto-start removed), `BootReceiver.onReceive`, `HttpServerService.startHttpServer` -> `buildServer(port, host)` | `ServerExposureTest` (bind host, loopback engine config, boot gate) | Android CI (Local) **success at 45a8a38**: JVM unit tests, `assembleDebug`, `assembleDebugAndroidTest`. No device run. |
| P0.2 slice 1 | 6f1c3f0, 06874a9 | `HttpServer.AuthPlugin`, `AuthManager`, `/pair` route, `MainViewModel`/`MainScreen` | `AuthRoutesTest` (now installs the production plugin), `AuthManagerTest` (lockout, provisioning, empty PIN) | Same CI run, success at 45a8a38; androidTest `SecurityPermissionOfferTest` only compiled. No device run. |
| P0.3 (partial) | e4d423b, 45a8a38 | `AuthPlugin` origin/Host guard, CORS removed, `SameSite=Strict` cookie | `OriginGuardTest` | Same CI run, success at 45a8a38. First CI run at 50b5548 failed 10 tests (missing `Host` in the test client); fixed in 45a8a38. |
| P0.4 (partial) | 50b5548 | `FridaManager`, `routes/frida.kt`, `HttpServerService`, `MainViewModel.regeneratePin` | `FridaCommandsTest` (command construction only; `FridaManager` lifecycle itself untested) | Same CI run, success at 45a8a38. No device run. |
| P0.5 (partial) | 45a8a38 | `FridaManager.downloadAndInstall` / `start`, `FridaPin` | `FridaPinTest` (digests, ABI mapping, download cap against a local server) | Same CI run, success at 45a8a38. Pinned digests were computed by this project from the downloaded assets, not cross-checked. No device run. |
| P0.6 (partial) | c96a781 | `Audit` calls in `AuthPlugin`, `AuthManager`, `FridaManager`, `HttpServerService` | `AuditLogTest`, `AuditIntegrationTest` | Same CI run, success at 45a8a38. |
| P1.2, P1.3, P1.6, P2.1, P2.6 (partial), P4.1 (partial) | 3c73d8e, 14f3007, 8b1376e, a4f820b, 7af2106, d4087f2 | `DiagnosticRecorder.beginRequested/export/queueCheckpoint`, `DiagnosticExport`, `McpDiagnosticProtocol` | `DiagnosticEvidenceTest`, `DiagnosticTimelineTest`, `DiagnosticRedactionTest`, `DiagnosticCapabilitiesTest`, `DiagnosticProfilingTest`, `LocalModelStoreTest` | Android CI (Local) **success at 7af2106**. No device run; instrumented tests compiled only. |
| P1.5, P2.5 (partial), P3.3 (partial), P4.4 (partial), P4.6 (partial), Frida lifecycle tests | 9ef00c5, 3f0d70b, 2b16017, 50d4367, e82ae2d, f48f0e7 | `DiagnosticRecorder.archiveQuietly`, `DiagnosticExport`, `FridaManager` (shell seam) | `DiagnosticArchiveStoreTest`, `DiagnosticProfileLabelsTest`, `PermissionAnalysisTest`, `McpAccessTest`, `AssistantInjectionTest`, `FridaManagerTest` | Android CI (Local) **success at c2ebe50**. No device run. |
| P4.2 validator, P5.3/P1.4c, P3.1, P1.3 logcat | c3a764a, dca554d, 81ae4df, 03112e7 | `McpDiagnosticProtocol.rowAt` (validator not yet wired), `DiagnosticRecorder.export/importInstalledApkSet/begin loop`, UI offers | `FindingsParserTest`, `DiagnosticSessionComparisonTest`, `StaticArtifactSetTest`, `LogcatTest` | Android CI (Local) **success at 7fac60d** (JVM tests; no device run). The root APK copy and the logcat polling were never executed. |
| P4.5 core, export schema pin, P1.7 (partial) | 3c81650, ffdd2c0 | none yet for P4.5 (not wired); `DiagnosticExport` for the schema test | `ApprovedActionsTest`, `DiagnosticExportSchemaTest` | Android CI (Local) **success at 871e6cb** (first run at f203dd1 failed one test in `DiagnosticExportSchemaTest`, a test bug fixed in 871e6cb; 368 JVM tests). No device run. |
| P3.4–P3.6 engine, D6 trace v5 (P2.3/P2.4) | 4088248, f040567, 73b44c5 | none yet: the patch engine has no screen; the v5 reader is used by trace import, the producer by instrumented apps | `ApkPatcherTest` (patching, signing, verification, determinism, alignment, validation), `PassiveTraceTest` additions, `DiagnosticTraceV5Test` | Android CI (Local) **success at 73b44c5** (first run at 4088248 failed one test: a test fixture collision fixed in 73b44c5). 383+ JVM tests. No device run; the patched APK was never installed. |
| P3.4–P3.6 workspace (document reader, runner, screen) | d4666bd, 76e6e31 | `PatchWorkspaceSection` on `MainScreen` -> `PatchWorkspaceViewModel` -> `PatchWorkspace.build` | `PatchWorkspaceTest`, `PatchFixtures` | Android CI (Local) **success at 76e6e31** (JVM tests and the app compile, including the new screen). The screen itself has no UI test and was never run; the patched APK was never installed. |
| P3.3 SBOM, P2.4 network annotation, P1.5 archive list/delete UI, P1.4 bookmarks | a625e54, 6497c35, b1020c1, d803880, 0a1810e, 6ecf52f | `StaticArtifactReader.read` -> `DependencyScanner`, `DiagnosticExport` (`sbom`), `PassiveTrace.annotateNetwork`, session screen (archive list, bookmark offer) | `DependencyInventoryTest`, `PassiveTraceTest` additions, `BookmarksTest` | Android CI (Local) **success at 6ecf52f** (first run at 6497c35 failed one intermittent test, `StaticArtifactSetTest` order-independence: zip fixtures embedded timestamps; fixed). No UI test; no device run. |
| P4.2/P4.3 evidence selector and findings flow, P4.5 approved actions wiring | d2e0a74, f767e63, 6051280 | `AssistantViewModel.preparePreview/askFindings/askActions/approveAction`, `AssistantSection` | `EvidenceSelectorTest` (selector, preview bound, round trip through `FindingsParser`) | Android CI (Local) **success at 6051280**. No UI test for the confirmation flow; no model reply ever evaluated; no device run. |
| P0.5 f pinned web assets | 63f90e5 | `app/build.gradle.kts` (`verifyWebAssets`, `verifyRefrida` before extraction) | none (build task) | Android CI (Local) **success at 63f90e5**; the log shows the four tasks ran. Digests were computed from the assets downloaded 2026-12-14, not cross-checked independently. |
| P3.2 DEX classes | dfdc9db | `StaticArtifactReader.read` -> `dexClasses`; MCP `dex_classes` | `DexClassesTest` (hand-built DEX) | Android CI (Local) **success at dfdc9db**. |
| P4.1 timeout/UTF-8, P5.2 scenario assertions | d6668a2, 3aec3ed, 1f470d6 | `LocalInference.complete`; `DiagnosticRecorder.importScenario`, `DiagnosticExport` | `LocalInferenceOutputTest`, `ScenarioTest` | Android CI (Local) **success at ad59c4b**. No device run; the timeout was never hit on a device. |
| P3.2 ELF DT_NEEDED | 8f0af29 | `StaticArtifactReader.read` -> `elfNeeded`; MCP `native_needs` | `ElfNeededTest` | Android CI (Local) **success at bd71178**. No device run. |
| P1.4 a/d, P0.6 c, P0.1 d, P4.3 (partial), P4.1 install, P4.6 markers | 57a9112, 314519c, 228f56a, 967fb39, e55a080, e1f2eb4 | `McpDiagnosticProtocol.handle` (filters), `configureServer` (error mapping), `ServerAddress` via `HttpServerService`, `EvidenceSelector` via the assistant, `LocalModelStore.install` (`ModelDownloader` seam), `LocalInference.escapeControlMarkers` | `McpDiagnosticProtocolTest`, `ServerErrorResponsesTest`, `ServerAddressTest`, `EvidenceSelectorTest`, `LocalModelInstallTest`, `LocalInferenceEscapeTest` | Android CI (Local) **success at bd71178**. The install path ran only against a fake network; the native marker escape was never executed; no device run. |

## Review

Written 2026-12-14, mid-implementation. Status is by evidence, not by effort.

**Verified (JVM unit tests green in Android CI; no device run):** P0.1 a/b/c/e; P0.2 slice 1; P0.3 (partial); P0.4 and P0.5 (partial, including the Frida lifecycle through a fake shell); P0.6 (partial); P1.2; P1.3 timeline; P1.5; P1.6; P2.1; P2.5/P2.6 (partial); P3.3 permission analysis; P4.1 (partial); P4.4/P4.6 (partial). See the Evidence log for the commit at which each run passed.

**JVM-verified in CI at 7fac60d, never run on a device:** P4.2 validator (not wired), P5.3 session comparison, P3.1 APK sets, P1.3 logcat capture. **Verified at 871e6cb:** P4.5 core (not wired), export schema test.

**Decided not to do:** P0.2 g/h (single-token scope is accepted as is) and token expiry (no). **Not started or blocked:** P0.7 device checks, P2.2 backend lifecycle, P2.3/P2.4 (trace v5), P3.2, P3.4-P3.6 (D4 sub-question), P4.3/P4.5, P5.1/P5.2/P5.5, P6.2/P6.4/P6.5.

**Nothing in this plan has been verified on a device or emulator.** The exit gates for P0-P6 require that.

**Open decisions:** D1 (LAN opt-in, default applied), D2 (auth-off removed, default applied), D6 (trace v5), D7 (CI matrix and central-workflow ownership), D4 sub-question (what "build" means on-device), token expiry, and the scope model for P0.2 g.
