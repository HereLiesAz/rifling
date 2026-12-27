# UI redesign plan

Status: **plan approved with four decisions (section 10); implementation starts at P0.** Written 2026-12-15.

Inputs: a screen-by-screen audit of the current UI (47 `ConveyOffer`s on one scrolling page, no navigation), and a catalogue of the whole Convey library read from its source (tags 0.8.11 to 0.8.13). The owner's three device screenshots were checked against the audit.

## 1. What is wrong today

Ranked by impact. Evidence is in the audit (file and line are cited there).

1. **One flat page, five unrelated jobs.** Server, diagnostics, patching, assistant and permissions share one `LazyColumn`. The most frequent and riskiest controls (services, security) sit below the longest section. Three sections have no heading style.
2. **Status and action are fused in one string**: "Stop ADB · running · port 5555", "Local only · Expose to the network (applies on next start)", "2 / 2 granted · Refresh". A reader cannot tell state from verb. TalkBack reads the state twice.
3. **Dangerous actions are one tap and unexplained.** Regenerate PIN (also silently stops Frida), ADB start (opens a TCP port on every interface, independent of "Local only"), ADB stop (`killall adbd` ends the user's own adb session), network exposure, archive delete.
4. **Failures are silent or misplaced.** HTTP start failure only logs. ADB failure is an uncaught `IOException` on the main thread (probable crash). Record refusals print at the very bottom of the section. Import failure says "Document rejected" and nothing else.
5. **Recording is a one-way trap.** After stop the options vanish; a new recording is refused until the last session is exported; auto-stop at 600 one-second samples is undisclosed.
6. **Real bugs in the UI path.** A saved HTTP port is overwritten by the service default (8080) on every resume. Root detection and `AuthManager.ensureProvisioned()` run on the main thread before the first frame. Root is never re-checked. Without root the whole diagnostics section disappears with no explanation.
7. **Developer-dump content.** "Process accounting", "Observed backend", raw SHA strings, raw JSON in findings, `take(8)` caps ("790 matches · 8 shown", no scroll), jargon build kinds with no explanation.
8. **Accessibility and robustness.** No `contentDescription`, heading or semantics anywhere in `ui/`; no insets or IME handling; rotation loses assistant, patch and port drafts; every string is a Kotlin literal; the window theme is light and flashes at launch.
9. **Hidden capability.** The web UI, MCP endpoint, token, Frida, archived sessions, SBOM and the audit log have no native surface or even a hint.

**Root cause of the look (found by rendering Convey headless).** `ConveyOffer`, `ConveyChip` and the other tone-coloured elements draw **no fill** unless the style's tone is `ConveyTone.Accent`; the default `ConveyTone.Mono` leaves them as bare text. The app never sets a tone, so every button in the owner's screenshots is plain text with no shape. Setting an Accent tone turns the same 47 offers into filled pills. The fix is a theme decision, not 47 edits. Offers also leave content padding to the caller (text touches the pill edge without it).

## 2. Convey: what it gives and what binds us

Read from the library source; full catalogue in the session notes. The decisions below follow from these facts.

**Rules that shape every screen**
- Every motion has a declared meaning (`ConveyGrammar`); an undeclared one throws on every build type. We only use library elements, so we never declare our own.
- One visible `Heroic` per surface. A second one demotes the outline and is logged (it only throws with `strict = true`, which we will enable in debug builds only). **Plan: exactly one Heroic per screen, none in Settings.**
- No disabled controls: a blocked element keeps its place, states its reason and escorts focus to what blocks it (`ConveyGate` plus `Modifier.conveyGateLocation`). We stop hiding controls when a prerequisite is missing; we show them blocked with the reason.
- No confirmation dialogs: `ConveyHold` (press and hold), `ConveyReversal` (collapse to a residue with Undo), `ConveyFuse`/`ConveySeal` for irreversible acts.
- No spinners: `ConveyState.Yielding` and `Modifier.conveyYield` (Determinate gives the only progress bar).
- Phases are caller-owned. `ConveyOffer` does not map `phase` to `state`; we pass both.

**Hazards found in the source**
- `ConveySystem` provides no background, content colour or Material theme. About 34 of the more elaborate elements (Pleat, Sieve, Receipt, Seal, Ledger, Baton, Burn, Aperture, Prose, Fuse and others) read `MaterialTheme.colorScheme`, not `ConveyPalette`. **We keep one palette object and feed it to both `ConveyPalette` and a matching dark `MaterialTheme`.**
- No `WindowInsets` handling anywhere in Convey. The app pads for status bar, navigation bar and IME.
- `ConveyField` is single-line only. Multi-line input (the assistant prompt) needs a styled `BasicTextField`.
- `ConveyNotice` takes its text from `labels` per state, collapses at Rest and takes layout space; there is no snackbar. Status lines go at the top of the screen they belong to.
- `ConveySheet` is an in-layout overlay, not a window modal. `ConveyPleat` and `ConveyShoal` are plain `Column`s (not lazy): use them only for bounded lists, and `LazyColumn` plus `ConveyListItem` for long ones.
- `ConveyBody`, kinetic text and `ConveySvoScene` load about 50 MB of lexicon data. **Not used.**
- Nothing has been judged on a real display by the library's author. Visual verification is therefore ours (section 8).

**Version.** The app pins 0.8.11. 0.8.12 adds `ConveyMenu` icons, rail and nesting; 0.8.13 adds `ConveyField(masked = true)` (password keyboard, copy and cut withheld, reveal toggle). Both are additive; nothing was removed. **Plan: bump to 0.8.13.** It removes the three Material `OutlinedTextField`s used for secrets (assistant key, patch passphrase and alias). JitPack has not been confirmed to have built 0.8.12 and 0.8.13; step P0.1 proves the bump alone in CI before anything depends on it. Fallback: stay on 0.8.11 and keep the Material fields for secrets.

## 3. Who uses it and for what

One developer on their own rooted device. Tasks, by frequency:

| Frequency | Task |
|---|---|
| Every session | See whether the bridge is up and where; start or stop it; pair a computer; pick an app and record; export |
| Often | Import evidence into a recording; review what was captured; ask the assistant about an export |
| Occasionally | Build a patched APK; manage ADB; change exposure; review or delete archived sessions |
| Rarely | Retention limits, port, start at boot, regenerate PIN, grant permissions |
| Never today, wanted | Find the web UI and MCP address; copy the URL; see why something was refused |

## 4. Information architecture

A bottom `ConveyNavigationBar` with five destinations. Only the selected destination is composed, which also keeps the one-hero rule honest. The selected destination survives rotation and process death (`rememberSaveable`). Notifications deep-link: the server notification opens Bridge, the recording notification opens Record.

~~~
Bridge   Record   Patch   Assistant   Settings
~~~

A `ConveyTopBar` carries the destination title and one status chip (root, server). A `ConveyNotice` slot sits directly under it for that screen's messages and refusals.

### 4.1 Bridge (the device as a server)

Answers: *is it up, where, who can reach it, how do I connect a computer.*

1. **Status card** (`ConveyCard`): the address in monospace, large, tappable to copy ("Copied" via `ConveyNotice` Settled). Stopped state says why if it cannot start (root missing, port in use) from a real error, not silence.
2. **One Heroic `ConveyOffer`**: "Start bridge" / "Stop bridge", with `phase` and `state = Yielding` while starting. Failure phase shows the cause.
3. **Connect a computer** (`ConveyDisclosure`, open until first pairing): three numbered steps, the pairing address as a copyable URL, the PIN in a masked `ConveyField` with reveal and a Copy action. Also states where the web UI, Swagger and the MCP endpoint are, and that MCP needs the token from `/pair`.
4. **Who can reach it**: a `ConveySwitch` "Reachable from other devices on this network" with its consequence written beside it and the resulting address. Changing it while running shows a `ConveyNotice` with a "Restart bridge now" action (today it silently waits for the next start).
5. **ADB over TCP**: its own card, separate from the bridge, because it is separate. State word, port, Start/Stop as a `ConveyHold` (it opens a debug port on every network interface; stopping ends the user's own adb session). The copy says both plainly. **Decided: starting ADB over TCP requires "Reachable from other devices" to be on** (consistent with D1). With it off, Start is a blocked offer that states why and escorts to the switch (`ConveyGate`). Stop is always allowed.
6. **Start at boot**: a `ConveySwitch`, off by default, with one line on what it means.
7. **Frida**: read-only status line (running, port, version pinned) with a note that it stops with the bridge and on PIN regeneration. No new control; it has no native UI today and adding one is out of scope.

Root missing: a `ConveyNotice` at the top, "Root is needed to start the bridge and ADB", with a **Check again** action (today root is never re-checked). Controls stay visible and blocked with the reason (`ConveyGate`), not greyed or hidden.

### 4.2 Record (diagnostics)

The long section becomes a linear flow with a `ConveyRail` header (Choose app, Options, Record, Review, Export). The recorder's admission rules (`RecorderRules`) stay the single authority; the UI only renders what they say.

- **Choose app**: a `LazyColumn` of `ConveyListItem` with the app icon in `ConveyAvatar`, search `ConveyField`, `ConveyChip` filters (Debuggable, Profileable, Running, All) and a `ConveyHorizonLine`-style "show more" only if the list is capped. No `take(8)`. The build kind gets one plain-language line ("Debuggable: UI events can be recorded", "Ordinary release: process accounting only"), not the jargon label. "Not observed" becomes "Not running".
- **Options** (after an app is chosen, so selecting an app no longer resets them): `ConveySwitch` rows, each with its consequence: Logcat text (root; redacted when saved), UI events (needs accessibility and a debuggable build; shows the Settings shortcut when the service is off). The orphan sentence goes. Sampling interval and duration are shown as fact ("1 sample per second, stops after 10 minutes").
- **Record**: the Heroic offer. Refusals appear in the top `ConveyNotice` and escort to the cause (notifications permission, accessibility, root). While recording: elapsed time, sample count, a Determinate `conveyYield` toward the automatic stop, live processes as a bounded list, bookmark field with Add. Stop is the same element.
- **Review** (stopped, unexported): `ConveyTabs` over Overview, Static, Profile, Trace, Logcat. Imports are a `ConveyListItem` per source (Build APK, Mapping, Comparison APK, CPU profile, App trace, Scenario, Installed APK set) with status and a single action each, grouped under "Build" and "Runtime". Import errors say which source and why. Filters become `ConveySieve` where there are facets (severity, source), `LazyColumn` otherwise. Findings and trace stacks use `ConveyPleat` (Folded, Peek, Full) with a cap and "Show more". **A recorded session can be discarded** (`ConveyReversal`), ending the trap.
- **Export**: the Primary offer; success shows a `ConveyReceipt` with file name, size and hash.
- **History**: archived sessions as a `LazyColumn`, Open (read-only summary, which does not exist today), Delete through `ConveyReversal`, retention under a `ConveyDisclosure`. `ConveyBurn` is a candidate for retention preview; decided in P5.

### 4.3 Patch

A `ConveyRail`: APK, Patch set, Signing, Build, Save. Each step is a `ConveyCheckpoint` stage with its own `satisfied` and `missingReason`, so Build is blocked with the reason instead of failing with text. Signing fields use masked `ConveyField`. Result is a `ConveyReceipt` with change count, signature verification, hashes, and the build comparison the provenance already carries. Save APK and Save provenance are offers on the receipt. Discard is a `ConveyReversal`. One `phase` per offer, so only the working one looks busy. The disclaimer ("for apps you own or are authorised to test, nothing is installed") stays, as a `ConveyNotice` at rest-visible position, not body text. The workspace state moves into a `SavedStateHandle`/file-backed store so a built APK survives process death until saved.

### 4.4 Assistant

- **Model** card: name, source (on-device or endpoint), size and RAM needs (known today, not shown), licence, data policy. Setup lives in a `ConveyDisclosure` that closes once a model is ready. Install weights shows size and storage and RAM check results before the Primary action, and errors say which check failed.
- **Ask**: multi-line prompt (styled `BasicTextField`, the one place Convey lacks), an evidence chip (`ConveyChip`, "Attach exported summary", with a count and preview on tap), and the Heroic Send. Suggested prompts ("Find evidence-linked findings", "Suggest actions") are chips. A disabled-looking missing prerequisite becomes a blocked Send with its reason.
- **Reply** is a card. Findings are `ConveyPleat` rows: claim and confidence in the header, evidence section and index in Peek, formatted evidence in Full (not `toString().take(300)`).
- **Suggested actions** use `ConveyHold` to approve, with the remaining time shown as a Determinate yield (the two-minute expiry is invisible today). Dismiss is a plain offer.
- History is one request at a time today; keeping a short in-memory thread is in scope only if it does not change `AssistantViewModel`'s contract.

### 4.5 Settings

- **Permissions**: one `ConveyAperture` per permission with the reason in plain words, an "Open app settings" escort after a permanent denial, and a correct empty state below API 33. `READ_PHONE_STATE` is described honestly (nothing in the native UI uses it).
- **Security**: Regenerate PIN as `ConveyHold`, with its full consequence written (revokes all paired clients and stops Frida). Redaction patterns (preferences only today) get a read view; editing is out of scope.
- **Storage and retention**: counts and the two limits (moved from Record).
- **Developer links**: web UI, Swagger, MCP, with Copy.
- **About**: version, build, licences (including Smali, apksig, Convey), the audit-log note.

## 5. Visual system

One source of truth: `RiflingPalette`, used for both `ConveyPalette` and a matching `MaterialTheme(darkColorScheme)`.

- **Direction (monochrome, dramatic, minimal; Pill shape):** near-black surfaces in four steps, off-white content, one restrained accent reserved for *recording* and *danger* (the existing red, `#E53935`, taken from the theme instead of hard-coded). Success and warning stay muted. Contrast checked with `ConveyColor.contrastRatio` in a unit test (4.5:1 for text).
- **Shape:** **`ConveyShapeSet.Pill`, Convey's default (decided).**
- **Tone:** `ConveyTone.Accent(onSurface, surface)`. **Required**, not cosmetic: without an Accent tone offers and chips have no fill (see section 1). Content inside an offer gets explicit padding.
- **Type:** Azrienoch Mono (`conveyTypeFontFamily(ConveyTypePreset.Mono)`) for addresses, PIN, hashes, ports, logs; a clean sans for body; a defined scale (title, section, body, caption, mono) with `heading()` semantics. Azrienoch's SERF and GRAD axes are not used (unverified off desktop).
- **Dark only**, set in the window theme so there is no light flash. Edge-to-edge with explicit inset padding (status bar, navigation bar, IME) in one shared scaffold.
- **Motion:** `ConveySystem(motionPolicy = Economy)` by default; the library already honours the system animator scale (reduce motion).
- **Strictness:** `strict = BuildConfig.DEBUG`, `onViolation` to Logcat and, in tests, to a failing assertion, so a design-rule violation fails CI instead of shipping.

## 6. Convey elements used, and why the rest are not

| Need | Element |
|---|---|
| Commands | `ConveyOffer` (one Heroic per screen), `ConveyHold` for consequential acts |
| Toggles | `ConveySwitch` (with `contentDescription` and `minTouchTarget = 48.dp`) |
| Text entry | `ConveyField`, masked for secrets; styled `BasicTextField` only for the assistant prompt |
| Choice | `ConveyChip` filters and options; `ConveySegmentedControl` for 2 to 4 modes |
| Navigation | `ConveyNavigationBar`, `ConveyTopBar`, `ConveyTabs` (Review), `ConveyRail` (flows) |
| Structure | `ConveyCard`, `ConveyListItem`, `ConveyDisclosure`, `ConveyAvatar`, `ConveyBadge` |
| Status | `ConveyNotice`, `Modifier.conveyYield`, `ConveyReceipt` |
| Gating | `ConveyGate` and `conveyGateLocation`, `ConveyCheckpoint` |
| Undo | `ConveyReversal` |
| Permissions | `ConveyAperture` |
| Evidence lists | `ConveyPleat` (bounded), `ConveySieve`, `ConveyHorizonLine`, `ConveyDeltaReadout` for run-over-run deltas |

Not used, on purpose: kinetic and Body text and `ConveySvoScene` (50 MB lexicon, decorative); `ConveyExpressive*`, `Orb*`, `ConveyChemistry`, `ConveyNucleation`, `ConveyGraft`, `ConveyMorphControl`, `ConveyFab` (decorative or gimmick for this app); `ConveyTether` (needs core `Act`s that cross a network, no use case); `ConveyPalimpsest`, `ConveyStrata`, `ConveyMargin` (no conflict or revision features); `ConveySummons` (only sees on-screen offers; revisit if a command palette is wanted); `ConveyHabit`, `ConveyTell` (learning defaults and gesture hints; later polish). `ConveyBaton` is held back: it would suit a job tray for exports, but exports are short today.

## 7. Architecture and the bugs that ride along

The redesign touches state, so these are in scope, not extras. Each is a checkbox below.

- **`BridgeRepository`** owns server state: the persisted port is the source of truth; the service binder feeds it; the UI never writes the service default back (fixes the port overwrite). Root and provisioning move off the main thread. Root state is an observable with an explicit re-check.
- **ADB actions** run on IO, catch and surface failures as `ConveyNotice` text, and refresh status from a single place.
- **ViewModels per destination**, state hoisted as immutable `UiState` plus one-shot effects; messages are state, rendered at the top of their screen.
- **Strings** move to `strings.xml` (all new UI text; existing text as it is touched), which also makes the audit's wording testable.
- **Test contract.** Two instrumented tests pin exact current labels (`ServiceRowTest`, `SecurityPermissionOfferTest`). They are rewritten for the new components in the same change that removes the old ones; nothing is deleted without its replacement.
- **Not touched:** the recorder, export, MCP, REST routes, patch engine and assistant protocols. The UI only calls the APIs listed in the audit; a redesign must not change their behaviour.
- **No back-door features:** no new REST route, no new permission, no new network call.

## 8. How we will know it works (verification)

Nothing can be run on a device from here. Two things can:

- **Local desktop render (primary visual check).** Convey ships a desktop build, and Compose Desktop renders offscreen. The screens are written as pure Compose (state in, callbacks out; no `android.*` imports in `ui/screens` and `ui/components`; Android specifics live in thin adapters). A scratch harness compiles them against Compose Desktop 1.12 and Convey 0.8.13 with the Kotlin Compose compiler plugin and renders each state to a PNG with `ImageComposeScene`, so every screen can be looked at before it is pushed. Proven on a first render (this is how the missing fills were found). Caveats: desktop Material3 is not the Android BOM's, fonts differ, no insets or IME, no TalkBack. It is a layout and design check, not a device check. The harness moves into the repo (`tools/ui-preview/`) in P0.5 so it is reproducible.
- **CI emulator.** Then, in addition:

- **Component tests** (compose-ui-test, `androidTest`, run by the existing emulator job): each screen with fake state asserts the controls, their blocked reasons, headings and content descriptions, and that exactly one Heroic is visible.
- **Design-rule test:** `ConveySystem(strict = true)` in tests, violations fail the build.
- **Screenshot artifacts:** each screen's states (empty, blocked, running, error, long list) are rendered with `captureToImage` and uploaded as a CI artifact, so the result can be looked at without a device. This is the visual check; it is an x86_64 emulator render, not the owner's phone.
- **JVM tests** for repositories, ViewModels and `UiState` reducers (fakes for shell, service and recorder).
- **Contrast test** for the palette.
- Each phase ends with a CI run; a box is ticked only when its tests ran green and a screenshot exists.
- Honest limits: TalkBack is not run; the library's own motion has never been judged on a display; real-device behaviour is the owner's to confirm.

## 9. Phases and todo

Deviations so far, each decided while building: system fonts instead of Azrienoch; `ConveyAperture` not used for permissions (two permissions, simple rows say more); string resources not introduced (the screens are pure Compose and rendered on the desktop, where `R` does not exist, so literals stay in one place per screen; localisation is a separate piece of work); history deletion uses hold-to-delete instead of `ConveyReversal` (an undo window per row needs a state object per list; revisit in polish).


Each phase is independently reviewable and mergeable. Merging releases (the release runs on every merge to `main`).

### P0 Foundations
- [x] P0.1 Bump Convey 0.8.11 to 0.8.13 (15a448e). JitPack serves the 0.8.13 artifacts (`.module` and `convey-android` aar answer 200); CI result pending.
- [x] P0.2 `RiflingPalette`, matching `MaterialTheme`, Pill shape set, Accent tone, system fonts (Azrienoch deferred: unverified off desktop), type scale; contrast unit test (`RiflingPaletteTest`, 5 tests, run locally). The dark window theme is in the Bridge/Settings wiring.
- [x] P0.3 `RiflingShell`: top bar with status chips, notice slot, navigation bar, status-bar, navigation-bar and IME insets, heading semantics (`SectionHeader`, `ScreenTitle`).
- [x] P0.4 Shared pieces: `RiflingOffer` (tonal below Primary, 52 dp, padding, blocked state), `RiflingCard` (works around Convey painting a card with the tone), `RiflingNotice`, `SectionHeader`, `Hint`, `TitleText`, `KeyValueRow`, `MonoText`, `SwitchRow`, `HoldAction`, `RiflingTextArea`. Copy is an action on each screen, not a separate component.
- [ ] P0.5 Preview harness in the repo (`tools/ui-preview/`: standalone Gradle project, desktop render of `ui/screens` fixtures to PNG, README); strict `ConveySystem` in tests; screenshot-to-artifact helper and CI upload step for the emulator job.

### P1 State and bug fixes (no visible change yet)
- [ ] P1.1 `BridgeRepository`; port source of truth; test that a saved port survives resume and service disconnect.
- [ ] P1.2 Root and provisioning off the main thread; re-check; tests with a fake shell.
- [ ] P1.3 ADB start and stop on IO with surfaced errors; tests for failure paths.
- [ ] P1.4 Start failure reported from `HttpServerService` (port in use, no root) to the UI.

### P2 Shell
- [ ] P2.1 Navigation bar, five destinations, saved selection, notification deep links.
- [ ] P2.2 Old page kept reachable behind a debug flag until P7 completes.

### Screens built (stateless, previewed on desktop)
- [x] Bridge, Settings, Patch, Assistant, Record (all five) with their `UiState` and `Actions`; previews in `tools/ui-preview/src`. Wiring to the real state (P1 to P7 adapters) is in progress.

### P3 Bridge
- [ ] P3.1 Status, start and stop, errors. P3.2 Connect a computer, PIN, copy. P3.3 Exposure with restart action. P3.4 ADB card (per the pending decision). P3.5 Start at boot, Frida line, root notice with re-check. P3.6 Replace `ServiceRowTest` and `SecurityPermissionOfferTest`.

### P4 Settings
- [ ] P4.1 Permissions with Aperture and settings escort. P4.2 Security and regenerate with Hold. P4.3 Storage and retention. P4.4 Developer links and About.

### P5 Record
- [ ] P5.1 App picker (lazy, filters, icons, plain-language build kinds). P5.2 Options that persist across selection. P5.3 Record and live view, refusals to the notice with escorts. P5.4 Review tabs and per-source imports with clear errors. P5.5 Discard a recording. P5.6 Export and receipt. P5.7 History (open, delete with undo, retention).

### P6 Patch
- [ ] P6.1 Rail and checkpoints. P6.2 Masked signing fields. P6.3 Result receipt with comparison. P6.4 Save, discard, survive process death.

### P7 Assistant
- [ ] P7.1 Model card and setup with size and RAM shown. P7.2 Prompt, evidence chip, send. P7.3 Findings pleats and formatted evidence. P7.4 Actions with hold and visible expiry.

### P8 Finish
- [ ] P8.1 Remove the old sections and the debug flag. P8.2 Accessibility pass (headings, descriptions, 48 dp, order, live-region noise). P8.3 Rotation and process-death tests. P8.4 `docs/ui.md` and README screenshots. P8.5 Review section here.

## 10. Decisions (answered 2026-12-15)

1. **Navigation:** five-destination bottom bar.
2. **Look:** monochrome dark, Convey's default Pill shape, one restrained red accent for recording and danger.
3. **ADB over TCP:** starting it requires the network-exposure switch; hold-to-start with the warning.
4. **Scope:** UI plus state fixes, string resources and replacement of the two pinned UI tests.

**Navigation order (2026-12-27):** six destinations, in the order the work goes: Bridge, Device, Patch, Record, Assistant, Settings.
