# Call capture script

`index.js` is the source of `app/src/main/assets/frida/trace.js`, the script Rifling runs on the device with the pinned `frida-inject` while a recording has call capture on. The app does not need node: the compiled script is committed.

~~~bash
tools/frida/trace/build.sh
~~~

Compiles `index.js` with `frida-compile` (the Java bridge is not bundled by Frida 17) as an iife script. The app prepends `globalThis.RIFLING_CONFIG = {...};` (Java classes to trace, network on or off, return values on or off) and the script prints one `RIFLING:{json}` line per event. Run the app's tests after changing it: `FridaCaptureTest` reads those lines.

To try it against a Linux process with the same injector release:

~~~bash
(printf 'globalThis.RIFLING_CONFIG = {"network":true};\n'; cat app/src/main/assets/frida/trace.js) > full.js
frida-inject -p <pid> -s full.js
~~~

No bodies, headers or payloads are read. Not run on Android by its author.

## The operator's own script

`index.js` ends by freezing `globalThis.rifling = { Java, emit, clip, show, warn, config }`. The app can append the operator's hook script after the compiled bundle (Patch, "Frida script"; `FridaExtension.compose`), so a hook runs as plain JavaScript with those helpers and needs no compiler on the phone. Events it emits with `k: "java"`, `cls`, `m` and `args` appear in the call timeline; they go through the same rate limit, line parser, field caps and redaction as the bundle's own. The script runs inside the recorded app and is the operator's code. A script error does not fail the recording; it shows up as a warning in the call notes.
