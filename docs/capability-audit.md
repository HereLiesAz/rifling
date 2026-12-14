# Rifling capability audit

Baseline: `39e67f71ccd2526dd603798df855d535b407d305` (2026-12-14).
Scope: source-level capability and security review against the original Android runtime inspector objectives. No device execution, independent GLEE review or comprehensive penetration test. Implemented means code exists, not device validation. Pending local inference PR #2 is not counted as main.

## Conclusion

Rifling combines the inherited Jezail security toolkit with process recording, cooperating debug-app trace ingestion, static APK analysis and read-only MCP evidence access. It is not yet a unified dynamic instrumentation suite. Imported event categories do not establish live collector coverage.

## Original requirements

| Capability | Status | Actual implementation |
|---|---|---|
| Installed app selection | Implemented | Package inventory and target selection |
| Record / Stop | Implemented | Foreground service and recovery checkpoints |
| Java/Kotlin tracing | Partial | Cooperating debug apps |
| Argument and return values | Missing | Counts and coarse return types only |
| Native function tracing | Partial | Imported traces and offline symbol lookup |
| Flutter AOT analysis | Partial | Imported normalized stack locations |
| Network observations | Partial | Imported status, bytes and timing |
| Intents, broadcasts, services | Partial | Separate device operations and imported events |
| Logcat | Partial | Separate inherited tooling |
| Exceptions | Partial | Cooperating JVM exception stacks |
| File and database operations | Partial | Separate management and imported metadata |
| Stack traces | Partial | JVM stacks and imported CPU profiles |
| Execution timing | Partial | Cooperating instrumentation and process sampling |
| Automatic attachment | Missing | No integrated instrumentation lifecycle |
| Searchable event timeline | Partial | Separate process, UI, trace and profile displays |
| Event filtering | Partial | Imported traces and static symbols |
| JSON export | Implemented | Combined structured reports |
| Sensitive-data protection | Partial | Primarily avoids collecting sensitive values |

Evidence: [recorder](../app/src/main/java/com/azzahid/jezail/core/services/DiagnosticRecorder.kt), [trace format](trace-format.md), [passive instrumentation](passive-instrumentation.md).

## Frida and build coverage

Frida installation/update, server lifecycle and external Refrida web assets exist. The native recorder does not consume Frida events or manage instrumentation sessions or coverage. See [FridaManager](../app/src/main/java/com/azzahid/jezail/features/managers/FridaManager.kt) and [routes](../app/src/main/java/com/azzahid/jezail/core/api/routes/frida.kt).

Debug builds support process accounting, optional accessibility metadata and cooperating instrumentation. Profileable release builds support process observations and imported profiles. Ordinary releases retain process and static observations. Flutter supports imported native frame locations; obfuscated builds support supplied mapping lookup and descriptive behavior grouping. Automatic backend selection is absent. See [native diagnostics](native-diagnostics.md).

## Static analysis and patch workspace

Implemented: APK and split acquisition (separate from analysis), manifest review, DEX and ELF inventories, cryptographic APK signature verification, baseline/candidate comparison.
Partial: R8/ProGuard mapping.
Missing: split-aware analysis, full decompilation, native disassembly, manifest editing, Smali/DEX editing, diagnostic probe insertion, native patch management, reversible patch sets, repackaging and signing. The current workspace is read-only comparison of externally prepared builds. See [static analysis](static-build-analysis.md).

## Security findings

Line references are to the audit baseline under `app/src/main/java/com/azzahid/jezail/`.

| Severity | Finding | Evidence |
|---|---|---|
| Critical | HTTP server auto-starts on rooted devices; authentication defaults off | MainActivity.kt:48–53; core/data/Preferences.kt:33–35 |
| Critical | Frida server listens on all interfaces | features/managers/FridaManager.kt:95–101 |
| High | Frida installation lacks explicit binary integrity verification | features/managers/FridaManager.kt:60–80 |
| High | Broad CORS with credentials | core/api/HttpServer.kt:243–254 |
| High | Inherited privileged REST operations lack session-specific authorization | core/api/HttpServer.kt:79–98 |
| High | No comprehensive privileged-operation audit trail identified | Inherited API architecture |

## AI and MCP

Native assistant, Azphalt verification, remote inference, MCP report discovery/search/pagination are implemented. Local inference is pending PR #2. Assistant-driven diagnostic operations and interactive reasoning workflow are missing; evidence-backed conclusions are partial. MCP access is read-only and scoped to exported reports. See [assistant](assistant.md) and [MCP](mcp.md).

## Expanded roadmap

- Unified timeline: synchronized evidence, searchable events, bookmarks and session comparison.
- Capability matrix: actual backend availability, compatibility, permissions and coverage gaps.
- Profiling: CPU flame graphs, memory trends, allocation analysis, thread contention and ANR investigation.
- Static analysis: split-aware inventories, dependency graphs, permission analysis, SBOM generation and vulnerability reporting.
- Authorized build workspace: source-controlled diagnostic variants, build provenance, reversible changes and artifact comparison.
- Evidence management: persistent session archives, fingerprints, configurable retention and redaction.
- Testing: developer-defined test operations, assertions, reproducible scenarios and regression comparisons.
- AI analysis: local evidence interpretation, structured findings, uncertainty reporting and explicitly approved diagnostic actions.
- Security: local-first operation, scoped authorization, verified dependencies and operation logs.

## Priority

P0 secure privileged services; P1 unify recording and evidence; P2 expand authorized instrumentation and profiling; P3 complete static analysis and build workspace; P4 integrate local inference and scoped MCP; P5 automated testing and regression analysis; P6 validate Android versions, architectures and frameworks.

No capability is considered complete merely because an event schema or UI label exists.


## Implementation plan and TODO

This is the execution checklist derived from the audit baseline, not a fresh capability certification. Preserve the audit above as historical evidence. Reconcile each item against current main before implementation; do not repeat existing work. Unchecked means not yet verified against its acceptance criteria, not necessarily absent. Work in priority order, with one independently reviewable feature per change. Security gates precede expansion of privileged capabilities.

### P0 — Secure privileged services

- [ ] P0.1 Disable automatic privileged-server exposure by default; require explicit activation and bind locally by default.
- [ ] P0.2 Require authentication for privileged API operations; scope authorization to the approved session and target.
- [ ] P0.3 Restrict CORS and validate request origins; test rejection of unauthorized cross-origin requests.
- [ ] P0.4 Restrict diagnostic service listeners to local interfaces; verify shutdown and revocation actually terminate access.
- [ ] P0.5 Verify diagnostic dependency integrity against pinned, trusted release metadata; reject mismatches.
- [ ] P0.6 Record privileged operations, authorization decisions, failures and revocations in a redacted audit log.
- [ ] P0.7 Add regression tests for defaults, authentication, target boundaries, origin restrictions, integrity failure and lifecycle cleanup.

**Exit gate:** No privileged service is exposed or usable without explicit authorization; negative tests and device checks demonstrate the boundary.

### P1 — Unified recording and evidence (depends on P0)

- [ ] P1.1 Inventory existing recorder, trace producer, profile importer, accessibility metadata and export formats; reuse their common contracts.
- [ ] P1.2 Unify evidence using a session identifier, monotonic timestamps, source provenance, explicit correlation identifiers and coverage metadata.
- [ ] P1.3 Integrate process samples, cooperating JVM events, imported profiles, accessibility events and authorized logcat observations into one chronological timeline.
- [ ] P1.4 Add search, source/type/time filters, bookmarks and session comparison.
- [ ] P1.5 Persist session archives with fingerprints, recovery checkpoints, retention and deletion controls.
- [ ] P1.6 Apply configurable redaction before persistence and JSON export; preserve schema compatibility or document migration.
- [ ] P1.7 Test start/stop, interrupted sessions, timestamp ordering, missing evidence, filtering and export round trips.

**Exit gate:** A controlled fixture produces a reproducible searchable session; exported evidence distinguishes collected, imported and unavailable observations.

### P2 — Authorized diagnostics and profiling (depends on P0–P1)

- [ ] P2.1 Report actual backend availability, Android version, architecture, target build type, permissions and limitations; select only permitted backends.
- [ ] P2.2 Integrate lifecycle management for supported developer-authorized diagnostic sessions, including attach readiness, cancellation and cleanup.
- [ ] P2.3 Expand cooperating debug-app instrumentation for JVM calls, timing, exceptions and explicitly opted-in, redacted argument/return observations.
- [ ] P2.4 Correlate authorized app-provided network, intent, broadcast, service, file and database metadata with session evidence.
- [ ] P2.5 Extend supported native and Flutter profiling using developer-provided symbols, platform profiling facilities and build-matched imported traces.
- [ ] P2.6 Add CPU flame graphs, memory trends, supported allocation analysis, thread contention and ANR investigation.
- [ ] P2.7 Validate with owned debug and profileable release fixtures; ordinary release coverage must report unsupported operations rather than imply access.

**Exit gate:** Fixture tests establish actual observations, source attribution, authorization boundaries and cleanup. An event schema alone does not demonstrate a collector.

### P3 — Static analysis and authorized build workspace (depends on P0; evidence integration depends on P1)

- [ ] P3.1 Analyze base and split APKs together, retaining per-artifact identity and provenance.
- [ ] P3.2 Improve DEX/ELF inventories, mapping resolution and supported offline code inspection for authorized artifacts.
- [ ] P3.3 Add dependency graphs, permission analysis, SBOM generation and sourced vulnerability reporting.
- [ ] P3.4 Build a source-controlled diagnostic-variant workspace for developer-owned projects, with manifest changes and source-level diagnostic probes.
- [ ] P3.5 Track reversible developer-supplied changes, artifact fingerprints, build configuration and toolchain provenance; preserve originals.
- [ ] P3.6 Build, package and sign authorized diagnostic variants with developer-controlled credentials; compare outputs against the baseline.
- [ ] P3.7 Test split handling, malformed inputs, rollback, signing verification and reproducible artifact comparison.

**Exit gate:** An owned fixture can be analyzed, built as a diagnostic variant, verified and compared without altering the original artifact. Binary rewriting, arbitrary third-party instrumentation and protection bypass are not part of this implementation checklist; their original audit gaps remain recorded above.

### P4 — AI and scoped MCP (depends on P0–P1)

- [ ] P4.1 Reconcile the merged local-inference implementation against current main; verify actual on-device inference, cancellation and resource handling.
- [ ] P4.2 Ground assistant findings in evidence identifiers, source provenance and explicit uncertainty.
- [ ] P4.3 Integrate session comparison and structured diagnostic findings into the assistant workspace.
- [ ] P4.4 Preserve read-only, authenticated MCP evidence access; verify report discovery, pagination and search boundaries.
- [ ] P4.5 Add explicitly approved, narrowly scoped diagnostic actions for owned test targets; never treat model output as authorization.
- [ ] P4.6 Test unsupported capabilities, misleading evidence, untrusted report content and unauthorized action rejection.

**Exit gate:** Local inference runs on a supported device, produces verifiable evidence-linked findings and cannot extend its own permissions.

### P5 — Automated testing and regression analysis (incremental throughout P0–P4)

- [ ] P5.1 Define developer-owned test fixtures and independently specified expected observations.
- [ ] P5.2 Support reproducible scenarios with developer-defined operations, assertions and cancellation.
- [ ] P5.3 Compare recorded sessions and artifacts against baselines with explicit tolerances and coverage differences.
- [ ] P5.4 Add unit, integration, device and negative authorization regression tests for each implemented capability.
- [ ] P5.5 Verify CI executes the relevant tests and publishes inspectable results; distinguish hand-off trackers from actual release execution.

**Exit gate:** A repeatable fixture demonstrates both expected observations and deliberate regression detection.

### P6 — Compatibility and release certification (depends on applicable preceding gates)

- [ ] P6.1 Define and execute the supported Android-version and CPU-architecture matrix.
- [ ] P6.2 Exercise owned Java/Kotlin, native, Flutter and obfuscated fixtures across debug and profileable release configurations.
- [ ] P6.3 Record ordinary release limitations, permission requirements and unavailable backend combinations.
- [ ] P6.4 Verify foreground-service recovery, resource use, session retention and redaction on supported devices.
- [ ] P6.5 Verify signed GitHub release publication, installation and smoke tests on supported devices.
- [ ] P6.6 Update the capability matrix with verified evidence, remaining gaps and known limitations.

**Exit gate:** Every supported capability has reproducible test evidence; unsupported combinations are explicitly documented.

### Completion protocol

For each checkbox, record the implementing commit, production caller, regression test and observed result. Verify existing code before adding new symbols; inspect callers outside tests before marking complete. Maintain documentation and preserve compatibility. Do not mark pending CI or unexecuted device tests as passed. Where a task is already implemented, verify its acceptance criteria before checking it off. Keep the historical audit unchanged and record new evidence here as work proceeds.
