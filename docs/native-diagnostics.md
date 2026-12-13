# Native process diagnostics

The native home screen offers an explicit local recording for installed debug builds that the operator is authorized to test. Choose a target, record, exercise the target, stop and export a JSON document. The package inventory and process-name query reuse the existing package manager.

Each sample contains elapsed monotonic milliseconds and an observation (`RUNNING`, `NOT_OBSERVED`, or `UNAVAILABLE`). Exact package names and private colon-suffixed process names count as observed. A missing or failed query is not evidence that the application stopped. A process name is not proof of foreground use, successful testing, or task completion. Short-lived processes between samples may be missed.

The recorder holds at most 600 samples in the activity ViewModel, at roughly one-second intervals. It survives configuration changes, but Android may terminate the app in the background; recordings are not durable until exported. Export uses Android's document picker. No app payloads, credentials, memory, private files, network traffic, or reporting requests are collected or sent. A new recording cannot replace the previous session until export succeeds.

## Conveyance

The [manifesto](https://github.com/HereLiesAz/Conveyance) is the design authority. The new section uses the published [Convey](https://github.com/HereLiesAz/convey) 0.8.11 components within ConveySystem. Recording retains one offer through invitation, progress, interruption and result; selection uses a resolvable gate, and export reports its own result. No new Material action controls, confirmation dialogs, or separate spinners are introduced. The dependency requires Android compile SDK 37; target SDK is unchanged.

Existing service controls, server routes and upstream web assets are unchanged. Full-screen Conveyance conversion, runtime employment/accessibility auditing, Frida compatibility, foreground service persistence and Android integration tests remain outstanding.
