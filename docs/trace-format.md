# Cooperating application trace format (versions 1–5)

A developer instruments an application they control, assigns stable integer IDs to trace sites in its source, measures elapsed time with a monotonic clock, and exports a JSON document. Select the app in Rifling, record process presence, stop, then import the document and export the combined session. The supplied report stays distinct from Rifling's observed process samples; its package field is checked against the selected target, but is not proof of origin or authenticity. No automatic method hooking or collection from unmodified apps is implemented.

The top-level object requires schemaVersion (1), packageName, startedAtEpochMillis (positive integer wall-clock origin) and events (array). Event times are nonnegative nanoseconds relative to that report's own monotonic origin, in nondecreasing order. Timing across the two independent recorders is approximate. Each event requires category, siteId (nonnegative signed 32-bit integer) and elapsedNanos. Optional fields: durationNanos, argumentCount (0–255), resultKind (VOID, NULL, BOOLEAN, NUMBER, TEXT, BYTES, OBJECT, UNKNOWN), outcome (SUCCESS, FAILURE, CANCELLED, UNKNOWN), httpStatus (100–599, NETWORK only), bytesTransferred and stackDepth (0–4096). All numerical fields are integers. Omit unavailable optional fields rather than supplying null.

Supported categories: JAVA_KOTLIN, NATIVE, FLUTTER, NETWORK, INTENT, BROADCAST, SERVICE, LOG, EXCEPTION, FILE, DATABASE, CALL_STACK. These identify developer-emitted events, not automatic capabilities. Source mapping from siteId to a static function or operation stays with the cooperating developer. There are no raw argument/return values, HTTP bodies or headers, intent extras, log messages, filenames, SQL statements, stack strings or arbitrary text fields. Do not encode sensitive data in numeric fields or site IDs.

Example:

```json
{
  "schemaVersion": 1,
  "packageName": "example.app",
  "startedAtEpochMillis": 1730000000000,
  "events": [
    {"category":"JAVA_KOTLIN","siteId":4,"elapsedNanos":1200,"durationNanos":300,"argumentCount":2,"resultKind":"NUMBER","outcome":"SUCCESS"},
    {"category":"NETWORK","siteId":7,"elapsedNanos":1500,"httpStatus":204,"durationNanos":800}
  ]
}
```

The reader accepts at most 512 KiB and 4096 events, rejects unknown and duplicate fields, mismatched package names and invalid timestamps, and retains only the typed metadata. Import and export are explicit document-picker actions; no network listener or external telemetry endpoint is added.

## Version 2: supplied relationships and symbol analysis

Version 1 remains accepted unchanged. Version 2 optionally accepts startedAtElapsedRealtimeMillis at the report root (Android elapsedRealtime at the same origin as startedAtEpochMillis). Events optionally carry parentEventIndex (zero-based index of an earlier event) and symbolName (static developer-supplied identifier, dot-separated ASCII identifier segments, maximum 160 characters). The same category/siteId pair must not supply conflicting identifiers. These are claims by the cooperating producer, not verified source mappings or reconstructed stack frames. Parent links may express asynchronous relationships. The reader rejects self and forward references, cycles at the event level, version-1 extensions, and invalid identifiers. Do not put user data in identifiers.

Rifling aggregates reported parent-child links by category and site ID, preserving counts. It computes per-site event/failure counts, lower median and maximum reported duration, direct-child categories and descriptive candidate roles. Behavioral groups share a category and a direct-child-category signature. No edge is inferred from temporal adjacency, and no original obfuscated name is reconstructed. A site can represent a call site rather than a unique function. The site IDs are local to the report; no cross-build equivalence is inferred.

When both origins are available and their implied wall-clock boot epochs differ by at most 2000 ms, Rifling marks the clock claim consistent, not verified. It associates an in-range trace event with the latest preceding UI delivery within 1000 ms. This is temporal proximity, not causality; delivery lag, wall-clock changes and clock claims can mislead. No associations are fabricated for missing or inconsistent origins. The observed recording interval ends at its last process or UI observation. The derived symbolAnalysis object is included in the combined JSON export, separate from raw observations, and is not accepted as trace input. No automatic extraction, rewriting or recovery of protected application internals is performed.

## Debug trace producer

The reusable [trace-producer module](passive-instrumentation.md) emits version-2 documents by default, or version 3 with opt-in stack capture from explicitly instrumented cooperating Android debug builds. It preserves original synchronous behavior and records metadata rather than argument or return contents. This is not automatic hooking.

## Version 3: structured JVM stacks

Versions 1 and 2 remain accepted unchanged. Version 3 retains the version-2 clock and parent-link contract and optionally adds entryStack and exceptionStack to each event. Each stack is an object containing frames (an ordered array, innermost first) and truncated (required boolean). A frame contains symbol (maximum 160 characters; dot-separated ASCII class and method identifiers, including constructors and class initializers) and optional nonnegative lineNumber. No file names, exception messages, raw stack strings, arguments, or thread names are accepted. exceptionStack requires FAILURE or CANCELLED. The reader enforces 32 frames per stack and 1024 total frames per document within the existing byte and event limits. Empty truncated stacks can represent exhaustion of the producer's frame budget. Absent stacks mean no supplied evidence.

The event-entry snapshot and throwable stack remain separate. The symbol analysis reports per-site stack counts; the event browser filters by event, site or frame and displays retained frames in order. Export preserves the original structured stacks. Parent links remain the only source of reported call edges; no edges are inferred across missing frames. These are cooperating-app JVM stacks, not native unwinding, Flutter AOT stack recovery, or system-wide crash interception.

## Version 4: mixed native and sampled stacks

Version 4 extends version 3 with optional artifactSha256 at the report root (64 lowercase hexadecimal SHA-256 characters for the supplied APK) and sampleStack on CALL_STACK events. A sampled stack is a point observation, not a method invocation or duration. All three stack types share the existing frame limits and preserve innermost-first order. Frames can have kind JVM (default if omitted), NATIVE or FLUTTER_AOT. JVM frames retain the version-3 symbol and optional lineNumber contract. Native and Flutter AOT frames require kind, nativeLocation with library (exact lib/ABI/name.so archive entry) and elfVirtualAddress (nonnegative signed 64-bit integer), and the report-level artifactSha256. They cannot supply symbol or lineNumber. The address must already be normalized to ELF virtual-address coordinates; raw process PCs, memory maps and arbitrary paths are not accepted.

The browser searches supplied frames, native library entries, hexadecimal ELF addresses and retained symbol candidates. The derived symbolAnalysis.nativeStackMatches list deduplicates native locations and resolves them only when the report's APK hash claim matches the imported baseline fingerprint. It preserves missing artifacts, hash mismatches, missing libraries, absent ranges, single retained candidates and ambiguity. Each match retains the total number of matching ranges and at most eight candidate references (zero-based index into staticArtifact.symbols, with offset within that symbol). A truncated inventory cannot establish uniqueness. Original stacks remain unchanged, and sampled frames create no inferred call edges. The format does not directly ingest Simpleperf or Perfetto recordings, perform live unwinding, calculate load bias or recover stripped Dart symbols. External authorized profiling tools must supply already-normalized frames in this format. The Android producer emits version 2 by default, version 3 when stack capture is enabled, and version 5 when correlation identifiers or value digests are actually recorded. The Android fixture tests exercise both the legacy metadata path and producer-generated version-5 output.

## Version 5: correlation identifiers and opt-in value digests

Versions 1 to 4 remain accepted unchanged. **A Rifling build that predates version 5 rejects a version-5 document** (it accepts only schema versions 1 to 4), so import version-5 reports with a current Rifling.

Version 5 keeps every earlier field and adds three optional event fields and one report field:

- `correlationId` (integer, 0 or more): an identifier the instrumented app assigned, for example one per user action, so related events can be grouped. It is the app's assertion; Rifling does not verify it and does not infer causality from it. Events sharing an identifier are listed as correlation groups (first start to last end, categories involved).
- `argumentDigests` (array of at most 16 strings) and `returnDigest` (string): a 64-bit truncated SHA-256 of the value, as 16 lowercase hex characters, computed by the producer over a type-tagged canonical form (objects contribute only their class name). When `argumentCount` is present, `argumentDigests` must have exactly that many entries. A void result has no `returnDigest`.
- `valuesObserved` (boolean, report root): the app explicitly opted in. Digests are refused unless it is `true`, and `valuesObserved` is refused before version 5.

Digests are one-way but short and unsalted: a low-entropy value (a small number, a boolean, a short code) can be recovered by guessing and hashing candidates. The producer records digests only for values the host passes to `observeValues`, and only when started with value observation enabled. Rifling never receives the values themselves, and the formats for versions 1 to 4 still contain no argument or return content.
