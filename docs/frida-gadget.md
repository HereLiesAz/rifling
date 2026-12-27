# Frida Gadget injection

Rifling's Gadget integration is for APKs the operator owns or is explicitly authorized to modify. It packages Frida Gadget as a native library and creates the matching configuration entry; it does not install or run the target application.

## Android companion configuration

Android requires the companion configuration to be named `libgadget.config.so` beside `libgadget.so` under each selected `lib/<abi>/` directory. Despite the suffix, the config file is UTF-8 JSON, not a shared library.

The patch workspace now generates this file for every explicitly selected ABI and packages it beside the matching Gadget library. The initial settings follow Frida's documented defaults:

~~~json
{
  "interaction": {
    "type": "listen",
    "address": "127.0.0.1",
    "port": 27042,
    "on_port_conflict": "fail",
    "on_load": "wait"
  },
  "teardown": "minimal",
  "runtime": "default"
}
~~~

The listen address defaults to loopback; it is not exposed to the LAN by default. Use adb forward to reach it from a development host. The current patch screen uses these defaults; the settings model validates the documented Frida options, but they are not yet exposed as UI controls.

The generator validates settings before producing bytes and writes one identically configured file per explicitly selected ABI. It does not guess an ABI when the APK inventory is missing or incomplete.

## Release payload integrity

Rifling downloads Frida Gadget 17.32.3 from the dedicated [Rifling release](https://github.com/HereLiesAz/rifling/releases/tag/frida-gadget-v17.32). The release contains one compressed asset for each supported Android ABI and a `SHA256SUMS.txt` manifest. The app pins the exact asset SHA-256 values, verifies the compressed archive before extraction, checks the extracted ELF class and machine against the selected ABI, and caches only the verified library. No Gadget binary is bundled in the app repository and no unverified fallback is permitted.

## Injection point selection

The patch screen requires the operator to enter the fully qualified class name declared by the target manifest, select one or more lifecycle hooks, and select target ABIs. Activity and ContentProvider hooks also require their target class names. The build resolves the selected classes through the complete APK DEX inventory, including indirect custom Application base classes and cross-DEX superclass definitions. If a selected method is inherited, Rifling adds an override that delegates to the immediate superclass before loading Gadget. Existing methods are retained; the load is inserted after a safe leading superclass call, or at method entry when no direct call is present. Methods with exception handlers or ambiguous control flow are refused. Rifling does not register or replace an Application class.

## Patch compatibility

The Gadget addition is a new patch operation/version. Existing patch format v1 semantics remain unchanged. Class-level fingerprints and containing-DEX fingerprints must be distinct in the newer format, so a change elsewhere in the DEX does not masquerade as a change to the selected class.


## Production patch path

When enabled in the Patch workspace, Gadget acquisition runs during the build. The operator explicitly supplies the manifest Application class and ABI selection. If the APK already contains native libraries, every selected ABI must be evidenced by a native-library path in the APK; if no native libraries are present, the explicit selection is still required. Existing Gadget destination paths and conflicts with patch-set DEX edits are refused.

The injector changes each DEX that contains a selected lifecycle class, adds libgadget.so and the JSON companion for each selected ABI, and records selected lifecycle hooks, version, selected ABIs and pinned archive digests in the provenance notes. Added .so entries are stored and 16 KiB aligned; APK signing preserves that alignment. The input APK is never modified. The integration has regression tests, but they are not considered verified until CI reports a passing run. Device validation remains pending.


## Required Android permission

The Gadget listener opens a local network socket. The target must declare android.permission.INTERNET already, or the supplied patch set must add it with a manifestPermission operation. Rifling refuses Gadget injection if the resulting permission state would not include INTERNET, and it refuses raw manifest replacement while Gadget injection is enabled.


## Lifecycle hook selection

The patch screen offers six explicit hook types:

- `Application.attachBaseContext(Context)`
- `Application.onCreate()`
- `Activity.onCreate(Bundle)`
- `Activity.onStart()`
- `Activity.onResume()`
- `ContentProvider.onCreate()`

The manifest-declared Application class is entered separately. Activity and ContentProvider hooks require their fully qualified class names. The build confirms that Activity targets are declared in the compiled manifest (including `activity-alias` target classes) and Provider targets are declared as providers. It also confirms that each selected class exists exactly once in the APK and reaches the required Android framework type through its full app-defined superclass chain, even when parent classes live in another DEX. Duplicate definitions, missing parents, cycles and incompatible ancestry are refused.

If a selected lifecycle method is inherited, Rifling adds an override that delegates to the immediate superclass before loading Gadget. Existing methods are retained. Injection follows a unique leading `invoke-super` call when present; otherwise it occurs at method entry. Methods with exception handlers, inaccessible declarations or ambiguous superclass control flow are refused. The boolean result of an inherited `ContentProvider.onCreate()` is preserved: the generated override captures the immediate superclass result before loading Gadget and returns that exact value. Existing overrides keep their own return path, and Gadget loading is inserted after a leading `move-result` when the superclass call is non-void. Framework classes and the manifest Application declaration are never replaced.

The patch screen discovers lifecycle candidates when an APK is selected. It limits Application hooks to the manifest-declared Application class and Activity/Provider hooks to manifest-declared components, then verifies each candidate against the complete DEX superclass hierarchy. Operators explicitly select the discovered hooks; no class names are guessed or silently substituted.
