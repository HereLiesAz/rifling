# Cooperating application trace format (version 1)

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
