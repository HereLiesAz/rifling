# Compatibility and limitations

This page distinguishes build declarations, automated test coverage and physical-device evidence. A declared ABI or passing JVM test is not proof that every device-dependent feature works.

## Build configuration

| Item | Current configuration | Source |
|---|---|---|
| Minimum Android | API 24 (Android 7.0) | `app/build.gradle.kts` |
| Target Android | API 36 | `app/build.gradle.kts` |
| Compile SDK | API 37 | `app/build.gradle.kts` |
| Native ABIs | `arm64-v8a`, `x86_64` | NDK ABI filters |
| Native inference | llama.cpp JNI for the two packaged ABIs | `app/src/main/cpp` |
| Root | Required per privileged feature, not for installing or using every local feature | libsu-backed operations |

Devices using only `armeabi-v7a` or `x86` are not supported by the current APK's native ABI configuration.

## Automated coverage

The repository's Android CI workflow runs JVM tests, debug and fixture builds, instrumentation APK compilation, lint and a release-configuration build. Its emulator job runs Android instrumentation on x86_64 images at API levels **24, 29, 31, 34 and 36**. API 34 also runs the fixture app's release, profileable-release and obfuscated-release instrumentation variants.

The emulator matrix does not cover arm64 devices. Consult [GitHub Actions](https://github.com/HereLiesAz/rifling/actions) for the actual status of the latest run. A queued or in-progress run is not a pass. The exact test suite and current gaps are tracked in [tasks/todo.md](../tasks/todo.md).

## Root and feature requirements

| Feature | Root requirement | Target/build requirement | Validation caveat |
|---|---|---|---|
| Native app screens and local process-session UI | No | Android API 24+ | Device behavior can differ by Android release and OEM. |
| Process sampling | No general root requirement | Installed target; process visibility is platform-dependent | A sample reports observation or unavailability, not proof of app use. |
| Accessibility event metadata | No root; user must enable Rifling's accessibility service and opt in | Debuggable target; event types only | No text, view hierarchy, input contents or screenshots are collected. Physical behavior still needs device checks. |
| Cooperating-app trace producer | No root | Producer must run inside a debuggable host app | Explicit source instrumentation only; no automatic hooks. |
| Imported trace/profile/APK analysis | No general root requirement for supplied files | Supported bounded formats | Imports are operator-supplied and not independently authenticated. |
| Installed base/split APK acquisition | Root for the installed-app acquisition path | Selected installed package | Package identity is not a signature or provenance proof. |
| Target logcat | Yes | Opt-in, target process IDs | Best-effort redaction and polling can omit lines. |
| Frida server and call capture | Yes | Pinned assets support arm64 and x86_64; call capture is opt-in | Real injector/server behavior requires physical-device validation. |
| Live Simpleperf | Yes | Explicit one-recording opt-in; selected app's main process; verified `/system/bin/simpleperf` | Capture is bounded to 10 seconds. The root-shell path and real output still require rooted-device validation. |
| Perfetto | No live collector in Rifling | Import an operator-produced SQL stack export | Raw Perfetto traces and live collection are not implemented. |
| Local LFM3 inference | No root | Signed model asset; sufficient RAM; arm64-v8a or x86_64 | Model load, speed, accuracy and thermal behavior require device benchmarks. |
| Local MCP diagnostics | No root | Bridge running; loopback peer; paired bearer token; stopped exported/checkpointed report | Read-only and loopback-only. |

A target's build kind is detected from Android's public debuggable flag and, on API 31+, `ApplicationInfo.isProfileableByShell()`. On older versions, profileability is unknown rather than assumed false.

## Evidence limitations

- Process observations indicate that a process was visible to the query. They do not prove foreground use, user interaction, successful task completion or that no short-lived process was missed.
- UI event metadata stores event type and elapsed time only. Delivery latency means temporal proximity is not causation.
- Trace documents are self-reported by a cooperating app. Their package name, clock origin, correlation identifiers and artifact digest are claims, not authentication.
- Version-5 value digests are short, unsalted and potentially guessable for low-entropy values. Enable them only for values that are acceptable to expose as digests.
- Folded-profile weights and Perfetto sample counts are profiler-specific quantities; they are not method invocation counts or guaranteed durations.
- Logcat and call-capture text is redacted on a best-effort basis. Review sensitive output before sharing.
- A supplied mapping can be checked for plausible overlap with an APK but cannot be proven to belong to it from names alone.
- Split APK inventories preserve per-artifact identity and hashes. They do not prove that the supplied files came from a trusted store or the same signed release.
- APK patching preserves the input and writes a separate output. A successful build and signature check do not prove that the patched app installs or behaves correctly.
- The Frida asset digests are pinned to published release assets; they have not been independently cross-checked against a second publisher channel.

## Physical-device validation still required

Use the [rooted-device verification checklist](device-verification.md). In particular, verify rooted shell behavior, Frida injection/call capture, live Simpleperf, service kill/recovery, real model installation/inference, APK patch install/launch, thermal/resource use, and behavior on arm64 hardware before treating those paths as production-certified.


## Profileable release verification

The app now has a `profileableRelease` build type. It inherits the ordinary
release configuration, is not debuggable, and merges
`src/profileableRelease/AndroidManifest.xml` with
`<profileable android:shell="true" />`. Android CI builds it and runs
`ProfileableBuildVariantTest` on the API 34 x86_64 emulator. This verifies
the manifest contract on an emulator; physical-device profiling and OEM
behavior remain separate checks.
