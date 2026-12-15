# Static build analysis

For an application you control or are authorized to examine, stop the recording and select its build APK. Android's archive package parser must report the recorded package. The package match does not prove the APK is the installed build. Rifling stores the SHA-256 fingerprint of the supplied document, not the APK itself. A temporary private cache copy is deleted after inspection. No code is loaded or executed.

The bounded reader inventories conventional classes*.dex and lib/<ABI>/*.so entries. DEX 035–040 method reference names include external references and do not establish definitions, overload signatures or calls. ELF32/64 little-endian symbol tables provide defined function names when present; stripped libraries, unsupported formats and skipped entries may yield incomplete inventories. For linked ELF executable sections, retained symbols also carry virtual address and byte size where valid. Select an exact ABI/library archive entry and enter an ELF virtual address in hexadecimal to list every retained containing symbol and offset. Nonzero ranges are half-open; zero-size symbols match their start only. ARM32 Thumb symbol values have their mode bit removed. No nearest-symbol guess is made; overlapping aliases remain ambiguous. This is offline lookup against the supplied build, not runtime PC conversion, DWARF line resolution, disassembly or Flutter AOT recovery. Previously saved inventories have no ranges until the APK is reimported. Ranges are exported with the inventory; the interactive query is not stored. Limits: 128 MiB archive, 32 MiB per code entry, 64 MiB total expanded code, 256 listed code entries and 4096 retained names (2048 per code kind and 1024 per entry). Invalid or omitted entries are identified where possible. Unsupported names are omitted.

Import the matching developer-supplied R8/ProGuard mapping as a second document. Class and method names are indexed with ambiguity retained, including overloaded/inlined candidates sharing an obfuscated name. Fields, line-aware retrace and advanced R8 metadata are not implemented. The mapping is bounded to 8 MiB and 8192 candidate pairs. Its SHA-256 is recorded independently. It is not independently verified against the APK. Replacing an APK clears the old mapping. An unsuccessful import leaves existing evidence intact.

The session screen searches static names and shows exact trace-symbol matches, when supplied, and original-name candidates from the mapping. The exported JSON retains separate staticArtifact and staticMapping fields alongside raw trace and derived behavior analysis. No inferred alias overwrites an original identifier. All data remains local until explicit document export.

Format references: [Android DEX](https://source.android.com/docs/core/runtime/dex-format), [R8 mapping format](https://r8.googlesource.com/r8/+/main/doc/retrace.md), [ELF gABI symbol tables](https://refspecs.linuxfoundation.org/elf/gabi4+/ch4.symtab.html).

## Build comparison workspace

Import a baseline APK, then a separately prepared candidate APK for the same selected package. Both documents are read only. The comparison hashes manifest, conventional DEX and native-library entry contents, independently of the symbol extraction limit. It compares those digests and the whole APK fingerprint, not ZIP timestamps. Parsed signer certificate fingerprints are compared separately as described below. A missing hash is unknown; an incomplete entry list cannot establish that an entry is absent. Limits are 257 relevant entries, 32 MiB per expanded entry and 64 MiB total expanded content per fingerprint pass. Other resources and signature blocks are not individually compared. Previously imported baselines must be reimported to supply entry hashes. Clear comparison removes only candidate evidence; replacing the baseline clears dependent mapping and candidate evidence. The original files are never altered, installed or executed. The existing session export includes both fingerprints and the derived buildComparison object.

Prepare authorized candidate builds in their source project: use a dedicated debug variant, source-controlled manifest and code changes, the cooperating trace-producer module for diagnostic probes, and the project's normal native build and signing configuration. Keep baseline build outputs and commits separate from candidate outputs and commits. Rifling compares artifacts produced by the authorized build system. It can also produce a patched candidate itself from a developer-supplied APK (see the patch workspace below). It does not bypass integrity checks, defeat platform or app protections, or sign with a key it was not given.

### Manifest security review

For newly imported baseline and candidate builds, Android's public package archive parser reports the target SDK, debuggability, shell-profileability (API 31+), backup and cleartext application flags, requested permissions and counts of exported activity, service, receiver and provider declarations. These counts describe parsed declarations, not actual reachability, permission enforcement, enabled state or exploitability. The cleartext and backup flags alone do not describe network security configuration, backup rules or platform-specific behavior. Requested permissions are declarations, not grants. Lists over 512 permissions or with unsupported identifiers are reported unavailable instead of partially compared.

The current APK signer certificate fingerprints returned by Android are hashed with SHA-256; they are not a complete verification of the APK signature schemes, rotation lineage, trust or install compatibility. On Android API 24–27 the legacy signature API is used; missing, failed or oversized signer results remain unknown. Signer sets are compared independently of whole-file hashes. The baseline and candidate security metadata and derived differences are included in the existing JSON export. Reimport older artifacts to populate these fields. No signing keys or private certificate material are read.

### Cryptographic APK signature verification

Newly imported APKs also undergo read-only verification using Android's [apksig](https://android.googlesource.com/platform/tools/apksig/) library, aligned with the Android Gradle Plugin version. The result is scoped to the device's Android API level and records verified signature schemes (v1, v2, v3, v3.1), verifier error counts when available, and SHA-256 fingerprints of verified signers. No v4 sidecar is inspected. VERIFIED, NOT_VERIFIED and UNAVAILABLE distinguish success, a rejected verification, and unavailable evidence. Verification exceptions, unsupported crypto or platform APIs, and preflight budget failures are not asserted to be invalid signatures. Unavailable results must not be interpreted as successful verification. Archives are limited by the existing 128 MiB input bound; verification additionally checks at most 4096 ZIP entries and 256 MiB declared expanded content before invoking the verifier. This preflight is not a sandbox or a guarantee of decompression resource use. No signature trust, installation compatibility, or independent signing-lineage equivalence is asserted. No keys are read, APKs rewritten, or signing performed. Previous imports require reimport to obtain this evidence. The current Android host implementation is covered by a signed instrumentation-APK test; the standard CI compiles but does not execute Android instrumentation tests.

Version-4 cooperating trace reports can now carry normalized native and Flutter AOT frame locations. The stack browser and export reuse the exact ELF range lookup only when the report's claimed APK fingerprint matches the imported baseline. See [Trace format](trace-format.md). This adds offline symbolication, not live unwinding or recovery of stripped names.

## What the static inventory records

All of this is read from a supplied or installed APK without running any of its code, and all of it is names and counts, not behaviour.

- **DEX method references** (`dex_methods`): the method references in the DEX tables with their return and parameter types as readable Java names (at most 2048, at most 16 parameters each). A reference is not a definition: the method may live in another DEX or in the platform.
- **DEX classes** (`dex_classes` in the MCP report, `dexClasses` in the export): for each class definition, the class and superclass names, access flags, and counts of static and instance fields and direct and virtual methods. At most 2048 classes; names that are not plain identifiers are skipped; a cut-off list is flagged as truncated.
- **Native libraries** (`native_needs`): per library, the shared libraries it asks the dynamic linker for (`DT_NEEDED`, at most 64) and the names it leaves undefined in its dynamic symbol table (`imports`, global or weak, at most 256, the alphabetically first when there are more). An import is a name the library expects another object to provide; nothing resolves it to a library, and it is not evidence the function is called.
- **Declared dependencies and SBOM** (`dependencies`, export `sbom`): libraries named by `META-INF/maven/*/*/pom.properties` and `META-INF/*.version` files, written as a CycloneDX 1.5 document with a package URL only for Maven coordinates. Shaded, obfuscated or statically linked code carries no metadata, so the list is never complete, and no vulnerability data is included or implied. An installed base-and-split set gets one merged SBOM labelled with the set scope and combined digest; a single supplied artifact's SBOM is never replaced by it.
- **Permissions** (`permissionAnalysis`): declared permissions split into documented runtime permissions by group and unclassified names, against the API 36 list bundled with Rifling. Declared, not granted.
- **Mapping check** (`mappingAssociation`): when both an R8/ProGuard mapping and an APK were supplied, how many of the APK's DEX class names appear as obfuscated names in the mapping. Overlap says the mapping is plausible for this APK, never that it is the build's own mapping; no overlap with a complete class list suggests a different build, and with a cut-off list it is weak evidence.

## Installed APK sets

With root, the session section can analyse every installed APK of the recorded package (`pm path`): the base and its splits. Paths are validated (plain absolute `.apk` paths in one install directory, exactly one `base.apk`), each file is copied read-only into private scratch storage, read with the same bounded reader as a supplied APK, and deleted. Nothing is installed, modified or executed. The result keeps one inventory per artifact (name, role, SHA-256, DEX files, native libraries, symbols) and a combined digest over the sorted `name:sha256` lines; paths such as `classes.dex` repeat across splits and are never merged. The export carries `staticArtifactSet` and the MCP section `apk_artifacts`. Limits: 32 artifacts and 512 MiB in total, 128 MiB per artifact.

## Patch workspace (engine)

For developer-owned or explicitly authorized artifacts, Rifling can apply a patch set to a supplied APK and sign the result with a developer-supplied key. This is repackaging, not compilation: patches are byte-level and entry-level changes the developer supplies.

A patch set is an ordered list of operations, each on a distinct entry: replace an entry (supplied bytes, and the SHA-256 the original must have), add an entry that does not exist, remove an entry (with the expected SHA-256), or overwrite bytes at an offset (the expected bytes and a same-length replacement, as hex). Every operation that touches existing bytes states what it expects to find; any mismatch aborts and no output is written. Paths must be plain relative paths; `META-INF` signature files cannot be patched because signing regenerates them.

The input file is never modified. The output keeps entry order and compression, drops the old signatures, aligns stored entries (4 bytes; 4096 for stored `.so` files), uses fixed timestamps, and, for a changed `classes*.dex`, rewrites the DEX header checksum and SHA-1 signature so the file stays valid. If a PKCS#12 keystore is supplied, the output is signed with v1, v2 and v3 using apksig and verified; the keystore and its passphrase are used in memory only and never stored. Without a key the output is unsigned and the provenance says so.

Next to the output, a provenance file records the input and output SHA-256 and sizes, every operation with the before and after hashes, the signer certificate fingerprints, the signature verification result, the tool, a timestamp and notes. The same inputs give byte-identical output on the same platform and library versions; this is not promised across platforms. Limits: 128 MiB input, 10,000 entries, 64 MiB per patched entry, 256 operations, 4096 bytes per byte patch.

### Patch-set document

The patch set is a JSON file, read strictly (exact keys, no duplicates, at most 16 MiB; replacement bytes inline as base64, at most 8 MiB each):

~~~
{"format":"rifling-patch-set-1","id":"debug-variant","description":"what this changes and why",
 "ops":[
  {"type":"bytes","path":"classes.dex","offset":120,"expected":"01020304","replacement":"09090909"},
  {"type":"replace","path":"AndroidManifest.xml","expectedSha256":"<64 hex>","content":"<base64>"},
  {"type":"add","path":"assets/probe.json","content":"<base64>"},
  {"type":"remove","path":"assets/old.txt","expectedSha256":"<64 hex>"}
 ]}
~~~

### Screen

The main screen has a Patch workspace section (no root needed): choose the APK, choose the patch-set document, optionally choose a PKCS#12 keystore and enter its passphrase (and a key alias if it holds several), build, then save the patched APK and its provenance through the document picker. Inputs are copied to private scratch storage; the keystore copy is deleted after every build and the passphrase is cleared; "Discard workspace" removes everything. Each build is recorded in the audit log (patch set id and the input and output hashes, never keys or passphrases).

Status: engine, document reader, screen and JVM tests exist. Not implemented: a binary-manifest attribute editor (only whole-entry replacement), Smali or DEX-level editing, installing or testing the result on a device, and comparing the output with its input through the build comparison. The patched APK has never been installed on a device.
