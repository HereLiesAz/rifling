# Capability status (addendum to the audit)

[The capability audit](capability-audit.md) is a historical record and is not edited. This page restates its matrix against the current code. **Every row is verified only by JVM unit tests in CI; nothing has been run on a device or emulator.** Details and the commit at which each test last passed are in `tasks/todo.md`.

## Original requirements

| Capability | Audit status | Now | What changed, and what is still missing |
|---|---|---|---|
| Installed app selection | Implemented | Implemented | Unchanged. |
| Record / Stop | Implemented | Implemented | Admission rules (`RecorderRules`) and the sampling loop (`SamplingLoop`) are separated from Android and tested with fakes; the foreground service and checkpoint file were not run. |
| Java/Kotlin tracing | Partial | Partial | Cooperating debug apps only. Producer schema v5, named site factories for every category. No fixture app exercises it end to end. |
| Argument and return values | Missing | Partial | Opt-in 64-bit digests of values the host passes, never the values; low-entropy values can be guessed from a digest. |
| Native function tracing | Partial | Partial | Imported traces and offline symbol lookup; native libraries now list `DT_NEEDED` and imported symbol names. No live native tracing. |
| Flutter AOT analysis | Partial | Partial | Unchanged. |
| Network observations | Partial | Partial | Producer can attach HTTP status and byte count inside an observed network operation. |
| Intents, broadcasts, services | Partial | Partial | Producer-side site factories only; nothing observes them automatically. |
| Logcat | Partial | Partial | Opt-in, root, target PIDs only, redacted; the capture loop has never run on a device. |
| Exceptions | Partial | Partial | Cooperating JVM exception stacks. |
| File and database operations | Partial | Partial | Producer-side site factories only. |
| Stack traces | Partial | Partial | JVM stacks and imported CPU profiles; frames can be retraced through an operator-supplied mapping. |
| Execution timing | Partial | Partial | Cooperating instrumentation and process sampling. |
| Automatic attachment | Missing | Missing | No live Simpleperf or Perfetto backend and no integrated instrumentation lifecycle. |
| Searchable event timeline | Partial | Implemented in the export | One merged timeline (samples, UI events, logcat, captured calls, aligned trace events) and an MCP search with `source`, `from_ms` and `to_ms` filters. No timeline screen. |
| Event filtering | Partial | Partial | MCP search filters; the screen filters profile labels only. |
| JSON export | Implemented | Implemented | Schema-pinned by a test; includes evidence coverage, capabilities, redaction report, SBOM, comparisons. |
| Sensitive-data protection | Partial | Partial | Redaction before anything is saved or exported (best effort, not guaranteed), an audit log, an authenticated server. |

## Security findings

| Audit finding | Now | Evidence |
|---|---|---|
| HTTP server auto-starts; authentication defaults off | Fixed in code | Starts only on request (or at boot if enabled); loopback unless LAN is turned on; authentication cannot be turned off (`ServerExposureTest`, `NoAuthOffSwitchTest`). |
| Plain HTTP on the network | Fixed in code | With "Reachable from other devices" on, the bridge serves HTTPS only (`BridgeTls`): a P-256 self-signed certificate made on the device, stored in app-private storage, renewed 30 days before expiry. The fingerprint is shown on the Bridge screen. Not verified with a real browser or on a device; the Flutter web UI's own WebSocket and fetch URLs over HTTPS are untested. |
| Frida listens on all interfaces | Fixed in code | Always loopback now, whatever the LAN switch says; stop by confirmed process id (`FridaManagerTest`). Loopback is still reachable by any app on the device, since the Frida server has no authentication: call capture uses the on-device injector, which needs no listener. |
| Frida installation lacks integrity verification | Fixed in code | Pinned 17.31.1 with SHA-256 for arm64 and x86_64, checked before install and before every start. The digests were computed from the official assets, not cross-checked independently. |
| Broad CORS with credentials | Fixed in code | CORS removed; foreign Origin and non-IP Host refused; `SameSite=Strict` cookie (`AllRoutesRequireAuthTest`). |
| REST operations lack session-specific authorization | Partly | Every route needs the shared token except `/pair` and `/api/status`; PIN lockout; revocation ends Frida. One token is shared by all paired clients and never expires, by decision. |
| No privileged-operation audit trail | Partly | Append-only, redacted, bounded audit log; there is no screen or API to read it. |

## Not done

- Anything on a device or emulator: the API and ABI matrix, fixture apps, service kill and recovery, resource use (P6, P5.1, P2.7). The post-release smoke test has run once: the published 2.0.10 release APK installed on an x86_64 emulator, launched and was still running 15 seconds later (central run 49473892140 on the `workflow-outcomes` branch). That shows it starts, not that anything works.
- Live Simpleperf or Perfetto capture; allocation, lock-contention and ANR analysis; a call graph.
- The CI changes in the central workflows repository, and a lint and emulator job (yours, D7).
- A flame-graph screen; the export carries the data.
- Installing a patched APK on a device, and manifest edits beyond the allowlisted flags, integers and strings, `<uses-permission>` and `<meta-data>` (no activities, services or intent filters).
- Vulnerability data for the SBOM: no advisory feed is bundled and none is guessed.
