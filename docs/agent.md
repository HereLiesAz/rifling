# On-device LFM3 agent

## Model decision

Rifling's on-device agent uses Liquid AI **LFM3-1.7B**, specifically an abliterated checkpoint. The first quantized candidate is the mradermacher importance-matrix `Q4_K_M` distribution derived from FrostWolfAI's Heretic-v2/ARA abliterated model. This is a candidate for device benchmarking, not a claim that its quality or runtime has been validated on every target device.

Candidate comparison:
- FrostWolfAI publishes the upstream Heretic-v2/ARA abliterated checkpoint and a refusal-focused evaluation. Its currently surfaced GGUF repository includes BF16; smaller quants may be published separately.
- mradermacher publishes static and importance-matrix GGUF quantizations of the FrostWolfAI checkpoint, including `Q4_K_M` around 1.1 GB.
- Vortecks publishes an independently abliterated LFM3 GGUF family and reports a different refusal/KL evaluation. It is a challenger, not the selected lineage.

Publisher-reported refusal counts and KL values are narrow evaluations, not general quality or agent-success benchmarks. Rifling must benchmark task completion and tool correctness itself.

## Runtime and format

Use the existing llama.cpp JNI runtime and private GGUF store. The selected asset must be distributed through the signed Azphalt model-asset flow, with a declared SHA-256, byte size and license. Download only after explicit user action. Verify the digest and GGUF header on installation and re-verify cached bytes before each model load. No model is bundled in the APK, and no model package code is executed.

LFM3 tool calling uses `<tool_call>`, `<function=...>` and `<parameter=...>` markup. Its normal chat template also carries role-aware assistant and tool messages. A plain single-turn ChatML prompt is not sufficient for an agent loop; the JNI boundary must preserve message roles and Kotlin must retain tool-call/result provenance.

## Agent architecture

- Assistant mode receives user text and optional explicitly attached report summary. It has no tool dispatcher.
- Agent mode receives a finite tool catalog, plans bounded steps, requests tools, consumes real handler results and then responds.
- Kotlin owns the catalog, argument validation, tool dispatch, package ownership checks, approvals, cancellation, output budgets and audit events. The model is an untrusted planner.
- Every tool call is parsed into a typed request. Unknown names, extra arguments, duplicate parameters, malformed envelopes and oversized values fail closed.
- Tool results are serialized as tool-role messages and never synthesized from model output.
- Device-changing operations remain proposals. The existing one-shot, expiring, fingerprint-bound approval flow is the only route to execution.

## Initial allowlist

1. `list_debuggable_apps`: read-only list of installed debuggable packages.
2. `get_exported_report_summary`: read-only summary of the currently attached exported diagnostic report.
3. `search_patch_catalog`: read-only search of native patch editors, patch-set-only features, planned capabilities and explicit exclusions. It cannot prepare or apply a patch.
4. `get_recording_status`: read-only state of the current recorder, evidence counts, typed capability availability/reasons and imported-evidence presence.
5. `list_archived_reports`: read-only list of completed archived reports and their stable report ids. Local-only stopped sessions are not exposed through MCP.
6. `read_report_page`: read at most eight rows from one allowlisted report section and exact report id. The offset addresses the original section.
7. `search_report`: literal, case-insensitive search over scalar values in one allowlisted section. Each request scans at most 256 rows and returns at most eight matches; optional source/time filters are additive and fail closed when a row lacks the requested field.
8. `inspect_debuggable_apk`: bounded PackageManager inventory for one installed debuggable package: version, SDK levels, requested permissions and declared activities/services/receivers/providers. Paths, metadata values and file contents are excluded.
9. `propose_start_recording`: create an approval proposal for a debuggable package. It does not start recording.
10. `propose_patch_workspace`: after approval, copy and inspect the installed debuggable APK set in private scratch storage through the existing root-gated extractor, then open the native Patch workspace for one implemented native editor. It never generates or applies a patch automatically.
11. `propose_analyze_installed_apks`: create an approval proposal for a package with an eligible completed recording. It does not execute analysis itself.

The report tools call the same internal MCP diagnostic protocol as the loopback HTTP endpoint; they do not make a network request or bypass its report-id, section, pagination, archive-integrity or stopped-session checks. The complete report section allowlist is shared from the MCP protocol implementation. Tool activity is visible in the session UI as bounded call/result summaries. Raw report content, prompts, credentials and tool payloads are not written to the audit log. Agent start, completion, failure, cancellation, and tool start/completion are audited.

No shell, arbitrary root, arbitrary filesystem access, network requests, APK installation, silent patching or direct destructive actions are exposed to the model. An approved Patch workspace handoff may copy the selected APK into Rifling private scratch storage; it never changes or installs the original. Additional tools require a typed handler, tests, policy review and UI disclosure.

## Execution budgets

The agent loop has a hard maximum number of model turns and tool calls, bounded tool output, an overall timeout, cancellation propagation and no retry loop on malformed calls. Each tool completion produces a content-light progress summary for the UI; the model receives the real bounded handler result. Tool errors are returned as bounded data; they do not expand permissions. Conversation state and credentials remain in memory only. Each attempted tool call, approval and execution outcome is audited without recording prompts, tokens or report contents.

## Runtime tuning

Use the LFM3 text-model sampling guidance: temperature 0.1, top-k 50, repetition penalty 1.1, and a fixed sampler seed for reproducible local runs. The signed model asset defaults to a 4 GiB minimum total-memory requirement; packages may declare a higher floor, never a lower one.

## Validation

Unit tests cover tool parsing, unknown names, argument shape, duplicate parameters, invalid package identifiers and size limits. GitHub CI is the build/test authority. Physical-device validation is still required for native LFM3 loading, memory and thermal behavior, latency, cancellation, and actual tool-call accuracy.

## Candidate sources

- [FrostWolfAI abliterated GGUF](https://huggingface.co/FrostWolfAI/LFM3-1.7B-abliterated-GGUF)
- [mradermacher importance-matrix GGUF quantizations](https://huggingface.co/mradermacher/LFM3-1.7B-abliterated-i1-GGUF)
- [Vortecks abliterated GGUF variants](https://huggingface.co/Vortecks/LFM3-1.7B-Heretic-Abliterated-GGUF)
- [Liquid AI LFM3 tool-use format](https://docs.liquid.ai/lfm/key-concepts/tool-use)
- [Liquid AI LFM3 chat template](https://huggingface.co/LiquidAI/LFM3-1.7B/blob/main/chat_template.jinja)


The report section allowlist also includes `allocation_events`,
`contention_events` and `anr_evidence` when the operator imports the
corresponding normalized evidence. These sections are read-only; the agent
cannot create or synthesize runtime evidence.
