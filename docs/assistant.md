# Rifling assistant: Azphalt LFM3-1.7B Uncensored

## On-device model assets

Select a signed Azphalt `kind: "asset"` package for the requested model, containing one remote
`type: "model"` asset with an empty path, HTTPS URL, SHA-256 digest and byte size. This uses the
[Azphalt model asset specification](https://github.com/HereLiesAz/azphalt/blob/main/spec/extension-manifest.md#assets),
not the off-device sandbox-weights tier. The native UI displays the model version, license, download size and RAM need before
the user installs. Installation streams to private no-backup storage, checks size and checksum,
and checks GGUF magic. Cached bytes are verified again before each inference. No model weights are
bundled and no setup script is run. Cancellation is cooperative at download reads and decode batches;
native model loading itself is not interruptible. Downloads restart rather than resume.

The CPU-only JNI engine uses llama.cpp at commit
`cc08aba60c975b2031df3118d4cc5ecc68ab4833` (MIT), built for arm64-v8a and x86_64.
Its single-turn LFM3 text template is based on upstream `models/templates/LFM3.jinja`;
the context is limited to 4096 tokens and output to 1024 tokens. Native inference has no
network, tool dispatch or shell interface. Only explicitly approved report summaries enter context.
Model weights stay cached after disconnect; prompts and replies remain session-only.
The actual store handoff and native runtime require Android device validation.

## Optional remote connection

The native assistant obtains a selected `kind: "llm"` connection package from Azphalt Store using
the documented `com.hereliesaz.azphalt.action.BROWSE` activity-result contract (host
`com.hereliesaz.rifling`, compatibility 0.1, one package). Select the LFM3-1.7B Uncensored
package. The exact listing ID and deployment are not hard-coded; the selected package must
identify the requested model by name or ID. There is no fallback model, bundled weights,
or automatically configured endpoint.

## Supported deployment

The optional remote integration supports an already deployed, pinned-model, HTTPS
`openai-chat` endpoint declared in the signed Azphalt package. It supports the declared
none/optional/required bearer mode and a declared nonsecret base-URL input. It displays
the package's exact model ID, destination, operator and prompt-handling disclosure before
any request. The selected endpoint runs inference outside Rifling; its actual weights
cannot be independently verified by this client. Sandbox-only packages and
A2A/Moyai-only packages, paid entitlements and unrelated models are rejected. No package
setup script is executed or downloaded model weights run. The selected connection and
prompt credentials remain in memory; selection is required again after process death.

## Evidence and authority

The Send offer submits the typed prompt to the displayed HTTPS destination. Optional
diagnostic context is a separately chosen and displayed summary of the explicitly
exported, checkpointed report, using the same summary as the read-only MCP endpoint.
Nothing is transmitted when preparing the preview. The preview remains the selected
snapshot, not a continuously updated feed. Remove it before sending if it should not
leave the device. Model output is untrusted display text only; no device operations,
tool dispatch, command execution, or automatic capture are attached to it. This is
not a general autonomous agent. Requests are limited to 8192 prompt characters,
8192 preview characters, 1024 requested completion tokens and a 256 KiB response.
HTTPS redirects are disabled. Cancelling discards the response; an already transmitted
prompt cannot be recalled.

## Package verification

The store's result extras are not a trust anchor. Rifling independently reads and
validates the archive, requires all file digests and a valid Ed25519 signature from
the currently pinned flagship store key, and checks manifest type, compatibility,
host scope, exact result ID/version, model selection and protocol. It reads small
connection headers only (2 MiB compressed, 4 MiB expanded, 128 entries). No package
payload is extracted or executed. This is a narrow consumer, not a general Azphalt
host; arbitrary compatibility ranges, other signers/counter-signatures and automatic
key rotation are not supported. A selected connection is session-only.

The reader/verifier in `app/src/main/java/com/hereliesaz/azphalt/azp/Azp.kt` is adapted
from [Azphalt's Kotlin reference](https://github.com/HereLiesAz/azphalt/blob/e26ba312e0265ed3d844048f1e901d3519607078/apps/storefront-cmp/azp/src/main/kotlin/com/hereliesaz/azphalt/azp/Azp.kt).
Changes: tighter header-specific limits, directory/path checks, strict bounded JSON
and Bouncy Castle base64 for older Android APIs. The Apache-2.0 license is retained
in [licenses/azphalt-Apache-2.0.txt](licenses/azphalt-Apache-2.0.txt).
The pinned public key is taken from the same revision's
[worker configuration](https://github.com/HereLiesAz/azphalt/blob/e26ba312e0265ed3d844048f1e901d3519607078/apps/storefront-worker/wrangler.jsonc).
Tests use the public portion of Azphalt's cross-implementation signature vector;
no signing private keys are bundled. Real model deployment and Android store
handoff still require device verification.


## Abliterated local agent model

The local agent accepts only an LFM3-1.7B model asset whose signed package identity or HTTPS source URL explicitly identifies an
`abliterated` or `Heretic` checkpoint. The selected starting candidate is
`mradermacher/LFM3-1.7B-abliterated-i1-GGUF:Q4_K_M`, an importance-matrix quantization derived from
`FrostWolfAI/LFM3-1.7B-abliterated`. The published Q4_K_M file is approximately 1.2 GB. This is a candidate, not a claim of device validation.
The standard LiquidAI instruction-tuned GGUF is rejected for local agent selection.

The agent shares the JNI runtime but uses a separate role-aware multi-turn loop. LFM3 assistant tool calls and tool-role responses are preserved
between turns. User and tool content is escaped at the native prompt boundary; assistant output preserves the documented LFM3 tool-call markup
while special-token injection is neutralized. The Kotlin tool registry and dispatcher remain the authority.


The LFM3 runtime uses temperature 0.1, top-k 50 and repetition penalty 1.1 as recommended by Liquid AI's text-model tool-use guide. Abliterated local assets default to a 4 GiB minimum total RAM requirement; the signed package may raise this threshold.
