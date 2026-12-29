# Native process diagnostics

The native Record destination offers an explicit local recording for a visible installed app. Choose a target, record, exercise the target, stop and export a JSON document. The package inventory and process-name query reuse the existing package manager.

Each sample contains elapsed monotonic milliseconds, process-query duration (not target method duration), and an observation (`RUNNING`, `NOT_OBSERVED`, or `UNAVAILABLE`). Exact package names and private colon-suffixed process names with the selected app's Android UID count as observed. Each successful process-accounting sample includes PID, virtual memory in KiB, thread count and the platform's cumulative CPU-time field where available. Up to 64 matching process records are retained per sample, with the observed total count. Adjacent complete snapshots report newly observed or no-longer-observed PIDs; these are not proof of a launch or exit, and no changes are inferred across missing or truncated observations. Isolated processes with another UID and custom process names are not attributed. Unsupported or malformed process tables are marked unavailable. A missing or failed query is not evidence that the application stopped. A process name is not proof of foreground use, successful testing, or task completion. Short-lived processes between samples may be missed.

The recorder holds at most 600 samples in a process-wide recorder, at roughly one-second intervals. A dedicated non-sticky foreground service starts only on explicit user request, with an ongoing notification and Stop action. The activity is a facade; leaving it does not stop the recording. If notifications become unavailable, the recorder stops. Android may still kill the process. A single asynchronous writer checkpoints the current session and its export state together using AtomicFile in Android's private no-backup directory. Rapid updates can coalesce; only the latest successful checkpoint is guaranteed after process death. An interrupted recording reopens stopped and marked interrupted, with no fabricated samples or automatic resumption. A corrupt checkpoint blocks replacement and offers recovery retry. Checkpoint failures remain visible, with retry and explicit export available for an in-memory session. The local checkpoint is replaced by a new recording only after the prior session was exported and its checkpoint saved. This is recovery of one session, not a permanent archive. The foreground service remains active through the final checkpoint attempt. Export uses Android's document picker. No app payloads, credentials, memory, private files, network content, or reporting requests are collected or sent; call capture records call names, network addresses and the arguments (and, if enabled, return values) of the Java methods you chose to trace, clipped to 160 characters each and redacted on a best-effort basis, only when switched on; it never reads bodies or headers. A cooperating app can explicitly export the metadata-only report described in [Trace format](trace-format.md); Rifling imports that document into a stopped session before export. The recorder does not inject into apps, hook methods or observe traffic unless the operator turns on call capture for that recording (see Call capture); it never decrypts or reads network content. A new recording cannot replace the previous session until export succeeds.

## Target capability detection

The diagnostic inventory reads Android's public debuggable flag and, on API 31 and newer, ApplicationInfo.isProfileableByShell(). Debuggable takes priority over profileable. A non-debuggable app on older Android versions is labeled profileability unknown. Failure to read package information is shown as unavailable, not an ordinary release. The package API is unchanged.

The recording backend remains process accounting for all build types, with optional content-free UI metadata for an explicitly opted-in debug target. The [debug trace producer](passive-instrumentation.md) can generate cooperating reports. A profileable release declares eligibility for shell profiling. Simpleperf folded and Perfetto SQL profile imports are available. Live Simpleperf capture is wired into the recorder behind an explicit one-recording opt-in: it checks root and the configured executable through libsu, targets the selected app's main process, captures for a bounded 10-second interval and parses a folded profile. This path still needs validation on a rooted physical device. Live Perfetto capture is not integrated. Declaring a target profileable does not assert that either tool is available. Ordinary releases retain process observations and authorized static artifact and trace import. No hidden API or protection bypass is attempted.

At recording start and during observation, Rifling compares the selected package's current UID, package-manager last update time and build capability against the initial identity. Changes or an unavailable identity stop observation; this is not cryptographic build verification. The initial capability and update time are preserved in the checkpoint and JSON export. Earlier checkpoints without these fields remain readable. See [ApplicationInfo](https://developer.android.com/reference/android/content/pm/ApplicationInfo#isProfileableByShell()) for the Android capability contract.

## Optional UI timeline

Enable Rifling UI diagnostics in Android Accessibility settings and explicitly opt in before recording an authorized debuggable app. Process-only recording remains available without accessibility. The service requests only click, scroll and window-state events, scopes delivery to the selected package, and disables delivery when the recording ends. The recorder independently checks foreground-service state, target package, UID, debug status and notification availability. Password events are ignored. No text, view hierarchy, input events, screenshots or event payloads are read. Only event kind and elapsed milliseconds at delivery are retained (maximum 2048). UI and process samples use the same elapsedRealtime origin. Accessibility delivery latency means proximity is not causation. Version-2 through version-5 cooperating-app traces may supply their Android elapsedRealtime origin and explicit parent links. Version 5 can additionally carry app-assigned correlation identifiers and opt-in value digests; digests are not raw values and can be guessable for low-entropy inputs. Version 3 additionally supports opt-in structured JVM entry and exception stacks, searchable per event and preserved in export. Rifling computes bounded site profiles, reported call graphs, behavioral groups and candidate roles, and conditionally associates nearby UI events. See [Trace format](trace-format.md). These are descriptive inferences rather than recovered original names; direct method capture remains unimplemented. Explicitly supplied APKs and build mappings can be inspected after stopping a session; see [Static build analysis](static-build-analysis.md). Revoking accessibility stops an opted-in session. No accessibility service is enabled programmatically.

## Conveyance

The [manifesto](https://github.com/HereLiesAz/Conveyance) is the design authority. The new section uses the published [Convey](https://github.com/HereLiesAz/convey) 0.8.16 components, drawn by the Record screen. Recording retains one offer through invitation, progress, interruption and result; selection uses a resolvable gate, and export reports its own result. No new Material action controls, confirmation dialogs, or separate spinners are introduced. The dependency requires Android compile SDK 37; target SDK is unchanged.

The Bridge screen's start/stop and ADB offers carry their observed state in the same control, and the port editors are inline fields that are only editable while the service is stopped. No service progress is fabricated: the offer reports the observed state, not the outcome of a dispatched command.

Authentication is always on and has no toggle. The network-exposure and start-at-boot offers disclose their actual setting and that a change applies on the next server start. The pairing PIN offer discloses that regeneration revokes existing tokens. Permission offers retain identity through request, refusal and observed grant; the OS still decides whether to grant permission. The recording and export offers declare their actual outcomes. The native screens use the shared Convey-based Compose design system. Android instrumentation now exercises the production foreground recorder lifecycle, AtomicFile checkpoint persistence and producer-generated trace-v5 import; consult the current Android CI run before treating those tests as passed. Physical-device validation remains outstanding for accessibility delivery/revocation, Frida compatibility, root-dependent capture and process-kill/reboot recovery.

## External Simpleperf folded profiles

After stopping an authorized target session, use Import CPU profile to attach a sanitized, single-event, plain UTF-8 folded-stack export produced by Simpleperf's [stackcollapse.py](https://android.googlesource.com/platform/system/extras/+/android17-release/simpleperf/doc/scripts_reference.md#stackcollapse_py). The supported layout is a thread label followed by semicolon-separated root-to-leaf frame labels and a final space plus a positive integer event weight. The first label is discarded as a thread label; equivalent remaining stacks aggregate across threads. Supply the default Simpleperf layout, not an arbitrary folded profile that omits the thread label. For an authorized existing perf.data recording, the external command is `python3 stackcollapse.py -i perf.data > profile.folded`. Select the plain text file, not gzip or perf.data. Use only a single event type and sanitize sensitive labels before import. The parser rejects paths, control characters in retained labels, malformed rows and oversized reports; it does not recognize arbitrary secrets encoded as printable names.

The importer retains at most 512 KiB of input, 2048 nonblank rows, 64 retained frames per row, 16384 retained frames before aggregation, and 160 printable ASCII characters per retained frame. It rejects weight overflow. The source SHA-256, distinct stacks and total event weight remain in the local checkpoint and export; the derived foldedProfileHotspots object lists inclusive weight (once per label per stack, including recursion) and leaf/self weight. Weights are not necessarily sample counts or time: their units depend on the original profiler event. No timestamps, CPU percentage, call counts, causal links, or independent package/build identity can be recovered from this format. Replacing an external profile requires a successful new import and does not change the timed trace or APK evidence. Optionally record the SHA-256 of the build the profile came from ("Save build claim", stopped session, before export; blank clears it). The export's `profileBuildCheck` compares that claim with the baseline artifact digest and reports `NOT_CLAIMED`, `NO_BASELINE`, `AGREES_WITH_BASELINE` or `DIFFERS_FROM_BASELINE`. Both digests are operator-supplied, so agreement is never described as verification. A new profile import discards the claim. This import path does not start a profiler process or intercept raw process data. Live Simpleperf capture is a separate, explicit root-gated recording option described above. Live Perfetto collection remains unimplemented; Perfetto SQL export import is described below.

## External Perfetto sample profiles

Use the supplied [Perfetto stack export query](perfetto-stack-export.sql) with an existing authorized CPU profiling trace. Select the trace-local UPID and perf session ID of the authorized process and stream, replacing the two -1 selectors. The query counts samples with a recorded callsite and no reported unwind error, then walks the callsite parent hierarchy to export root-to-leaf stacks. It does not export raw process addresses, thread names, timestamps or mapping paths. Use the [Trace Processor CLI](https://perfetto.dev/docs/reference/trace-processor-cli) with `trace_processor query -f perfetto-stack-export.sql trace.pftrace > profile.csv` (default CSV, no output caps). Inspect and sanitize symbol labels before importing. The supported CSV header is rifling_stack_hex,sample_count; each row contains a quoted semicolon-separated sequence of hexadecimal ASCII frame labels and a positive decimal sample count. Import CPU profile automatically recognizes this exact format. Empty, malformed, over-depth or oversized exports are rejected rather than silently dropping rows. The same existing limits and hotspot aggregation apply. Source type and sample counts are retained separately from Simpleperf's unspecified event weights. Existing saved profiles without a source type continue to display as Simpleperf folded profiles. Counts cover only the exported eligible samples, not all sampling attempts, and labels may collapse equal names from distinct binaries. No CPU time or causal relationship is inferred. Raw Perfetto binary trace parsing and live collection are not implemented.

## Evidence contract

A session is one `DiagnosticSession`. Each list in it has its own origin, time base and provenance; nothing is merged or inferred across lists.

| Evidence | Field | Origin | Time base | Status in export |
|---|---|---|---|---|
| Process samples | `samples` | Collected by Rifling | `elapsedMillis` from session start (monotonic) | collected |
| UI events | `uiEvents` | Collected by Rifling, opt-in accessibility metadata | `elapsedMillis` from session start | collected, or unavailable when not enabled |
| Trace events | `traceReport` | Supplied by a cooperating debug app | `elapsedNanos` from the report's own origin; alignment to the session needs the report's elapsed-realtime origin | imported |
| Folded profile | `foldedProfile` | Operator-supplied Simpleperf or Perfetto export | none (weights only) | imported |
| Static artifact | `staticArtifact` | Operator-supplied APK | none | imported |
| Build comparison | `comparisonCandidate` | Operator-supplied APK compared with the baseline | none | imported |
| Captured calls | `calls` | Collected by Rifling when the operator opts in (root, Frida injector): see Call capture below | `elapsedMillis` from session start (from the call's epoch time) | collected, or unavailable when not enabled |
| Logcat | `logcat` | Collected by Rifling when the operator opts in (root): the target's own PIDs only, message text, redacted before saving | `elapsedMillis` from session start (from the log line's epoch time) | collected, or unavailable when not enabled |

Every session has a random `sessionId` assigned at start (absent only in sessions recorded before it existed). The export carries a derived `coverage` list stating, for each source, whether it was collected, imported or unavailable, with a count and a note. Imported evidence is not independently verified. Absence is reported as unavailable, never as empty. The MCP `report_id` is the `sessionId` when present.

## Session archive

After each successful export, Rifling keeps a redacted copy of the session in app-private storage (`noBackupFilesDir/diagnostic-archive`, excluded from backup). One file per session identifier, plus an index that records each file's size and SHA-256. A file whose bytes no longer match its indexed digest is refused when read, not repaired; a corrupt index is kept as `index.json.corrupt` and rebuilt from the files. A single session larger than the store's size limit is not archived, and a failed archive never fails or delays the export it follows.

Retention is by count: the newest 20 sessions are kept by default. The session screen's "Archived sessions to keep" field accepts a whole number from 0 to 200 and applies it at once, deleting the oldest sessions beyond it (0 keeps none). The newest five archived sessions are listed with a delete action. A second field, "Delete archived sessions older than this many days" (0 to 3650, 0 = never), sets an age limit that is applied at once and again each time a session is archived. The audit log records `archive.save`, `archive.delete` and `archive.retention` (with the number kept or the age limit, and the number deleted), never session content.

The export of a new session includes `sessionComparison` against the newest archived session of the same package. Archived sessions are readable, read-only, over the local MCP interface: `rifling_archive_list` lists them (id, package, times, size, digest, never content) and an archived id works as `report_id` in the page and search tools. They are the redacted copies, are checked against their indexed digest on every read, and are served only to a local caller holding the MCP token. The current report is still exported explicitly; an archived session needs no new export.

## Call capture (opt-in, root, Frida)

Off by default and switched on per recording ("Call capture (Frida)" under What to capture). Rifling runs the pinned `frida-inject` (17.31.1, the same release as the pinned Frida server) as root on the device, attached to the app's main process, with a bundled script. No computer, Frida client or running Frida server is involved. The injector is a one-time download of about 85 MB, checked against a pinned digest before it is installed and again before every run.

What is watched: native `connect()` and `getaddrinfo()` in libc (addresses and host names), Java `Socket.connect`, `InetAddress.getAllByName`, `URL.openConnection` and OkHttp calls (method and URL), and the Java classes or `class!method` names the operator types (arguments, truncated to 160 characters; return values only if enabled in the configuration, off by default). Bodies, headers and payloads are never read. The script drops events beyond 400 a second and reports how many; the session keeps at most 5000 calls and says when it stopped at the limit.

Attaching changes the app: hooks run inside its process, it can behave differently, and an app that detects Frida may refuse to run. Rifling attaches to the process that exists when the first sample is taken, so calls made before that, during app start, are not seen, and a restarted app process is not followed (the capture ends and says so). Only the main process is attached, not other processes of the same app. Ending the recording stops the injector, which unloads the script and reverts the hooks.

Call text is the app's own data. It is redacted like log text (summaries and every detail field) before the recovery checkpoint, the archive and the export. The review shows counts by kind, not the text. The export section is `calls`, and the MCP section is `calls` with a `source` of `CALLS` on the timeline.

Verified: the script and the on-device client mechanism were run on Linux with the same `frida-inject` release (native `connect` and `getaddrinfo` events, the output format the parser reads). Not verified: anything on Android. In particular the Java hooks (the OkHttp, URL and user-named classes), SELinux permission for the injector, attaching to a real app, and the root-shell streaming are untested on a device. The Java bridge is compiled into the script (`tools/frida/trace`); rebuild it with `tools/frida/trace/build.sh`.

## Target logcat (opt-in, root)

This is a separate evidence source from a cooperating application's trace document. Rifling's trace reader continues to reject log-message fields: the trace schema carries only the typed event metadata documented in [Trace format](trace-format.md). Logcat message text is collected only by Rifling's own root-gated, per-session opt-in collector described below; it is not imported from a trace document and is never inferred from trace events.


The session section offers "Logcat" for the next recording. When enabled, Rifling polls `logcat -d` once per sample for each observed target PID (up to 8) and keeps the lines in `logcat`: elapsed time from session start, priority, PID, tag and message text. Lines from other processes and from before the session are never kept. Repeated dumps are de-duplicated, order is by time, and the list is bounded (5000 lines, 500 characters per message, 64 per tag); the export states when it was truncated. Capture needs root and an explicit opt-in per session, and is reported as unavailable otherwise.

Log text is the app's own text and may contain sensitive data. It is redacted before it is written to the recovery checkpoint, the archive and the export: bearer values, JWTs, `key=value` pairs for sensitive keys, e-mail addresses and long opaque runs, plus any operator patterns. Redaction is best-effort; review exported logs before sharing them. The format of `logcat -v threadtime -v epoch` is parsed strictly and unmatched lines are skipped, not guessed. This path has been unit-tested on the JVM only; it has not been run on a device, and log buffers rotate, so a busy app can lose lines between polls.

## Record screen

The Record destination is one flow with three tabs. **Record** chooses an installed app (search, filters, plain-language build kinds), shows what will be captured (process accounting always; logcat text and UI events are opt-in and explain what they need), and starts the recording; refusals appear in the notice slot at the top with an action where one exists. While recording it shows samples, elapsed time, a progress bar toward the automatic stop (one sample per second, stopping at 600), live UI events and recent samples, bookmarks and the processes seen. **Review** (after stopping) adds evidence from seven sources (baseline APK, mapping, candidate APK, installed APK set, CPU profile, cooperating-app trace, scenario), each with its own status and the reader's own error when it is refused, and shows what was captured: build comparison (clearable), names in the build (filterable), native lookup (library entry plus ELF address), CPU profile (hot spots, heaviest stacks, flame outline, build claim), trace sites and stack traces (filterable, frames on selection). Export writes redacted JSON and keeps a redacted copy in **History**, where saved recordings can be listed and deleted. A stopped recording that has not been exported can be discarded (a hold gesture); the discard is audited as `diagnostic.discard` and removes the recovery file.


## Your own Frida hooks

The Patch screen has a "Frida script" card: a text field for your own hook script (up to 65,536 characters), a switch, "Insert the example", "Save script" and "Save assembled" (writes the capture bundle plus your script to a file). While the switch is on, call capture appends the script after the bundle at the start of a recording. Nothing is compiled on the phone; the bundle exposes `rifling` (Java bridge, `emit`, `clip`, `show`, `warn`, `config`) and your script is plain JavaScript. It runs inside the recorded app, as your code; the events it emits as `k: "java"` pass the same caps and redaction as the bundle's. Patching an APK with a Frida gadget is not part of this.

## Turning discoveries into patch suggestions

An exported recording can be fed back into Patch ("Suggestions from a capture") to find where its discovered hosts, addresses, URLs and
call arguments sit verbatim in the chosen APK's code, as a draft patch set to review, edit and load. See docs/static-build-analysis.md.

## DiagnosticBackend

A `DiagnosticBackend` interface (`prepare`, `isReady`, `cancel`, `cleanup`) names the lifecycle a live-capture backend
goes through, independent of what captures. Today's only backend is a thin adapter over the sampler's existing
methods (no behavior change); `DiagnosticRecorder.serviceDestroyed` now calls `backend.cleanup()` instead of `stop()`
directly, though `cleanup()` still just calls `stop()`. `DiagnosticBackendTest` covers the contract with a fake.
## Comparison tolerance setting

Settings has a "Build comparison" tolerance field (0 to 100 percent, default 10, matching the prior hardcoded default)
alongside the retention limits. It is read once at export time (`ComparisonToleranceInput.fraction`, passed as
`Tolerance.relative`), so changing it only affects future exports; already-archived sessions and their stored
comparisons are not recomputed.

## Comparison baseline picker

The History tab lets the operator pin a specific archived session of an app as that app's comparison baseline
(`DiagnosticRecorder.setComparisonBaseline`), instead of always comparing against the newest. Picking `null`
(the "Use the newest instead" action) restores the default. The choice is in-memory only (not persisted across
process death) and applies the next time that package is recorded and exported.

## Related-events display

Trace schema v5's correlation groups (events the app itself marked with one identifier) now have their own filterable
list on the Record screen ("Related events"), one row per group: its id, event count, the categories it spans and its
time span. Previously only a count appeared; each group's members were visible only in the export. The app asserts the
identifier; nothing here verifies the events are actually related, only that the app claimed they are.

## Drawn flame graph

The flame-graph section on the Record screen now draws the graph (nested, proportionally-widthed bars, heaviest first,
shaded by depth only) above the existing text outline, both behind the same reveal toggle. `FlameGraphBounds.prune` bounds
the tree first (depth, children per row, a minimum share of the total), folding anything cut into one grey remainder bar
of the same combined width, so the drawn view never lays out an unbounded tree and never silently loses width.

## Fixture modules (P5.1, started)

`:fixture-jvm` is a new, minimal Gradle module (plain `kotlin("jvm")`, no Android plugin): two never-obfuscated
classes (`PlainTarget`, `LinkedTarget`) with a fixed, documented method/field contract, meant as ground truth for a
future collector fixture test (P3.2-style exact-byte assertions) before anything is run through DEX or R8. Not
depended on by `:app`. **Important limitation:** this session has no Android SDK or Gradle execution available, so
only the module's own Kotlin source was verified (compiled and its 3 unit tests run on a standalone JVM harness,
outside Gradle). Whether `settings.gradle.kts`'s new `include` and the module's `build.gradle.kts` actually resolve
under a real Gradle sync has not been checked here; that needs CI or a local build.

Explicitly not attempted: `:fixture-native` (would need the NDK/CMake toolchain), an obfuscated R8 variant with a
mapping file, and Flutter AOT — each needs a toolchain or build step this session cannot run or verify at all, and a
mistake in any of them risks breaking the whole project's Gradle sync, not just one file.
## ScenarioRunner

`ScenarioRunner` (internal) runs a `Scenario` — an ordered list of steps (`Launch`, `SendIntent`, `Wait`, `Assert`)
with per-step timeouts — against a `ScenarioEnvironment` seam, the same fake-driven pattern as `SamplingLoop`/
`SamplingEnvironment`. It stops at the first failed or timed-out step, or the moment the environment reports it is
no longer active (cancellation), and reports which outcome ended the run (`ScenarioEnd`). No real environment exists
yet: that needs a fixture app to drive (P5.1), so nothing here is wired into live recording. `ScenarioRunnerTest`
covers completion, a plain wait step, a failed step stopping the run, a timed-out step, and cancellation.

## :fixture-native (P5.1, continued)

A second new module, alongside `:fixture-jvm`: a minimal `android.library` with its own tiny CMake build (no
FetchContent, no external native dependencies) exporting two JNI functions (`FixtureNative.add`, `.version`) with a
fixed, documented contract, for a future collector test against known ELF exports/symbols. Not depended on by
`:app`. **Unverified here, by explicit instruction to build it anyway:** this session has no Android SDK, NDK or
device; nothing about this module — not even partial compilation — was checked locally. Whether it resolves under
Gradle, whether the NDK toolchain picks it up, and whether the exported symbols actually appear in the built `.so`
are all open until a real build (CI or a local machine) runs it.

## :fixture-app (P2.7/P6.2, started)

A third fixture module, and the first that is an actual Android *application* (not a library): a minimal,
dependency-free app with one empty activity and four build types — `debug` (default, debuggable), `release`
(ordinary), `profileableRelease` (`isProfileable = true`, not debuggable) and `obfuscatedRelease` (`isMinifyEnabled
= true`, the default AGP optimize rules, no custom keep) — so a future collector test can install each variant and
check that `DiagnosticBuildKind` classification matches what was actually built. Not signed for release here (no
keystore in this repository), so only the debug variant installs as is; the others would need a developer's own
signing key, same as any other release build.

A plain, non-manifest class, `ObfuscationTarget` (one method, `sumOfSquares`), exists only to be renamed by R8 in
`obfuscatedRelease`: `FixtureActivity` is referenced by the manifest, so AGP's default rules keep its name, but
`ObfuscationTarget` is free to be renamed, giving a future retrace/deobfuscation fixture test a known ground truth
to compare a real build's `mapping.txt` against.

**Unverified here, by explicit instruction to build it anyway:** no Android SDK or device in this session; nothing
about this module, including whether `isProfileable`/`isMinifyEnabled` on a `create(...)` build type are valid at
this AGP version, or whether R8 actually renames `ObfuscationTarget` as expected, was checked locally.

Still not done, and explicitly out of scope for this module alone: instrumenting it with `PassiveTrace` (needs
`:trace-producer` wiring), androidTests, typed "unsupported" results (P2.7's remaining pieces), Flutter AOT, and
`expected.json` itself (needs a real `mapping.txt` to write against, which needs a build).

## Live capture backend (P2.5)

`SimpleperfBackend` (internal) orchestrates a live `simpleperf record` of one target process, behind
`DiagnosticBackend`: `prepare()` checks the binary is present and executable, `record()` runs the capture and
reports the captured `perf.data` size, `cleanup()`/`cancel()` remove both the recording and the converted report
file. `SimpleperfCommands` builds every shell command as a plain, tested string (bounded pid/duration, escaped
paths), so the exact command for a given input is checked without a shell.

**`captureFoldedProfile()` completes the pipeline:** it runs `record()`, then simpleperf's own
`report-sample --protobuf` (never this project's own guess at the raw `perf.data` format), pulls the converted
file back through the shell as base64 (the standard way to move binary bytes through a text-only shell channel),
and decodes it with `SimpleperfReportSample` — a from-scratch but schema-verified protobuf decoder of simpleperf's
own documented, versioned report-sample format. Both the binary file framing (`SIMPLEPERF` magic, little-endian
version, length-prefixed records) and the folding algorithm (which frames are kept, in what order, what the
weight is — including that the leaf frame is deliberately excluded, matching the real tool's own behavior, not a
bug) were read directly from AOSP's current, real source, not guessed or recalled from training data:
- https://android.googlesource.com/platform/system/extras/+/refs/heads/main/simpleperf/cmd_report_sample.proto (the wire schema)
- https://android.googlesource.com/platform/system/extras/+/refs/heads/main/simpleperf/scripts/stackcollapse.py (the folding algorithm)
- https://android.googlesource.com/platform/system/extras/+/refs/heads/main/simpleperf/scripts/simpleperf_report_lib.py (`ProtoFileReportLib`, confirming the wire-level semantics the `.proto` comments don't fully spell out, such as `callchain[0]` being the leaf)

Not implemented, matching `stackcollapse.py`'s plain default invocation only: `--trace-offcpu` on/off-cpu
handling, `--kernel`/`--jit` annotation suffixes, and `--pid`/`--tid` thread-label variants.

`SimpleperfCommandsTest`/`SimpleperfBackendTest`/`SimpleperfReportSampleTest`: 28 JVM tests, all passing,
including hand-encoded real protobuf fixtures (there is no `protoc` here to generate genuine ones) and a full
`captureFoldedProfile()` round-trip through a fake shell into the real, trusted `DiagnosticFoldedProfileReader`.

**Production wiring added 2026-12-28; device validation remains open:** the Record screen has an explicit, one-recording
Simpleperf opt-in, gated on root. The recorder checks `/system/bin/simpleperf` with `test -x` through libsu's real
root shell, captures only the selected package's main process for a bounded 10-second interval, converts the capture
through Simpleperf's own `report-sample --protobuf`, and parses the result with the verified decoder above. Raw and
converted files live in the app-private cache directory and are removed in a non-throwing cleanup path. Stop and
service destruction cancel the owning coroutine; a shell command already executing is bounded by Simpleperf's
10-second duration and its `finally` cleanup.

**Not yet verified on hardware:** no rooted Android device or actual Simpleperf executable was available here, so
the fixed `/system/bin/simpleperf` path, libsu execution, device-specific protobuf output and a real CPU profile
remain unverified. Do not call this device-validated until a real rooted-device capture is completed.


## Audit, retention and redaction controls

Settings provides a native audit viewer with the newest 20 entries visible, a
refresh action, and a JSONL copy of up to 500 newest entries. Audit retention
is configurable from 100 to 10,000 events; the file remains byte-bounded as
well. Audit records contain event names, outcomes and sanitized metadata,
never prompts, report bodies, credentials or raw tool payloads.

Custom redaction accepts up to 20 Java regular expressions, 200 characters
each and 4,000 characters total. Invalid expressions are rejected before
saving. The patterns use the existing bounded per-field execution budget.
Optional per-field switches can additionally redact trace symbols/stack
frames and static mapping names. These switches are off by default because
they reduce symbol analysis; reports explicitly mark when names were
redacted, and mapping association/retracing is reported unavailable.

Stopped recordings are retained locally in History as redacted archive
entries. Local-only entries remain hidden from MCP until the operator exports
them. The History tab can reopen a saved session after the current session is
cleared. Archive retention applies count, age and aggregate-byte quotas, with
oldest sessions removed first to satisfy the byte quota.


## Imported allocation, contention and ANR evidence

The Record screen accepts three normalized JSON formats, each tied to the
recorded package and bounded to 1 MiB:

- `rifling-allocation-1`: timestamped class allocation counts and bytes.
- `rifling-contention-1`: timestamped lock classes, optional owner/waiter
  thread labels and wait durations.
- `rifling-anr-1`: ANR reason, main-thread label and a bounded stack.

These are normalized interchange documents, not claims of direct support for
arbitrary Perfetto protobufs, heap dumps or bugreport archives. External
collectors must preserve provenance and normalize into the documented schema.
Counters, durations, elapsed ranges, row counts and text lengths are bounded;
unknown fields and package mismatches are rejected. Names and stack text pass
through the same redaction pipeline before checkpointing and export. The
evidence appears in Review, JSON export and read-only MCP sections.
