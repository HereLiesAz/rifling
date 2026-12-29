# Frida Gadget injection

Rifling can add Frida Gadget to an APK that you own or are explicitly authorized to modify. The feature is part of the native Android Patch workspace. It creates a patched copy; it does not install or launch the target application. The original APK remains unchanged.

This page covers the current implementation: Frida Gadget **17.32.3**, six selectable Android lifecycle hooks, manifest-backed component discovery, and support for custom indirect Application inheritance across multidex APKs.

## Requirements and current limits

- The APK must contain a compiled `AndroidManifest.xml` and DEX files that Rifling can inspect.
- The manifest must declare a literal custom `android:name` for its Application class. APKs using Android's implicit default Application are not eligible for this Gadget workflow.
- Activity and ContentProvider choices are discovered from manifest declarations and checked against DEX class metadata. An `activity-alias` contributes its `targetActivity`, not a synthetic class.
- Each selected class must have one unambiguous definition and a complete app-defined superclass chain to the expected Android framework class. Indirect inheritance and parents in other DEX files are supported.
- Select only ABIs supported by the target. If the APK already contains native libraries, every selected ABI must appear in its native-library inventory. If it has no native libraries, choose the ABI explicitly based on the device or distribution target.
- The target must have `android.permission.INTERNET` after patching. It must already be present or be added through an explicit `manifestPermission` patch operation.
- The current UI uses Frida's default listener configuration. Custom Gadget configuration values are not exposed as Patch screen controls.

The integration is intended for authorized application testing. It does not replace the manifest Application class, alter class inheritance, bypass application protections, or bundle Gadget binaries in the Rifling source tree.

## Patch workflow

1. Open the native **Patch** workspace and select the APK you are authorized to modify.
2. Create or select the patch set you want to apply.
3. Enable **Inject Frida Gadget**. Rifling reads the compiled manifest and all target DEX files, then resolves the manifest Application class and discovers eligible lifecycle hooks.
4. Review the discovered hooks. Select only the Application, Activity, or ContentProvider hooks needed for the test. Activity and Provider candidates are limited to components declared in the manifest and verified against the complete DEX superclass hierarchy.
5. Select the target ABI or ABIs. Do not select an ABI merely because Gadget publishes it; it must match the APK/device deployment target.
6. Build and sign the patched APK. Gadget assets are downloaded during the build, verified, and cached only after successful verification.

If discovery reports an error or no eligible hooks, do not guess a class name or force an unsupported target. Check that the manifest declares a custom Application class and that the relevant component class is present in the APK's DEX files with a resolvable superclass chain.

## Supported lifecycle hooks

| Hook | Target class | Android method |
|---|---|---|
| Application attach | Manifest-declared Application | `attachBaseContext(Context)` |
| Application create | Manifest-declared Application | `onCreate()` |
| Activity create | Manifest-declared Activity | `onCreate(Bundle)` |
| Activity start | Manifest-declared Activity | `onStart()` |
| Activity resume | Manifest-declared Activity | `onResume()` |
| Provider create | Manifest-declared ContentProvider | `onCreate()` |

The Application class is resolved from the manifest. Activity and ContentProvider classes are selected from the discovered candidate list. One or more hooks can be selected, including multiple hooks on the same class.

### Inheritance and method handling

Rifling resolves the complete app-defined superclass chain across every DEX before editing. When the selected class inherits the lifecycle method, Rifling adds an override that delegates to its immediate superclass before loading Gadget. This preserves the inherited implementation rather than skipping it.

When the selected class already declares the lifecycle method, Rifling preserves its body and inserts Gadget loading after a unique leading direct-super call when one is present. If there is no direct-super call, loading is inserted at method entry. For a non-void superclass call, its result is captured before the Gadget load; in particular, the boolean returned by `ContentProvider.onCreate()` is preserved.

The injector refuses ambiguous or unsafe cases, including duplicate DEX class definitions, unresolved or cyclic inheritance, incompatible framework ancestry, inaccessible or non-overridable methods, multiple or non-leading matching superclass calls, exception-handler regions, duplicate Gadget loads, and DEX conflicts with the supplied patch set. It does not silently replace or register an Application class.

## Gadget configuration and connection

Android expects the companion configuration file to be named `libgadget.config.so` beside `libgadget.so` under each selected `lib/<abi>/` directory. Despite the suffix, the config file is UTF-8 JSON, not a shared library.

The current integration generates the following default configuration for each selected ABI:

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

The listener binds to loopback, not the LAN. `on_load: wait` means the target process pauses at Gadget initialization until a Frida controller connects and resumes it. This is intentional for interactive instrumentation; it can look like an application startup hang if no controller attaches. The port-conflict policy is `fail`, so another listener already using port 27042 prevents Gadget from starting.

On a development host, forward the device's loopback port:

~~~bash
adb forward tcp:27042 tcp:27042
~~~

Connect a Frida 17.x client to the forwarded endpoint using the package name or process identifier supported by the client workflow. Keep the client and Gadget major versions compatible. Remove the forwarding rule when the test is complete:

~~~bash
adb forward --remove tcp:27042
~~~

The generated config uses Frida's documented defaults. Although the settings model validates supported options, custom settings are not currently exposed in the native Patch UI.

## Release payload integrity

Rifling downloads Frida Gadget **17.32.3** from the dedicated [Rifling release](https://github.com/HereLiesAz/rifling/releases/tag/frida-gadget-v17.32). The release contains compressed Android assets for:

- `armeabi-v7a` (ARM)
- `arm64-v8a` (ARM64)
- `x86`
- `x86_64`

The app pins each asset's SHA-256 digest. It verifies the compressed archive before XZ extraction, then checks the extracted ELF class and machine against the selected ABI. The extracted library is re-hashed and only a verified cache entry is reused. Downloads and extraction are size-bounded. There is no unverified fallback and no Gadget binary is bundled in the app repository.

## APK packaging and patch compatibility

For each selected ABI, Rifling adds:

- `lib/<abi>/libgadget.so`
- `lib/<abi>/libgadget.config.so`

It replaces only the DEX files containing selected lifecycle classes. Each DEX replacement is bound to the original DEX SHA-256. Existing Gadget destination paths, duplicate archive entries, and conflicting patch-set edits are refused. Raw manifest replacement is not allowed while Gadget injection is enabled; supported typed manifest operations remain available.

The native libraries are stored uncompressed and aligned to 16 KiB. APK signing preserves the alignment. Existing patch format v1 semantics remain unchanged; the newer patch format keeps class-level and containing-DEX fingerprints distinct.

The patcher requires `android.permission.INTERNET` in the resulting manifest because Gadget opens a local listener socket. Rifling does not silently add this permission. Add it explicitly in the patch set if it is absent.

## Verification status

Regression tests cover lifecycle discovery, indirect and cross-DEX inheritance, manifest component filtering, all six hook types, method injection, result preservation, and refusal cases. Test source being present is not evidence that it passed: consult the [main-branch Actions runs](https://github.com/HereLiesAz/rifling/actions) for the current CI result.

Device validation is a separate requirement. Startup behavior for each hook, controller attachment and resume, single-load behavior in real processes, APK install/signature compatibility, and 16 KiB native-library alignment on target devices must be checked on-device before treating the integration as production-verified.


## Native configuration controls

The Patch screen exposes the supported non-secret Gadget configuration:
loopback listen address (`127.0.0.1` or `::1` only), port, port-conflict
policy, on-load behavior, teardown policy and runtime (`default`, `qjs`
or `v8`). The generated config and selected values are included in patch
provenance. Non-loopback listen addresses are rejected so a Gadget listener
cannot be exposed on the device's network interface. Optional token, origin,
certificate and asset-root fields are not collected by the current native UI.


Regression tests now assemble real fixture DEX files and verify multiple selected
hooks in one Activity, inherited Activity discovery across DEX files, and
ContentProvider boolean-return preservation: the superclass result is consumed
before Gadget-loading instructions are inserted. These are code-level checks;
they do not replace install/startup/controller validation on physical devices.
