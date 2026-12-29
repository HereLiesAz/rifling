# Native UI design record

This file replaces the original December 15 redesign plan, which described the pre-redesign single-page UI and several defects that are no longer a reliable description of current main. It is a concise record of the current design direction and remaining verification gates, not a second implementation backlog.

## Current application structure

Rifling's primary interface is a native Jetpack Compose Android application. The six native destinations are:

1. **Bridge** — local server, pairing, network exposure and ADB controls.
2. **Device** — device information and management tools.
3. **Patch** — APK selection, inspection, patch configuration, build, signing and provenance.
4. **Record** — target selection, explicit diagnostic recording, evidence review, import and export.
5. **Assistant** — local LFM3 assistant and bounded agent workflows, with an optional signed HTTPS direct-chat endpoint that has no device tools.
6. **Settings** — permissions, security, storage, retention and application settings.

The embedded browser interface is a separate Flutter web build packaged into the APK. It supplements the native app; it is not the primary UI and is not required for native APK patching. See [UI.md](../UI.md).

## Design system

- Convey is pinned at 0.8.16 in app/build.gradle.kts.
- Native screens use a dark, restrained visual system and shared Compose components.
- Consequential operations must disclose their effect and use an explicit hold or approval boundary where appropriate.
- Progress and completion states must reflect observed work; do not display fabricated progress.
- User-facing labels should describe the action and its actual state in plain language.
- Accessibility semantics, focus behavior, touch targets and API-level differences are part of the feature contract, not optional polish.

The original plan's proposed component names and individual layout recipes are not normative where the current implementation has evolved. Production code and the current screen tests are authoritative.

## Preview and automated verification

tools/ui-preview/ renders the pure-Compose screen fixtures to desktop PNGs. This is useful for layout review, but it does not reproduce Android window insets, IME behavior, TalkBack, device fonts or platform permission dialogs.

Android CI builds the application, compiles the instrumentation APK and runs instrumentation on x86_64 emulators at API 24, 29, 31, 34 and 36. API 34 also exercises the fixture app's release, profileable-release and obfuscated-release variants. Check the actual [Actions runs](https://github.com/HereLiesAz/rifling/actions); a queued or in-progress run is not a pass.

## Remaining verification

Physical-device checks remain necessary for:

- Root-gated Bridge, ADB, Frida, logcat, call capture and Simpleperf behavior.
- Notification permission denial, foreground-service lifecycle and recovery after process death.
- Accessibility delivery and revocation on real devices.
- Model installation, inference latency, memory and thermal behavior.
- APK patch installation, signing, resource rendering, adaptive icons, density selection, aliases and intent filters.
- TalkBack, keyboard/IME behavior, display cutouts and OEM-specific navigation.

The active task list is [tasks/todo.md](todo.md). Product capability and platform limitations are recorded in [docs/capability-status.md](../docs/capability-status.md) and [docs/compatibility.md](../docs/compatibility.md).
