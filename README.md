# Rifling

**An Android security-testing and diagnostic toolkit.**

Rifling is a native Android application for authorized testing of devices and applications you own or have permission to assess. It combines a local device bridge, an embedded browser interface, Android device-management tools, diagnostic recording, APK analysis and patching, Frida integration, and a bounded on-device assistant.

[![License](https://img.shields.io/github/license/HereLiesAz/rifling)](LICENSE)
[![Android](https://img.shields.io/badge/Android-7.0%2B-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![CI](https://github.com/HereLiesAz/rifling/actions/workflows/android-ci.yml/badge.svg)](https://github.com/HereLiesAz/rifling/actions/workflows/android-ci.yml)

## What Rifling provides

- **Device bridge:** an authenticated REST API and embedded browser UI, with a web terminal, screen mirroring, and device-management routes.
- **Device management:** package and process inspection, app operations, permissions, certificates, files, logs, ADB controls, and system information. Operations that require elevated access are root-gated.
- **Diagnostic recording:** an explicit, notification-backed foreground session that samples process visibility and resource metadata. Optional sources include content-free accessibility event metadata, target-process logcat, Frida call capture, and bounded live Simpleperf capture.
- **Evidence import and export:** import cooperating-app trace documents (schemas 1–5), Simpleperf folded profiles, Perfetto SQL profile exports, APKs, split APK sets, and mapping files. Export a structured JSON report with source provenance, coverage, redaction metadata, and derived analysis.
- **APK analysis and patching:** inspect manifests, DEX and ELF metadata, compare builds, prepare hash-bound patch sets, edit supported manifest/DEX/archive entries, and sign patched output with a developer-supplied key.
- **Frida integration:** manage the pinned Frida server and injector workflows, and add Frida Gadget to an authorized APK through the native Patch workspace.
- **Assistant and on-device agent:** use the signed, privately stored LFM3-1.7B abliterated model candidate. An optional signed Azphalt package can configure plain-text HTTPS chat without device tools. Agent mode is local-only, uses a bounded allowlist, and keeps device-changing actions approval-gated.

These are implemented capabilities, not a claim that every path has been validated on every device. See [compatibility and limitations](docs/compatibility.md) and the [capability status](docs/capability-status.md).

## Requirements

- Android 7.0 (API 24) or newer.
- Supported native ABIs: `arm64-v8a` and `x86_64`.
- Root is **not** a global installation requirement. Individual privileged operations, including Frida server management, call capture, target logcat and selected APK acquisition paths, require root and report unavailable capabilities when prerequisites are missing.
- A computer with Android Platform Tools is useful for ADB forwarding and development workflows.

## Install and start

1. Download the current APK from [GitHub Releases](https://github.com/HereLiesAz/rifling/releases).
2. Install it:

   ```bash
   adb install -r Rifling-<version>-release.apk
   ```

3. Open Rifling. The bridge does not start automatically. Start it from the **Bridge** screen when you need the API or browser interface.
4. For a local computer connection, forward the default bridge port and open the pairing page:

   ```bash
   adb forward tcp:8080 tcp:8080
   ```

   Visit [http://localhost:8080/pair](http://localhost:8080/pair), complete PIN pairing, and use the issued bearer token for API requests. The browser interface is at [http://localhost:8080/](http://localhost:8080/).

The bridge listens on loopback by default. Authentication is always enabled. Pairing is required before protected API routes can be used.

### Network access

LAN access is a separate, explicit setting on the Bridge screen. When enabled, the bridge serves HTTPS rather than plain HTTP, using a device-generated self-signed certificate. Compare the certificate SHA-256 fingerprint shown in Rifling with the certificate presented by the device before trusting it. The network listener rejects foreign browser origins and non-IP Host names. Turning on LAN access is not required for ADB-forwarded local use.

The MCP endpoint is more restricted: it is loopback-only and exposes read-only access to explicitly exported, checkpointed reports. Do not expose or reverse-proxy it.

## Common endpoints

The default bridge port is `8080`; the port can be changed in the app.

| Path | Purpose |
| --- | --- |
| `/` | Embedded browser interface |
| `/pair` | PIN pairing |
| `/terminal` | Web terminal |
| `/mirror` | Screen mirror |
| `/refrida` | Refrida web IDE |
| `/api/swagger` | Interactive REST API documentation |
| `/api/json` | OpenAPI document |
| `/api/mcp` | Local, authenticated, read-only MCP diagnostics endpoint |

Protected API calls require the bearer token returned by pairing. The OpenAPI JSON and Swagger UI routes are available on Android 12 (API 31) and newer; the app returns an explicit unsupported response on older versions. For example:

```bash
curl -H "Authorization: Bearer $RIFLING_TOKEN" \
  http://127.0.0.1:8080/api/device
```

See the in-app Swagger page for the current route and request contract. The browser interface and REST API are documented separately from the native Android screens; see [Embedded browser interface](UI.md).

## Diagnostic workflow

1. Select an installed target in **Record** and explicitly start a session.
2. Keep the ongoing notification visible; use its Stop action or the app's Stop control to end capture.
3. Review the process observations and any explicitly enabled evidence sources.
4. Import cooperating-app traces, profiles, APKs or mappings only when you have the corresponding authorized artifact.
5. Export the report through Android's document picker.

Process samples indicate process visibility, not foreground use or proof that a test action succeeded. Accessibility capture stores event type and timing only; it does not read view text or screenshots. Logcat and call capture are separate opt-ins with root requirements. Free-form text redaction is best-effort, not a guarantee.

Rifling does not automatically inject hooks into arbitrary apps. The trace producer is for cooperating debuggable apps and emits developer-assigned metadata. Imported trace documents are self-reported and are not independently authenticated.

- [Native diagnostics and recording](docs/native-diagnostics.md)
- [Cooperating-app trace format, versions 1–5](docs/trace-format.md)
- [Trace producer integration](docs/passive-instrumentation.md)
- [Local MCP diagnostics](docs/mcp.md)

## APK analysis and patching

The **Patch** workspace works on copies of supplied or explicitly acquired APK artifacts. Operations are bound to expected input hashes and refuse mismatches rather than silently applying to a different build. Supported editors include archive entries, selected manifest attributes and permissions, DEX/Smali classes, resource-backed values, component metadata, and Frida Gadget injection. Build output can be signed with a developer-controlled keystore; Rifling does not possess the original developer's signing key.

- [Patch catalog and operation contracts](docs/patch-catalog.md)
- [Frida Gadget injection](docs/frida-gadget.md)
- [Static build analysis](docs/static-build-analysis.md)

Patched output still requires installation and behavioral verification on the intended device. A successful archive build is not proof that the target application will run correctly.

## On-device assistant

Rifling's local agent uses Liquid AI LFM3-1.7B with an abliterated checkpoint. The selected Q4_K_M quantization is a benchmark candidate, not a universal performance guarantee. Model packages are obtained through the signed Azphalt asset flow, verified, and stored privately; model weights are not bundled in the APK.

The model is an untrusted planner. Kotlin validates every tool call, enforces budgets and package boundaries, and owns approvals. The agent has no arbitrary shell, arbitrary filesystem, unrestricted network, or automatic patch-application tool.

- [Assistant and local model](docs/assistant.md)
- [Agent architecture, allowlist and trust boundaries](docs/agent.md)

## Build and verification

Android CI runs JVM tests, builds the debug and fixture variants, compiles the instrumentation APK, runs lint/release-configuration builds, and executes Android instrumentation on x86_64 emulators at API levels 24, 29, 31, 34 and 36. The matrix does not cover arm64 hardware. A green CI run does not replace physical-device checks for root-dependent features, Frida, Simpleperf, thermal/resource behavior, or target-app compatibility.

See [workflow behavior](.github/workflows/README.md), [device verification checklist](docs/device-verification.md), and [compatibility status](docs/compatibility.md). Check the current [Actions runs](https://github.com/HereLiesAz/rifling/actions) for actual results; do not infer a pass from a badge or an in-progress run.

## Security and intended use

Use Rifling only on devices and applications you own or are explicitly authorized to test. Keep the bridge loopback-only unless remote access is necessary, verify its TLS fingerprint before connecting over a network, protect pairing tokens, and enable optional capture sources only when needed. Imported artifacts and trace metadata are untrusted input. Redaction is best-effort and should not be treated as a substitute for reviewing exported evidence.

Rifling is under active development and is provided without warranty. Some integrations and device-dependent paths remain unverified; the documentation identifies those limits rather than presenting them as certified behavior.
