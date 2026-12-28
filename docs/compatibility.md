# Compatibility and limitations

See also [capability status](capability-status.md) for the audit matrix against the current code.

This page states what the build configuration and the code support, and what has actually been verified. It does not certify behaviour on any device: **no capability below has been verified on a device or emulator beyond three observations: the published release APK installs, launches and stays up on an x86_64 emulator (post-release smoke test, 2.0.10); the few instrumented tests pass on an API 34 x86_64 emulator; and the owner's screenshots of the app running on a rooted device (2026-12-15) show the Bridge screen rendering with services stopped until root is granted.** Unit tests run in CI on the JVM. **D7 decided 2026-12-28: instrumented tests now run automatically on every push and pull request, across every supported API level (24, 29, 31, 34, 36) on the x86_64 emulator**, accepting the added CI time; arm64 is still not covered (no arm64 emulator exists on CI runners).

## Build configuration

| Item | Value | Source |
|---|---|---|
| minSdk / targetSdk / compileSdk | 24 / 36 / 37 | `app/build.gradle.kts` |
| Native library ABIs (`rifling_llama`) | `arm64-v8a`, `x86_64` | `abiFilters` |
| Other ABIs (`armeabi-v7a`, `x86`) | Not supported: the APK ships only `arm64-v8a` and `x86_64` native libraries, so Android refuses to install it (INSTALL_FAILED_NO_MATCHING_ABIS) | no native build, no pinned Frida build |
| Root | Required for the HTTP server controls, ADB, Frida and most inherited tooling | libsu |

## Supported-matrix status

| Android version | arm64-v8a | x86_64 | Verified |
|---|---|---|---|
| 7.0 (API 24) to 16 (API 36) | Declared supported by minSdk/targetSdk; no arm64 emulator exists on CI runners | Declared supported by minSdk/targetSdk | **Runs automatically on every push and pull request (API 24, 29, 31, 34, 36 x x86_64), since D7 (2026-12-28).** arm64 is not covered by CI at all. |

## What each target build type can provide

Rifling reports this per session as `capabilities` in the export (see `DiagnosticCapabilities`). Summary:

| Evidence path | Debuggable build | Profileable release | Ordinary release | Unknown build type |
|---|---|---|---|---|
| Process-name sampling | Yes | Yes | Yes | Yes |
| Accessibility UI metadata (opt-in, needs the accessibility service) | Yes | No | No | Unknown |
| Cooperating-app trace import (the producer refuses to run in a non-debuggable app) | Yes | No | No | Unknown |
| Imported Simpleperf / Perfetto profile (operator-supplied) | Yes | Yes | Yes | Yes |
| Static analysis of a supplied APK | Yes | Yes | Yes | Yes |
| Target logcat (opt-in, root) | Yes | Yes | Yes | Yes |
| Live Simpleperf / Perfetto capture | Not implemented | Not implemented | Not implemented | Not implemented |
| Frida server (pinned 17.31.1) | Root and arm64 or x86_64 only; started by the bridge, not used by call capture | same | same | same |
| Call capture (opt-in, root, pinned frida-inject, on the device) | Root and arm64 or x86_64; not run on a device | same | same | same |

A profileable release build is classified from the public `isProfileableByShell` flag (API 31+); on older Android versions it is reported as unknown, not false.

## What an ordinary release build cannot provide

An ordinary (non-debuggable, non-profileable) release build is analysed from the outside only:

| Not available | Why | What remains |
|---|---|---|
| UI event metadata | Needs an authorised debuggable target | Process-name samples |
| Cooperating-app traces | The producer refuses a non-debuggable app | Importing a profile or static analysis of the APK |
| Live Simpleperf or Perfetto capture | Not implemented for any build type; shell profiling needs a debuggable or profileable target | Import of an operator-produced folded or Perfetto SQL profile |
| Method-level names in obfuscated code | The release is shrunk and renamed | An operator-supplied mapping (checked for plausible overlap, not proven) |
| Anything that needs protection to be bypassed | Rifling attempts no hidden API or protection bypass | Declared manifest flags, DEX class and method names, native `DT_NEEDED` and imports, declared dependencies |

## Known limitations

- Imported traces, profiles and artifacts are operator-supplied and not independently authenticated.
- Folded-profile weights are sample counts with no timestamps; they are not method call counts or durations.
- Memory trend data is virtual size (VSZ), not resident or heap memory.
- Process observations show a process name was present, not that the app was used or tested.
- Free-form text is redacted on a best-effort basis before it is saved or exported; trace symbol names and static symbols are not rewritten.
- Logcat is collected only when the operator opts in, with root, for the target's own processes; busy apps can lose lines between polls (rotation), the text is redacted best-effort, and the path has not been run on a device. It is a separate Rifling-collected source: cooperating-app trace documents do not accept or carry log-message text.
- Obfuscated builds need an operator-supplied mapping; lookup is by name. The export's `mappingAssociation` reports how many of the APK's DEX class names appear in the mapping, which makes a mismatched mapping visible but does not prove the mapping belongs to that build.
- A supplied APK is analysed on its own. The installed base and split APKs of the recorded package can be analysed together (root required): each keeps its own name, role, digest and inventory and the set has a combined digest. Operator-supplied split documents, cross-artifact comparison and per-artifact build fingerprints are not implemented. Package identity of a set is a claim that its APKs share one install directory and that the base matches the package name; it is not a signature check.
- The Frida pin supports `arm64` and `x86_64` only. The pinned digests were computed from the official release assets and not cross-checked against an independent source.
