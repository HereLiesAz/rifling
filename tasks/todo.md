# Rifling implementation plan

Source: `docs/capability-audit.md` (historical baseline; unchanged). This is a cumulative work log. The original audit reconciliation and early P0–P6 plan below are dated historical snapshots, not a current statement that nothing has been built or tested. Prefer the latest dated follow-up sections and the current [capability status](../docs/capability-status.md). Pending CI and physical-device checks remain open until their actual results are recorded.

Rules (from the audit's completion protocol):
- One independently reviewable change per task. Security gates precede capability growth.
- A box is checked only with: commit, production caller, regression test, observed result.
- Pending CI or unexecuted device tests are not passes. Record evidence in the "Evidence" column of the log at the bottom, not in the audit.
- Paths: `J/` = `app/src/main/java/com/azzahid/jezail/`, `T/` = `app/src/test/java/com/azzahid/jezail/`.

## Historical reconciliation deltas against the original audit (2026-12-14)

- Audit P0.1 missed `BootReceiver.kt:11-13` (starts server on boot) and the bind: `HttpServer.kt:70-71` calls `embeddedServer(CIO, port)`, no host, so 0.0.0.0.
- New finding: `routes/frida.kt:114` writes an unvalidated `binaryName` into `pkill -f` / `killall` / `nohup` (`FridaManager.kt:17,120`). Shell injection and path traversal for any authenticated caller. Folded into P0.4.
- `AuthRoutesTest` exercises a copy of the plugin (`:64-90`), not the real `AuthPlugin`. Existing auth tests do not prove production behavior. Folded into P0.7.
- Audit text "local inference pending PR #2" is stale: PR #2 is merged (`LocalInference.kt`, `LocalModelAsset.kt`, `cpp/`). It has zero tests. P4.1 reworded accordingly.
- Web UI and Refrida are downloaded from `releases/latest` at build time (`app/build.gradle.kts:161-207`): unpinned, conflicts with P0.5, and the UI's token handling cannot be inspected from this repo.
- `android-ci.yml` runs JVM tests and only compiles the androidTest APK. No lint, release build, or device run. `ci-report@main` is unpinned.
- No fixture apps, APKs, `.so`, or Flutter artifacts exist. No `profileable` markers.

## Decisions recorded during the initial audit (all listed decisions have since been made)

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

## Historical P0–P6 execution plan (use later follow-ups for current status)

The original phase checklists are retained as the audit trail. Later implementation and verification records supersede earlier notes where they conflict.

## P0 — Secure privileged services

### P0.1 Local-only, explicit-start server (D1)
- [x] a. Remove `LaunchedEffect(isRooted)` auto-start (`MainActivity.kt:55-59`).
- [x] b. `BootReceiver.kt`: start only if new pref `serverStartOnBoot` (default false).
- [x] c. `HttpServer.buildServer(port, host)`; default `host = "127.0.0.1"`. Pref `exposeLan` (default false) + toggle on the Bridge screen (`BridgeScreen`).
- [x] d. (green in CI at bd71178) Notification and `ServerStatus.url` (`HttpServerService`) show the real bind address: the text is now built by the pure `ServerAddress` (device IP read only for an all-interfaces bind), covered by `ServerAddressTest`. The notification itself was never rendered on a device.
- [x] e. Tests: Preferences defaults; BootReceiver starts nothing by default; engine config host is loopback unless `exposeLan`.
- Done when: fresh install on a rooted device exposes nothing until the user starts it, and it listens on loopback only.
- **Status: a, b, c, e checked (unit tests green in CI at 45a8a38; see Evidence log). d (notification/status text) now has a test, green in CI at bd71178; device check pending (P0.7 c).** Earlier note: local Gradle cannot resolve `de.undercouch.download` (plugin portal not reachable from this container), so `ServerExposureTest` has not run. Boxes stay unchecked until CI (Android CI, Local) reports on this commit and a device check passes. Unverified API assumption: `EmbeddedServer.engineConfig.connectors` in Ktor 3.2.3.

### P0.2 Mandatory, scoped authentication (D2)
- **Slice 1 status (code written, NOT verified; CI + device pending):** a, b, c and part of d below. `AuthPlugin` is now `internal` and `AuthRoutesTest` installs the production plugin; `isEnabled()` is always true, stored `auth_enabled` is ignored (no migration needed), PIN provisioned at server/app start; bypass is the exact set {`/pair`, `/api/status`}, so Swagger/OpenAPI JSON need a token; constant-time compare; 5 failures lock pairing for 60 s; empty stored PIN never pairs. Also: `/pair` returns 429 while locked out; `SecurityException`/`IllegalAccessException` now map to 403 (f); cookie is `SameSite=Strict` (e, `Secure` not set: plain HTTP). Not done: token expiry, `/pair` session replacement semantics, g (scope to session/target), h.
- [x] a. Extract `AuthPlugin` into `Application.installAuth()` shared by production and tests; rewrite `AuthRoutesTest` against it.
- [x] b. Auth always on; first run generates PIN/token. Migrate stored `auth_enabled=false`.
- [x] c. Bypass narrowed from `startsWith` to exact `/pair` (GET/POST) and `/api/status`; decide swagger/json (default: require auth).
- [x] d. (green in CI at 467d246) `AuthManager`: PIN attempt throttling + lockout, `MessageDigest.isEqual`, token expiry, revocation; `/pair` no longer silently kills the existing session: **decided 2026-12-15, one token is shared by every paired client**; pairing again returns the existing token and only a PIN regeneration revokes it (`AuthManagerTest`). **Token expiry: decided no (2026-12-14).** Throttling, constant-time compare and revocation are done and verified (CI 871e6cb); `/pair` still replaces the stored token.
- [x] e. Cookie `SameSite=Strict` and `HttpOnly` (set at `/pair`). `Secure` does not apply: the server speaks plain HTTP on loopback or the LAN; there is no TLS to be secure about.
- [x] f. `SecurityException` and `IllegalAccessException` map to 403 (`configureServer`, pinned by `ServerErrorResponsesTest`, green in CI at bd71178).
- ~~g. Scope: route-level guard binding privileged routes (adb, frida, files, package, appdata, intent, certificate) to the active session id + target package. **Needs a read of `DiagnosticSession` and each route group first; split into one sub-PR per route group.**~~ **Decided not to do (2026-12-14): single-token scope is accepted as is.**
- ~~h. Model on `McpAccess`/`authorizeMcp` (`routes/mcp.kt:25-55`), already fail-closed.~~ **Decided not to do (2026-12-14): single-token scope is accepted as is.**
- Done when: every `/api` route returns 401 unauthenticated; wrong-target requests return 403; lockout verified.

### P0.3 CORS and origin/Host validation
- **Status (code written, JVM tests green in CI at 2ef8f39, no device run):** CORS plugin removed (the UI is same-origin; no cross-origin offered). `AuthPlugin` now first refuses any request whose `Origin` differs from `Host`, or whose `Host` is not an IP literal / `localhost` (DNS rebinding); the pairing cookie is `SameSite=Strict`. Not done: configurable allowed origins for a dev UI (a: partly, by removal), converting state-changing GETs to POST (c) — deferred because the build-time web UI / Refrida clients cannot be inspected and may call them with GET; `SameSite=Strict` mitigates cookie CSRF meanwhile. `ktor-server-cors` dependency left in `app/build.gradle.kts`. mDNS-style hostnames (`pixel.local`) are now refused as Host.
- [x] a. Replace `anyHost()` + `allowCredentials` (`HttpServer.kt:243-255`) with explicit configurable origins.
- [x] b. Plugin rejecting mismatched `Origin`/`Host` on all state-changing requests (DNS-rebinding guard).
- [x] c. (green in CI at 3d945e6) State-changing Frida lifecycle routes (`/api/frida/start|stop|install|update`) are now POST. **GET is kept on purpose:** the pinned web UI release (jezail_ui v1.0.5, checked by reading its compiled `main.dart.js`: `/frida/start|stop|install|update` are sent through the same GET helper as `/frida/status`) still calls them with GET, so removing GET would break its Frida controls. GET stays behind the token, the origin/Host guard and the SameSite=Strict cookie, and is audited. Remove GET when the UI is bumped. `AllRoutesRequireAuthTest` asserts both methods are registered.
- [x] d. (green in CI at 2ef8f39) Tests on the real `configureServer()`/`configureRouting()` (`AllRoutesRequireAuthTest`): foreign Origin and foreign preflight get 403 on every kind of request including the bypass paths, no response carries CORS allow headers. Rebinding Host is covered at function level by `OriginGuardTest` (the test client cannot reliably spoof `Host`).
- Risk: web UI on another origin (dev server) breaks; allowed origins must be configurable.

### P0.4 Frida listener, input validation, lifecycle
- **Status (code written, JVM tests green in CI at 2ef8f39, no device run):** new `FridaCommands` (allowlist for binary name, port 1024–65535, quoting, anchored process pattern); loopback listen unless LAN exposure is enabled (D1); `start` refuses when already running; `stop` polls, escalates to `-9`, and returns whether the server is really gone, the route returns 409 when it is not; routes validate `port`/`binaryName`; `HttpServerService` stops Frida on stop/destroy (off the main thread) and `MainViewModel.regeneratePin` stops it on revocation. A `ShellRunner` seam now lets `FridaManagerTest` drive the real lifecycle with a fake root shell (already-running refusal, integrity refusal before any launch, loopback vs LAN launch string, bad name/port reach no shell, stop polling/escalation/failure); written, NOT verified, green in CI at 2ef8f39. Not done: pid tracking (uses an anchored `pgrep/pkill -f` on the exact binary path instead), converting GET start/stop/install to POST, install path (`withRootFS`) tests.
- [x] a. `-l 127.0.0.1:$port` (`FridaManager.kt:100`); LAN only via D1 opt-in.
- [x] b. Validate port range; `binaryName` against `[A-Za-z0-9._-]+`; quote all shell args.
- [x] c. (green in CI at 467d246) Pid tracking: `FridaManager.trackedPid` is recorded after `start`; every candidate id (tracked, or proposed by `pgrep`) is confirmed through its `/proc/<pid>/cmdline` as started from exactly the install path before it is used; `stop` ends only confirmed ids with `kill <pid>` (then `kill -9 <pid>`), never by name; `pkill`/`killall` are gone from the Frida path; a recycled id owned by another program is not killed; after an app restart the server is found again the same way. `stop()` still polls and reports failure, the route returns 409. `FridaManagerTest`, `FridaCommandsTest`. `DeviceManager` has its own unrelated `pkill` (killing an app by name on request) and is not part of this.
- [x] d. `start()` refuses if already running.
- [x] e. (green in CI at 3d945e6) `FridaManager.stop()` runs through `FridaManager.stopInBackground()` from `HttpServerService.stopHttpServer`/`onDestroy`, and now from `AuthManager.regeneratePin()` itself via `AuthManager.onRevoked` (previously only the main screen's view model did, so any other caller revoked without ending Frida).
- [x] f. Extract command construction to a pure function.
- [x] g. (green in CI at 3d945e6) Tests: loopback bind asserted, injection rejected, stop failure reported (earlier); cleanup on revocation (`AuthManagerTest`: the hook runs once, after the token is cleared, and never on pairing) and the background stop (`FridaManagerTest`: off-thread, failure never reaches the caller, default runs the real stop through the shell). Not covered: the service's `onDestroy` calling it (an Android lifecycle callback).
- Risk: Wi-Fi Frida (`-H device:27042`) and the Refrida UI break; document `adb forward`.

### P0.5 Frida integrity (D3)
- **Status (code written, JVM tests green in CI at 2ef8f39, no device run):** `FridaPin` pins 17.31.1 for arm64 and x86_64 (archive and extracted-binary SHA-256, computed 2026-12-14 from the downloaded official assets; xz integrity checked; NOT cross-checked against an independent source). Install downloads with an 80 MiB cap, verifies the archive, extracts, verifies the binary, and only then writes to the device; `start` re-verifies the installed binary with `sha256sum` and refuses anything else (existing installs of other versions must be reinstalled); `/update` reinstalls the pin; `latestVersion` reports the pin with no network call. Also fixes an ABI bug: `x86_64` devices matched `x86` first. Devices on other ABIs (arm32, x86) are now refused. Not done: install location (`/data/local/tmp`) review (d); pinning the build-time web UI/Refrida downloads (f).
- [x] a. (D3: pin) Bundled resource: pinned version **17.31.1** + SHA-256 per supported ABI (arm64-v8a, x86_64). Digests computed from the downloaded assets and NOT cross-checked against an independent source (the release page did not list digests when queried). Document that the host `frida` client must match the pinned server's major version.
- [x] b. `verifyDigest(file, expected)`; verify the xz before `withRootFS` copy; throw on mismatch; write nothing.
- [x] c. Size cap in `NetworkUtils.downloadFile`; refuse any version other than the pinned one; `/update` and `/info` `latestVersion` no longer track "latest" (updates ship as a new pin in an app release).
- [x] d. (green in CI at 467d246) `start` now runs `chmod 700` on `/data/local/tmp/.jezail` and `/data/local/tmp/.jezail/frida` before verifying and launching (best effort: a failure leaves the SHA-256 check as the control). The location itself is unchanged (moving it would orphan existing installs). Never run on a device; whether another shell-user process can still reach the directory depends on the ROM.
- [x] e. Re-verify an existing install before start.
- [x] f. (CI log at 63f90e5 shows `:app:downloadWebAssets`, `:app:verifyWebAssets`, `:app:downloadRefrida`, `:app:verifyRefrida` run in a successful build; a wrong digest was never tried, so the failure path is untested) `app/build.gradle.kts` now downloads jezail_ui v1.0.5 and refrida v1.0.0 by exact tag and a `Verify` task fails the build unless the SHA-256 matches (digests computed 2026-12-14 from the downloaded assets; not cross-checked independently; the assets were extracted and looked sane, nothing more). Original text: Pin web UI + Refrida build-time downloads (`app/build.gradle.kts:161-207`) by tag + checksum.
- [x] g. Tests: mismatch rejected without writing; non-pinned version refused; ABI-to-digest table complete for every supported ABI.

### P0.6 Redacted audit log
- **Status (code written, JVM tests green in CI at 2ef8f39, no device run):** `AuditLog` (JSON lines in `filesDir/audit.log`, 256 KiB bound, drops oldest half; sensitive keys dropped, bearer/token/PIN/UUID-shaped text redacted, control characters stripped, values capped) behind a never-throwing `Audit` facade. Emitted from `AuthPlugin` (denied-origin, denied-auth, and allowed for state-changing calls + Frida start/stop/install/update GETs; plain reads are not logged to keep the bound meaningful), `AuthManager` (denied-wrong-pin, lockout, granted, revoke), `FridaManager` (start/stop/install/update), `HttpServerService` (start/stop). 500 responses no longer carry exception type/message/stack. Not done: any UI/API to read or export the log; retention setting; audit of `/pair` HTTP attempts beyond `AuthManager` outcomes; the MCP token is not logged (never passed in).
- [x] a. `AuditLog`: append-only, bounded, JSON lines, app-private storage; redactor for tokens, PINs, `Authorization`, `Cookie`.
- [x] b. Emit from `AuthPlugin` (allow/deny, method, path, peer), `AuthManager` (pair, failure, revoke), `FridaManager` (start/stop/install + digest result), `HttpServerService` lifecycle. `/api` and `/pair` only; never MCP bearer token.
- [x] c. (green in CI at bd71178) Stop returning stack traces/exception detail to clients (`HttpServer.kt` `Throwable` handler returns a fixed body). `ServerErrorResponsesTest` drives the real `configureServer()` (android `Log` mocked) and asserts no exception type, message or frame text in the 500 body. 400/409/403 handlers still echo their own exception message by design; handlers must not put sensitive values in those messages.
- [x] d. Tests: token never appears; deny/allow/revoke events present; bounding.

### P0.7 Regression suite + gate
- [ ] a. Real-server tests (injectable SDK check or Robolectric): defaults, unauth on every route group, origin/Host, target boundary, integrity failure, lifecycle cleanup. **Partly done (green in CI at 2ef8f39; the first run failed on a test bug, fixed):** `AllRoutesRequireAuthTest` registers the real `configureServer()` + `configureRouting()` (asset context stubbed by reflection, `Log` mocked), enumerates every registered method+path from the router and asserts each is refused without a token except the exact bypass paths; plus look-alike path cases. `ServerErrorResponsesTest` drives the real `configureServer()` for error mapping. Origin/Host is covered by `OriginGuardTest`. New `FridaServerIntegrationTest` drives an authenticated `/api/frida/start` request through the production `configureServer()` + `configureRouting()` + `AuthPlugin`, verifies the installed-binary digest failure becomes HTTP 403, and asserts no chmod/launch command ran. The same test exercises the shutdown helper used by both explicit server stop and `onDestroy`, proving Frida cleanup runs on a worker thread. CI pending. Target-boundary scoping remains intentionally deferred under the accepted single-token authorization decision.
- [x] b. (green in CI at 2ef8f39) Prefs migration for stored `auth_enabled=false`: no code reads the key, so the migration is "ignore it"; `NoAuthOffSwitchTest` is a source guard that fails if any file references an auth switch again, and `AllRoutesRequireAuthTest` shows no route is open. Not a preferences fixture: there is nothing to migrate.
- [ ] c. Device check on a rooted device: nothing exposed at boot; `nmap`/`ss` shows loopback only; shutdown closes Frida. **Manual; record honestly if not run.** **Partial, from owner screenshots 2026-12-15 12:19-12:22 on a rooted device (build not identified, no `ss`/`nmap` output): before root was granted the main screen showed HTTP server stopped, ADB stopped and "Root access required to control services"; Security showed "Local only", Start at boot on (a user setting; the default is off) and a pairing PIN; after root, ADB showed running on port 5555 while the HTTP server stayed stopped. The patch workspace, process diagnostics, logcat opt-in and assistant sections render. Not checked: listening sockets, behaviour at boot, Frida shutdown. Finding: ADB over TCP (`service.adb.tcp.port`) is not governed by the Local-only setting; adbd listens on every interface and relies on its own key authorization, and the screen does not say so.**
- **Gate:** no privileged service usable without explicit authorization; negative tests green.

---

## P1 — Unified recording and evidence (after P0 gate)

### P1.1 Contract inventory
- [x] Contract table in `docs/native-diagnostics.md`: time origins (session `elapsedMillis` vs trace `elapsedNanos`), stack types, provenance per list. No code.

### P1.2 Session identity, provenance, coverage
- **Status (code written, JVM tests green in CI at 2ef8f39, no device run):** `DiagnosticSession.sessionId` (nullable, random UUID assigned at start; old checkpoints read with null; checkpoint schema unchanged at 1, no trace-format change); `DiagnosticCoverage` derives COLLECTED/IMPORTED/UNAVAILABLE per source at export time; export assembly extracted to pure `DiagnosticExport.toJson` (also P1.7a) and now includes `coverage`; MCP `report_id` uses `sessionId` with the old composite as fallback. Not done: per-event provenance, correlation identifiers, enriching coverage with enabled-vs-attempted backends (P2.1).
- [x] a. `DiagnosticSession`: nullable `sessionId`, `schemaVersion` (assign in `beginRequested`, `DiagnosticRecorder.kt:260`).
- [x] b. `DiagnosticEvidence.kt`: `EvidenceSource`, `EvidenceStatus {COLLECTED, IMPORTED, UNAVAILABLE}`, derived `DiagnosticCoverage` (computed at export, not stored).
- [x] c. MCP `reportId` uses `sessionId`, falls back to the old composite (`McpDiagnosticProtocol.kt:166`).
- [x] d. Checkpoint compat: `DiagnosticCheckpointStore.kt:72` requires `schemaVersion == 1`. Add only nullable fields, or accept `1..2`.
- [x] e. Do NOT add session metadata to `DiagnosticTraceReport` (reader rejects unknown fields).
- [x] f. Tests: id uniqueness/persistence; coverage derivation; old checkpoint still reads.

### P1.6 Redaction (before P1.3 logcat and P2.3; now the primary control for logcat message text)
- **Status (code written, JVM tests green in CI at 2ef8f39, no device run):** `TextRedactor` (built-in detectors for bearer values, JWTs, sensitive `key=value` pairs, e-mail; FREE_TEXT mode also replaces 40+ char opaque runs, SYMBOL mode does not so long mangled symbols survive; operator regexes from `Preferences.redactionPatterns`, invalid/over-long skipped) and `DiagnosticRedaction` (process names, folded-profile labels with duplicate-stack re-merge so the profile still validates). Applied to the checkpoint file and to exports; the in-memory session stays raw. Export carries a `redaction` object (policy id, custom pattern count, replacements). Trace symbols and static symbols are deliberately NOT rewritten (native matching needs exact names); documented in `DiagnosticRedaction`. Not done: UI to edit patterns (preference only), redaction of `staticMapping`/trace symbol names, per-field policy.
- [x] a. `DiagnosticRedaction` pure policy: denylist regexes, hash-or-drop for symbols, profile labels, process names. Policy in Preferences.
- [x] b. Apply in `publish` before `queueCheckpoint` (`:153`) and in the export transform (`:481-493`); record policy id + counts in export.
- [x] c. Re-merge duplicate folded stacks after label redaction (`DiagnosticFoldedProfile.validate` needs distinct stacks).
- [x] d. Define scope: trace symbols vs static symbols (redaction breaks `DiagnosticNativeMatch` exact-name matching).
- [x] e. Tests: ordering; duplicate merge; checkpoint and export both redacted; old checkpoint compat.

### P1.3 Unified timeline (D5: full logcat)
- [x] a. `DiagnosticTimeline.build(session)`: `TimelineEntry(source, status, elapsedMillis?, refIndex, kind)`. Unaligned trace events flagged, never fabricated. Folded profile as session-level summary entry only (no timestamps).
- [ ] b. (code written, JVM tests green in CI at 2ef8f39, no device run) `LogcatEntry`/`LogcatParser`/`LogcatCollector` and the recorder loop (opt-in, root, target PIDs only, `logcat -d -v threadtime -v epoch` polled per sample, de-duplicated, bounded), redaction in checkpoint/archive/export, timeline + coverage + capability + MCP `logcat` section + UI opt-in; `LogcatTest`. NOT device-tested; format and rotation behaviour on real devices unverified. Original item text: `LogcatObservation` with message text: scoped to the target pid/package only, bounded (entries and bytes), explicit opt-in like `captureUi`, root/READ_LOGS authorization check. Passes through P1.6 redaction before checkpoint, export and MCP exposure. Recorder coroutine beside the sampler (`DiagnosticRecorder.kt:270-307`).
- [x] b2. (documentation complete 2026-12-28) `native-diagnostics.md` and `compatibility.md` distinguish Rifling's opt-in, root-gated target logcat collector from imported cooperating-app traces; `trace-format.md` continues to reject log-message fields. Device behavior remains unverified under P1.3b.
- [x] c. MCP section `timeline` (additive).
- [x] d. Tests: ordering with ties; unaligned events; profile-only session; logcat bounds; secrets in log text redacted in checkpoint, export and MCP search.

### P1.5 Session archives
- **Status (code written, JVM tests green in CI at 2ef8f39, no device run):** `DiagnosticArchiveStore` (one file per session id, `index.json` with SHA-256 + size per file, integrity-checked load, explicit delete, retention by count and age, corrupt index preserved and rebuilt, ids restricted to canonical UUIDs) with `DiagnosticArchiveStoreTest`. Production caller: a redacted copy is archived after each successful export (`DiagnosticRecorder.archiveQuietly`, retention `Preferences.archiveRetentionCount`, default 20). Since: the session screen lists the newest 5 archived sessions with a delete action (`DiagnosticRecorder.archived/deleteArchived`, audited; green in CI at 2ef8f39, no UI test). Not done: UI to open an archived session, archive-on-stop (only on export), age-based retention setting, quota near 32 MiB beyond the per-session cap, the `exportedSnapshot()` single-session assumption.
- [x] a. `DiagnosticArchiveStore`: directory under `noBackupFilesDir`, one `AtomicFile` per sessionId, index with SHA-256 + size; reuse `DiagnosticCheckpoint.validate`.
- [x] b. Retention prefs (count/age); delete actions in `DiagnosticRecorder` and `DiagnosticSessionViewModel`. Checkpoint stays the live recovery path. **Since (green in CI at 2ef8f39 for the parser; no UI test):** the session screen has an "Archived sessions to keep" field and an "Apply retention limit" action (`ArchiveRetentionInput`, 0 to 200; `DiagnosticRecorder.setArchiveRetention` stores it, deletes the surplus now and audits the count; `ArchiveRetentionInputTest`). Age-based retention (code written, green in CI at e563372): `Preferences.archiveMaxAgeDays` (0 = never, up to 3650), a second field on the session screen, applied immediately and at every archive (`ArchiveRetentionInput.parseDays/ageMillis` tested; the store's age pruning was already tested in `DiagnosticArchiveStoreTest`).
- [x] c. (green in CI at 3d945e6) `exportedSnapshot()` still gates the current report. Archived sessions are now readable over MCP through `rifling_archive_list` and an archived id as `report_id` (page and search only; `DiagnosticRecorder.archivedEntries/loadArchivedSession`; integrity-checked, redacted copies, completed sessions only; `McpDiagnosticProtocolTest`; `docs/mcp.md`).
- [x] d. Tests: index corruption; fingerprint mismatch; eviction; delete while active; 32 MiB quota.

### P1.4 Search, filters, bookmarks, comparison
- [x] a. MCP `rifling_report_search`: optional `source`, `from_ms`, `to_ms` (additive; AND; rows lacking the field never match; page tool rejects them; `docs/mcp.md`). JVM tests green in CI at bd71178; no device run.
- [ ] b. (UI instrumentation added 2026-12-28; CI pending) `DiagnosticBookmark` + `DiagnosticSession.withBookmark` (max 32, label 1-80 printable chars, non-decreasing time), `DiagnosticRecorder.addBookmark`, a label field and offer while recording, redaction of labels, MCP `bookmarks` section, checkpoint validation, `BookmarksTest`. `ScreensTest.recordingBookmarkFieldSubmitsTheLabelAndClearsAfterward` now enters a label and verifies the production screen callback. Original item text: `DiagnosticBookmark(elapsedMillis, label)` nullable bounded list; labels length-limited/redacted.
- [x] c. `DiagnosticSessionComparison.compare(a, b)` over summary stats, coverage, per-site profiles (needs P1.5).
- [x] d. Tests: filter combinations (`McpDiagnosticProtocolTest`, green at bd71178); bookmark limits (`BookmarksTest`); differing coverage (`DiagnosticSessionComparisonTest`).

### P1.7 Tests + gate
- **Status (implementation and regression coverage added 2026-12-28; current CI pending):** export assembly is pure (`DiagnosticExport.toJson`, a); `DiagnosticTestFixtures.session` supplies deterministic identity/origins; the production recorder and foreground service now share an Android-free lifecycle authority for start admission, successful foreground promotion, sampler generation, explicit stop, natural completion, service destruction and restore. The production restore orchestration is shared with JVM fake-store tests; `DiagnosticCheckpointStoreTest` separately exercises real Android `AtomicFile` persistence/corruption/recovery. The remaining gate is the reproducible fixture run on a physical device.
- [x] a. Extract export assembly (`DiagnosticRecorder.kt:480-493`) to pure `DiagnosticExport.toJson(session)`.
- [ ] b. (partly; updated 2026-12-29) Recorder start/stop/restore admission is testable on the JVM: `RecorderRules`/`RecorderFlags` hold the start gate, export-serving gate, modify-while-stopped gate and capture refusals, used by `DiagnosticRecorder`; `RecorderRulesTest` covers all 2^11 start-gate flag combinations. `DiagnosticTestFixtures.session` supplies deterministic shared session identity/origins. Restore orchestration has JVM fake-store tests and Android instrumentation against the real `AtomicFile` store, including corruption preservation and successful retry. Still open: instrumentation of the actual recorder/sampling lifecycle loop end-to-end.
- [ ] c. Tests: cross-source ordering, interrupted recovery, missing evidence, filtering, export parse-back. Ordering, missing evidence, filtering and parse-back are covered. Interrupted recovery is covered at the checkpoint level by `CheckpointRecoveryTest` and through production restore orchestration with a real Android `AtomicFile` store, including corruption preservation and retry. Still open: recovery through the full `DiagnosticRecorder` service lifecycle.
- **Gate:** fixture produces a reproducible searchable session; export distinguishes collected/imported/unavailable.

---

## P2 — Authorized diagnostics and profiling (after P0, P1)

- **P2.1 status (updated 2026-12-29; CI pending):** `DiagnosticCapabilities.resolve` (pure; per-backend AVAILABLE/UNSUPPORTED/UNKNOWN with a reason from SDK, ABIs, build kind, accessibility, notifications, root) is stored on the session at start and exported. The Review tab now shows the captured capability snapshot, backend status/reason, SDK, ABI and target build; `RecordEvidenceTest` covers supported and unsupported cases. Simpleperf's post-admission executable failure now has its own stable `SIMPLEPERF_EXECUTABLE_UNAVAILABLE` refusal code, distinct from missing root, and the operator message no longer incorrectly suggests root is missing. Still open: typed results for other silent capability refusals, Perfetto presence probing and root detection beyond the cached libsu shell.
- [x] P2.1 `DiagnosticCapabilityReport` + resolver: build kind, `SDK_INT`, ABIs, accessibility, notifications, root, Simpleperf/Perfetto, Frida state. Per-backend `AVAILABLE|UNSUPPORTED|UNKNOWN` + reason; snapshot stored at start. Frida not selectable until P0.4/P0.5. Pure matrix test. **Done, stale checkbox corrected 2026-12-27:** `DiagnosticCapabilities.kt` (`DiagnosticBackend` enum, `BackendCapability`, `DiagnosticCapabilityReport`, the resolver matching every clause above), stored on the session (`DiagnosticSession.capabilities`) and covered by its own matrix test.
- [x] P2.2 `DiagnosticBackend` (`prepare`, `isReady`, `cancel`, `cleanup`); adapt current sampler; `serviceDestroyed` (`:319`) calls `cleanup`. Fake-backend lifecycle tests. **Added 2026-12-27:** `DiagnosticBackend` interface, with the sampler wrapped as a thin adapter over its existing methods (no behavior change — `cleanup()` still just calls the existing `stop()`); `serviceDestroyed` now calls `backend.cleanup()`. `DiagnosticBackendTest` (fake backend, lifecycle ordering). Deliberately NOT done: restructuring the sampler's own internals (`beginRequested`'s inline wiring of the capture/logcat/recording job) to actually live inside the backend rather than being wrapped from outside — that would be a real behavior change to the live-recording control flow, and I'm not rewriting it without a device to verify against.
- **P2.2 status (implementation and tests added; current CI pending):** the recording loop remains extracted as `SamplingLoop` over `SamplingEnvironment`; `SamplingLoopTest` covers interval sampling, process observations, prerequisite loss, target changes, cancellation boundaries and no post-end pause. `RecorderLifecycle` now governs the production foreground-service promotion, recording generation, stop, service destruction and restore transitions, with stale sampler writes refused. `DiagnosticBackend` remains the lifecycle seam for the in-app sampler; live Simpleperf is now wired through a separate, explicit root-gated capture job, while live Perfetto remains unimplemented.
- **P2.3 + P2.4 status (code written, JVM tests green in CI at 2ef8f39, no device run):** trace schema v5 (D6 decided yes): reader accepts `correlationId`, opt-in `argumentDigests`/`returnDigest` (16 lowercase hex, at most 16, count must match `argumentCount`, no digest for VOID) and report-level `valuesObserved` (digests refused without it; all v5 fields refused before v5); versions 1-4 unchanged; checkpoint range 1..5. Producer: `start(context, captureStacks, observeValues)`, `observeValues(site, Object[], op)`, `correlated(id, block)`; document version is 5 only when digests or ids were recorded, else 2/3 as before. Analysis: `correlationGroups` (export, MCP `correlation_groups`). `trace-format.md` and `passive-instrumentation.md` updated, including that older Rifling builds reject v5. Tests: `PassiveTraceTest` additions, `DiagnosticTraceV5Test`. Since: `annotateNetwork(status, bytes)` populates `httpStatus`/`bytesTransferred` inside an observed NETWORK operation (tests added, green in CI at 2ef8f39). Producer helpers for the other categories: requested by the owner after first being left out; added as named `Site` factories (`Site.intent/broadcast/service/file/database/network`) over the generic `observe` API, which already recorded every category (`everyCategoryIsObservableThroughTheGenericApi`, green at 2ef8f39); `namedSiteFactoriesCarryTheirCategoryAndValidateLikeTheConstructor` (green in CI at 3d945e6). Not done: UI display of groups, an end-to-end fixture app, androidTest import of a v5 document.
- [ ] P2.3 + P2.4 (one schema bump, D6) — trace v5: optional per-event `argumentDigests`, `returnDigest`, `correlationId`; separate `ValueObserver` opt-in; new `PassiveTrace.start` overload (keep existing); category helpers (`observeNetwork`, ...). Keep v1–4 accepted; update checkpoint range (`DiagnosticCheckpointStore.kt:128`); carve out the "no raw values" statements in `trace-format.md`/`passive-instrumentation.md`. Requires P1.6. Label correlation "temporal proximity, not causality". **Stale checkbox corrected 2026-12-27:** the status paragraph above already says this schema bump is done; **UI display of groups added 2026-12-27:** a new filterable "Related events" section on the Record screen lists each correlation group (id, event count, categories, span), where previously only a count appeared (`RecordEvidence.traceCorrelations`, `RecordEvidenceTest`). Still not done, as the status paragraph above already said: an end-to-end fixture app and an androidTest import of a real v5 document (both need P5.1).
- **P2.5 status (code written, JVM tests green in CI at 2ef8f39, no device run):** `DiagnosticProfileLabels.resolve` maps hotspot labels through an imported `StaticNameMapping` at export time (`foldedProfileResolvedHotspots`: exact matches only, ambiguity listed not chosen, stored labels stay raw). Since (green in CI at 2ef8f39): operator-claimed build identity (`DiagnosticFoldedProfile.claimedBuildSha256`, `DiagnosticSession.withProfileBuildClaim`, `ProfileBuildClaim.check` -> export `profileBuildCheck`, `DiagnosticRecorder.claimProfileBuild`, session-screen field; `ProfileBuildClaimTest`, `docs/native-diagnostics.md`). Agreement is two operator claims agreeing, labelled as such. Not done: rooted physical-device verification of live capture and native Dart symbol handling.
- [x] P2.5 Profile import: optional operator-claimed `buildSha256`, match check vs `staticArtifact.sha256` (claim-only); apply `StaticNameMapping` at analysis time, stored labels stay raw. Live capture = `DiagnosticBackend` behind P2.1. **Live capture started 2026-12-28, per explicit instruction:** `SimpleperfBackend`/`SimpleperfCommands` orchestrate `simpleperf record` against a target pid behind `DiagnosticBackend`, with every shell command built as a tested, bounded, escaped string (10 JVM tests, fake-shell driven). Deliberately stops at raw `perf.data` bytes: converting that into the folded-stack format this project already parses needs simpleperf's own Python tooling or a protobuf decoder, and I won't risk showing fabricated-looking profiling data from a conversion I can't verify without a real device. Still not done: that conversion, resolving the real on-device binary path/ABI, wiring into `DiagnosticRecorder`, and using the real `libsu` shell instead of a fake. **Live capture completed 2026-12-28:** the conversion I'd stopped short of is done -- `SimpleperfBackend.captureFoldedProfile()` runs `record()`, then simpleperf's own `report-sample --protobuf`, pulls the result back as base64 and decodes it with a new `SimpleperfReportSample`, a from-scratch protobuf decoder of simpleperf's real, documented `cmd_report_sample.proto` wire format. Every byte-level and algorithmic detail (file framing, which frames are kept, that the leaf frame is deliberately excluded) was verified by fetching AOSP's actual current source directly (the .proto schema and the real `stackcollapse.py`/`simpleperf_report_lib.py`), not guessed or recalled. 28 JVM tests total (`SimpleperfReportSampleTest` added, hand-encoding real protobuf fixtures since there's no `protoc` here; `SimpleperfBackendTest` extended with a full end-to-end round-trip through the real `DiagnosticFoldedProfileReader`). Production integration now uses the real libsu root shell and checks `/system/bin/simpleperf` at runtime; only physical-device verification of the path and captured output remains open.
- **P2.6 status (code written, JVM tests green in CI at 2ef8f39, no device run):** `DiagnosticFlameGraph.build` (path-merged tree, recursion-safe, sample units) and `DiagnosticTrends.memory` (virtual-size trend with explicit gaps) are derived into the export as `flameGraph` / `memoryTrend`, with `DiagnosticProfilingTest`. Since (code written, green in CI at e563372): a text outline of the flame graph on the session screen (`FlameGraphText.lines`: indented by depth, heaviest first, share of root, bounded depth/children/lines, omissions stated; `FlameGraphTextTest`; toggled by "Show flame-graph outline"). It is an outline, not a drawn flame graph. Not done: a drawn flame graph, allocation / contention / ANR (need new importers), RSS/PSS data.
- [ ] P2.6 `DiagnosticFlameGraph.build` (tree merge, handles recursion); `DiagnosticTrends.memory` labelled "virtual size" (VSZ, not RSS); UI composable. Allocation/contention/ANR need new importers — separate later tasks. **UI composable added 2026-12-27:** `FlameGraphBounds.prune` (bounded tree, remainder folding, `FlameGraphBoundsTest`) and `FlameGraphView` (a drawn, nested, proportionally-widthed Compose view, shaded by depth) on the Record evidence screen, alongside the existing text outline. `ScreensTest.reviewDrawsTheBoundedFlameGraphFrames` now drives a real profile through `RecordEvidence`'s view model input and asserts the frame labels render; CI pending. Device/desktop visual verification remains open.
- [ ] P2.7 Fixture module(s): debuggable, profileable release, ordinary release, instrumented with `PassiveTrace`; androidTests; typed "unsupported" results. **Updated 2026-12-28:** `:fixture-app` has debug/release/profileableRelease/obfuscatedRelease variants. `PassiveTraceFixtureTest` runs only on the debuggable variant and verifies a version-2 report without raw return values. `FixtureBuildKindTest` checks the installed package's actual debuggable and profileable-by-shell flags against each Gradle variant. Android CI runs the four fixture instrumentation variants on API 34 and debug instrumentation across API 24/29/31/34/36. CI execution pending. Typed unsupported states now exist in the shared capability matrix (`Availability.UNSUPPORTED`) and the recorder admission/probe boundaries (`CaptureRefusalCode`), with `DiagnosticCapabilitiesTest` and `RecorderRulesTest` coverage. This part is implemented; the P2.7 gate remains open until the fixture instrumentation and Android CI results are observed.
- **Gate:** fixture tests show observations, attribution, authorization boundary, cleanup.

## P3 — Static analysis and build workspace (after P0)

- **P3.1 status (code written, JVM tests green in CI at 2ef8f39, no device run):** `StaticArtifactSet` (per-artifact name/role/digest/inventory, order-independent combined digest, validation), `InstalledApkPaths` (strict `pm path` validation), `DiagnosticRecorder.importInstalledApkSet` (root `cp` of the recorded package's installed APKs into private scratch, package check on base, deleted after), UI offer in the session section, MCP section `apk_artifacts`, coverage and checkpoint validation, `StaticArtifactSetTest`. Not done: operator-supplied split documents (only installed packages), cross-artifact comparison, DEX/ELF depth (P3.2), per-artifact `BuildFingerprint`, device test of the root copy.
- [x] P3.1 `ArtifactSet(artifacts: [ArtifactEntry(name, role BASE|SPLIT, sha256, inventory)])`; `importApkSet`; feed `MyPackageManager.getApkPaths` into it; per-artifact key (paths collide on `AndroidManifest.xml`/`classes.dex`, `BuildComparison.kt:18`); size budget per artifact + total; checkpoint-compatible. Tests: duplicate paths, mismatched `split=`, malformed zips. **Stale checkbox corrected 2026-12-27:** the status note above already describes the engine and its tests (including the refused-set cases this line asks for, `StaticArtifactSetTest`) as done; its own remaining gaps (operator-supplied split documents, cross-artifact comparison, per-artifact `BuildFingerprint`, a device test) are already listed there.
- **P3.2 status (partial, code written, green in CI at 2ef8f39):** `StaticArtifactReader.dexClasses` reads DEX class definitions (class and superclass names, access flags, static/instance field and direct/virtual method counts from the class data header; at most 2048 classes; non-identifier names skipped) onto `StaticArtifactInventory.dexClasses`, MCP section `dex_classes`, checkpoint validation, `DexClassesTest` with a hand-built DEX. ELF `DT_NEEDED` per native library (`elfNeeded`, `NativeLibraryNeeds`, MCP `native_needs`, `ElfNeededTest`; green in CI at 2ef8f39). Mapping-to-APK association check (green in CI at 2ef8f39): `MappingAssociation.check` counts the APK's DEX class names that appear as obfuscated names in the supplied mapping (export `mappingAssociation`; statuses NO_DEX_CLASSES, OVERLAPS_DEX_CLASSES, NO_OVERLAP; a cut-off class list weakens a no-overlap result; overlap is plausibility, never identity), `MappingAssociationTest`. ELF imports (green in CI at 2ef8f39): `StaticArtifactReader.elfImports` lists undefined global/weak `.dynsym` names (sorted, distinct, first 256) on `NativeLibraryNeeds.imports`, in MCP `native_needs` and checkpoint validation; `ElfImportsTest`. Names only: nothing resolves an import to a library or says it is called. Method prototypes (code written, green in CI at e563372): `StaticArtifactReader.dexMethodRefs` reads `method_ids` + `proto_ids` + parameter type lists into `DexMethodRef` (owner, name, readable return and parameter types, at most 2048 references, at most 16 parameters), on `StaticArtifactInventory.dexMethods`, MCP `dex_methods`, checkpoint validation; `DexMethodRefsTest` with a hand-built DEX. References, not definitions. Line-aware retrace (code written, green in CI at e563372): the mapping reader keeps method lines with their obfuscated and original line ranges (`StaticNameMapping.methodLines`, at most 8192); `MappingRetracer.retrace/retraceSymbol` returns every fitting original frame in mapping order (range offset, single-line originals, inlined frames naming their declaring class, no nearest-line guess); `DiagnosticRetrace` retraces trace entry/exception stack frames into the export's `retracedFrames` (at most 512 rows, only frames the mapping knows); `MappingRetracerTest`. The mapping is operator-supplied, so a retrace shows what the mapping says, not that it belongs to the build (see `mappingAssociation`). ELF exports (code written, green in CI at 9511a52): `StaticArtifactReader.elfExports` lists defined global/weak function and object names from `.dynsym` (sorted, distinct, first 256) on `NativeLibraryNeeds.exports` next to imports (`ElfImportsTest`). Static call graph (code written, green in CI at 9511a52): `StaticArtifactReader.dexCallEdges` walks every method's instruction stream with exact opcode widths and switch/array payload sizes and records `invoke-*` caller/callee counts (`StaticArtifactInventory.dexCalls`, MCP `dex_calls`, at most 4096 distinct edges, stops a method's scan at an unknown opcode; `DexCallEdgesTest` with a hand-built DEX). Names the instruction's callee, not the run-time target. Nothing left in P3.2 except what needs a real build to check.
- [x] P3.2 DEX class-def/proto reader (`DexIndex`), ELF `DT_NEEDED`/imports, line-aware retrace, mapping-to-APK association check. **Stale checkbox corrected 2026-12-27:** the status paragraph directly above this line already says "nothing left in P3.2 except what needs a real build to check"; only the checkbox was never flipped.
- **P3.3 status (permission analysis written, JVM tests green in CI at 2ef8f39, no device run):** `PermissionAnalyzer` splits declared permissions into documented runtime ("dangerous") permissions by group and unclassified names, for baseline and candidate, in the export as `permissionAnalysis` (basis stated: API 36 list bundled with Rifling; declared, not granted; unlisted is not assumed normal). Not done: dependency graph, SBOM, vulnerability reporting, protection levels beyond runtime. **Dependencies and SBOM (code written, green in CI at 2ef8f39):** `DependencyScanner` reads declared libraries from `META-INF/maven/*/*/pom.properties` and `META-INF/*.version` (bounded, validated, sorted) onto `StaticArtifactInventory.dependencies`; `SbomExporter` emits CycloneDX 1.5 JSON (`sbom` in the export; purl only for Maven coordinates; limits stated in metadata). `DependencyInventoryTest`. Not done: a dependency graph, vulnerability reporting (needs a sourced advisory feed; none is bundled and none is guessed). **APK-set SBOM (green in CI at 2ef8f39):** `StaticArtifactSet.mergedDependencies/mergedNativeLibraries` feed one merged CycloneDX `sbom` for an APK set, labelled with the set scope and combined digest and never replacing a single-artifact SBOM (`ApkSetSbomTest`).
- [x] P3.3 `DependencyInventory`, permission protection-level classification, `SbomExporter` (CycloneDX), advisory data bundled and versioned (no network). **Advisory mechanism added 2026-12-27:** `DependencyAdvisories` (exact Maven coordinate, exact version string matching only, no semver range comparison) wired into the export as `dependencyAdvisories`, next to `sbom`/`permissionAnalysis` (`DependencyAdvisoryTest`). Its bundled dataset (`entries`) is deliberately empty: this project will not assert a dependency's known-affected versions from an unsourced guess. Still open: sourcing and populating real advisory data from an authoritative feed (OSV.dev or NVD, dated snapshot) — a content-curation task, not a code one. **Dataset populated 2026-12-28:** fetched https://api.osv.dev/v1/vulns/ directly (not recalled) for every coordinate this project actually pins (`gradle/libs.versions.toml`); only `com.google.code.gson:gson` had any advisory on OSV at all (GHSA-4jrv-ppp4-jm57 / CVE-2022-25647, fixed 2.8.9), now bundled with its exact `affected[].versions` list copied verbatim from the API response. The pinned gson version (2.13.1) is well past the fix and does not match. Every other pinned coordinate checked (Ktor 3.2.3, kotlinx-coroutines-core 1.10.2, mockk 1.13.16, libsu 6.0.0, smali 3.0.10, ARSCLib 1.4.0, xz 1.10, AGP/apksig 9.4.1) has no OSV listing, which is recorded as "checked, none found" in the file's own doc, not silently omitted. `DATASET_VERSION` bumped to `1-osv-2026-12-28`; `DependencyAdvisoryTest` extended with two tests against the real entry (5 total, all passing).
- **P3.4–P3.6 status (engine written, JVM tests green in CI at 2ef8f39, no device run, no UI):** `PatchSet`/`PatchOp` (replace, add, remove, byte patch; strict validation), `ApkPatcher` (verifies expected bytes/hashes, never touches the input, drops old signatures, aligns stored entries, fixed timestamps, DEX checksum+signature fixup, apksig v1/v2/v3 signing, verification, `PatchProvenance` JSON), `KeystoreSigner` (PKCS#12 into memory only), `ApkPatcherTest`; documented in `static-build-analysis.md`. D4 decided: in scope, authorized artifacts only. Since: `PatchBundleReader` (strict JSON patch-set document, base64 content inline, `rifling-patch-set-1`) and `PatchWorkspace.build` (read, patch, sign, provenance) with `PatchWorkspaceTest` (written, green in CI at 2ef8f39). Production caller written (green in CI at 2ef8f39): `PatchWorkspaceViewModel` + `PatchWorkspaceSection` on the main screen (choose APK, patch-set JSON and optional PKCS#12 keystore; passphrase held in memory for the build only and cleared; keystore copy deleted after each build; save patched APK and provenance through the document picker; audit entries). Binary-manifest boolean editor (code written, green in CI at e563372): `AxmlEditor.setBoolean` edits one allowlisted boolean attribute of `<application>` in a compiled manifest (in place, or inserted in resource-id order with the pool, map and later string indices fixed up), exposed as `PatchOp.SetManifestBoolean` / document type `manifestBoolean`, bound to the manifest's SHA-256 and recorded in the provenance; `AxmlEditorTest` (results read back with apksig's independent `AndroidBinXmlParser`), `ManifestPatchTest`. Only hand-built manifests were tested, never aapt2 output or a device install. DEX-level editing (code written, green in CI at 9511a52): `PatchOp.DexMethodPatch` / document type `dexMethod` replaces whole instructions of one uniquely named method with the same number of code units, verified against the expected units, on instruction boundaries found by walking the method (`StaticArtifactReader.dexMethodCode/dexInstructionStarts`), with the DEX checksum and signature recomputed; several may share a DEX entry (`DexMethodPatchTest`). Same-length only: there is no Smali assembler, so a method cannot grow and classes cannot be added. Not done: other manifest edits, per-patch rollback beyond keeping the original, device install test. `BuildComparison` hookup (code written, green in CI at e563372): `PatchWorkspace.build` compares the input and the output with `BuildComparison` and writes it into the provenance JSON as `buildComparison` (`PatchWorkspaceTest`); the screen does not show it yet. **Decision items done (2026-12-15, code written, JVM tests run locally against the real libraries and green; CI pending):** Smali assembler bundled (`com.android.tools.smali:smali` and `smali-baksmali` 3.0.10, Google Maven, keep rules in `proguard-rules.pro`): `PatchOp.SmaliClassPatch` / document type `smaliClass` replaces or adds whole classes of a `classes*.dex` through `DexSmali` (baksmali, edit, assemble at the DEX's own API level, post-check of class set and untouched members), so methods can grow; `PatchOp.SetManifestPermission` / `manifestPermission` declares or drops `<uses-permission>` (`AxmlEditor.setPermission`); `SetManifestInt` / `manifestInt` and `SetManifestString` / `manifestString` set allowlisted integer and string attributes (`AxmlEditor.setInt/setString`); `SetManifestMetaData` / `manifestMetaData` adds, changes or drops `<meta-data>` (`AxmlEditor.setMetaData`); several manifest operations may share the manifest. Tests: `SmaliPatchTest`, `ManifestPermissionTest`, `ManifestValueTest`, `ManifestMetaDataTest`. Never installed or run on a device.
- [x] P3.4–P3.6 (D4: in-app, patching in scope; original item text) Workspace in app-private storage for developer-owned projects: manifest changes, source-level probes, change log with originals preserved, provenance manifest (inputs, toolchain, artifact SHA-256), build + sign with developer-controlled signing keys (Android Keystore, never exported), compare via existing `BuildComparison`. Revise `static-build-analysis.md` "no rewriting" in the same change. **Open: P3.4 says source-controlled projects, but on-device Gradle is impractical. Confirm "build" means repackage + apksig re-sign of a developer-supplied artifact with an edited manifest, not compiling source.** Do not start P3.4 until confirmed. **Started 2026-12-28, per explicit instruction to build blindly and verify on-device:** `DeveloperProjectStore`/`DeveloperProject` add the app-private persistence layer (one file per project, integrity-checked index, same pattern as `DiagnosticArchiveStore`), resolving the ambiguity myself since the existing `ApkPatcher`/`PatchProvenance`/apksig re-signing machinery already IS the repackage-and-resign interpretation (confirmed by reading `ApkPatcher.kt` and `ArtifactPatch.kt`'s `PatchProvenance`, which already tracks inputs, a per-operation change log with before/after hashes, and signing info — this was already most of the "provenance manifest" ask). `DeveloperProjectStoreTest` (7 JVM tests, all passing). **UI wiring added 2026-12-28:** a "Developer projects" block on the Patch screen's "Patch set" step (save/open/delete, additive, no Frida Gadget code touched). Still open: the "source-level probes" half of the original ask (out of scope for an artifact-level store), and the `static-build-analysis.md` "no rewriting" revision (checked, and it turned out to be a narrow, unrelated manifest-editor-refusal statement that needed no change, not a general claim).
- [x] P3.7 (green in CI at e563372) Tests: split handling (`StaticArtifactSetTest`), malformed input (`ApkPatcherTest`, `PatchWorkspaceTest`, `AxmlEditorTest`), rollback (a failed patch writes no output and never touches the input), known-good vs tampered signature (`SignatureTamperTest`: verified, one flipped stored byte, unsigned), reproducible output (`the same inputs give identical signed bytes`) and a comparison fixture (`PatchWorkspaceTest`). The patched APK was never installed.
- **Gate:** owned fixture analyzed, built, verified, compared; original untouched.

## P4 — AI and scoped MCP

- **P4.1 status (code written, JVM tests green in CI at 2ef8f39, no device run):** `LocalModelStoreTest` (verified-asset acceptance and every rejection path: missing, wrong magic, wrong size, tampered digest, per-checksum addressing, cancellation, URL validation) and a RAM requirement now enforced before every inference via `LocalModelStore.requireRam` (previously install-only). Since: a 5-minute wall-clock timeout around `LocalInference.complete` and UTF-8-safe decoding of the byte-limited native output (`decodeBounded`, `LocalInferenceOutputTest`; green in CI at 2ef8f39). Since: `ModelDownloader` seam in `LocalModelStore.install` (production `HttpsModelDownloader`) and `LocalModelInstallTest` through a fake network (redirect validation and loop bound, non-200, digest/size mismatch, over- and under-long bodies, missing GGUF magic not kept, cancellation removes the `.part` file, cached model never re-downloaded); written, green in CI at 2ef8f39. A rejected-magic install now deletes the file it renamed into place. The audit-text correction ("pending PR #2" is stale) is recorded in the reconciliation notes at the top of this file, not by editing the audit. Thermal and low-memory guard (code written, green in CI at e563372): `InferenceGuard` refuses a local run at thermal status SEVERE or worse (API 29+) or when the system reports low memory, with a reason; checked in `LocalInference.generate`; `InferenceGuardTest` covers the decision, not the platform reads. Still open: a GGUF androidTest (needs a valid tiny GGUF model file and a device; none exists here).
- [x] P4.1 (start now) Reconcile merged inference: injectable downloader + `LocalModelStore` JVM tests (bad magic/size/checksum, cancel, `.part` cleanup, `validateUrl`); RAM check inside `LocalInference.complete` (currently install-only, `LocalModelAsset.kt:91`); wall-clock timeout; UTF-8 truncation at cut; tiny-GGUF androidTest (not executed in CI until P5.5); correct stale audit text via an addendum in the Evidence log, not by editing the audit. **Stale checkbox corrected 2026-12-28:** the status note above already describes every item here as done except the tiny-GGUF androidTest, which needs a device and a real model file this session has neither of.
- **P4.2 status (validator written, JVM tests green in CI at 2ef8f39, no device run, NOT integrated):** `FindingsParser` accepts model output only as `{"findings":[...]}` with exact keys, requires a real (section, index), a confidence in low/medium/high and a stated limitation, returns the cited row taken from the report (never from the model), drops and counts everything else. Now integrated (code written, green in CI at 2ef8f39, no UI test): `EvidenceSelector` picks up to 24 bounded rows (bookmarks, failed trace events, error/warning log lines, first non-running and last sample, top hotspots, security changes) and `PreviewBuilder` puts them with the summary in the attached preview (at most 8192 characters); the assistant screen has "Ask for evidence-linked findings" which sends a fixed JSON-only prompt and shows only the findings `FindingsParser` could resolve against the report, with the cited row, the stated limitation and a count of dropped ones; the system prompt asks for JSON findings only when requested. `EvidenceSelectorTest`. Not done: showing resolved rows as expandable links, comparison data in the preview (P4.3 session comparison), evaluating real model output on a device. `reportId` content binding unchanged.
- [x] P4.2 (parser, selector, preview and findings screen are all wired and tested; see the status above) `core/assistant/Findings.kt` (claim, section, index, reportId, confidence, limitation); bounded evidence selector; expose `McpDiagnosticProtocol.sectionRows` internally; strict JSON parse; drop findings whose (section, index) do not resolve; UI shows resolved rows. `reportId` becomes content-bound after P1.2/P1.5.
- [x] P4.3 Feed session comparison and `build_changes`/`build_security_changes` into the assistant (needs P1.4). **Stale checkbox corrected 2026-12-27: the status note below already describes this as fully done.** **Partly done (code written, green in CI at 2ef8f39):** `EvidenceSelector` already offered `build_security_changes`; it now also offers up to 4 changed (ADDED/REMOVED/MODIFIED) `build_changes` rows, addressed by their comparison index so findings resolve through `FindingsParser` (`EvidenceSelectorTest`). **Session comparison (code written, green in CI at 9511a52):** the comparison with the newest archived session of the same package is now stored on the exported session (`DiagnosticSession.previousComparison`, computed at export with both sides redacted, hotspot labels redacted, validated in checkpoints, carried into the archive), served as `comparison_metrics`, `comparison_coverage`, `comparison_sites` and `comparison_hotspots`, and the evidence selector offers up to 3 rows from each (metrics only when outside tolerance) so findings can cite them (`PreviousComparisonTest`). No picker: the baseline is always the newest earlier archived session of that package.
- **P4.4 status (tests written, JVM tests green in CI at 2ef8f39, no device run):** `McpAccessTest` covers `McpAccess.bearer` and `McpAccess.local` boundaries. Still open: true route-level tests (429 concurrency, 512 KiB cap, token rotation mid-request, `exportedSnapshot()` gating) which need a Ktor test host with a controllable peer address and recorder seam.
- [x] P4.4 Route-level tests: `McpAccess.bearer`, token rotation, 429 concurrency, 512 KiB cap, `exportedSnapshot()` gating. **Done (green in CI at 467d246):** `McpRoutesTest` mounts the real `mcpRoutes` with a fake `McpEvidenceSource` (the production `RecorderEvidence` is unchanged behaviour; the cap is a parameter, default 512 KiB): token/origin/host refusals before any evidence read, content type, protocol version, 16 KiB request cap, response cap -> 413, GET/DELETE -> 405, third concurrent request -> 429 with the first two completing, a token revoked mid-request gets no evidence. `McpAccess` now also treats the literal peer name `localhost` as loopback (the test engine reports it; real engines report an IP). `exportedSnapshot()` gating itself is `RecorderRules.mayServeExport` (`RecorderRulesTest`).
- **P4.5 status (core written, JVM tests green in CI at 2ef8f39, no device run, NOT wired to the assistant UI):** `ApprovedAction` (two narrow, package-bound actions), `ActionProposals.parse` (strict, allowlisted, owned targets only; output is a suggestion that cannot run), `ActionApprovals` (one-shot, expiring, fingerprint-bound approval; mismatch discards), `ApprovedActionsTest`. Now wired (code written, green in CI at 2ef8f39, no UI test): "Ask for suggested actions" on the assistant screen sends a fixed JSON-only prompt; replies are parsed with `ActionProposals` against the installed **debuggable** apps as owned targets; each valid suggestion is shown with `describe()` and runs only after "Approve and run" (one-shot, 2-minute expiry, fingerprint-bound); `AnalyzeInstalledApks` runs only when a completed session of that package exists; every approval or refusal is audited. Model output still never reaches an executor except through that tap. Not done: device testing, an androidTest of the confirmation flow.
- [x] P4.5 (wired and tested; see the status above; the confirmation screen has no UI test and nothing has run on a device) Sealed `ApprovedAction` allowlist; UI confirmation showing exact action; one-shot token bound to parameters + package; gate on `DiagnosticBuildKind.DEBUGGABLE`; model text reaches executor only as a proposal object; never reuse `JezailApp` REST routes.
- **P4.6 status (tests written, JVM tests green in CI at 2ef8f39, no device run):** `AssistantInjectionTest` pins that hostile preview/prompt text cannot add a message or change the system prompt, that no preview means no evidence, that oversized inputs are refused, that report row text never reaches the summary the model sees, and that tool-call-shaped replies are plain text. Since: `LocalInference.escapeControlMarkers` (a Kotlin pre-filter with the same marker list as the native `safe_content`, applied to every message before it crosses JNI) and `LocalInferenceEscapeTest`; green in CI at 2ef8f39. The native function itself is still not executed by any test (no native test runner in CI); the two lists must be kept identical by hand. Capability messaging (CI pending for the latest prompt update): `AssistantChatClient.SYSTEM_PROMPT` now accurately describes the explicit, root-gated 10-second live Simpleperf option, while continuing to identify live Perfetto, allocation, lock-contention and ANR profiling, and automatic call graphs as unavailable; pinned by `AssistantInjectionTest`. No model reply was ever evaluated, so whether a model follows it is unmeasured. Still open: unauthorized-action rejection test (needs P4.5 route-level wiring).
- [x] P4.6 (tests green; the native `safe_content` itself is never executed by a test, its Kotlin pre-filter is; whether a model obeys the prompt is unmeasured) Tests: injected instructions in `ui_events`/`trace_events`/symbol names stay inside the data block; unauthorized action rejected; unsupported-capability messaging; Kotlin port or native test for `safe_content`.
- **Gate:** local inference runs on a supported device, emits evidence-linked findings, cannot extend its permissions.

## P5 — Testing and regression (incremental)

- [ ] P5.1 Fixture modules (`:fixture-jvm`, `:fixture-native`, obfuscated R8 variant + mapping; Flutter AOT if feasible) + `expected.json` specified independently of the collector. **Started 2026-12-27:** `:fixture-jvm` module added (plain `kotlin("jvm")`, two documented-contract classes, 3 passing unit tests) — but only the module's own Kotlin source was verified, on a standalone JVM harness outside Gradle; this session has no Android SDK or Gradle execution to confirm the module actually resolves in a real build. That check is CI's or a local build's to do, not mine here. **`:fixture-native` added 2026-12-28, unverified by explicit instruction:** a second module, minimal `android.library` with its own tiny dependency-free CMake build, two JNI exports with a fixed contract (`FixtureNative.add`/`.version`). Not even partially checked here (no Android SDK/NDK/device at all); whether it resolves under Gradle is unknown until a real build runs it. **Obfuscated R8 variant added 2026-12-28, unverified by explicit instruction:** `:fixture-app` has a fourth build type, `obfuscatedRelease` (`isMinifyEnabled = true`, the default AGP optimize rules, no custom keep rules), plus a new plain class `ObfuscationTarget` (not manifest-referenced, so R8 is free to rename it and its methods) as the ground-truth class a future retrace/deobfuscation fixture test compares a real build's `mapping.txt` against. Not run: no Android SDK/NDK here to actually produce that `mapping.txt` and confirm it renames what's expected. **2026-12-28, per explicit instruction to complete this:** `expected.json` now exists (`fixture-app/expected.json`) as a schema, specified independently of any collector -- its real values (`mappingFileSha256`, each class/method's `obfuscatedName`) are null placeholders, not fabricated content, because they genuinely cannot be known without running a real R8 build to produce a real `mapping.txt`, which this environment cannot do (no Android SDK/Gradle execution here). **CI integration added 2026-12-28:** Android CI now builds the JVM fixture tests, native library, and all four Android fixture variants (debug, release, profileableRelease, obfuscatedRelease), and uploads the APK/AAR outputs plus R8 mapping as a run artifact. Workflow path filters include all fixture modules. The first successful run will provide real R8 mapping evidence; the independent expected contract still needs to be populated from that output and exercised by a collector/retrace regression. **Flutter AOT fixture: checked, and it is infeasible here, not just unverified** -- this environment has no Flutter/Dart SDK at all (confirmed: `flutter`/`dart` are not on PATH), and producing a real AOT-compiled `libapp.so` needs the actual Flutter SDK and a real `flutter build` of a Flutter module, not something that can be faked with hand-written code the way the native/JVM fixtures were. The backlog's own wording hedges this item ("if feasible"); it is not, in this session. Not attempted: installing a multi-gigabyte SDK blind to attempt this would be a large, failure-prone undertaking disproportionate to an explicitly optional item.
- **P5.2 status (assertions only, code written, green in CI at 2ef8f39):** `rifling-scenario-1` document (`ScenarioReader`, strict) with count/range and coverage assertions evaluated by `ScenarioEvaluator` against the recorded session; evidence that does not exist fails instead of counting as zero; attached on the session screen (`DiagnosticRecorder.importScenario`), evaluated at export into `scenarioResult`; `ScenarioTest`. Not done: scenario *operations* that drive the app, cancellation, golden-session comparison inside a scenario.
- [x] P5.2 Scenario spec + runner next to `DiagnosticRecorder`: operations, assertions, cancellation. `ScenarioRunner` enforces per-step timeouts around operations and waits; parent cancellation propagates, while a step timeout becomes `TIMED_OUT`. `AndroidScenarioEnvironment` now launches the selected package, sends package-scoped broadcasts and supports the positive `process_visible` assertion. The Record screen exposes a live launch smoke check during an active recording. It intentionally does not assert that a process is absent because Android may hide other apps' processes. `ScenarioRunnerTest` covers timeout/cancellation boundaries; `AndroidScenarioEnvironmentTest` exercises Android launch/intent dispatch; CI and emulator verification pending.
- **P5.3 / P1.4c status (updated 2026-12-29; CI pending):** `DiagnosticSessionComparison.compare` uses explicit `Tolerance`, reports coverage differences first, keeps missing-side metrics null, and computes per-site occurrence/failure and same-source hotspot-share deltas. Export compares against the selected archived baseline, falling back to the newest same-package session. The History tab already exposes per-session "Use as comparison baseline" and "Use the newest instead" controls; the selection is stored in Preferences and restored across process starts. `RecordUiMapperTest` covers baseline marking and new `ScreensTest.historyBaselineControlsSelectAnArchivedSessionAndRestoreNewestDefault` exercises both UI actions. The Settings tolerance input and golden JSON cases are implemented. Still open: comparisons of artifacts beyond the existing `BuildComparison` model, plus CI verification of the latest golden/UI tests.
- [ ] P5.4 Per-capability unit, integration, device, and negative-authorization tests (tracked in each task above).
- [ ] P5.5 CI:
  - [x] a. `ci-report` pinned to `HereLiesAz/workflows` commit `9cba8f6` (HEAD of its main on 2026-12-14; the registry only requires the action path in `uses:`).
  - [x] b. `lint-and-release-build` job runs `:app:lintDebug :app:assembleRelease` apart from the test job. **Green on `main` at 7f908b9** after the generated-assets dependency fix (02024c7) and the five real `NewApi` findings fixed (bd2c233: Kotlin Base64, untimed `waitFor`), none suppressed. It builds the release APK with the Smali libraries and keep rules; never installed or run.
  - [x] c. `emulator-test` job runs `:app:connectedDebugAndroidTest` on an x86_64 emulator (API 34; the full API matrix on a manual run). **Green on `main` at 7f908b9 (run 49473773659, after one re-run: the first attempt failed resolving Smali dependencies with Maven Central `429`).** The instrumented tests are few, so a pass proves little; arm64 and the API 24-31/36 matrix have not run.
  - [x] d. Unit-test, lint and emulator reports are uploaded as artifacts (`actions/upload-artifact` pinned to the SHA the central workflows use).
  - [x] e. `.github/workflows/README.md` explains Local vs Central, the smoke test and the emulator matrix below the generated table.
- **Gate:** one fixture shows expected observations and a deliberate regression caught.

## P6 — Compatibility and release

- **P6.1/P6.3 status:** `docs/compatibility.md` states the declared matrix, per-build-type capabilities and known limitations; it says explicitly that nothing is device-verified. **D7 decided 2026-12-28 (automatic): the emulator-test job now runs on every push and pull request across API 24/29/31/34/36 x86_64**; arm64-v8a is still not covered (no arm64 emulator on CI runners, a runner limitation, not a policy choice).
- [x] P6.1 Matrix (API 24/29/31/34/36 x arm64-v8a/x86_64) in CI + `docs/compatibility.md`. armeabi-v7a/x86 are excluded by `abiFilters`; document that. **Partly done, corrected 2026-12-27 (checkbox left unchecked, matching the status note above it):** `docs/compatibility.md` documents the matrix, the excluded ABIs and why, and the manual `emulator_matrix` dispatch input (API 24/29/31/34/36). Still open, as already stated above: the matrix does not run automatically in CI (manual dispatch only), pending decision D7. **D7 resolved 2026-12-28 (automatic):** `android-ci.yml`'s `emulator-test` job runs unconditionally on push/PR across the full API matrix (24/29/31/34/36), x86_64 only; arm64-v8a remains excluded, a CI-runner limitation (no arm64 emulator available there), not a policy gap.
- [ ] P6.2 Run fixtures across debug and profileable (`src/profileable/AndroidManifest.xml` or build type). **Unblocked 2026-12-28:** `:fixture-app` (see P2.7) now has debug/release/profileableRelease build types to run across, once a device exists to run them on.
- [x] P6.3 Ordinary-release limitations consolidated into a table in `docs/compatibility.md` ("What an ordinary release build cannot provide"); the stale mapping limitation there now mentions `mappingAssociation`. Documentation only.
- [ ] P6.4 Device tests: service kill/recovery, resource use, retention, redaction.
- [x] P6.5 Post-release smoke: done by the project owner in `HereLiesAz/workflows` (PR #303, commit `9cba8f6`): `android-apk-smoke-test.yml` downloads the published APK, compares its SHA-256 with the built one, runs `apksigner verify`, installs and launches it on an x86_64 emulator and fails if the process is gone or crashed; `android-github-release.yml` calls it when the purpose profile sets `smoke_test: true` (only this repository). Not yet seen running: no release has been made since it landed, and the first release run is its first evidence. **First run 2026-12-15 on release 2.0.10 (merge of PR #13, central run 49473892140): downloaded asset `Rifling-2.0.10.10-release.apk`, `apksigner verify` passed (v2 only), installed and launched on an x86_64 emulator, still running 15 s later (pid 3870). Releases happen on every merge to `main`; earlier notes that this was waiting on a release were wrong.**
- [x] P6.6 Capability matrix restated against the current code as an addendum: `docs/capability-status.md` (the audit itself is unchanged). It says plainly that every row is JVM-verified only; update it when a device run changes a row.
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
| P0.7 a/b, P0.3 d, P1.5 b, P2.4, P2.5, P3.2, P3.3, P4.6 | 98eb1ea, 7a3eaf4, 44bf5c3, 24cc183, 059b96f, e0cde25, f69c0e0, 4cd44b1, 2493372, 27d4877 | route tree via `configureServer()`/`configureRouting()`; `DiagnosticRecorder.setArchiveRetention/claimProfileBuild`; `DiagnosticExport` (`profileBuildCheck`, `mappingAssociation`, merged `sbom`); `StaticArtifactReader.elfImports`; `AssistantChatClient.SYSTEM_PROMPT` | `AllRoutesRequireAuthTest`, `NoAuthOffSwitchTest`, `ArchiveRetentionInputTest`, `ProfileBuildClaimTest`, `MappingAssociationTest`, `ApkSetSbomTest`, `ElfImportsTest`, `PassiveTraceTest` (categories), `AssistantInjectionTest` | Android CI (Local) **success at 2ef8f39** (earlier runs failed on two test bugs: a Kotlin inference slip and reading the route tree before the test application started; both fixed). The route test found every registered route refused without a token except the bypass paths. No device run. |
| P0.3 c, P1.5 c, P2.4 factories, P1.7 b/c, P0.4 e/g | 0e1c949..3d945e6 (see git log) | `frida.kt` `lifecycle` (POST + legacy GET), `McpDiagnosticProtocol` archive list and archived ids via `DiagnosticRecorder.archivedEntries/loadArchivedSession`, `PassiveTrace.Site` factories, `RecorderRules` in `DiagnosticRecorder`, `AuthManager.onRevoked` -> `FridaManager.stopInBackground` | `AllRoutesRequireAuthTest` (POST and GET registered), `McpDiagnosticProtocolTest`, `PassiveTraceTest`, `RecorderRulesTest`, `CheckpointRecoveryTest`, `AuthManagerTest`, `FridaManagerTest` | Android CI (Local) **success at 3d945e6** (the first run at 8911464 failed to compile: new defaulted parameters after the trailing lambda of `McpDiagnosticProtocol.handle` rebound its callers; fixed). No device run; the web UI's Frida controls were checked only by reading its compiled script, not by using it. |
| P0.4 c, P0.2 d (shared token), P0.5 d, P4.4, P6.3 | ac0e1e6..467d246 | `FridaManager.trackedPid/livePids/stop` (kill by confirmed pid), `AuthManager.pair`, `FridaCommands.restrictInstallDirCommand`, `mcpRoutes(evidence, maxResponseBytes)` with `McpEvidenceSource` | `FridaManagerTest`, `FridaCommandsTest`, `AuthManagerTest`, `McpRoutesTest` | Android CI (Local) **success at 467d246** (an earlier run failed one test that asserted no `chmod` at all after the permission change was added; fixed). No device run: pid confirmation through `/proc/<pid>/cmdline` and `chmod 700` were exercised only against a fake shell. |
| P2.2 (loop seam), P3.2 (DEX methods, retrace), P3.4-P3.6 (manifest editor, build comparison), P3.7, P1.5 b (age), P2.6 (outline), P4.1 (guard) | 02d7a8b..e563372 | `SamplingLoop` in `DiagnosticRecorder`, `StaticArtifactReader.dexMethodRefs`, `MappingRetracer`/`DiagnosticRetrace` in the export, `AxmlEditor` via `PatchOp.SetManifestBoolean`, `PatchWorkspace` comparison, `Preferences.archiveMaxAgeDays`, `FlameGraphText`, `InferenceGuard` | `SamplingLoopTest`, `DexMethodRefsTest`, `MappingRetracerTest`, `AxmlEditorTest`, `ManifestPatchTest`, `PatchWorkspaceTest`, `SignatureTamperTest`, `ArchiveRetentionInputTest`, `FlameGraphTextTest`, `InferenceGuardTest` | Android CI (Local) **success at e563372** (the run at 313db9a failed four `DexMethodRefsTest` tests: the fixture never wrote its string table; fixed). The manifest editor was checked only against hand-built manifests with apksig's parser, never aapt2 output or a device; nothing here ran on a device. |
| P4.3 (session comparison), P3.2 (ELF exports, DEX call graph), P3.4-P3.6 (DEX method patches) | a119d98..9511a52 | `DiagnosticRecorder.export` stores `previousComparison`, `EvidenceSelector` comparison rows and MCP `comparison_*` sections, `StaticArtifactReader.elfExports/dexCallEdges`, `ApkPatcher` `DexMethodPatch` | `PreviousComparisonTest`, `ElfImportsTest`, `DexCallEdgesTest`, `DexMethodPatchTest` | Android CI (Local) **success at 9511a52**. Hand-built DEX only; no real build, no device, no installed patched APK. |
| P3.4-P3.6 (Smali classes, manifest permissions, ints, strings, meta-data) | pending commit | `ApkPatcher` `SmaliClassPatch` via `DexSmali`; `SetManifestPermission/Int/String/MetaData` via `AxmlEditor` | `SmaliPatchTest`, `ManifestPermissionTest`, `ManifestValueTest`, `ManifestMetaDataTest` (and the existing patch tests, all 81 run locally) | Android CI pending. Not run on a device. |
| Split APK merge (app + CLI) | pending commit | `ApkArchive`, `SplitApkMerger` (ARSCLib 1.4.0), `PatchWorkspaceViewModel.chooseApks`, multi-pick in `PatchRoute`, `tools/apk-tool` | `SplitApkMergerTest` (22, run locally with the compiler harness) | Android CI pending. Locally: real 2.0.14 release APK single and base + two hand-made ABI splits -> `apksigner verify`, `aapt2 dump badging` (debuggable, native-code both ABIs), `zipalign -c -P 16`. Never installed on a device. |
| Debuggable device mode (ro.debuggable via root-manager module, restart, reminder notification) + Frida preset | pending commit | `DebugMode`, `DebugModeNotifier`, `DebugModeReceiver`, `DebugModeViewModel`, Bridge section, `tools/frida/debuggable.js`, BootReceiver manifest filter split | `DebugModeTest` (20, run locally), `BridgeScreenTest` (6 added, not run), UI preview render | Android CI pending. Never run on a device; Magisk/KernelSU/APatch module loading and the restart unconfirmed. |
| Frida call capture on the device (frida-inject, trace script, session `calls`, Record UI) | pending commit | `FridaInjectManager`, `FridaCapture`, `DiagnosticCalls`, `tools/frida/trace` -> `assets/frida/trace.js`, recorder wiring, Record options | `FridaCaptureTest` (30), `CallsEvidenceTest` (8), `RecordCallsTest` (10) run locally; script + injector run on Linux against a real process (connect/getaddrinfo events) | Android CI pending. Not run on Android: Java hooks, SELinux, attach to a real app, root-shell streaming. |
| Update check popup + Convey progress for downloads and long steps | e0d3b33, ecb6c6a | `UpdateCheck`, `UpdateFetcher`, `UpdateViewModel`, `UpdateDialog`, Settings Updates; `RiflingOffer(progress)`, `downloadFile(onProgress)`, injector/model/patch/merge progress | `UpdateCheckTest` (11), `ProgressTest` (5), merger steps test, Record/Patch mapper tests run locally; UI previews rendered | Android CI pending. Not run on a device. |

## Review

Written 2026-12-14, mid-implementation. Status is by evidence, not by effort.

**Verified (JVM unit tests green in Android CI; no device run):** P0.1 a/b/c/e; P0.2 slice 1; P0.3 (partial); P0.4 and P0.5 (partial, including the Frida lifecycle through a fake shell); P0.6 (partial); P1.2; P1.3 timeline; P1.5; P1.6; P2.1; P2.5/P2.6 (partial); P3.3 permission analysis; P4.1 (partial); P4.4/P4.6 (partial). See the Evidence log for the commit at which each run passed.

**JVM-verified in CI at 7fac60d, never run on a device:** P4.2 validator (not wired), P5.3 session comparison, P3.1 APK sets, P1.3 logcat capture. **Verified at 871e6cb:** P4.5 core (not wired), export schema test.

**Decided not to do:** P0.2 g/h (single-token scope is accepted as is) and token expiry (no). **Not started or blocked:** P0.7 device checks, P2.3/P2.4 (trace v5), P3.2, P3.4-P3.6 (D4 sub-question), P4.3/P4.5, P5.1/P5.2/P5.5, P6.2/P6.4/P6.5.

**Nothing in this plan has been verified on a device or emulator.** The exit gates for P0-P6 require that.

**Open decisions:** D1 (LAN opt-in, default applied), D2 (auth-off removed, default applied), D6 (trace v5), D7 (CI matrix and central-workflow ownership), D4 sub-question (what "build" means on-device), token expiry, and the scope model for P0.2 g.

## UI redesign

Separate plan, approved and implemented (see `tasks/ui-redesign.md` for the decisions): the five-destination shell and screens ship; deep links from notifications, the export receipt and the licence list are not done.

## Native parity with the bridge's web interface

Request: everything the web interface shows is also in the app. Decision: a sixth destination, **Device**, built in slices; each slice reads through the same manager code the bridge routes call.

- [x] 1 Device info and stats, logs, processes, system (props, env, proxy, DNS), SELinux toggle (`DeviceRowsTest`)
- [x] 2 Files (list, read, write, rename, mkdir, chmod/chown/chgrp, upload, download)
- [x] 3 Packages (list, details, launch, stop, uninstall, backup, permissions, clear data/cache, signatures)
- [x] 4 App data (prefs read/delete, databases read/execute; prefs write not yet) and certificates
- [x] 5 Controls (keys, text, clipboard, screenshot, intents; AppOps not yet)
- [x] 6a Frida lifecycle (start, stop, install, update); ADB is already on Bridge
- [x] 7 File upload and save-a-copy (single files), package install (APK, XAPK, split zip), AppOps, proxy/DNS/property edits
- [x] 8 Live log stream, keycode entry, shared-preferences write (also routed through the bridge, now escaped and validated), folder save as zip, package APK save and backup, screen mirror, root terminal

Not verified on a device. Slice 1 is JVM-tested for the row mapping only; the screens have not been rendered.

## Frida script in the Patch screen

Added a hook-script card to Patch (editor, switch, example, save, save assembled). The capture bundle now exposes a frozen `rifling` object and the app appends the saved script after it when call capture starts. Not done: embedding a Frida gadget in a patched APK. Not verified on a device.
## Patch rebuild loop

Request: recompile after making changes. Blockers found: the keystore copy was deleted after every build (so each rebuild meant choosing it again), and a patch set could only be replaced by choosing a file. Done: the keystore stays in private scratch until discard; a patch set up to 64 KiB opens in an on-screen editor with Apply; the build button reads "Rebuild" after a result. Not verified on a device.

## Patch suggestions from a capture

Request: patches that make use of what the Frida server discovers. Built: Patch reads an exported recording's calls, finds where
each discovered value (host, address, URL, Java-call argument) sits verbatim in the chosen APK's DEX entries, and offers the result
as a draft patch-set document (same bundle format, same reader) with every replacement defaulting to the bytes found, so loading it
unedited and building changes nothing. The operator edits a replacement, of the same byte length, to make it do something, then loads
it as the patch set. Declined, and not built: embedding a Frida gadget in a patched APK (persistent runtime instrumentation baked into
the binary) — out of scope for this assistant regardless of the pentest framing. Not verified on a device.


## Class-byte, ABI and Application-subclass inventory

Approved scope (2026-12-27): automate extraction of exact class bytes, SHA-256 hashes, ABI inventory, and custom `android.app.Application` subclasses for supplied APKs and installed split-APK sets. Integrate with existing static inventory, exports and MCP reports. Do not change unrelated functionality.

### Plan
- [ ] 1. Reconcile current DEX/manifest/archive/export/MCP paths and define bounded, deterministic data contracts. Preserve compatibility for older serialized inventories.
- [ ] 2. Implement exact DEX class-definition byte extraction. Record source artifact, DEX entry, class descriptor, byte range/offset semantics, byte length and SHA-256. Validate ranges and malformed DEX input; make truncation explicit rather than returning partial class bytes as complete.
- [ ] 3. Implement ABI inventory from native library paths, preserving per-artifact provenance and distinguishing no native libraries from incomplete scans.
- [ ] 4. Resolve manifest application class names (fully qualified, relative and shorthand forms) against DEX definitions; traverse superclass chains to identify custom Application subclasses, and report missing/ambiguous hierarchy evidence.
- [ ] 5. Integrate all outputs into single-APK and split-set models, JSON export and MCP report sections/pages; retain per-artifact identity.
- [ ] 6. Add regression tests for exact bytes/hash, multidex, split APKs, multiple ABIs, obfuscated/inherited Application subclasses, unresolved classes, malformed inputs, limits, serialization and MCP exposure.
- [ ] 7. Run available JVM verification, inspect diff against main, update documentation and this plan with observed evidence. CI/device checks remain pending until actually observed.


Implementation status (2026-12-29): bounded exact DEX class_def/class_data/method-instruction extraction, per-class SHA-256, ABI directory inventory and manifest Application hierarchy resolution are on main in `StaticArtifactInventory.kt`. New fields are nullable for older saved inventories. Added direct tests for exact source ranges, independently recomputed digests, budget truncation, malformed code offsets and archive ABI derivation; CI pending. Split-set class-byte provenance is covered by `StaticArtifactSetTest`; a new test covers Application hierarchy resolution across splits plus missing, duplicate and incomplete evidence. New JSON-export and MCP-page assertions now verify exact class-byte records retain the owning split and that merged ABI rows are exposed. Multiple distinct ABIs across two splits are now covered (`arm64-v8a` and `x86_64`). Remaining fixture gaps include multidex, malformed DEX tables beyond code ranges, and manifest parsing from a real binary XML fixture. No checklist item is marked complete until CI confirms.

### Acceptance criteria
- Each reported DEX byte range is an exact, independently verifiable slice of the originating DEX; a class record groups its non-contiguous class definition, encoded class data and method instruction ranges, not Smali or reconstructed code.
- Each class digest is SHA-256 over the retained source ranges; the parent APK SHA, split filename (when applicable) and DEX entry make provenance unambiguous.
- ABI results are derived from actual packaged native library paths and retain the owning APK/split.
- Manifest-declared custom Application subclasses are resolved through superclass relationships without treating unresolved data as proof.
- Bounds, malformed data and truncation are surfaced explicitly; no silent partial extraction.
- Existing sessions and old JSON inventories remain readable.
- Production callers, regression tests and observed verification are recorded before any task is marked complete.

### Verification
- Independent SHA-256 calculation for fixture byte slices.
- Byte-for-byte equality against source DEX ranges.
- Hand-built DEX/manifest fixtures for edge cases; split-set tests for provenance.
- Export round-trip and MCP page assertions.
- JVM unit tests; Android CI result recorded when available. No device verification claimed without a device run.


## Frida Gadget injection (approved 2026-12-27)

The earlier capture-suggestion note declined persistent Gadget injection as out of scope. That decision is superseded by the owner's explicit approval on 2026-12-27. Scope remains developer-owned or explicitly authorized APKs; no protection bypass.

### Plan
- [x] 1. Reconcile the existing patch v1 contract, APK/split ABI evidence, DEX class/method inventory, manifest Application resolution, and patch UI. Preserve v1 semantics.
- [x] 2. Acquire Frida Gadget 17.32.3 from the published Rifling release [frida-gadget-v17.32](https://github.com/HereLiesAz/rifling/releases/tag/frida-gadget-v17.32); pin the four compressed SHA-256 digests, download only selected ABI assets, verify before XZ extraction, verify ELF machine/class, and cache verified extracted libraries. The release has four uploaded ABI archives plus `SHA256SUMS.txt`; the production asset manager is wired into patch preparation. CI execution remains a separate gate.
- [x] 3. Wire the UTF-8 JSON libgadget.config.so generator into patch preparation for each selected ABI; validate documented Frida options, retain safe loopback defaults, and include config/version/hash data in provenance. Native controls for all documented non-secret options are implemented.
- [x] 4. Discover injection candidates from actual DEX method declarations and manifest hierarchy across Application, Activity and ContentProvider lifecycle hooks. Require explicit selection; never silently create/register an Application subclass. All six supported hooks and inherited cross-DEX discovery are implemented; unsupported or ambiguous control flow is refused.
- [x] 5. Add backward-compatible patch format v2 class-level and containing-DEX SHA-256 preconditions; retain format v1 behavior exactly.
- [x] 6. Package verified Gadget and generated config under lib/<abi>/ for selected, evidenced ABIs; require explicit ABI choice if evidence is absent or incomplete. Production patch preparation adds both entries per ABI, rejects path conflicts, stores native entries and preserves 16 KiB alignment through signing.
- [x] 7. Add regression tests for download/integrity/cache, ELF validation, config serialization/path placement, ABI selection, hook discovery/selection, v1 compatibility, v2 mismatch behavior, packaging and provenance. Tests are authored; successful CI execution remains open.
- [x] 8. Update documentation and operator instructions. CI and physical-device checks remain separate gates.

### Progress
- [x] Created `feature/frida-gadget-injection` from PR #40 head `393513674910b2239c74b9ea5dd27cf8540ace67`.
- [x] Added the initial documented-listen config generator and JVM tests for defaults, optional fields, invalid settings, per-ABI paths and explicit ABI selection.
- [x] Added `docs/frida-gadget.md` with the approved packaging/configuration and injection-selection contract.
- [x] Published and verified the five release assets at `frida-gadget-v17.32` (four ABI archives plus `SHA256SUMS.txt`); GitHub asset digests match the pinned archive hashes.
- [x] Added release-pinned ABI asset metadata, bounded download, compressed SHA-256 verification, XZ extraction, ELF class/type/machine validation, and a digest-checked private cache in `FridaGadgetAssets`.
- [x] Added strict patch-set v2 parsing and class + containing-DEX SHA-256 precondition enforcement in `ApkPatcher`; v1 remains the default and keeps its original schema.
- [x] Added tests for release mapping/ELF validation and v1/v2 parsing plus class/DEX mismatch rejection.
- [x] Wired the verified asset manager, config generator, explicit Application/hook/ABI selection UI, DEX injector, native-library packaging and provenance into PatchWorkspace/ApkPatcher. The initial injector supports only direct Application subclasses and attachBaseContext; it refuses unsupported hierarchies, raw manifest rewrites and ambiguous control flow. Gadget listen mode requires INTERNET, which must already be declared or be added by an explicit manifestPermission patch operation.
- [x] Regression tests now cover lifecycle injection, preservation/refusal cases, ABI packaging and stored native entries. The latest Android CI run still fails one unrelated bookmark UI test on all emulator lanes; Gadget-specific regression results must be rechecked after that is fixed. Device validation remains pending.

### Results review
The production patch path now downloads only selected pinned release assets, verifies archive hashes and ELF architecture through FridaGadgetAssets, injects Gadget loading into an explicitly selected manifest Application class, creates companion config entries, packages native libraries with 16 KiB alignment, and records version/hook/ABI/archive digests in provenance. The first supported hook is intentionally limited to a direct android.app.Application subclass. The target must declare android.permission.INTERNET or add it through the selected patch set. Regression tests were added. The implementation and release assets are complete; CI confirmation and physical-device validation remain open. Binaries remain release-hosted only, not bundled in the app repository.


## Frida Gadget lifecycle expansion (2026-12-27)

- [x] Add six selectable lifecycle hook definitions: Application attachBaseContext/onCreate, Activity onCreate/onStart/onResume, ContentProvider onCreate.
- [x] Resolve app-defined superclass chains across all target DEX files; reject duplicate class definitions, missing selected classes, cycles and incompatible framework ancestry.
- [x] Inject into multiple DEX files without replacing the manifest Application class or changing class superclasses.
- [x] Validate Activity and ContentProvider targets against compiled manifest declarations, including activity-alias targetActivity.
- [x] Add regression coverage for indirect Application inheritance, cross-DEX resolution, discovery and all six hook types.
- [x] Replace manual Activity/ContentProvider class entry with a candidate picker backed by lifecycle discovery. Candidates come from the selected APK's manifest and complete DEX inventory.
- [x] Document the six hooks, candidate discovery, indirect/multidex inheritance, safe-injection limits, ABI and permission requirements, controller connection steps, and outstanding verification.
- [ ] Add regression coverage for existing ContentProvider return-register preservation and multiple hooks on one class. Tests are now authored; execution remains pending CI.
- [ ] Run JVM/Gradle tests in CI and fix any compile or behavioral failures.
- [ ] Validate on-device startup behavior for all six lifecycle hooks and confirm Gadget is loaded once per process.
- Status: candidate discovery and the picker are implemented on main. Code-side test execution is pending CI. Device startup, controller attachment, per-process single-load behavior, APK signing/alignment on target devices, and compatibility with real applications remain unverified and are assigned to owner device checks. Documentation: `docs/frida-gadget.md` is the operator guide and is linked from the README APK patching section.


## Native point-and-click APK patch catalog (approved 2026-12-27)

The owner approved a broad App Cloner-inspired patch catalog with a strict requirement: all configuration and patch execution must be available in the native Android app. The embedded web UI is optional, never a dependency. See [Native APK patch catalog](../docs/patch-catalog.md) for the architecture, full capability inventory, exclusions and acceptance criteria.

### Architectural decisions

- Reuse the existing PatchOp, PatchSet, PatchBundleReader, ApkPatcher, manifest/DEX tooling, provenance and Frida Gadget integration. Do not create a parallel APK rewrite engine.
- Every point-and-click feature is a typed definition with stable ID, category, parameters, compatibility, dependencies, conflicts, preview, validation and verification.
- Pipeline: inspect -> configure -> resolve -> preview -> validate -> apply to private copy -> sign/verify -> provenance -> save/discard.
- The original APK is immutable. All edits bind to exact source hashes; imported patch bundles remain declarative and strictly validated.
- Capability availability distinguishes engine support from native editor availability.
- No protection bypass, anti-detection/evasion, stealth surveillance, hardware/subscriber identifier forgery or disabling security controls to defeat their purpose.

### Phase 0 — catalog foundation and first native editor

- [ ] 1. Define the catalog/domain model and availability states; map existing patch operations honestly. Implemented; regression test authored, execution pending.
- [ ] 2. Add the searchable, categorized catalog to the native Android Patch destination. Implemented; regression test execution pending.
- [ ] 3. Implement point-and-click manifest editing for supported application flags, label/version metadata and permissions using the existing patch-set format. Implemented; regression test execution pending.
- [ ] 4. Bind generated operations to the selected APK's actual manifest SHA-256; refuse stale/missing evidence. Implemented with bounded, duplicate-entry-safe hashing; regression test execution pending.
- [ ] 5. Preview generated operations in the existing patch-set editor before build. Implemented; dependency/conflict resolution remains a follow-on.
- [ ] 6. Unit regression tests are authored for catalog availability, strict bundle generation, input validation and exact manifest-entry hashing; run JVM/Gradle tests and Android CI. No CI run has been observed for this branch. Device checks remain separate.

### Results review

Documentation and architecture are recorded in docs/patch-catalog.md. The native catalog, first manifest editor and hash-bound patch generation have production callers. Tests are authored but not executed. The Android CI workflow runs on main pushes and pull requests targeting main; this working branch has not had a CI run. Device verification remains pending. The branch includes the current main version bump and has no commits behind main.


## Native point-and-click resource replacement (2026-12-27)

- [ ] Discover unique existing PNG/WebP entries under res/mipmap* and res/drawable* in the selected APK. Implemented with bounded ZIP-entry enumeration; regression execution pending.
- [ ] Add a native Android picker for the target resource and replacement image. Implemented; regression execution pending.
- [ ] Validate image decoding, identical format and pixel dimensions, bounded bytes and exact original-entry SHA-256. Implemented; regression execution pending.
- [ ] Generate a strict ReplaceEntry bundle and pass it through the existing patch pipeline. Implemented; regression execution pending.
- [ ] Execute the new JVM regression tests and inspect the Android UI/build in CI.
- [ ] Device-check PNG/WebP replacement across density variants and install/signature behavior.

### Results review
The native editor handles one existing raster resource per generated patch set. It intentionally does not create resource-table entries, resize assets, rewrite adaptive-icon XML or batch all density variants. Tests are authored; no execution result is claimed.


## Native manifest metadata and SDK editors (2026-12-27)

- [ ] Add point-and-click editors for min/target/max SDK metadata and application string metadata using existing typed manifest operations. Implemented; regression execution pending.
- [ ] Validate SDK ordering, metadata name/value pairing, duplicate/conflicting metadata operations and exact manifest fingerprint. Implemented; regression execution pending.
- [ ] Run JVM/Gradle tests and Android CI; verify the compiled manifest editor on device. Pending.

### Results review
The native manifest form now emits supported SDK integer and application metadata operations. SDK cross-field ordering is checked when the relevant values are both supplied. Existing AxmlEditor remains the only writer; no new manifest rewrite path was added. CI and device verification are not claimed.


## PR #41 review findings (2026-12-27)

- [x] Keep the exact generated raster-resource target visible in the patch-set summary description.
- [x] Fully decode original and replacement raster data before generating a patch, with a 16-megapixel input cap and sampled 4-megapixel decode budget.
- [x] Discover valid locale-qualified resource folders, including region casing and BCP-47 `b+` qualifiers.
- [x] Add regression coverage for locale-qualified discovery and target-path preview.
- [ ] Run JVM tests, lint, debug/release builds and inspect CI results.

### Results review

The resource patch description now names the exact archive path, so changing the selector cannot hide which resource the generated operation targets. Image validation now performs a real BitmapFactory decode after bounded header inspection; decoded bitmaps are recycled immediately. Locale path matching permits uppercase and plus characters without relaxing the filename or resource-directory constraints. Tests are authored; CI execution is pending.


## Main CI regression follow-up (2026-12-27)

- [x] Fix the unrelated unit-test compilation failure by importing `StaticArtifactSet` in `StaticArtifactSetTest.kt`; production type already exists in the models package.
- [ ] Re-run main CI and resolve any remaining failures.


## Backlog reconciliation (2026-12-27)

Request: proceed with open backlog items. A pass against the actual code found P2.1 and P3.2 (as scoped) already fully implemented by earlier work, with only their checkboxes left stale; P3.3 and P6.1 were already accurately described by existing status notes just above their checkboxes, which this pass left as is. Confirmed still genuinely open, not touched in this pass:

- ~~P2.2 `DiagnosticBackend` lifecycle interface~~ — done 2026-12-27 (see P2.2's own line in the plan above); this entry is stale.
- P3.3's advisory-data half (above).
- P5.1 fixture modules (`:fixture-jvm`, `:fixture-native`, an obfuscated R8 variant and mapping, Flutter AOT if feasible) — none exist.
- P5.2 a scenario *runner* that drives operations against a live target during recording — `ScenarioEvaluator` (post-hoc, checks a finished session against a spec) exists; a live runner does not.
- P6.2 a `profileable` build variant (`src/profileable/AndroidManifest.xml` or build type) to exercise `isProfileableByShell` detection on a real build — not added.
- P6.4 device tests (service kill/recovery, resource use, retention, redaction) — needs a device.
## Patch workspace APK selection and manifest defaults (2026-12-28)

- [x] Populate manifest editor defaults from the selected APK's package metadata; omit unchanged values from generated patch sets.
- [x] Gate installed-app enumeration and APK extraction on an active root grant; validate `pm path` output with the shared installed-APK path policy and merge the base plus split APKs through the existing pipeline.
- [x] Add mapper and Compose instrumentation coverage for populated fields and installed-app selection.
- [ ] Verify unit tests, lint, release build and emulator instrumentation on the current main CI run; test root extraction on a rooted device.

## Remaining native resource and manifest editors (2026-12-27)

- [x] Fix PR #42 findings: scope duplicate checks to selected components, accept Unicode Java identifiers, and reset drafts by stable APK-selection identity.
- [x] Add activity-alias discovery plus create/update/remove operations, target-activity validation, optional label/permission, enabled/exported state, native UI and patcher coverage. Tests authored; CI execution pending.
- [x] Add compiled string/color discovery through ARSCLib and exact-configuration resources.arsc replacement generation.
- [x] Add native string/color editor UI and patch-workspace wiring.- [x] Add regression fixtures for activity aliases, Unicode names, unrelated duplicate declarations, and compiled resource table values.
- [ ] Verify ARSCLib 1.4.0 API compatibility by running the resource-table regression tests in CI.
- [x] Implement coordinated PNG/WebP density-variant family replacement with per-entry hashes and exact original dimensions. Regression tests authored; CI execution pending.
- [x] Implement adaptive-icon XML discovery and resource-table resolution for existing raster-backed foreground/background/monochrome layers; reuse single-image or density-family replacement. Vector layers remain unsupported. Tests authored; CI execution pending.
- [x] Implement exact-component intent-filter append, replace and remove operations for actions, categories and common data attributes. Tests authored; CI execution pending.
- [x] Add native intent-filter editor UI, discovery, strict patch bundle parsing and APK patcher dispatch. Tests authored; CI execution pending.
- [ ] Run JVM tests, lint, debug build and release build; resolve every failure.
- [ ] Device-check resource rendering, density selection, adaptive icons and component/intent-filter behavior.

### Results review
The three automated review findings on PR #42 are addressed in source and regression coverage. The component editor now includes activity aliases. A first compiled string/color editor uses ARSCLib to edit a single exact resource configuration and replaces the hash-bound resources.arsc entry through the existing patch pipeline. Tests have been authored but have not yet been executed. Adaptive icons, density families and intent-filter editing remain outstanding.


## PR #42 review findings (2026-12-27)

- [x] Scope ambiguity checks to the exact component keys being changed; unrelated duplicate declarations do not block unique targets.
- [x] Validate component names with Java identifier rules rather than ASCII-only matching; retain Unicode names.
- [x] Key component draft state to the selected APK's stable selection ID, not its display name.
- [x] Add regression tests for unrelated duplicates and Unicode component names.
- [ ] Run JVM tests, lint, debug/release builds and inspect CI results.

### Results review

The two generator findings are covered by regression tests. The remaining Compose state issue is fixed by using the APK selection ID for both filter and desired-state draft state. The component editor call site already supplies this ID; the function signature now consumes it. Test and CI execution remain pending.


## PR #42 CI compatibility follow-up (2026-12-27)

- [x] Replace resource-table editor calls that targeted the newer ARSCLib API with the pinned 1.4.0 `ValueType`, `ValueItem` and `Entry` APIs.
- [x] Keep plain-string edits separate from complex/style entries and retain only literal ARGB8 color values in the color editor.
- [x] Add/adjust resource-table fixtures to use the pinned library's value API.
- [ ] Re-run PR CI; resolve remaining compile or regression failures before merging.



## Android unit-test regression repair (2026-12-27)

- [x] Allow valid package-relative activity-alias names in both AXML editing and patch-set validation.
- [x] Correct UTF-8 binary-manifest fixture lengths so Unicode component names are encoded correctly.
- [x] Use `TableBlock.getBytes()` instead of the mutable bytes view when serializing ARSCLib fixtures.
- [x] Remove the activity-alias false positive from the UI-state sensitive-field scanner.
- [x] Mark the related-events test fixture as trace schema v5 before assigning correlation IDs.
- [x] Align flame-outline toggle labels with the documented UI wording.
- [x] Make the malformed DEX test corrupt the actual class-data header.
- [ ] Resolve the two lifecycle-injection regression failures without weakening their behavioral assertions.
- [ ] Run the full unit-test suite, lint and Android build in the repository's local CI; verify the workflow outcome before merging.

### Results review

The first repair pass addresses the deterministic fixture and validation defects identified in run 52175552583. The two lifecycle-injection failures remain open pending a focused diagnosis; no assertion has been weakened. CI verification is pending.


## Post-merge Android regression follow-up (2026-12-27)
- [ ] Fix binary XML string-pool encoding for labels containing spaces while retaining strict attribute-name validation.
- [ ] Build valid ARSCLib resource-table fixtures with explicit packages and verify serialized `resources.arsc` size before ZIP insertion.
- [ ] Preserve stable trace-category identifiers in related-event filter haystacks.
- [ ] Resolve the remaining Frida lifecycle-injection assertions from the latest merged-main CI report.
- [ ] Run full unit tests, lint, release build, and emulator checks where enabled; record exact run evidence.


## Regression follow-up corrections (2026-12-27)
- [ ] Refresh ARSCLib table/package chunks before serializing resource fixtures; load the resulting bytes and assert package presence.
- [ ] Keep strict attribute-name validation separate from string-pool value encoding.
- [ ] Match the flame graph toggle labels to the established UI/test contract.
- [ ] Add post-assembly lifecycle-hook invariants and resolve the exact emitted-opcode mismatch in CI.
- [ ] Run all JVM tests, lint, release build, and emulator checks where enabled.


## CI follow-up after merged Android regression repair (2026-12-28)
- [ ] Replace `TableBlock.createEmpty()` in populated resource fixtures with `TableBlock()`; retain refresh, serialization, and reload assertions.
- [ ] Accept `CONST_STRING_JUMBO` and `INVOKE_STATIC_RANGE` in assembled lifecycle-hook validation, with opcode diagnostics on failure.
- [ ] Run the full JVM suite, lint, debug/release builds, and instrumentation APK compilation; record the exact run and outcome.


## CI follow-up after PR #58 merge (2026-12-28)
- [ ] Refresh mutated resource tables in both string/color and adaptive-icon patch generators before serialization; retain parse-back regression coverage.
- [ ] Normalize dexlib2 opcode names before lifecycle post-assembly validation; retain checks for compact/range forms and superclass result preservation.
- [ ] Run full JVM tests, lint, debug/release builds and instrumentation APK compilation; record exact CI run and outcomes.


## Main CI follow-up after PR #59 merge (2026-12-28)
- [x] Diagnose the six remaining `SmaliPatchTest` failures from main run `52197628531`: opcode names were uppercased but retained dexlib2 hyphen/slash separators, so comparisons against underscore constants still failed.
- [x] Normalize dexlib2 opcode punctuation (`-` and `/`) to `_` and add a direct regression test for compact and range opcode names.
- [ ] Run the focused lifecycle tests and full JVM suite, lint, debug/release builds and instrumentation APK compilation; record the new main CI run before considering the repair verified.

### Results review

Run `52197628531` confirms resource-table serialization and release/lint build now pass, but six lifecycle tests still fail because the emitted opcode names are `INVOKE-SUPER`, `CONST-STRING`, and `INVOKE-STATIC`, while the validator expects underscores. The failure is separator normalization, not the earlier case normalization. The follow-up fixes the exact mismatch and adds regression coverage; verification is pending.


## Follow-up after PR #60 CI (2026-12-28)
- [x] Confirm lifecycle injection output is correct; two remaining failures were test assertions comparing raw lowercase dexlib2 opcode names against uppercase underscore names.
- [x] Normalize test opcode assertions through `FridaLifecycleInjector.normalizeOpcodeName`, matching production validation.
- [ ] Re-run focused lifecycle tests and full CI; merge only after required checks pass and verify the resulting `main` CI run.

### Results review

PR #60 CI reduced the lifecycle failures from six to two. The two remaining failures report the expected instruction sequence (`invoke-super`, `move-result`, `const-string`, `invoke-static`, `return`); the implementation emitted the correct instructions, but tests compared raw dexlib2 names with uppercase enum-style names. The test assertions now use the production normalization helper. Verification remains pending.


## Android instrumentation compile follow-up (2026-12-28)
- [x] Diagnose `ScreensTest.kt` compile failures: two `PatchActions` fixtures supplied zero-argument lambdas for the four-argument `onBuild` callback.
- [x] Update both fixtures to accept `(SigningSecrets, String?, Set<String>, Set<FridaLifecycleHook>)` while preserving the build counter assertion.
- [x] Record the fixture contract lesson.
- [ ] Verify Android instrumentation compilation and all required CI; merge only when green, then verify `main` CI.

### Results review

The lifecycle unit tests now compile and pass in the supplied run. The build proceeds to Android instrumentation compilation, where two stale `PatchActions` test lambdas fail against the current four-parameter `onBuild` API. The test fixtures now match the API; CI verification is pending.


## Follow-up: second stale patch callback fixture (2026-12-28)
- [x] Correct the remaining `PatchActions` fixture in `patchShowsTheSigningFieldsOnlyOnceAKeystoreIsChosen`; it also supplied a zero-argument `onBuild` lambda.
- [ ] Verify the complete Android CI run on the follow-up PR; update this result after CI.

### Results review

The first follow-up changed the blocked-build fixture but missed the signing-fields fixture. Main CI identified the remaining zero-argument callback at `ScreensTest.kt:143`. Both `PatchActions` fixtures now accept the four callback parameters. Verification is pending.

## On-device LFM3 agent foundation (2026-12-28)

Decision: retain Liquid AI LFM3-1.7B and select an **abliterated** checkpoint. The initial quantization candidate is the mradermacher importance-matrix Q4_K_M build derived from FrostWolfAI's Heretic-v2/ARA abliterated checkpoint. Do not silently substitute the standard model or another family. Keep the model asset signed, checksum-pinned, privately stored and verified before every load.

Implementation sequence:
- [x] Record the agent architecture and trust boundaries; define the first bounded tool catalog and strict LFM3 tool-call parser.
- [x] Make native inference accept role-aware multi-turn conversations and format LFM3 tool catalogs and tool responses correctly. Kotlin preserves system/user/assistant/tool roles; JNI emits LFM3 `<tool_response>` blocks and escapes untrusted content.
- [x] Add a bounded agent loop with cancellation, step and output budgets; tool results must come from Kotlin handlers, never model claims.
- [x] Connect read-only APK and diagnostic tools: bounded installed debuggable APK metadata inventory, current recording status, patch catalog search and attached exported-report summary. Device-changing actions remain approval proposals using existing one-shot ActionApprovals.
- [x] Add UI progress, bounded tool-call/result summaries, cancellation and audit events without persisting prompts, credentials or conversation content.
- [x] Add regression coverage for parser attacks, unknown tools, loop budgets, cancellation, tool-result provenance and safe APK metadata projection.
- [ ] Verify full JVM tests, lint, debug/release builds and instrumentation compilation through GitHub CI.
- [ ] Benchmark abliterated Q4_K_M candidates on physical Android devices for tool-call accuracy, task completion, latency, peak memory, thermal behavior and refusal behavior before declaring a production default.

### Results review

The first foundation change defines four allowlisted tools: list debuggable targets, read an explicitly attached report summary, and create approval-gated proposals for recording or installed-APK analysis. It does not grant shell, arbitrary root, network, file-write or direct destructive operations. CI caught and drove fixes for the parser-test JSON import, role-aware assistant callsite, the required UI callback, and a JUnit 4 coroutine test returning a non-Unit value. Full CI verification remains pending. Android test compilation caught the new required agent callback missing from the direct AssistantActions constructor in ScreensTest; that callsite is updated. The JUnit 4 coroutine test returning a non-Unit value is also corrected. API 24/34 instrumentation exposed a BridgeScreenTest helper assuming a matched text node always owns the custom accessibility action; the helper now locates the node by action label. The model candidate is a research selection, not yet device-validated.


## On-device agent read-only tool expansion (2026-12-28)

- [x] Add bounded installed-debuggable-APK inspection: version, SDK levels, requested permissions and declared components only; no paths, arbitrary files or non-debuggable packages.
- [x] Add current recording/evidence status as a read-only tool.
- [x] Show bounded tool call/result summaries in the assistant UI while keeping raw tool payloads out of the audit log.
- [x] Audit agent start, completion, failure, cancellation and per-tool start/completion without storing prompts, credentials or report content.
- [x] Add parser, progress-summary and APK-projection regression tests.
- [ ] Verify JVM tests, lint, debug/release builds and instrumentation compilation through GitHub CI.
- [ ] Validate the new PackageManager inventory and agent UX on physical Android devices.
- [x] Add a one-shot approval-gated handoff from the agent to the native Patch workspace, restricted to installed debuggable apps and capabilities marked NATIVE_EDITOR plus engineSupported. Approval only selects/extracts the APK and opens the workspace; the operator configures and builds.

### Results review

The agent can now inspect a selected installed debuggable APK's package metadata and declared components, read the current recording state, and consume an explicitly attached exported report. Read-only APK output is projected to a fixed schema and capped per collection; it never exposes source paths or arbitrary metadata. Tool progress shows which operation ran and a content-light result summary. The agent can propose a native Patch workspace handoff, but Kotlin validates the package and capability, and the operator must approve before APK extraction and navigation. No patch is authored or applied automatically. Audit records contain operation labels/status only, not prompts or payloads. CI and device validation remain pending.


## Recorder and live-profiling hardening (2026-12-28)

- [x] Replace string-only optional-capture refusals with stable typed codes for accessibility, target build kind, logcat root, call-capture root, and invalid call-capture configuration. Preserve operator-facing messages and test each refusal path.
- [x] Make Simpleperf capture temporary files self-cleaning on success, empty capture, malformed conversion, and shell exception. The raw perf.data and protobuf report are deleted in a non-throwing finally path.
- [ ] Verify JVM tests, lint, Android builds, and instrumentation compilation in GitHub CI.
- [x] Wire live Simpleperf through the real libsu root shell, runtime `/system/bin/simpleperf` executable check, explicit one-recording UI opt-in, bounded main-process capture, profile parsing and temporary-file cleanup. [ ] Validate the binary path and a real capture on a rooted physical device.

### Results review

The recorder exposes machine-readable refusal codes at the UI boundary. Simpleperf now runs from the production recorder through libsu's root shell, with executable probing, an explicit UI opt-in, a bounded capture and private temporary-file cleanup. Regression tests cover refusal codes, command construction, conversion and cleanup. Latest Android CI is pending; no device capture was performed.


## Recorder lifecycle CI repair and integration coverage (2026-12-28)

- [x] Fix the flame-graph screen fixture to use actual newline-delimited folded stacks.
- [x] Focus the bookmark field before typing; the custom field does not expose RequestFocus until it is clicked.
- [x] Make MCP timeline page tests use completed sessions, matching the production rule that only stopped exported reports can be paged.
- [x] Add an Android-free recorder lifecycle state machine used by the foreground service and sampler for start admission, service promotion, stop/cancellation, natural completion, and restore success/failure; cover stale sampler tokens and every legal/illegal transition in JVM tests.
- [x] Retain AtomicFile instrumentation coverage for checkpoint persistence, corruption preservation, and recovery across separate store instances.
- [x] Extract production restore orchestration behind injected read/apply operations; test fake-store success, empty store, failed read/retry, overlapping restore refusal, and cancellation propagation.
- [ ] Verify unit tests, instrumentation, lint and builds in GitHub CI.


### Recorder lifecycle implementation results (2026-12-28)

The foreground service now reports successful promotion before the recorder can enter RECORDING. The sampler receives a generation token from the lifecycle state machine; explicit stop and service destruction invalidate it synchronously, so a cancelled sampler's finally block cannot overwrite the stopped checkpoint. Natural sampler termination is accepted only for the still-current generation. Checkpoint restore has explicit RESTORING, STOPPED/IDLE and RESTORE_FAILED transitions, including retry admission. The existing SamplingLoop JVM tests and AtomicFile instrumentation tests remain complementary coverage; new lifecycle tests pin the actual production transition authority. CI pending.


### Fake-store restore seam results

The same RecorderCheckpointRestore orchestration now runs in production and JVM tests. It applies only recovered snapshots, converts unfinished checkpoints to stopped/interrupted/unexported state, leaves corrupt storage untouched on read failure, refuses overlapping restores before touching storage, and propagates cancellation while leaving the lifecycle in a retryable failure state.


### Recorder-loop stop-race follow-up (2026-12-28)

- [x] Prevent optional per-sample capture work from starting after the recorder generation is invalidated between sample publication and `afterSample`.
- [x] Add a deterministic regression test proving stop-raced samples do not launch optional capture work or schedule another pause.
- [ ] Verify the focused and full JVM suites in GitHub CI; device lifecycle validation remains separate.

### Results review

`SamplingLoop` now checks that its generation remains active after publishing a sample and before running optional capture work. This closes a stop race where Frida/logcat work could begin after explicit stop. The new test covers the exact interleaving. CI is pending; no local tests were run. Live Simpleperf is now connected to the production recorder behind an explicit opt-in; physical-device validation remains pending.


### Live Simpleperf production wiring (2026-12-28)

- [x] Add a one-recording Simpleperf opt-in to Record UI and SavedStateHandle; default remains off.
- [x] Require root both when enabling the option and immediately before service start.
- [x] Verify `/system/bin/simpleperf` with `test -x` through libsu's real root shell; capability reporting distinguishes verified, unavailable and unprobed.
- [x] Capture only the selected package's main process for a bounded 10-second interval; convert using `report-sample --protobuf` and the existing verified decoder.
- [x] Keep raw and converted files in app-private cache storage and remove them on every capture outcome; cancel the capture job on every stop path.
- [ ] Verify JVM tests, Android builds and instrumentation compilation in GitHub CI.
- [ ] Validate the executable path and a real capture on a rooted physical device.

### Results review

The previously isolated Simpleperf backend is now called by the production recorder. It is never run implicitly: the operator must enable the option for the next recording. The recorder verifies root and executable availability, waits for the selected app's main process, captures for ten seconds, parses the generated folded stacks and attaches them to the session. Temporary files are held in app-private cache storage and cleanup is best-effort/non-throwing. Stop invalidates the profiling job; an already executing shell command is bounded by the capture duration and runs its cleanup before returning. No physical device was available, so the fixed system path, libsu execution and real output remain unverified.


## Native Azphalt model acquisition (2026-12-28)

- [x] Remove the mandatory external Azphalt Store activity handoff from the Assistant model-selection path.
- [x] Browse the host-scoped Azphalt Repository API for free LFM3 model packages supporting the model media domain.
- [x] Download package archives directly, verify the repository-published SHA-256 digest, then independently verify the signed AZP archive and pinned signer before parsing the model manifest.
- [x] Add an in-app model catalog and selection flow; preserve the existing private model-weight installation and inference paths.
- [x] Update screen-preview and instrumentation call sites for the new selection action; add catalog-state regression coverage.
- [ ] Verify JVM tests, lint, debug/release builds and instrumentation compilation through GitHub CI.
- [ ] Verify catalog discovery and a complete model install/inference on a physical Android device.

### Results review

The Assistant now queries Azphalt's public Repository API directly with Rifling's host app ID, mediaDomains=model, and the asset,llm package kinds. It excludes paid packages, filters to the requested LFM3-1.7B abliterated family, follows API pagination, downloads the selected .azp, checks its published fileDigest, and then applies the existing pinned-signature and manifest validation. The Assistant UI renders catalog choices in-app; no Azphalt Store activity is launched. The model weights remain separately downloaded from the signed asset URL by the existing private-storage installer. CI and physical-device validation are still pending.

## Recorder CI compilation repair (2026-12-28)
- [x] Update call-capture tests to assert typed refusal messages and preserve the invalid-configuration assertion.
- [x] Pass typed refusal messages to the notice mapper while retaining the existing notice text/action assertions.
- [x] Restore the missing parameter list on the backtick-named capture-refusal test.
- [x] Make the AtomicFile integration fixture accept suspend test bodies so production restore orchestration can run inside `runBlocking`.
- [ ] Verify the full GitHub Actions run on the resulting `main` commits. No local tests were run.

### Results review

Run `52378238707` exposed stale tests after `RecorderRules.captureRefusal` changed from `String?` to `CaptureRefusal?`, a missing `()` in a backtick-named test declaration, and a non-suspend AtomicFile fixture invoking suspend restore orchestration. The four source repairs are committed directly to `main`; CI verification is pending.


## Recorder restore and sampler CI follow-up (2026-12-28)
- [x] Make checkpoint restore apply callbacks non-null and invoke them only when a checkpoint was actually recovered; empty stores must return to IDLE without a spurious apply.
- [x] Correct the sampling-loop test's active-check script to account for the post-publication stop-race guard while retaining the intended two samples and termination during the third query.
- [ ] Verify Android CI and emulator instrumentation on the resulting main commits. No local tests were run.

### Results review

The failed run 52392469317 exposed two restore assertions because the orchestration called apply with null for an empty store, and one sampler assertion because its scripted active-check count predated the additional post-record stop check. The production restore API now makes absence explicit by skipping apply and accepting only a recovered checkpoint; the sampler test still checks the stop-during-third-query behavior with the correct check count. CI verification is pending.


## Main emulator regression follow-up (2026-12-29)
- [x] Diagnose the API 24/29/31/34/36 instrumentation failures from run [52413267623](https://github.com/HereLiesAz/rifling/actions/runs/52413267623): the empty-store test still asserted that the restore callback ran with a null checkpoint, contradicting the production restore contract; the bookmark UI test typed into a merged label node that had no `RequestFocus` action.
- [x] Keep the empty-store integration test aligned with the non-null apply contract: an empty store returns `EMPTY`, leaves lifecycle `IDLE`, and never invokes apply. This correction is already on main before the failing run's source SHA.
- [x] Change the bookmark UI test to target the actual editable semantics descendant (`hasSetTextAction()`, unmerged tree) and invoke `SemanticsActions.SetText` directly, because this component does not expose `RequestFocus`.
- [ ] Verify the corrected tests and the full emulator matrix on the new main CI run [52414397327](https://github.com/HereLiesAz/rifling/actions/runs/52414397327).

### Results review

Run 52413267623's unit/build job passed, but emulator instrumentation failed on API 24 and API 29. The downloaded XML reports two failures: the stale empty-store callback assertion and bookmark text input against a node without `RequestFocus`. The first was already corrected in the restore integration test; the second is fixed in commit `e45900685df11d47ba9b028bab75281b78b4f75e`. The same two failures occurred on all five API levels (24/29/31/34/36). The corrected UI test now uses the editable descendant's SetText semantics action rather than `performTextInput`, which requires a focus action this component does not expose. The corrected run is pending; no pass is claimed.


## R8 fixture ground-truth follow-up (2026-12-29)
- [x] Inspect the first real `obfuscatedRelease` artifact from Android CI run [52413267623](https://github.com/HereLiesAz/rifling/actions/runs/52413267623). The APK and mapping were produced, but `ObfuscationTarget` was absent from `mapping.txt`: R8 had removed the unreferenced class instead of renaming it. The previous null placeholders were therefore not yet safe to populate.
- [x] Add a narrowly scoped `-keep,allowobfuscation` rule so R8 retains the fixture class and method while remaining free to rename them; add `:fixture-app:verifyObfuscatedReleaseMapping` to fail if either mapping is missing or unchanged.
- [x] Populate `fixture-app/expected.json` with the real mapping-file digest and obfuscated names from corrected CI artifact 52418116315; preserve the exact 751-byte mapping as `expected-mapping.txt` and add an independent digest + retrace regression against the fixed expectations.
- [ ] Verify the new R8 mapping task and Android CI run on main.

### Results review

The first artifact exposed that R8 tree-shook the supposedly obfuscated class. The narrowly scoped keep-but-allow-obfuscation rule fixed the fixture. The corrected artifact from run 52418116315 contains the retained, renamed class and method. Its exact mapping bytes were preserved (SHA-256 `a3858e2956765b45ef9180ad53cc422b40bf37c0709253505e7e715d3c28ea4b`); `expected.json` now records the observed class and method names, and `MappingRetracerGroundTruthTest` checks the digest and retraces obfuscated `a.a` to `ObfuscationTarget.sumOfSquares` at original line 10. The app JVM test source set includes the fixture contract and mapping snapshot. This is implementation coverage only; the mapping Gradle task and new regression remain unverified by a post-change CI run.


## Frida trace dependency security update (2026-12-29)
- [x] Resolve the `minimatch` advisories in `tools/frida/trace`. Dependabot runs [52414625990](https://github.com/HereLiesAz/rifling/actions/runs/52414625990) and [52414982511](https://github.com/HereLiesAz/rifling/actions/runs/52414982511) showed `frida@17.32.0` requires `minimatch@^10.0.1`, while the patched version is `11.0.10`. Added the narrowly scoped `frida.minimatch=11.0.10` override and committed the regenerated lockfile. The dedicated Frida Trace Build run [52415338433](https://github.com/HereLiesAz/rifling/actions/runs/52415338433) passed a clean `npm ci` and compiled the trace agent successfully. Its compiled `trace.js` artifact has the same Git blob SHA-1 as the checked-in `app/src/main/assets/frida/trace.js` (`3fdcff6e4625b51744cc22743fc9610a8db6ce83`), so no generated asset change was needed.


## Release hand-off configuration blocker (2026-12-29)
- [ ] Restore the repository Actions variable `WORKFLOWS_GATEWAY_URL` required by `.github/workflows/android-github-release.yml`. The release hand-off runs [52415121587](https://github.com/HereLiesAz/rifling/actions/runs/52415121587), [52415135472](https://github.com/HereLiesAz/rifling/actions/runs/52415135472) and [52415205399](https://github.com/HereLiesAz/rifling/actions/runs/52415205399) failed before dispatch with `Repository variable WORKFLOWS_GATEWAY_URL is not configured`. This is repository configuration, not an application build failure; the correct endpoint cannot be inferred or safely invented. Re-run release hand-off after the variable is restored.


## Current main CI queue (2026-12-29)
- [ ] Android CI run [52415675976](https://github.com/HereLiesAz/rifling/actions/runs/52415675976) targets the current source test set at `4241fb89` and is pending. It includes the DEX class-byte range/digest/truncation tests, split Application hierarchy and multi-ABI tests, JSON/MCP class-byte provenance tests, R8 mapping verification, and the recorder bookmark semantics correction. Earlier run [52414688377](https://github.com/HereLiesAz/rifling/actions/runs/52414688377) remains in progress and is holding the queue; no result is claimed for the current run.
- [x] Frida dependency override/lockfile verified by [Frida Trace Build 52415548371](https://github.com/HereLiesAz/rifling/actions/runs/52415548371); clean install and agent compilation succeeded.

## Documentation audit and overhaul

- [x] Inventory the repository's Markdown documentation, including front-facing docs, guides, architecture/design records, capability references, API and trace-format contracts, setup/build/release instructions, troubleshooting, tool READMEs and contributor/developer instructions.
- [x] Audit the documentation against current source, build configuration, CI triggers, security boundaries, supported formats and known device limitations. Preserve the original capability audit as a dated historical record; label the patch catalog roadmap and UI redesign record so neither is mistaken for current status.
- [x] Rewrite the root `README.md` around Rifling's current Android app, bridge, diagnostics, APK workspace, assistant, security model, setup and authoritative documentation links.
- [x] Rewrite `UI.md` to describe the embedded Flutter browser interface and its pinned build-time asset flow.
- [x] Rewrite `docs/assistant.md` to match direct Azphalt Repository model acquisition, signed local model storage and the bounded LFM3 agent trust boundary.
- [x] Refresh `docs/compatibility.md` and `docs/capability-status.md` to distinguish build declarations, x86_64 emulator CI, root requirements and physical-device gates.
- [x] Correct stale Simpleperf and trace-v5 statements in `docs/native-diagnostics.md` and `docs/trace-format.md`; reconcile patch editor status in `docs/static-build-analysis.md` and `docs/patch-catalog.md`.
- [x] Rewrite `docs/device-verification.md` as a physical-device checklist, including service lifecycle, trace-v5 import, Simpleperf, model and APK patch validation.
- [x] Replace the obsolete UI redesign plan with a current design record; update workflow documentation and consolidate Frida trace verification into the single local Android CI workflow.
- [x] Review remaining architecture, MCP, Frida, producer, update, tool and contributor docs; keep historical audit material explicitly identified as historical rather than rewriting its original findings.
- [x] Review links, commands, workflow names, API/ABI declarations and version references in the updated front-facing documentation.

### Results review

Completed on main. The root README and browser UI guide were rewritten, the assistant and compatibility/capability docs were reconciled with current code, and stale Simpleperf, trace-v5, patch-workspace and emulator-CI claims were corrected. The old UI redesign plan is now a current design record. The historical capability audit remains unchanged and is explicitly paired with current status documentation. Physical-device limitations remain documented rather than being presented as verified.

## Recorder service lifecycle integration and trace-v5 fixture import

- [x] Add an Android instrumentation test that starts the real DiagnosticRecorder, promotes the real foreground service, waits for production samples, stops the service, and verifies the final AtomicFile checkpoint.
- [x] Extend the installed debug fixture app to generate a producer-authentic schema-v5 report only after explicit correlation/value-digest opt-in; assert digests are retained and raw values are absent.
- [x] Add an Android instrumentation path that generates a schema-v5 report with the shipped PassiveTrace producer, imports it through DiagnosticRecorder.importTrace into a stopped session, and verifies the imported and checkpointed correlation/digest fields.
- [ ] Verify the new service lifecycle and v5 fixture/import tests across the Android CI emulator matrix; resolve every failure without weakening behavioral assertions.
- [ ] Keep process-kill/reboot recovery, notification denial, rooted-device capture and OEM-specific service behavior open for physical-device verification.

### Results review

Production-path and fixture instrumentation source has been added. This is stronger than a hand-authored JSON parser fixture: the app and fixture app both generate the v5 document with the shipped producer, and the app test passes those exact bytes through the real stopped-session import path. The foreground-service test uses the app's real recorder/service/sampler and verifies the saved AtomicFile state. The follow-up also replaces the remaining charset-name conversion in `PassiveTraceImportTest` with explicit UTF-8 decoding, matching the already-correct recorder integration test. GitHub CI has not yet confirmed these additions; no pass is claimed. Android CI run [52417000013](https://github.com/HereLiesAz/rifling/actions/runs/52417000013) exposed a compile error in both new AndroidTest files: Kotlin resolved ByteArrayOutputStream.toString to the Charset overload, but the tests passed a charset-name String. Replaced both conversions with explicit `String(bytes, Charsets.UTF_8)` construction. The artifact confirms all 1,326 JVM tests passed and the Frida trace install/compile/asset comparison step passed. The build-test job and all five emulator jobs (API 24, 29, 31, 34 and 36) failed at the same AndroidTest Kotlin compilation step; lint/release was still running at the last check. The follow-up run [52418116315](https://github.com/HereLiesAz/rifling/actions/runs/52418116315) is pending at commit `6313386b`; it includes the corrected UTF-8 conversions, foreground ActivityScenario and cleanup guards. No pass is claimed.

## Approved six-workstream completion pass (2026-12-28)

The owner approved completing the local LFM3/MCP integration and the five remaining implementation tracks. Work is committed directly to `main` as it progresses. GitHub CI is the only test authority; no local tests are run. Physical-device gates stay open until an owner/device run supplies evidence.

### 1. LFM3 MCP/API integration
- [x] Share the MCP report section allowlist with the local agent tool schema.
- [x] Expose archived-report listing, bounded report pagination and bounded literal report search to LFM3 through typed tools.
- [x] Dispatch through the same `McpDiagnosticProtocol` used by HTTP, including stopped-report checks, report-id validation, archive SHA-256 verification, section allowlist and bounded results.
- [x] Extract the in-process MCP adapter and add adapter, parser and schema regression tests.
- [x] Keep package inspection, recording status, patch-catalog search and approval-gated proposals in the existing typed local tool registry; no generic route proxy or unrestricted MCP client.
- [ ] Verify the expanded tool schema, dispatcher and tests in GitHub CI.
- [ ] Verify LFM3 model installation/inference/tool-call reliability on physical devices.

### 2. CI and recorder/trace verification
- [x] Replace the emulator-runner multiline shell conditional with a single-line script. The previous script failed after the Gradle test tasks had completed because the shell received an unterminated `if`.
- [x] Make the R8 fixture method reachable from its manifest Activity so the mapping check measures a real retained method.
- [x] Add a non-debuggable `profileableRelease` app variant and API-34 instrumentation assertion for `isProfileableByShell`.
- [x] Wire generated branding/Refrida assets to every asset-merge task, including `mergeProfileableReleaseAssets`, rather than only debug/release.
- [ ] Verify the corrected shell script across all API matrix jobs and API-34 release/profileable/obfuscated fixture runs.
- [ ] Verify the R8 mapping assertion on GitHub CI.
- [ ] Verify recorder foreground-service lifecycle and producer-generated trace-v5 import on the full matrix.
- [ ] Resolve any remaining failures without weakening assertions.

### 3. Audit logging, redaction and archives
- [x] Add a native audit-log viewer, bounded JSONL export and configurable event-count retention.
- [x] Complete pairing-attempt audit coverage across success, wrong PIN/lockout, malformed input and route-level lockout refusal; tests cover malformed and pre-check lockout outcomes.
- [x] Add native editing/validation for bounded operator redaction patterns and opt-in trace-symbol/static-mapping per-field policies.
- [x] Redact imported allocation, contention and ANR labels; record when trace/mapping symbol names were redacted and suppress invalid retracing/association.
- [x] Archive stopped sessions automatically as redacted local-only entries; only explicit exports are visible through MCP, including after index recovery.
- [x] Add native reopening of archived sessions and aggregate archive byte quotas alongside count and age retention.
- [ ] Verify audit, redaction and archive regression tests in GitHub CI and inspect the native UI on emulator.

### 4. Capability reporting and live scenarios
- [x] Add a non-invasive Perfetto executable probe and distinguish binary availability from unsupported live capture.
- [x] Improve root-state detection when libsu has not initialized its cached shell yet.
- [x] Add three bounded live scenarios with launch-intent/process assertions, deadlines and cancellation on stop.
- [x] Add a shell-profileable release variant and instrumentation check (also listed under CI).
- [x] Keep sampling in the backend lifecycle and centralize optional Frida/Simpleperf/Logcat resource ownership, replacement and terminal cleanup in `DiagnosticCaptureLifecycle`; lifecycle regression tests are authored.
- [ ] Verify capability probes and live scenarios on physical devices; emulator visibility is not proof of OEM/root behavior.

### 5. Patch catalog and Frida Gadget
- [x] Add pre-build patch dependency/conflict validation for duplicate manifest targets, alias removal/filter conflicts and alias creation ordering.
- [x] Add native controls for non-default Gadget loopback address, port, conflict policy, on-load behavior, teardown and runtime; persist non-secret settings in provenance.
- [x] Keep Gadget listeners loopback-only; reject non-loopback addresses.
- [x] Candidate discovery already covers the six supported Application/Activity/ContentProvider lifecycle hooks and inherited app classes.
- [x] Add regression coverage for ContentProvider return-register preservation, multiple hooks on one class, and inherited lifecycle hooks spanning multiple DEX files. Correct opcode normalization and DEX-version decoding in these assertions.
- [x] ABI packaging regression: APK patch fixtures now retain both supported runtime ABIs and assert 16 KiB alignment for each stored native library.
- [x] Gadget configuration regression: exercise all four explicitly supported ABI directories, full optional-setting serialization, deterministic config bytes, replacement of an existing config and staging-file cleanup.
- [x] Provenance regression: assert signed output records input/output hashes, per-patch before/after hashes, signer certificate fingerprint, signature verification status and an injected timestamp.
- [ ] Verify all Gadget, ABI packaging and provenance regression tests in GitHub CI.
- [ ] Device-check all supported lifecycle hooks, controller attachment, single-load behavior and install/signature/alignment on real apps.

### 6. Diagnostic evidence and analysis
- [x] Accurate virtual-memory trend reporting already exists and explicitly labels values as virtual size, not memory in use.
- [x] Add bounded, package-bound normalized allocation, contention and ANR JSON importers with strict schemas, provenance, redaction, Review sections, export and MCP sections.
- [x] Correlation and clock-alignment reporting already exists for trace/process/UI/call evidence, including unaligned trace events.
- [x] Extend MCP section coverage and add parser/section regression tests for imported evidence.
- [ ] Verify all new evidence importers and report sections in GitHub CI; add real collector-produced fixtures before claiming compatibility with raw Perfetto, heap-dump or bugreport formats.

### Results review
The implementation now includes the local LFM3 MCP adapter, audit/redaction/archive controls, capability probes and live scenarios, patch preflight and Gadget settings, profileable build verification, and normalized allocation/contention/ANR imports. Regression tests and documentation were added. **No new CI checks are marked passed yet.** Physical-device gates remain open. The remaining code-owned work is CI confirmation and any fixes it exposes. Physical-device validation remains owner/device dependent.


### Frida lifecycle regression repair (2026-12-29)

- [x] Repair the three failing `FridaLifecycleInjectorTest` cases: opcode assertions now use the same canonical normalization as the production injector, and the ContentProvider fixture is decoded using the DEX 039/API-28 version it actually assembles.
- [ ] Confirm the repaired JVM suite and Android emulator matrix in GitHub Actions. No CI pass is claimed until the run reports success.


### Patch workspace and Gadget regression coverage (2026-12-29)

- [x] Extend the APK fixture to include both supported packaged ABIs and assert 16 KiB alignment for both native libraries after patching.
- [x] Verify Gadget configuration is emitted identically to all four explicitly supported ABI directories, including every optional documented setting; verify replacement leaves no temporary or backup files.
- [x] Verify signed provenance serialization includes artifact hashes, patch before/after hashes, signer fingerprint, signature verification and deterministic test timestamp.
- [ ] Confirm the expanded regression suite in GitHub Actions. No local tests were run and no CI pass is claimed.


## Main CI repair follow-up (2026-12-29)
- [x] Restore the Android release workflow to the exact centralized tracker source recorded in the repository-ID registry. Remove the stale copied proxy that required the retired `WORKFLOWS_GATEWAY_URL` variable.
- [x] Normalize the ContentProvider lifecycle test's opcode names, matching the Activity and inherited-hook tests and production validation.
- [x] Keep the profileability assertion out of the ordinary debug instrumentation target and API levels below 31; retain the actual assertion when CI installs `profileableRelease` on API 34.
- [x] Superseded: SetText semantics changed the displayed text but did not update the controlled bookmark value. The current regression test now drives the actual pointer-input focus path and types through the editor.
- [ ] Verify the latest main Android CI run across JVM tests, all five emulator API levels, lint and release-configuration builds. Do not mark CI complete until GitHub reports success.
- [ ] Re-check the producer-generated trace-v5 import and foreground-service lifecycle tests in that same run.

The previous Android CI run 52441930350 was on the earlier Frida test commit. Its only JVM failure was the ContentProvider assertion still comparing raw opcode names; the later normalization commit fixes that specific test gap. Emulator artifacts showed the debug-target profileability assumption and a bookmark callback that received an empty label. The current fixes are committed, but a green run is still required. The Android release workflow now uses the registry's exact tracker and its subsequent hand-off run succeeded; central release execution is not a target-local CI test.


## R8 mapping verifier correction (2026-12-29)
- [x] Fix `verifyObfuscatedReleaseMapping` to tolerate R8 mapping-v2 metadata comments between a class header and its member entries. The prior parser stopped at the first `#` metadata line, falsely reporting the retained `sumOfSquares` method as missing.
- [x] Verify the corrected verifier through the successful `build-test` job in Android CI run [52503354715](https://github.com/HereLiesAz/rifling/actions/runs/52503354715). That job completed the full Gradle command, including JVM tests, fixture variants and `:fixture-app:verifyObfuscatedReleaseMapping`.
- [ ] Complete a fully green Android CI run. Run [52504784344](https://github.com/HereLiesAz/rifling/actions/runs/52504784344) confirmed the field text could appear while the controlled callback remained empty. The next run [52506599974](https://github.com/HereLiesAz/rifling/actions/runs/52506599974) uses a real touch on the labelled parent, asserts focus, and types with `performTextInput`.


## Central release tracker correction (2026-12-29)
- [x] Replace the stale gateway-dispatch proxy at `.github/workflows/android-github-release.yml` with the exact registered tracker source from `HereLiesAz/workflows/registry/1495600748/android-github-release-57374b22.source.yml` (commit `d82816c8f35ae18b7bda4da942554a0db196f132`). The prior tracker restoration was not actually present on `main`; the file still contained the legacy `WORKFLOWS_GATEWAY_URL`/OIDC `/dispatch` proxy.
- [x] Verify the central controller's repository re-sync and confirm the target file/manifest remain aligned with the registry. Sync run [52449290285](https://github.com/HereLiesAz/workflows/actions/runs/52449290285) completed successfully; the managed target tracker is controller-owned.
- [x] Verify a real Android GitHub Release execution after the correction. Central run [52449460065](https://github.com/Azcamehere/workflows-overflow/actions/runs/52449460065) completed successfully, including build/release and APK smoke test; the target commit has a successful terminal Check Run and outcome record.


## Android instrumentation failure diagnosis (2026-12-29)
- [x] Inspect all five emulator report artifacts from Android CI run [52448211380](https://github.com/HereLiesAz/rifling/actions/runs/52448211380). Every API lane failed the same single test: `ScreensTest.recordingBookmarkFieldSubmitsTheLabelAndClearsAfterward`, where the bookmark callback received an empty label. The JVM report artifact had no failures.
- [x] Superseded by the labelled-editor selector and real input-path corrections below. The merged label parent itself does not expose the editor's `SetText` action.
- [ ] Re-check all five emulator lanes, the R8 mapping task, fixture builds and full JVM tests. Do not treat the earlier cancelled build-test job as a build failure; it was cancelled after the fail-fast emulator failure and its follow-up artifact upload then had no files.


## Frida Gadget release and implementation status correction (2026-12-29)
- [x] Confirm the existing [frida-gadget-v17.32 release](https://github.com/HereLiesAz/rifling/releases/tag/frida-gadget-v17.32) is published and contains all four ABI archives plus `SHA256SUMS.txt`. The tag names Frida Gadget 17.32.3; the earlier proposed `frida-gadget-v17.32.3` tag does not exist and is not needed.
- [ ] Verify the full Gadget regression suite in a green GitHub Android CI run.
- [ ] Validate Gadget startup, controller attachment, single-load behavior, signing/alignment and all six lifecycle hooks on real devices/apps.


## Central tracker generator repair (2026-12-29)
- [x] Fix the central controller's tracker generator so target workflows preserve their trigger contract but contain only an inert `hand-off` job with no proxy marker, OIDC permission, gateway call or polling. Controller regression run [52503722940](https://github.com/HereLiesAz/workflows/actions/runs/52503722940) passed, including the release-centralization regression.
- [x] Trigger the documented target repository re-sync. Controller sync [52504017803](https://github.com/HereLiesAz/workflows/actions/runs/52504017803) completed successfully and wrote target commit `46097360f3aa89c0cbd875e14e6d1154ef476544`. The current managed workflow was re-read and confirmed to contain only the inert hand-off job, with no `WORKFLOWS_GATEWAY_URL` or proxy marker.
- [x] Verify the post-correction central release run [52504159692](https://github.com/HereLiesAz/workflows/actions/runs/52504159692) reaches a terminal result and is reflected in target commit `46097360f3aa89c0cbd875e14e6d1154ef476544` status and Check Run. The central build/release and APK smoke test both passed.
- [x] Inspect the first bookmark semantics correction in Android CI run [52503354715](https://github.com/HereLiesAz/rifling/actions/runs/52503354715). JVM tests, R8 verifier, fixture builds and build-test passed; all emulator lanes exposed the same incorrect SetText test interaction.


## Bookmark semantics test follow-up (2026-12-29)
- [x] Inspect API 36 report from run [52503354715](https://github.com/HereLiesAz/rifling/actions/runs/52503354715): the merged label parent does not expose `SetText`; the failed action was in the test selector, not the production bookmark callback.
- [x] Superseded: the sibling selector found the intended editor, but SetText still did not update the controlled bookmark state. The current test now uses touch injection and real text input.

- [x] Verify that a later controller re-sync recognizes the generated tracker and preserves the original registry source hash. Sync [52505914333](https://github.com/HereLiesAz/workflows/actions/runs/52505914333) succeeded; registry source SHA-256 remained `28da03bee80979b975e8dd8f5d9d278de59957a9b31e665638038b1bd48f426d` and the target tracker was regenerated without the temporary comment or gateway proxy.
- [ ] Verify the follow-up central release run [52506077496](https://github.com/HereLiesAz/workflows/actions/runs/52506077496) reaches a terminal outcome on the re-sync-triggering commit.


## Bookmark callback test interaction correction (2026-12-29)
- [x] API 29/31 reports after the sibling selector showed the visible text changed but the controlled bookmark callback remained empty. The SetText semantics action did not exercise the component's real controlled-value path.
- [x] Superseded: the labelled parent handles pointer input without exposing a semantics OnClick action, so the test must use `performTouchInput { click() }`, not `performClick()`.

- [ ] Verify real touch injection for ConveyField's pointer-input focus target in Android CI run [52506599974](https://github.com/HereLiesAz/rifling/actions/runs/52506599974): `performTouchInput { click() }`, assert focus, then type through `performTextInput`; verify the production bookmark callback on all five emulator APIs.


## Ktor LAN HTTPS engine correction (2026-12-29)
- [x] Confirm the startup failure's root cause: `buildServer` configured `sslConnector` on CIO, whose server engine does not implement HTTPS.
- [x] Replace the server engine with Ktor Netty for both loopback HTTP and opt-in LAN HTTPS; retain the existing PKCS#12 certificate, fingerprint and no-cleartext-LAN guard.
- [x] Add a regression test that starts the production LAN TLS server and asserts the TLS-capable Netty engine is running.
- [ ] Verify JVM tests and Android build through GitHub Actions; do not mark the runtime fix verified until CI reports success.


## Azphalt model catalog HTML response (2026-12-29)
- [x] Confirm the catalog client used the `www.azphalt.store` hostname while Azphalt canonical Repository API examples and deployment verification use `https://azphalt.store`.
- [x] Switch the catalog and package-detail client to the canonical API hostname.
- [x] Reject non-JSON API responses with an endpoint-specific error and a bounded response preview instead of exposing a low-level JSON token error.
- [x] Add regression coverage for valid JSON and an HTML storefront response.
- [ ] Verify JVM tests and Android builds through GitHub Actions.
