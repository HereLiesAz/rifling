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

## Native Android interaction model

The Patch destination will expose:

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
