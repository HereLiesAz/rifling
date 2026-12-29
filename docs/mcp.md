# Rifling MCP diagnostic endpoint

Rifling exposes a read-only Model Context Protocol (MCP) endpoint at
`http://127.0.0.1:<server-port>/api/mcp`. Start the existing HTTP server,
pair locally (authentication is always on), and supply the existing bearer token
as an Authorization header. The endpoint checks the loopback peer and local
address, a loopback Host header, absence of browser Origin, enabled
authentication and a valid explicit bearer token on every request. Cookies
alone do not authenticate MCP. Do not expose or reverse-proxy this endpoint
to the network. The inherited REST API has its own existing policy, which is
unchanged.

Only a stopped report that has been exported explicitly in Rifling and
successfully checkpointed is available. An MCP call cannot start or stop a
recording, select a target, change settings, invoke arbitrary REST routes,
run commands, inspect private files, inject hooks or capture traffic.

## Transport

Stateless JSON-only Streamable HTTP, MCP revision 2025-06-18. POST supports
initialize, ping, tools/list and tools/call. Notifications receive HTTP 202
without a body. GET and DELETE are unsupported (405 for authorized requests).
No SSE, resource subscriptions, OAuth discovery or MCP session IDs are
implemented. Use a local client that accepts explicit bearer headers and
JSON responses. The client must negotiate the returned protocol version.
Request bodies are limited to 16 KiB, responses to 512 KiB, and two concurrent
POST requests. Use smaller pages if a response exceeds the limit.

## Tools

- `rifling_report_summary`: identifies the current exported report,
  typed backend availability/reasons, provenance, source fingerprints, evidence-coverage rows and supported sections.
  Returns available=false if no report is eligible.
- `rifling_archive_list`: no arguments. Lists up to 50 archived sessions, newest first, with `report_id`, package name, start and save times, size and SHA-256. No session content. An archived `report_id` (a canonical lower-case UUID) is accepted by the page and search tools exactly like the current report's id; the archived copy must pass its integrity check and be a completed session, and a malformed id never reaches the archive store.
- `rifling_report_page`: requires report_id from the summary and a named
  section. Optional offset (default 0) and limit (default 8, maximum 32).
  Returns available, total, items and next_offset. Missing evidence is
  different from a known empty list. A stale report ID fails closed.
- `rifling_report_search`: accepts the same report_id, section, offset and
  limit plus a required literal query (1–160 characters, no control characters).
  Searches scalar values case-insensitively, not field names or regular
  expressions. Returns indexed matches, scanned row count and next_offset.
  Each request scans at most 256 source rows and returns at most 32 matches.
  An empty result can have a continuation; advance using next_offset until
  null. Match indices address the original unfiltered section through the
  page tool. No search accesses live processes or files.
  Optional narrowing, all additive and combined with AND: `source` (a row's
  top-level `source` field equals it, case-insensitive; in practice the
  `timeline` section), `from_ms` and `to_ms` (inclusive bounds on a row's
  top-level `elapsedMillis`; non-negative integers, `from_ms` not above
  `to_ms`). A row that lacks the field a set filter needs never matches, so a
  filter is never silently ignored. Filtered rows still count as scanned, and
  indices and next_offset still address the original section. The page tool
  rejects these arguments.

The named sections cover process samples, UI event metadata, supplied trace
events and stacks, static symbols, DEX files/classes/methods/calls/class-byte
records, native libraries and dependencies, ABI inventory, skipped entries,
mapping candidates, baseline and candidate entry fingerprints and security
metadata, build differences and comparison metrics/coverage/sites/hotspots,
profile stacks and hotspots, site profiles, supplied call edges, behavior
groups, temporal UI associations, native symbol candidates, `logcat` and
`calls` (opt-in captures, redacted), and a merged chronological `timeline`
(process samples, UI events, logcat, captured calls and trace events whose
clock claim is consistent with the session) with a `timeline_unaligned` list
of trace events that could not be placed. Imported normalized runtime evidence adds `allocation_events`, `contention_events` and `anr_evidence` only when present. Derived sections reuse Rifling's existing
analysis, not a second recording backend. All evidence retains its original
limitations: an imported trace is not independently authenticated, sampled
weights are not method invocation counts, and static native candidates are
not observed calls.


## Local LFM3 integration

Agent mode invokes the same four diagnostic tools directly through
`McpDiagnosticProtocol`; it does not loop back through HTTP and does not need
a bridge token. It exposes `rifling_report_summary`,
`rifling_archive_list`, `rifling_report_page` and
`rifling_report_search` as typed LFM3 tools named
`get_exported_report_summary`, `list_archived_reports`,
`read_report_page` and `search_report`.

Stopped sessions are archived locally on stop as redacted, local-only entries; the MCP archive list and report loaders expose only entries explicitly exported by the operator. Export upgrades the same archive entry to exported without creating a duplicate. The native History tab can reopen either kind after the current session is cleared. Archive count, age and aggregate-byte quotas are enforced independently.

The agent's page/search limit is at most eight rows and its complete tool
result budget is 4 KiB. A result that exceeds the budget is rejected with a
request to narrow the query; it is never silently truncated into malformed
JSON. Report IDs and section names are validated by the same protocol as the
HTTP endpoint. Archive reads pass through the archive store's SHA-256
integrity check. The attached current report must be stopped and exported.
These tools are read-only; recording, patching and analysis proposals remain
subject to the existing native approval workflow.
