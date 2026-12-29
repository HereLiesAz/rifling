# Native APK patch catalog

## Product contract

Rifling's APK patching workflow is a **native Android feature**. APK selection, inspection, patch configuration, previews, validation, builds, signing, verification, provenance and rollback must all work inside the Android app. The embedded web UI is optional and must never be required to configure or apply a patch.

The catalog takes inspiration from the breadth of [App Cloner](https://appcloner.app/), but is not intended to reproduce every option or its implementation. Rifling focuses on controlled APK transformation, developer-authorized instrumentation, privacy configuration and reproducible testing.

The patcher operates only on APKs the operator owns or is explicitly authorized to modify. It does not install or execute the target APK as part of patching. The input artifact is immutable; every build creates a separate output.

## Architecture

### One patch contract

Every point-and-click option maps to a typed patch definition and produces operations consumed by the existing patch engine. The UI must not implement a second, competing APK rewrite path.

A definition records:

- Stable identifier and catalog category.
- User-facing title, concise explanation and risk/impact note.
- Availability state: implemented, partial, planned or restricted.
- Editable parameters with validation and safe defaults.
- Required artifact evidence, Android API level and ABI constraints.
- Dependencies, conflicts and ordering requirements.
- The typed operations it produces.
- A verification strategy and regression tests.

The catalog is metadata and configuration, not executable code supplied by imported patch bundles. Imported patch sets continue through the strict bundle reader and patch-set validation path.

### Build pipeline

1. **Select and inspect** the APK or split set. Record its fingerprint, manifest, DEX inventory, resources and native ABIs within existing archive and expansion bounds.
2. **Configure** patches in native Android editors. Show only parameters relevant to the selected patch.
3. **Resolve** dependencies, conflicts, duplicate targets and ordering. Refuse ambiguous or unsupported combinations rather than guessing.
4. **Preview** the exact intended changes, including affected archive paths, manifest declarations, classes/methods and native libraries.
5. **Validate** source fingerprints and per-entry/class preconditions immediately before writing.
6. **Apply** typed operations to a private working copy. Never mutate the selected input.
7. **Sign and verify** with an operator-supplied signing identity when requested. Preserve 16 KiB native-library alignment.
8. **Record provenance**: input/output SHA-256, patch IDs and versions, parameters (excluding secrets), operation results, tool versions, signing/verification results and warnings.
9. **Save or discard** the output and provenance. Rebuilding starts from the original input, not a previously modified output.

Patch profiles and patch chains are declarative. They must be deterministic, ordered, inspectable and validated as a whole before any operation runs. Rollback means discard the generated output or rebuild from the immutable original; it must not attempt speculative reverse edits.

### Existing implementation to reuse

The repository already has a strict patch operation/set model, patch bundle reader, APK patcher, manifest editor, DEX/Smali operations, provenance, signing/verification and Frida Gadget integration. These are the foundation. Do not replace them with an unrelated patch engine.

Today, several operations are reachable through imported/editable patch-set JSON rather than dedicated point-and-click editors. The catalog must distinguish engine support from native editor availability; it must never label an option as fully available merely because a low-level primitive exists.

## Catalog

Availability is tracked independently for the patch engine and the native editor. Unless a row says otherwise, the editor is **planned** even where a low-level operation already exists.

### Name, icon and package identity

- Replace app label and version name.
- Set version code and SDK metadata.
- Replace launcher, round and adaptive icons.
- Add or remove launcher icon resources and shortcuts.
- Replace selected strings, colors, fonts and splash assets.
- Inspect package ID changes and reference consistency before any supported package rename.

### Manifest and components

- Add, remove and edit supported permissions.
- Edit supported application flags and metadata.
- Add, remove and edit activities, services, receivers and providers.
- Edit exported/enabled state and intent filters.
- Add deep links and app links.
- Configure backup rules, network security configuration and cleartext policy.
- Configure foreground-service declarations and component metadata.
- Inspect SDK compatibility and component consequences before building.

### DEX and managed-code injection

- Add or replace classes from validated Smali.
- Edit method bodies and instruction ranges.
- Add method-entry, method-exit and exception-observation hooks.
- Add constructor and lifecycle hooks.
- Modify selected arguments and return values with explicit type/register validation.
- Add application, activity, service, receiver and provider initialization callbacks.
- Resolve class hierarchies across multidex and retain exact class/DEX fingerprints.
- Discover candidates from actual manifest and DEX evidence; never infer component identity from a class name alone.

### Native libraries and instrumentation

- Add custom shared libraries for explicitly selected, evidenced ABIs.
- Inspect ELF class, machine, dependencies and exported symbols.
- Configure native load order and documented initialization points.
- Add JNI/native instrumentation where a stable, testable integration point exists.
- Configure Frida Gadget version, ABI, lifecycle hooks, transport and runtime options.
- Validate ELF architecture, hashes, dependencies, destination conflicts and 16 KiB alignment.
- Keep instrumentation engines modular; Gadget is one provider, not the patch architecture itself.

### Runtime diagnostics

- Method and lifecycle tracing.
- Class-loading, thread and process observations.
- Exception/crash capture.
- Network, file and database diagnostics.
- Performance timing and memory summaries.
- Explicitly enabled diagnostic logging with bounded retention and redaction.
- Exportable diagnostic profiles and evidence.

### Privacy and app behavior

- Remove or narrow manifest permissions where technically valid.
- Configure cleartext/network access policy and opt-in network blocking.
- Configure screenshot/recents behavior where Android permits it.
- Configure storage/cache behavior and bundled files.
- Configure WebView privacy and debugging settings.
- Configure notification behavior and app-specific display preferences where supported.
- Clearly distinguish manifest declarations from runtime grants and platform-enforced behavior.

### Display and interaction

- Theme, status/navigation bar and system-bar appearance.
- Orientation and supported resize/aspect-ratio behavior.
- Font scale, locale, RTL and resource overrides.
- Layout/drawable/string replacements.
- Activity transitions, splash screens and window behavior.
- Input, clipboard and selection behavior where it can be changed without bypassing platform security.

### Network and WebView

- Per-domain allow/block rules.
- Proxy configuration for explicitly authorized test environments.
- Request/response diagnostics with sensitive-data redaction.
- WebView settings, URL handling, cookie/cache behavior and safe-browsing configuration.
- Cleartext policy and network-security configuration.
- TLS diagnostics and test CA configuration only for controlled test environments.

### Storage and bundled data

- Bundle selected assets and configuration files.
- Configure app-specific external storage paths where supported.
- Configure cache cleanup and exit cleanup.
- Bundle developer-provided data files.
- Configure backup behavior and data migration hooks.
- Inspect storage permissions and scoped-storage compatibility.

### Profiles and automation

- Searchable catalog with filters for category, availability, compatibility and risk.
- Saved patch profiles with versioned parameters.
- Ordered patch chains.
- Conditional patches based on verified artifact evidence.
- Import/export of declarative patch definitions.
- Multi-APK application only when every target independently satisfies the same preconditions.
- Patch diff, conflict explanation, validation report and rollback/rebuild.

## Explicit exclusions

The following are not patching goals:

- Bypassing licensing, signature, integrity, anti-tamper, anti-cheat, fraud or attestation checks.
- Hiding root, instrumentation, cloned apps, security tools or the patcher's presence to defeat another app's controls.
- Evading app-clone detection or disguising a modified build as an unmodified one.
- Forging protected hardware/subscriber identifiers such as IMEI or IMSI, or impersonating another device.
- Disabling device-owner, administrator, accessibility or platform security controls to defeat their purpose.
- Stealth persistence, covert surveillance, credential capture or concealed collection of user data.

Privacy and test controls must be transparent, explicitly configured and constrained by Android's supported APIs. A feature that Android does not permit an APK to control must be shown as unsupported, not simulated as if it worked.

## First native resource editor: raster icon and drawable replacement

The native Patch screen includes point-and-click editors for min/target/max SDK values and application string metadata entries, in addition to discovering existing, unambiguous `res/mipmap*` and `res/drawable*` PNG/WebP entries. The operator chooses one and selects a replacement image from Android's document picker. Rifling validates that both images decode, have the same format and identical pixel dimensions, then generates a strict `ReplaceEntry` patch bound to the original entry SHA-256. The input APK remains unchanged and the generated operation is reviewed in the existing patch-set editor before build.

SDK metadata and application metadata are generated as typed manifest operations and are bound to the same compiled-manifest fingerprint. SDK ordering is checked when both adjacent values are supplied; an existing uses-sdk element is required by the current binary XML editor. The native resource editor now supports plain string values and literal ARGB8 colors in `resources.arsc`, retaining resource IDs and the selected configuration qualifiers. Styled strings, references and RGB/ARGB 4-bit or RGB 8-bit color encodings are omitted. Raster image replacement supports one existing PNG/WebP archive entry or a discovered density family. Family replacement scales a selected source image to each original pixel size, retains each variant path and format, and emits one hash-bound operation per archive entry. The adaptive-icon editor discovers existing `mipmap-anydpi-vN`/`drawable-anydpi-vN` XML and resolves resource-backed raster foreground, background and monochrome layers through `resources.arsc`. Replacing a layer edits the referenced image entry or its density family without changing the adaptive-icon XML or resource ID. Vector-backed layers are omitted; color-only backgrounds are edited through the compiled color editor. Nine-patch images, fonts, layouts, vector drawables and splash resources remain planned.

## Native manifest component enabled-state editor

The Android Patch screen now discovers existing literal declarations for activities, activity aliases, services, broadcast receivers and content providers. It exposes a native switch for each component and generates a hash-bound `manifestComponentEnabled` operation through the existing strict patch-set reader and APK patcher. The operation changes only `android:enabled`; it does not change `android:exported`, permissions, intent filters, component class names or other manifest behavior.

Components whose `android:name` or explicit `android:enabled` value cannot be resolved as a literal are omitted. Only the selected target is required to be unique; unrelated duplicate declarations do not block a different unique component. Unicode Java class identifiers are accepted. A separate native intent-filter editor can append, replace or remove one exact filter on an existing activity, activity alias, service, receiver or provider. The activity-alias editor can create an alias targeting one unique existing activity, update its target, enabled/exported state, label or permission, and remove the alias with its nested filters. Updates preserve existing filters; aliases are not silently retargeted. It supports action, category and common data attributes (`mimeType`, `scheme`, `host`, `port`, `path`, `pathPrefix`, `pathPattern`, `schemeSpecificPart`, `sspPrefix`, `sspPattern`, `pathAdvancedPattern`, `pathSuffix`, `sspAdvancedPattern` and `sspSuffix`); new filters append at the end, and existing filters are addressed by their zero-based order. Component declarations themselves are not added or removed. CI and device verification remain pending until observed.

## Native Android interaction model

The native Patch destination is designed to expose:

- A searchable, categorized catalog.
- A detail/editor screen for each implemented patch.
- Inline explanations, compatibility and risk notes.
- Defaults that are conservative and reversible.
- A selection summary with dependencies and conflicts.
- A pre-build diff and validation report.
- Per-step progress and actionable failures.
- A build receipt with output fingerprint and provenance.

The web interface may later expose the same domain operations through shared application services, but the Android app remains the complete control surface.

## Delivery plan

This is the staged product-expansion roadmap, not the live implementation checklist. Current implementation and verification status are maintained in [capability status](capability-status.md) and [tasks/todo.md](../tasks/todo.md). A roadmap item may already have a partial or complete implementation; use the current catalog sections and those status records before starting work.

### Phase 0 — Catalog foundation and first native editor

- [ ] Define typed catalog metadata, availability states, parameters, dependencies and conflicts.
- [ ] Map current patch operation capabilities to truthful engine/editor availability.
- [ ] Add native searchable catalog and category/detail navigation in the Android Patch destination.
- [ ] Implement the first point-and-click editor for manifest application flags, label/version metadata and permissions, generating the existing strict patch-set format.
- [ ] Preview the exact manifest operations and validate against the selected APK's manifest SHA-256.
- [ ] Add model, generation, UI mapping and regression tests.

### Phase 1 — Branding, resources and manifest

- [ ] Icon/resource replacement and validation.
- [ ] Resource string, color, font and theme overrides.
- [ ] Component and intent-filter editor.
- [ ] Manifest compatibility and permission impact review.
- [ ] Conflict/dependency resolver and unified preview.

### Phase 2 — DEX and native injection

- [ ] Generalize the current Smali/lifecycle tooling behind typed patch definitions.
- [ ] Expand DEX method/class injection and safe hook templates.
- [ ] Generalize native library injection and ELF inspection.
- [ ] Complete Frida Gadget configuration controls and lifecycle/device verification.
- [ ] Add per-operation provenance and failure isolation.

### Phase 3 — Runtime diagnostics and app behavior

- [ ] Runtime diagnostic modules and opt-in profiles.
- [ ] Network/WebView, storage, display, notification and privacy editors.
- [ ] Platform/API compatibility checks and device-specific limitations.

### Phase 4 — Profiles and advanced workflows

- [ ] Versioned profiles, patch chains and conditional application.
- [ ] Patch import/export and compatibility checks.
- [ ] Multi-APK processing with per-artifact validation.
- [ ] Full diff, rollback/rebuild and verification reporting.

## Completion rules

A capability is complete only when it has:

1. A typed definition and production implementation.
2. A native Android editor and a reachable production caller.
3. Compatibility, dependency and conflict validation.
4. A preview and provenance record.
5. Regression tests for success, mismatch, malformed input and refusal paths.
6. An observed passing CI result.
7. Device verification where Android runtime behavior is involved.

A catalog entry may be marked **engine-supported** while its point-and-click editor is pending. Do not claim device validation from compilation or JVM tests.


## App Cloner reference option inventory

This is the intake inventory supplied for the project, retained so future work can be checked against the requested breadth. It is not a claim that every option is technically possible or approved. Each item must pass the architecture, platform compatibility, safety and completion rules above. **Restricted** items are documented for scope clarity only and are not implementation tasks.

### Name and icon options

Replace icon; remove launcher icon; add launcher icons; remove launcher icon shortcuts; add launcher icon shortcuts.

### Cloning options

No kill; process name workaround; package name check workaround; APK check workaround; clone check workaround; hide Google Play Services; disable Google login prompt; local activities; change app references; cloning message; hide from Cloned apps; update check.

Local activities, app-reference inspection/change and user-visible cloning messages are candidates. Check workarounds and hiding/Google-login manipulation intended to defeat another app's clone, integrity or identity checks are **restricted**.

### Identity and tracking options

Change Android ID; change Google Service Framework (GSF) ID; change advertising identifiers; change IMEI / IMSI; change Wi-Fi MAC address; change Bluetooth MAC address; hide Wi-Fi info; hide SIM and operator info; hide DNS servers; build props; hide CPU / GPU info; randomize battery level; change WebView User-Agent; change system User-Agent; change install / update time; randomize user creation time; randomize device uptime; hide Meta Install Referrer; disable AppsFlyer tracking; Firebase Crashlytics.

Transparent tracking opt-outs, app-scoped User-Agent changes and diagnostic configuration are candidates where supported. Forging protected hardware/subscriber identifiers, impersonating a device, falsifying attestation-relevant properties or hiding environment details to evade detection are **restricted**. Device-wide identifiers and system properties are not ordinary APK manifest settings.

### Privacy options

Password-protect app; pattern-lock app; stealth mode; fake Calculator; disable contacts access; disable calendar access; disable call log and SMS access; disable accounts access; remove permissions; disable permission prompts; disable sensors access; exclude from recents; auto-remove from recents; incognito mode; prevent screenshots; disable in-app search; incognito keyboard; in-app floating keyboard; keystroke dynamics anonymization; hide password characters; disable auto-fill; disable Smart Lock login; exit app on screen off; sneeze to exit; hide developer mode; hide root; hide other apps; hide cloned apps; hide system apps; hide all installed apps; hide App Cloner; battery charging state; hide power saving mode; automatic time / timezone; Knox Warranty Bit; accessibility access; disable device administrator; disable accessibility services; disable Logcat logging; flush Logcat buffer on exit.

Transparent app-local privacy controls and supported permission removal are candidates. Stealth mode, fake calculator concealment, hiding root/instrumentation/apps/security tools, Knox-state manipulation, disabling administrator/accessibility/security services to defeat controls, and suppressing/clearing forensic logs to conceal activity are **restricted**. Android may not allow an APK to enforce some of the remaining options; unsupported controls must be labeled as such.

### Mock options

Spoof location; hide mock location; fake environment sensors; fake time zone.

Mock location, sensor and time-zone values are candidates only for explicit testing in a controlled target app. Hiding mock-location indicators or disguising test instrumentation is **restricted**.

### Display options

Status bar color; navigation bar color; toolbar color; light status bar; immersive mode; hide notch; invert colors / dark mode; allow dark mode; color filter; color mode; language; font scale; change default font; RTL support; rotation lock; flip screen / HUD mode; no relayout on rotation; skip dialogs; dismissable dialogs; floating app; free-form window; multi-window support; picture-in-picture support; larger aspect ratios; display size; add padding; replace text on screen; modify views; enable views; zoomable image views; blur image views; hide menu items; disable nested scrolling; activity transitions; disable hardware acceleration; keep screen on; screen saver; prevent changing brightness; palm rejection; disable fullscreen editing; keyboard adjust; splash screen; welcome message; add snow.

These are candidates subject to resource structure, Android version, windowing mode and framework support. System-wide display size, notch behavior, brightness and window modes may be outside the target APK's control.

### Media options

Mute volume on start; mute while in foreground; set volume on start; mute for text on screen; prevent app from changing volume; volume rocker locker; volume control indicator; start sound; disable sound effects; disable haptic feedback; force front / back camera; disable cameras; preferred camera app; mute mic; fake headphones; disable Chromecast button; disable MediaBrowserService.

App-local sound, haptic and supported camera-selection behavior are candidates. Device-wide audio routing and camera/microphone control may require privileged APIs or user consent and must not be represented as guaranteed APK patches.

### Notification options

Are notifications enabled; notification filter; quiet time; notification sound; notification vibration; heads-up notifications; notification priority; notification timeout; snooze notifications; ongoing notifications; auto-hide notifications; clear notifications on exit; notification color; show notification time; notification dots; replace notification icon; remove notification icon; notifications visibility; local-only notifications; remove notification actions; remove notification people; simple notifications; long text notifications; replace notification text; single notification group; single notification category; show toasts as notifications; toast filter; toast position; toast duration; toast opacity; toast prefix; invert toasts.

Candidates must distinguish target-app notification construction from user/system notification settings and Android-version restrictions. Rewriting notification content must not misrepresent security or transaction messages.

### Storage options

Install to SD-card; allow backup; prompt to keep app data on uninstall; request All files access permission; disable photo and media access; redirect external storage; bundle app data; bundle original app; bundle files and directories; bundle internal files and directories; delete files and directories on exit; clear cache; device storage warning; disable space management.

App-specific asset bundling, cache and supported backup/resource behavior are candidates. Scoped storage, all-files access, SD-card installation and uninstall retention are platform-controlled and must be validated rather than promised.

### Sharing, selection and copy options

Disable app defaults; disable share actions; allow sharing images; allow text selection; disable text selection actions; select all on focus; long-press to reveal password; disable clipboard access; set clipboard data on start; clipboard timeout; copy text from text views; always allow copy and paste; long-press to translate.

Candidates must preserve password-field semantics, user consent and Android clipboard restrictions. Clipboard injection or collection must never be hidden.

### WebView options

WebView metrics opt-out; WebView safe browsing; WebView privacy options; disable Chrome Custom Tabs; WebView URL / data monitor; WebView override URL loading; WebView text zoom; Facebook WebView login cookies.

Candidates require precise WebView detection and must not weaken TLS, cookie isolation or safe-browsing defaults without an explicit test-only reason.

### Networking options

User-Agent workaround; disable all networking; enable / disable networking via notification; disable mobile data; disable background networking; disable networking when the screen is off; disable networking without VPN; exit app without VPN; mock Wi-Fi connection; mock mobile connection; mock Ethernet connection; network roaming; hide Mobile Hotspot; hide link address; keep Wi-Fi on; override bind address; disable clear-text networking.

App-scoped network allow/block rules, VPN-required fail-closed behavior, proxy diagnostics and cleartext policy are candidates. Device-wide mobile-data toggles, connection impersonation and hiding network state to evade checks are restricted or platform-limited. A User-Agent change must be explicit and must not be described as a security workaround.

### Navigation options

Floating Back button; press Back again to exit; confirm exit; minimize on Back; swipe to go back; Back always finishes; long-press Back action; legacy options menu; shake action; fingerprint tap action; fingerprint long-tap action; volume up key action; volume down key action; volume up and down key action; kiosk mode; popup blocker; disable in-app reviews; show 'Bring app to front' notification; long-press timeout; double-tap timeout.

App-local navigation and accessibility-friendly gesture settings are candidates. Kiosk behavior and biometric event handling require platform support and explicit user-visible configuration.

### Launching options

Remove widgets; auto-start; show app on lock screen; show app in power menu; quick settings tile; secret dialer code; start for outgoing call; launch from browser; persistent app; no background services; force-close on exit; disable wake locks; job scheduling; start other app; open links with; complete action using; file and URL associations; document launch mode; make Home app; make camera app; make assist app; S-Pen events; headphones events; power events; disable screen on / off events; disable USB events; launch app with USB device; disable NFC events; launch app when NFC tag is read; launch app when storage is mounted; request permissions; request ignore battery optimizations.

Candidates must use documented Android components, roles, intents and user approval. Secret/covert triggers and persistence intended to evade user control are not goals. Home, camera and assist roles remain user/system controlled.

### Automation options

Auto-press buttons; auto-scroller; set brightness on start; Do Not Disturb controls; Wi-Fi controls; Bluetooth controls; auto-rotate controls; flashlight while app is open; execute Tasker tasks; send broadcast on start; send broadcast on exit; send broadcast on resume; send broadcast on pause.

App-local automation and explicit integrations are candidates. Device-wide controls require supported APIs, runtime permissions and clear user consent.

### Game, TV and Wear options

Expansion files; Play Asset Delivery (PAD) support; key mapper; FPS monitor; enable TV version; Android TV device; Samsung DeX support; joystick pointer; scroll with keyboard; picture-in-picture support; make watch app.

Build-format inspection, supported input/display adaptations and diagnostic overlays are candidates. PAD and expansion-file changes must preserve signing and delivery contracts.

### Manifest and resource options

Version name; version code; minimum SDK version; target SDK version.

Version name/code and supported SDK metadata are represented by existing patch operations. SDK changes require compatibility review and may make an APK un-installable or incompatible.

### Developer options

Android version; show touches; show app info notification; Logcat viewer; show memory info; perform Garbage Collection; make test only.

App-local diagnostic overlays and test-only manifest settings are candidates. Falsifying platform version or concealing diagnostics is not a goal. Garbage collection is advisory and does not guarantee memory reclamation.


## Pre-build dependency and conflict resolution

Every imported or generated patch set now runs a semantic preflight before build.
It rejects duplicate writes to the same manifest attribute, repeated
permission/metadata/component/alias targets, repeated intent-filter targets,
filters attached to an alias removed by the same set, and filters that appear
before the alias they depend on. Errors identify the exact target and the
required ordering. This complements, rather than replaces, the patcher's
source-hash, target-existence, hierarchy, resource and DEX validation. The
resolver never guesses missing APK facts or silently rewrites the operator's
patch set.
