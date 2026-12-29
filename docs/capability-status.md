# Capability status

This page is the current implementation-oriented companion to the historical [capability audit](capability-audit.md). The audit records an earlier baseline; use this page and the linked source/docs for the current design. Test code being present is not evidence that the current CI run passed.

## Recorder and evidence

| Capability | Current implementation | Remaining verification |
|---|---|---|
| Explicit Record / Stop | Non-sticky foreground service, visible notification, package identity re-checks, generation-based lifecycle authority and bounded process sampler | New service-level instrumentation test must pass the current Android CI matrix; rooted-device and process-kill/recovery checks remain separate. |
| Checkpoint recovery | AtomicFile checkpoint store, interrupted-session recovery, retryable read failure and single writer | Validate service destruction/process death and recovery on physical devices. |
| Optional UI metadata | Explicit accessibility opt-in for debuggable targets; only event kind and elapsed time | Physical-device accessibility delivery and revocation checks. |
| Target logcat | Explicit root-gated opt-in for target process IDs, bounded polling and best-effort redaction | Rooted-device validation and loss/rotation behavior. |
| Frida call capture | Explicit root-gated opt-in, pinned injector, bounded event parsing and redaction | Real target attachment, capture, stop and cleanup on rooted devices. |
| Live Simpleperf | Explicit one-recording opt-in, root-shell executable probe, selected main-process capture for a bounded 10-second interval, folded-profile parsing and temporary-file cleanup | Verify executable availability, libsu invocation and actual profile output on a rooted device. |
| External profiling and evidence imports | Simpleperf folded-stack and Perfetto SQL stack-export import; bounded normalized JSON import for allocation, contention and ANR evidence | Raw Perfetto traces, heap dumps/HPROF and Android bugreports are not accepted as source formats. Live Perfetto collection is not implemented. Do not claim raw-format compatibility without authentic collector-produced fixtures and parser coverage. |
| Trace import | Strict bounded reader for schemas 1–5, with v5 correlation IDs and opt-in value digests | New Android test imports a real producer-generated v5 document into a stopped recording; CI result pending. |

## APK analysis and patch workspace

- Static artifact inspection covers supplied APKs and installed base/split APK sets, retaining per-artifact hashes and inventories.
- DEX inventory includes bounded class-definition, class-data and method-instruction byte ranges with per-class digests. ABI inventory is derived from archive native-library entries.
- Build comparison, manifest inspection, R8 mapping association, dependency metadata and native ELF metadata are available within their documented limits.
- The native Patch workspace supports hash-bound patch sets, supported manifest operations, resource-backed edits, component and intent-filter edits, DEX/Smali changes, split merge and Frida Gadget injection.
- Output signing uses a developer-supplied key. No original signing key is available to Rifling.
- Device installation and behavior checks for patched output remain open. Some resource-table and real-world APK edge cases still need broader fixtures and CI confirmation.

## Assistant and MCP

- The local LFM3-1.7B abliterated model candidate is selected; signed Azphalt model acquisition, private storage, JNI inference and the bounded tool loop are implemented in source.
- The model has no unrestricted shell, filesystem or network tool. Device-changing operations require the native approval path.
- MCP exposes read-only, authenticated, loopback-only access to explicitly exported and checkpointed reports.
- Model quality, memory, latency, thermal behavior and actual task success require physical-device benchmarks.

## Build and platform verification

The configured Android CI workflow runs JVM tests, builds the app and fixtures, compiles instrumentation tests, runs lint/release-configuration builds, and executes instrumentation on x86_64 emulators at API 24, 29, 31, 34 and 36. API 34 also runs fixture release/profileable/obfuscated variants. Arm64 devices are not covered by this emulator matrix.

Check the current [Actions runs](https://github.com/HereLiesAz/rifling/actions) before describing any check as passing. The current source additions for the recorder service lifecycle and producer-generated trace-v5 import require a successful run before their verification status can be upgraded.

## Outstanding device gates

- Rooted-device Simpleperf, logcat and Frida capture, including stop and cleanup.
- Service kill, reboot recovery, notification denial/revocation and checkpoint integrity.
- LFM3 model acquisition, inference quality, latency, memory, cancellation and thermal behavior.
- APK patch install/launch and resource, density, adaptive-icon and component behavior on target devices.
- Arm64 device coverage and OEM-specific behavior.
- Real trace/profile artifacts from independently controlled fixture apps and comparison against expected observations.
