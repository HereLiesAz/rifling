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
