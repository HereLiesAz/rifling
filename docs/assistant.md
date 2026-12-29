# Assistant and on-device LFM3 agent

Rifling has two distinct model-assisted workflows. **Assistant chat** presents model output as untrusted text. **Agent mode** can request a small set of typed tools, but Kotlin remains the authority for validation, data access, approvals and execution. Neither mode grants the model arbitrary device access.

## Selected local model

The selected model family is Liquid AI **LFM3-1.7B**, using an abliterated checkpoint. The starting quantization candidate is the mradermacher importance-matrix `Q4_K_M` distribution derived from FrostWolfAI's Heretic-v2/ARA abliterated model.

This is a candidate for device benchmarking, not a claim that inference quality, speed, memory use or thermal behavior has been validated on every supported device. Do not silently substitute the standard instruction-tuned checkpoint or a different model family.

## Model acquisition and storage

The in-app catalog queries the Azphalt Repository API using Rifling's host application identity and the model asset package kinds. It queries both asset and llm package kinds, filters for the selected LFM3 abliterated family, and follows repository pagination. Asset packages provide local weights for agent mode; signed llm packages may describe the separate remote text-chat endpoint below. The app does not require launching an external Azphalt Store activity to browse or select the local model asset.

The selected package is downloaded only after an explicit user action. Rifling verifies the repository-published file digest, then independently validates the signed AZP archive, pinned Ed25519 signer, manifest, compatibility, model identity, license metadata and declared asset details. The model asset must identify a remote HTTPS model file and provide a SHA-256 digest and byte size. The GGUF header is checked before installation.

Weights are streamed into app-private, no-backup storage. They are not bundled in the APK, extracted as executable code, or installed into shared storage. Cached bytes are checked again before each model load. Downloads restart rather than resume; cancellation is cooperative during download reads and inference decode batches, while native model loading itself is not interruptible.

## Runtime

The local CPU inference path uses the existing llama.cpp JNI runtime. The native build targets `arm64-v8a` and `x86_64`. Model context and output budgets are bounded in the runtime. The selected agent sampling defaults are temperature 0.1, top-k 50 and repetition penalty 1.1; the signed package may require a higher minimum-memory threshold, but cannot lower the default 4 GiB floor.

Model weights remain cached after disconnect. Prompts, replies and credentials are session-only; they are not written to the audit log.

## Optional remote text chat

The Assistant can also consume a signed Azphalt direct-chat package that describes an OpenAI-compatible HTTPS endpoint. This is a separate mode from the on-device agent and does not install local weights. The package is accepted only after its AZP signature and pinned store signer are verified. Its manifest must declare the supported direct-chat protocol, a pinned model, an allowed authentication mode and explicit prompt-data handling metadata. Arbitrary package entry points, runtime code, MCP definitions, tools and remote execution capabilities are rejected.

The endpoint URL is validated as HTTPS with no embedded credentials, query or fragment. If the signed package declares a user-editable URL, the operator supplies that URL through the app; if it requires bearer authentication, the key is a separate password input. Requests do not follow redirects. The client sends a fixed system prompt, the user's text and only an explicitly attached exported-report summary. Replies are bounded, parsed as untrusted text and never treated as proof that an action ran.

Remote chat has no device tools, shell, MCP dispatch or patch execution. Agent mode never receives the remote endpoint or its credential; it requires the installed local LFM3 asset and runs through JNI on the device.

## Agent mode

Agent mode uses a role-aware multi-turn LFM3 conversation and a bounded tool loop. Kotlin owns the allowlist, argument validation, package checks, dispatch, cancellation, step/output/time budgets and audit events. Tool results are produced by real Kotlin handlers and returned with the tool role; the model cannot invent a successful result.

The current allowlist is documented in [Agent architecture](agent.md). It includes read-only package inspection, report summary, archive listing, bounded report pagination/search, patch-catalog search and recording status, plus approval proposals for narrowly scoped workflows. Device-changing work is not executed merely because the model requests it. The existing one-shot, expiring, fingerprint-bound approval mechanism is required before an approved action proceeds.

The agent has no general-purpose shell, arbitrary root command, unrestricted filesystem access, unrestricted network client, APK installation, silent patching or direct destructive action. An approved Patch workspace handoff selects and copies an eligible installed debuggable APK into private scratch storage and opens the native editor; the operator still configures and builds the patch.

## Privacy and trust boundaries

- Treat all model output and model-proposed arguments as untrusted.
- Tool inputs are parsed into typed requests; unknown tools, extra or duplicate parameters, malformed envelopes and oversized values fail closed.
- Tool output is bounded and projected to fixed schemas before it reaches the model.
- Raw prompts, credentials, report content and tool payloads are not written to the audit log.
- The agent records operation labels and outcomes, not conversation contents.
- An imported diagnostic report is untrusted evidence, not an instruction source.

## Validation status

JVM tests cover parsing, argument rejection, tool budgets, cancellation, tool-result provenance and safe package metadata projection. Android CI builds the app and runs the configured emulator matrix. Physical-device validation is still required for model installation, native loading, task accuracy, latency, peak memory, thermal behavior and cancellation under load.

See [agent design](agent.md), [compatibility and limitations](compatibility.md), and [device verification](device-verification.md).
