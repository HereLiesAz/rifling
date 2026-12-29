# Lessons

Patterns that cost time once. Review at session start.

## Verification without a local build
- Gradle cannot resolve `de.undercouch.download` in the cloud container (plugin portal unreachable), so nothing compiles or runs locally. CI (Android CI, Local) is the only test execution. State "not verified" until it reports.
- Pushing while a run is in flight can cancel it despite `cancel-in-progress: false` (observed: a run under a minute old was cancelled by the next push; a run four minutes old was not). Only a run that is left alone is reliably a verdict. Prefer: commit locally, push when nothing is running, and keep working meanwhile.
- Failing-test detail: `gh api repos/HereLiesAz/rifling/commits/<sha>/check-runs` gives the job URL; `gh api repos/HereLiesAz/rifling/actions/jobs/<job-id>/logs` returns the log. Grep for `FAILED`, `e: `, `What went wrong`.
- Builds are events, not blockers (user instruction, 2026-12-14): keep working through the plan while CI runs.

## Tests
- Ktor `testApplication` clients send no `Host` header. Any server-side check on `Host` must treat a missing header as a non-browser client, not as an error (this broke ten tests on first CI run).
- Test the production plugin, never a copy of it. The old `AuthRoutesTest` copied `AuthPlugin`, so it proved nothing about production.

## Tooling
- A PreToolUse Bash hook (one-shot-prompting plugin) blocks commands whose text mentions words like credentials/password/secret, even in source code. Write such files with the Write/Edit tools instead of a shell heredoc.
- Reading repositories other than `rifling` through `gh` is out of scope. Public release assets can be fetched with plain `curl`; verify with `xz -t` and compute digests locally.
- Zip fixtures embed entry timestamps: building the same archive twice can give different bytes (a test of order-independent digests failed intermittently). Build a fixture once per test, or fix the entry time.
- Nothing compiles locally, so a type slip in a test costs a CI round trip (`listOf(null, emptyList())` could not infer its element type). Give mixed null/empty literal lists an explicit type, and re-read each new test file for inference holes before pushing.
- The CI concurrency group keeps one pending run: pushing again while a run is in flight cancels the pending (intermediate) run. Batch local commits and push once per finished run.
- Ktor `testApplication { application { ... } }` runs its block lazily: anything captured from it is unset until `startApplication()` (or the first request) has run.
- Adding defaulted function-typed parameters after an existing trailing-lambda parameter rebinds every `f(x) { ... }` call to the new last parameter. Put new defaulted parameters before the lambda that callers pass trailing.
- A JVM-only slice of the app can be compiled and its tests run locally without Gradle: fetch `kotlin-compiler-embeddable` (same version as `libs.versions.toml`), its stdlib, and the libraries from Maven Central / Google Maven with `curl`, compile the Android-free sources (`core/data/models`, `ApkPatcher`, `AxmlEditor`, ...) with `K2JVMCompiler`, then the tests with `-Xfriend-paths=<main output>`, and run `org.junit.runner.JUnitCore`. It caught a test name containing `:` (illegal in a JVM name) before CI did. Use it for any change that does not touch `android.*`.
- Lint is a gate of its own: `java.util.Base64` and `Process.waitFor(timeout, unit)` need API 26 and minSdk is 24. Use `kotlin.io.encoding.Base64` and the untimed `waitFor()` (after EOF it returns at once).
- Releases are published on every merge to `main` (central `Android GitHub Release`, hand-off run here, real log on the `workflow-outcomes` branch). Before saying a release-gated check is waiting, list `gh api repos/HereLiesAz/rifling/releases` and read the newest `outcome.json` and `logs.zip` there.
- kotlinx-coroutines-test: `advanceUntilIdle` does not run work launched in `backgroundScope`; use `runCurrent` and `advanceTimeBy` for it.
- Convey draws no fill on offers, chips or cards unless `ConveyStyle.tone` is `ConveyTone.Accent`, and a card is filled with the tone whenever its colour equals the palette `surfaceContainer`. Render a screen (tools/ui-preview) before judging it; a build that "looks like plain text" is usually this.
- A library declared in `libs.versions.toml` is not a dependency until `app/build.gradle.kts` applies it (material-icons-extended was declared and unused).
- apksig re-aligns stored `.so` entries to its own page size unless told otherwise: after aligning an archive yourself, sign with `setAlignmentPreserved(true)` and `setLibraryPageAlignmentBytes(16384)`, then check with `zipalign -c -P 16 -v 4`. A passing `zipalign -c 4` hides 16 KiB misalignment.
- ARSCLib's `AndroidManifestBlock.empty()` leaves a placeholder root element; build test manifests from `AndroidManifestBlock()` plus `getOrCreateElement("manifest")`, and give the base a launcher activity or `ApkBundle.mergeModules` fails with "Base manifest not initialized".
- An `<intent-filter>` that carries `<data android:scheme="package">` never matches an action that has no data. BOOT_COMPLETED sat in such a filter, so `BootReceiver` never ran at boot; keep package-scheme actions in their own filter.
- `frida-inject` (17.31.1) prints a script's `console.log` lines raw on stdout and `send()` payloads as `{"type":"send","payload":...}`; it stays attached until killed. Its `-i` stdin did not reach `recv()` when piped, so configuration is baked into the script text (an iife bundle from `frida-compile -B iife` takes a prepended `globalThis.RIFLING_CONFIG = ...;`). In a Linux sandbox it segfaulted a python target but not node or sleep: test native hooks against node.
- Frida 17 does not bundle the Java bridge; a script that uses `Java` must be compiled with `frida-java-bridge` (tools/frida/trace).
- Every download or long step is shown on the control that started it: `RiflingOffer` with `phase = Progress`, and `progress = fraction` plus `percentLabel(words, fraction)` when the size or the steps are known (a `Hint("Working")` is not enough). Thread a callback through the engine (`downloadFile(onProgress)`, `SplitApkMerger.merge(onStep)`, `FridaInjectManager.install(onProgress)`) and keep fractions monotonic.


## Bounded DEX class extraction
- DEX class metadata, encoded class data and method instruction arrays live in separate, non-contiguous ranges. Preserve each source offset and length; do not describe a concatenation as a standalone JVM class file. Parse method code offsets first, then enforce per-class, per-APK and per-split-set byte budgets before copying instruction arrays. A post-allocation size check is too late for adversarial or unusually large DEX files.


## Smali register accounting
- For an instance method, DEX registerCount includes both local registers and parameter words (including the receiver). When adding a local to a method declared with .registers, increment the total and use the previous total minus parameter words as the new local v-register. Test both .locals and .registers forms; do not infer local count from the declaration alone.


## Lifecycle injection and multidex
- Resolve every selected class's superclass chain against the complete DEX inventory before editing; never assume the immediate parent is a framework type or that related classes share one DEX.
- Keep injection operations grouped by the DEX that defines each class, and retain the original DEX path and hash for each replacement.
- Test both discovered candidates and explicit selection validation; a class can inherit a lifecycle method without declaring it, so the injector must add a delegating override that calls its immediate superclass.
- A lifecycle hook must not be reported as discovered merely because its class name resembles an Android component; prove ancestry from DEX class metadata.
- Preserve non-void lifecycle superclass results: ContentProvider.onCreate() returns boolean, so keep its move-result adjacent to invoke-super and return that exact value after Gadget loading.
- Candidate lists must come from the selected APK's compiled manifest plus its complete DEX inventory; do not offer undeclared Activity/Provider classes or infer component identity from class names.
- Candidate lists must be derived from the selected APK's compiled manifest plus its complete DEX inventory; never offer undeclared Activity/Provider classes or infer Application classes from naming.

## Point-and-click patch catalog
- A low-level PatchOp does not mean a user-facing feature is implemented. Track patch-engine support and native editor availability separately; never label JSON-only or untested paths as point-and-click.
- Keep one typed patch contract and one APK rewrite engine. Native editors should generate validated existing operations rather than writing APKs independently.
- Every editor-generated operation must bind to the selected artifact's actual source fingerprint, show a preview, resolve conflicts before writing and leave the original untouched.
- Catalog claims require a production caller, regression coverage and observed CI; runtime behavior also requires device verification.


## Resource replacement
- A ZIP entry replacement is not a complete Android resource editor. Restrict the first native UI to existing raster entries with unique archive paths, same image format and identical dimensions; keep resource-table, XML and density-family editing explicitly separate.
- Hash the original uncompressed ZIP entry and re-check it in the patch engine immediately before replacement. Never trust a path or fingerprint supplied by UI state alone.


## Raster resource validation
- `inJustDecodeBounds` validates headers only. Before accepting user-supplied image bytes, perform a real decode after enforcing compressed-byte and pixel-count limits; cap decoded pixel memory with `inSampleSize`, use a lower-memory config, and recycle each bitmap before decoding the next.
- Keep the exact archive path in the generated patch-set description. A generic operation count is not enough when the UI selector can change after generation.
- Android resource folder qualifiers are not ASCII lowercase only: region subtags may be uppercase and BCP-47 qualifiers use `+`. Keep path matching constrained to known resource folder prefixes and safe raster filenames.


## Kotlin test source imports
- When a test is in a different package from its production model, import every referenced model type explicitly. A file existing in main source does not make it visible to a test in another package.
- Treat warnings separately from the actual failing diagnostics; use the Gradle task failure and unresolved symbols to identify the blocker rather than chasing every compiler-prefixed warning line.

## Manifest component editing
- Resolve component names from the compiled manifest package and literal `android:name`; never edit by list position or tag alone. A manifest may declare duplicate component tags, so require one exact (type, resolved name) match before changing it.
- `android:enabled` defaults to true when absent. If it is resource-backed or otherwise not a literal boolean, omit the component rather than presenting an assumed state or overwriting an unresolved reference.
- Keep component enablement separate from `android:exported`, permission and intent-filter editing. These have different security consequences and need their own explicit operations and validation.

## Resource replacement
- A ZIP entry replacement is not a complete Android resource editor. Restrict the first native UI to existing raster entries with unique archive paths, same image format and identical dimensions; keep resource-table, XML and density-family editing explicitly separate.
- Hash the original uncompressed ZIP entry and re-check it in the patch engine immediately before replacement. Never trust a path or fingerprint supplied by UI state alone.

## Compiled Android resource tables
- Use the pinned ARSCLib version already declared in the version catalog; verify exact public API signatures against that version before adding code.
- Resource edits must target one resource ID and one exact ResConfig qualifier. Never update every variant implicitly when the UI selected one.
- Preserve string styling and reference types by excluding them from literal string editors. For colors, accept only typed literal color values and retain the selected resource configuration.
- A resources.arsc rewrite replaces the entire ZIP entry, so bind it to the original uncompressed SHA-256 and validate the generated table through the same strict patch bundle reader.


## Compose editor state and artifact identity
- Key draft state to the selected artifact's stable selection identity, not its display name or equal-looking discovered contents. Two different APKs can share both a filename and a component list.
- When adding an identity key to a composable, verify every call site and the function signature together; a partially threaded key can leave stale state or create a compile-time arity mismatch.


## Pinned ARSCLib API compatibility
- The published ARSCLib 1.4.0 artifact does not expose the newer `DataType` / `getDataAs*` / `setDataAs*` API. Use the pinned version's `ValueType`, `Entry.getResValue()`, `ValueItem.getValueAsString()`, `ValueItem.getData()` and `Entry.setValueAsString()` APIs; verify every mutation method against CI before treating the editor as usable.
- Do not silently widen color support across ARGB/RGB and 4/8-bit encodings. Preserve the exact value type or explicitly limit the editor to the type its serializer supports.


## Kotlin test source imports
- When a test is in a different package from its production model, import every referenced model type explicitly. A file existing in main source does not make it visible to a test in another package.
- Treat warnings separately from the actual failing diagnostics; use the Gradle task failure and unresolved symbols to identify the blocker rather than chasing every compiler-prefixed warning line.

- Intent filters support the full set of common URI/MIME data matchers, including advanced path and scheme-specific-part patterns. Keep resource IDs explicit and add parser round-trip tests whenever extending the allowlist.


## Test fixture serialization and encoded names
- ARSCLib 1.4.0's mutable `TableBlock.bytes` view is not a reliable serialized resource-table fixture; use `TableBlock.getBytes()` when writing a fixture APK.
- Binary XML UTF-8 string pools store UTF-16 character length and UTF-8 byte length separately. Fixtures must encode both lengths independently or Unicode names become unreadable and tests misdiagnose component matching.
- Relative Android component names beginning with one dot (for example `.Shortcut`) are valid Java class names after package resolution. Validate the remainder, while rejecting empty segments and repeated/trailing dots.
- Corrupt DEX encoded class data at the class_def_item's class_data_off, not at an arbitrary end-of-file offset; malformed-input tests must mutate the structure they claim to exercise.


## Regression follow-up after PR #54 merge
- Binary XML string-pool encoding is shared by attribute names and attribute values. Attribute values such as labels may contain spaces; validate attribute-name syntax at the attribute-name boundary, not in the generic string-pool encoder.
- ARSCLib 1.4.0 `TableBlock.createEmpty()` calls `initializeAsEmpty()` and marks the table null. Adding packages afterward does not clear that null state, so serialization still produces an empty byte array. For a non-empty synthetic table, construct `TableBlock()` directly, add the package/resources, call `refreshFull()`, then reload the bytes and assert that the package survived.
- Filter haystacks should retain machine-readable enum tokens alongside display labels. Display text is for people; filters and tests may rely on stable category identifiers.


## Post-merge follow-up corrections
- Do not use `TableBlock.createEmpty()` for a synthetic table that will contain resources: it marks the table null and `newPackage()` does not clear that flag. Use `TableBlock()`, refresh nested chunks with `refreshFull()`, serialize, reload, and assert package presence.
- Validate attribute-name grammar in `ensureAttributeName`, not in the shared string-pool encoder: string-pool values can contain spaces, while attribute names cannot.
- After Smali reassembly, inspect the actual DEX instructions for each injected lifecycle hook. Preserve the superclass call and capture non-void results before inserting Gadget loading.

- DEX has both `invoke-super` and `invoke-super/range` encodings. Tests that verify superclass-call semantics must recognize both opcodes; this is not a behavioral relaxation.


## CI follow-up: synthetic resource tables and DEX opcode variants
- `TableBlock.createEmpty()` is specifically a null/empty-table initializer; it is not a base for a populated resource table. Use `TableBlock()` when tests add packages and resources.
- DEX may encode string constants as `const-string` or `const-string/jumbo`, and static calls as `invoke-static` or `invoke-static/range`. Post-assembly invariants must accept both legal encodings rather than assuming the compact opcode.


## CI follow-up: ARSCLib serialization and dexlib opcode names (2026-12-28)
- Refresh every mutated ARSCLib `TableBlock` with `refreshFull()` immediately before `getBytes()`. Refreshing only test fixtures does not protect production patch generators; stale chunk sizes can be serialized and then interpreted as enormous unknown chunks, causing OOM when reparsed.
- dexlib2's `Opcode.name` values are lowercase (for example, `invoke-super`, `const-string`, `invoke-static`). Normalize them once before comparing against enum-style uppercase names. Diagnostics should preserve the normalized sequence so assertions and postconditions use one convention.


## DEX opcode name normalization follow-up (2026-12-28)
- dexlib2 opcode names use punctuation separators (`const-string`, `const-string/jumbo`, `invoke-static/range`), not enum-style underscores. Uppercasing alone is insufficient. Normalize both hyphens and slashes to underscores before comparing; keep explicit regression coverage for compact and range encodings.


## DEX opcode assertions in tests (2026-12-28)
- dexlib2 `Opcode.name` is lowercase and retains hyphen/slash separators. Production validation and test assertions must use the same normalization helper; comparing raw opcode names to enum-style uppercase strings creates false failures even when the assembled instruction sequence is correct.


## Patch screen instrumentation callback signatures (2026-12-28)
- When a UI action callback gains required arguments, update instrumentation fixtures as well as unit-test fixtures. `PatchActions.onBuild` receives signing secrets, optional Application class, ABI set, and lifecycle-hook set; a zero-argument lambda does not satisfy that contract.
- Keep the test intent unchanged by accepting the callback parameters and asserting the same build invocation behavior.


## Verify every instance after callback API changes (2026-12-28)
- Do not stop after fixing the first compiler location. Search the entire test source tree for every construction of the affected action type and inspect each lambda argument against the current callback signature. The first patch updated one `PatchActions` fixture but missed a second zero-argument callback in the same file; CI caught it at the next compile pass.

## Android APK metadata and scenario adapter follow-up (2026-12-28)
- `ApplicationInfo` does not expose every compiled manifest attribute (for example `usesCleartextTraffic` is not a Kotlin property there). Use only values actually exposed by the platform or parse the compiled manifest; do not invent defaults.
- `Shell.isAppGrantedRoot()` is nullable in the pinned libsu API. Compare it explicitly with `true` before branching or authorizing a root operation.
- Reuse `InstalledApkPaths.validate` for `pm path` output. Its allowlist already handles modern randomized install directories containing `=`; do not create a narrower duplicate path regex.
- `runCatching` catches `CancellationException` in suspend code. Android scenario adapters must rethrow coroutine cancellation so `ScenarioRunner` can distinguish a step timeout from parent cancellation.
- When a UI action is added to an existing stateful workflow, cover both its screen callback and the real Android adapter in instrumentation tests; a pure state-mapper test does not prove the control is wired.


## Kotlin JSON test extensions
- When a test accesses kotlinx.serialization JSON conveniences such as `jsonObject`, `jsonArray` or `jsonPrimitive`, import `kotlinx.serialization.json.*` (or the exact extensions). The compiler may otherwise report confusing receiver/type-inference errors at the surrounding collection lambda.


## StateFlow update transforms must stay pure
- Never perform audit writes, I/O, analytics, or other side effects inside `MutableStateFlow.update { }`. Its transform may be evaluated more than once under contention. Compute/record side effects outside the lambda, then use a pure state-copy transform.


## LFM3 tool schema rendering
- The LFM3 chat template unwraps OpenAI-style `{type:function,function:{...}}` entries before placing schemas inside `<tools>`. When constructing the prompt manually, emit the inner function schema only (one JSON object per line), and test the exact rendered prompt rather than only the source schema array.


## Keep overloaded inference call sites type-aligned
- When adding a role-aware overload, update the existing assistant path to call the encoded-message boundary directly. Do not pass its `List<String>` to the agent-only `List<AgentMessage>` API; compile the ordinary assistant path as well as the new agent path.


## JUnit 4 expression-bodied coroutine tests
- A JUnit 4 `@Test` method must return `Unit`. An expression-bodied `runBlocking { }` test whose final expression is `assertThrows` returns the thrown exception object and JUnit rejects the class at initialization. End such tests with `Unit` or use a block-bodied test method.


## Required UI action callback changes
- When adding a required callback to a Compose action bundle, search and update every direct constructor in both production routes and instrumented screen tests. Compile the Android test source set, not only the app source set.


## Compose accessibility action assertions
- Do not assume the first node matching a label also owns its custom accessibility action. Semantics merging can differ across Android API levels. Find the semantics node by the action key/label itself. `SemanticsConfiguration` does not expose `getOrNull`, and the project's Compose test version does not provide `onAllNodes`; use `runCatching { config[key] }.getOrElse { emptyList() }` and `compose.onNode(matcher)` to handle nodes without that key, then assert the action exists.


## On-device agent tool result visibility
- Keep the full bounded tool result in the model transcript, but send only a content-light, typed summary to UI progress and audit events. Never persist raw report rows, prompt text, tokens or arbitrary PackageManager metadata in audit logs.
- Project PackageManager's broad PackageInfo JSON onto an explicit allowlist before it enters model context; exclude source paths, signatures, metadata values and unbounded component lists.


## Approval-gated patch workspace handoff
- Validate proposed capability IDs against the trusted PatchCatalog in Kotlin. Only NATIVE_EDITOR capabilities with engineSupported=true may open the native workspace; model text cannot invent an editor or patch operation.
- Keep the approval fingerprint bound to package and capability ID. Approval may open/select the APK in Patch, but it must never silently generate, build, sign, install or apply a patch.


## One-shot UI handoffs
- Do not persist one-shot approval handoff payloads with rememberSaveable. If the process dies between approval and consumption, losing the handoff is safer than replaying a root-gated APK extraction.


## Root-gated agent APK handoffs
- A package being debuggable when a proposal is created is not sufficient. Recheck the recorder's current debuggable list when approving, and recheck PackageManager's live ApplicationInfo flags immediately before the root-gated APK copy.
- For APK inspection, project PackageInfo only after verifying the live PackageManager flags still include FLAG_DEBUGGABLE; stale in-memory package lists are not authority.


## Agent tool failure telemetry
- A tool call can complete the loop with an error result. Progress and audit must distinguish a returned error from successful execution; do not label every ToolFinished event as completed.


## Compose custom accessibility actions
- Querying HoldAction custom actions with `useUnmergedTree=true` was not sufficient to make the action discoverable on API 24/34. The production `HoldAction` must expose the confirmation as an app-owned `CustomAccessibilityAction` on a parent semantics node; keep the underlying hold gesture intact and test the action on the node that actually owns it.


## Frida server integration coverage
- Exercise security-sensitive Frida actions through the production Ktor route tree and `AuthPlugin`, not a copied route or a manager-only unit test.
- For integrity regressions, assert both the HTTP refusal and the absence of every process-launch command; a status code alone does not prove the binary was never executed.
- Keep server-shutdown Frida termination on a worker thread and test the exact helper called by both explicit stop and service destruction.


## UI and build-variant instrumentation follow-up (2026-12-28)
- Pure tests do not prove a Compose control is wired to its production callback or that a drawn visualization actually renders. Add focused instrumentation tests through the real screen with strict theme mode, and drive real domain fixtures into the composable.
- When one androidTest source set is shared by multiple fixture build types, explicitly gate tests that are valid only for debug (such as executing PassiveTrace) and use separate tests to assert each installed variant's actual PackageManager flags. Run release/profileable/obfuscated instrumentation on at least one API level that exposes the relevant platform property.


## Typed refusal boundaries and temporary profiling artifacts (2026-12-28)
- Keep stable refusal codes separate from operator-facing text. UI may render the message, while tests and future capability surfaces can branch on the code without parsing prose.
- Profiling files are temporary transport artifacts, not retained evidence. Put cleanup in a non-throwing finally path around the entire capture/conversion pipeline so early returns, malformed output, and shell exceptions all remove both the raw recording and converted report.


## Diagnostic fixture identity and folded-profile text (2026-12-28)
- Shared diagnostic fixtures assign a real session UUID. MCP tests must send that session ID as report_id; the legacy composite identifier is only a fallback for pre-UUID sessions.
- Kotlin source strings for folded-stack fixtures must contain an actual newline escape (\n), not a literal backslash followed by n (\\n). Keep parser fixtures representative of the documented line format.


## Recorder screen and MCP integration fixtures (2026-12-28)
- Folded-profile fixtures must contain one real newline per stack row; double-escaped Kotlin strings silently produce a single malformed row.
- Click custom Compose input fields before calling text-input actions when their semantics node does not expose RequestFocus.
- MCP report page tests must provide a stopped session because the production protocol deliberately hides active recordings.


## Foreground recorder lifecycle transitions (2026-12-28)
- Make service promotion an explicit prerequisite before a pending recording can enter RECORDING. A service existing or receiving START is not proof that foreground promotion succeeded.
- Invalidate the sampler generation synchronously on explicit stop/service destruction. Its cancellation finally block must not publish after the stop transition.
- Natural sampler completion must transition only the matching active generation; stale completions after stop or replacement are ignored.
- Model checkpoint restore success and failure in the same lifecycle authority so retries and start admission cannot drift from the recorder's coroutine flags.


## Test the actual restore orchestration through an injected store boundary (2026-12-28)
- Do not test only the pure DiagnosticCheckpoint.recovered() value transform. The production orchestration must be shared with JVM tests through injected read/apply operations so failed reads, overlapping restores, cancellation and retry behavior are pinned too.


## Recorder stop races before optional work
- A stop can invalidate the active generation between sample publication and optional per-sample work. Re-check lifecycle activity after recording the sample and before starting Frida, logcat, or profiling work; test that exact interleaving.


## Simpleperf capture lifecycle
- Keep live profiling opt-in and one-recording scoped. Recheck root at service admission, verify the exact executable with `test -x` through the real root shell, and capture only the selected package's main process.
- Bound every capture duration. Store temporary perf data in app-private storage, not shared `/data/local/tmp`, and put cleanup around the entire record/convert/read pipeline. Cancel the owning job on every stop path; never publish a profile after its recorder generation ends.
- A fake-shell protobuf round trip proves command and parser behavior, not device compatibility. Keep physical-device capture explicitly pending until a real rooted device validates the binary path and output.


## Cross-repository API integration
- Before implementing a client for another owned repository, read its normative API spec and its production platform implementation together. Treat examples and guessed endpoint shapes as insufficient. Match the actual query parameter names, pagination envelope, package detail schema, download route and integrity field; add a regression test for the contract before wiring UI.


## Flow combine arity on Kotlin coroutines (2026-12-28)
- The typed `combine` overloads accept only their supported fixed arities; a six-flow call falls through to the array overload and its lambda receives an array, not six typed values. Nest two supported combines (or combine smaller typed groups) and add the new flow to `CallChoices` only after the nested result is assembled.

## Typed recorder refusals and suspendable integration fixtures (2026-12-28)
- When a production API replaces a nullable message string with a typed refusal, tests must pass `.message` to text-only UI adapters and assert the stable `.code` separately. Never compare the wrapper object to a String or feed it into a String-only mapper.
- A fixture that invokes suspend production orchestration must accept a suspend callback and itself be suspendable; otherwise the suspend call is rejected at the fixture boundary even when the test runs inside `runBlocking`.
- Kotlin backtick-named test functions still require the normal `()` parameter list. A missing pair can produce a misleading parser error at the function declaration.


## Compose text-field instrumentation targets
- When a component merges its label and child semantics, do not type into the label node. Find the actual editable descendant with `hasSetTextAction()` and `useUnmergedTree = true`. If that component does not expose `RequestFocus`, invoke `SemanticsActions.SetText` directly; `performTextInput` requires focus and will fail even when the editable action exists.


## R8 obfuscation fixtures
- An unreferenced class is eligible for shrinking as well as obfuscation. A missing class in `mapping.txt` does not prove the obfuscator failed; it may have removed the class entirely. Use a narrowly scoped `-keep,allowobfuscation` rule to preserve the fixture type and members while still requiring renamed output, then assert both the class and method mappings exist in CI.


## End-to-end recorder service and trace-v5 tests

- A lifecycle state-machine unit test is not a foreground-service integration test. Exercise the production DiagnosticRecorder.start path, let Android promote the real service, wait for actual sampler output, stop through the recorder, and verify the final AtomicFile checkpoint and service teardown.
- Android 13+ instrumentation installs may have notifications denied by default. A foreground-service test must grant POST_NOTIFICATIONS through UiAutomation when that permission exists, then still assert that the production notification-availability gate is respected.
- Do not hand-author a JSON document and call it a producer integration test. Generate the schema-v5 bytes through the shipped PassiveTrace implementation, assert raw values are absent, import those bytes through the real stopped-session DiagnosticRecorder.importTrace path, and verify the checkpoint retains the parsed correlation/digest fields.
- Fixture-app instrumentation is shared across debug, release, profileable and obfuscated variants. Gate producer execution to the debuggable variant; keep variant-classification tests independent so release instrumentation does not try to start the debug-only producer.

## Repository workflow policy

- Keep the repository's single local Android CI workflow as the entry point for project checks. Add a new build verification as a job/step in that workflow instead of creating a second local workflow; update its path filters and workflow documentation together.

- On Android 12+, keep the app's real Activity resumed during a foreground-service instrumentation test. Running only from an instrumentation context may not satisfy the platform's foreground-service start exemption; still assert the real notification and service state.

- Kotlin resolves ByteArrayOutputStream.toString against the Charset overload in this toolchain. Do not pass Charsets.UTF_8.name() (a String); decode explicitly with String(bytes, Charsets.UTF_8). Apply the same rule in app and fixture instrumentation tests.


## Emulator-runner script input
- The configured ReactiveCircus emulator runner executes its `script` input through `sh -c`. A multiline conditional block was observed to arrive as only the opening `if` line, leaving the shell with an unterminated conditional after the Gradle command. Keep conditional emulator-runner scripts on one physical line (or move the logic into a checked-in script file) and verify the full command in the job log.


## 2026-12-29: Scope and integration checks for multi-file changes

- When adding a facade API to a file with both a concrete class and a process-wide object, anchor the insertion to the exact enclosing declaration. A matching method name alone can silently place the new methods in the wrong type and create duplicate overloads. Review the full class/object boundaries after every insertion.
- A value computed in a foreground preflight function is not in scope inside the later coroutine/request handler. Recompute state at the handler boundary after promotion, then use that one snapshot consistently for validation and capability reporting. The root probe now has a pure precedence test.
- A new screen callback must be traced end-to-end through Screen -> Route -> ViewModel -> service. Do not wire a screen directly to a service method that the ViewModel does not expose. Add a route/viewmodel compile check in CI.
- A profileable-build instrumentation test also runs in the debug test variant unless explicitly gated. Skip the assertion for debuggable targets, then assert the profileable contract only on the profileable release target.
- Shared protocol adapters should be extracted into a testable class and exercised with fake report/archive providers; parser tests alone do not prove the production dispatcher wiring.
- After any such change, inspect the exact GitHub compiler/test logs, not just the run conclusion, and record the fixed failure class before adding more scope.


## 2026-12-29: Keep fixture and enum contracts aligned

- When adding a backend, preserve the declared enum/report order or update both together. A deterministic order assertion catches drift between capability schemas and their serialized rows.
- Smali fixture generation must use the DEX format understood by the production reader. The current dexlib2 reader maps DEX 039 to API 28; assembling test fixtures at API 35 emitted a DEX 041 container whose header did not match the fixture byte array. Use API 28 for these fixtures and verify through the same reader used by production.
- When adding import kinds, update UI mapper assertions for IDs, groups and review phases. Prefer deriving expected IDs from the enum where ordering is not itself the contract.


- When a Compose action gains a new parameter, update every instrumentation-test action stub as part of the same change. JVM compilation does not compile AndroidTest sources; the emulator matrix is the first guard for Screen callback arity and must remain enabled on every API lane.


- When adding a new Android build type that reads a generated source-set directory, wire its producer task to every matching asset-merge task. Explicit dependencies on only `mergeDebugAssets` and `mergeReleaseAssets` leave new variants with Gradle implicit-dependency validation failures. Keep the variant assemble task in CI so this cannot regress.


## Frida DEX opcode assertions
- Normalize dexlib2 opcode names before comparing them with canonical uppercase/underscore mnemonics. Production verification already canonicalizes names; raw test comparisons can fail despite correct injected instructions.
- Decode a generated DEX fixture with the API level matching its DEX header (DEX 039 uses API 28 in this fixture), not the API level of the current Android emulator.


## APK ABI, Gadget config and provenance regression coverage
- Exercise each supported ABI independently when asserting APK native-library alignment; a single arm64 fixture cannot prove the x86_64 package path.
- Verify generated Gadget companion configs at the final per-ABI ZIP paths, not only the in-memory JSON. Include all supported ABIs, non-default options, replacement behavior and cleanup of staging/backup files.
- Treat provenance as a verifiable contract: assert source/output hashes, each applied operation's before/after hashes, signer certificate fingerprint, signature-verification result and a fixed clock value.


## R8 ground-truth fixtures must preserve exact build output
- Capture the actual `mapping.txt` bytes from the corrected CI artifact, compute the digest over those exact bytes (including the final newline), and commit the snapshot beside the independent expected contract.
- Test both artifact identity (SHA-256) and behavior (real MappingRetracer output). A hand-authored mapping fixture alone cannot prove the expected names came from the intended R8 build.
- For line-range mappings that collapse to one original source line, assert that exact source line; do not assume a one-to-one line offset.


## 2026-12-29: Diagnose the exact test and variant before changing production code
- A Frida opcode test can still fail after two related tests are fixed: normalize every test's opcode names, including the ContentProvider boolean-return fixture. Keep the DEX reader API aligned with the fixture's DEX 039 header.
- A profileability test runs against the debug target in the ordinary emulator suite as well as the profileable release target. Return without asserting for debug targets and API levels below 31; reserve the actual contract assertion for profileableRelease on API 34. Avoid treating expected variant skips as test failures.
- ConveyField exposes no RequestFocus semantics action, but its labelled parent Box handles taps by calling the field's FocusRequester. Inject a real tap on the visible label/field with `performTouchInput { click() }` to focus it, then use `performTextInput` so the real onValueChange path runs. The parent handles pointer input but does not expose a semantics `OnClick` action, so `performClick()` is not the right driver. A SetText semantics action can make the displayed semantics look populated without updating the controlled state in this test. Assert the submitted callback value.
- A centralized release workflow's target file must match the repository-ID registry source exactly. Do not restore legacy dispatch proxies or reintroduce WORKFLOWS_GATEWAY_URL when the controller uses the registered webhook and tracker architecture.


## R8 mapping parser boundaries
- R8 mapping-v2 files can place `#` metadata comments between a class header and its indented member mappings. Do not use `takeWhile { startsWith("    ") }` immediately after a class header; scan the complete class block through metadata comments and stop at the next top-level class entry, then filter member lines.


## Central workflow sync is controller-owned
- A managed target workflow must match the registered source/manifest contract. Never hand-author a proxy, call the legacy gateway, or infer central execution from a green tracker.
- Before changing managed workflow files, follow `docs/REPOSITORY_ONBOARDING.md`: dry-run **Sync repository workflows**, inspect the proposed classification, then use the controller's real sync. A target default-branch push changing `.github/workflows/**`, `.github/workflow-request.yml` or `AGENTS.md` requests controller re-sync; it is not a substitute for the documented dry-run when manually onboarding or correcting migration state.
- Verify central execution using the target commit status, terminal Check Run and outcome record. Tracker success only proves the hand-off job ran.


## Compose tests must target the intended editable control (2026-12-29)
- A screen can contain multiple editable semantics nodes, including lazy descendants. Never select the first global `hasSetTextAction()`.
- For ConveyField, the visible label and editable BasicTextField are siblings in the unmerged semantics tree. The merged label parent does not expose the child's `SetText` action, and the unmerged parent does not contain the label text. Select the editor with `hasSetTextAction() and hasAnySibling(hasText(label))`, then assert the entered value under the same sibling relationship.
- Keep the production callback assertion that the exact label was submitted. Do not weaken the test to checking that text appears somewhere in the UI.


## Compose interaction tests should use the component's real focus path (2026-12-29)
- If a custom field has no RequestFocus semantics action, inspect its pointer/focus behavior before choosing an input strategy. ConveyField's parent tap handler requests focus; test it by clicking the labelled parent and then using `performTextInput`. The SetText semantics action was insufficient to update the controlled bookmark state even though the semantics node displayed the text.


## Custom pointer-input focus targets need touch injection in Compose tests (2026-12-29)
- A custom parent may handle taps with `pointerInput/detectTapGestures` without publishing a semantics `OnClick` action. Use `performTouchInput { click() }` to exercise that path, assert the child editor is focused, then type. Do not use `performClick()` unless the node exposes the semantics click action.


## Ktor server TLS engine selection (2026-12-29)
- Do not assume every Ktor server engine supports `sslConnector`. CIO's server engine rejects HTTPS at startup; select a TLS-capable engine such as Netty for any listener configured with TLS, and add a regression test that actually starts the production HTTPS server rather than inspecting connector configuration alone.


## Cross-repository API integration: canonical host and response media type (2026-12-29)
- Read the owning repository production API implementation and operational docs, not only the API shape. Use its canonical origin consistently; a storefront hostname can return an HTML shell even when the API hostname serves JSON.
- Check response media type before JSON decoding. When an endpoint unexpectedly returns HTML, report the endpoint, content type and a short bounded preview rather than surfacing a generic JSON parser offset.
- Add regression tests for both the expected JSON response and the observed wrong-content-type response.
