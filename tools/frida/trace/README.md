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
