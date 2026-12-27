# Frida Gadget injection

Rifling's Gadget integration is for APKs the operator owns or is explicitly authorized to modify. It packages Frida Gadget as a native library and creates the matching configuration entry; it does not install or run the target application.

## Android companion configuration

Android requires the companion configuration to be named `libgadget.config.so` beside `libgadget.so` under each selected `lib/<abi>/` directory. Despite the suffix, the config file is UTF-8 JSON, not a shared library.

Rifling's generator implementation creates the file, but it is not yet wired into the production patch-build path. The initial settings follow Frida's documented defaults:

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

The listen address defaults to loopback; it is not exposed to the LAN by default. The documented listen options can be changed in Rifling: address, port, port-conflict policy (`fail` or `pick-next`), load policy (`wait` or `resume`), token, origin, certificate and asset root. The teardown setting is `minimal` or `full`; the runtime is `default`, `qjs` or `v8`.

The generator validates settings before producing bytes and writes one identically configured file per explicitly selected ABI. It does not guess an ABI when the APK inventory is missing or incomplete.

## Release payload integrity

Rifling downloads Frida Gadget 17.32.3 from the dedicated [Rifling release](https://github.com/HereLiesAz/rifling/releases/tag/frida-gadget-v17.32). The release contains one compressed asset for each supported Android ABI and a `SHA256SUMS.txt` manifest. The app pins the exact asset SHA-256 values, verifies the compressed archive before extraction, checks the extracted ELF class and machine against the selected ABI, and caches only the verified library. No Gadget binary is bundled in the app repository and no unverified fallback is permitted.

## Injection point selection

A target's declared custom Application and DEX method declarations determine candidate lifecycle hooks. Rifling must present the discovered candidates and require an explicit selection. It must not silently invent or register an Application subclass when the target has none; that would also require a manifest change. A ContentProvider or Activity hook is an alternative only when discovered and explicitly selected.

## Patch compatibility

The Gadget addition is a new patch operation/version. Existing patch format v1 semantics remain unchanged. Class-level fingerprints and containing-DEX fingerprints must be distinct in the newer format, so a change elsewhere in the DEX does not masquerade as a change to the selected class.
