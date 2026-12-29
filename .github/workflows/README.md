# Repository automation

<!-- central-workflow-outcomes:begin -->
## Workflow outcomes

Latest completed execution across refs. Append `&view=json` to a badge URL for the exact executor, run/attempt and links; `&view=run` opens the archive when available, otherwise native Actions.
Central outcomes and logs live on this repository's `workflow-outcomes` branch: `runs/<run-id>/<attempt>/` (primary) or `runs/1504479950/<run-id>/<attempt>/` (secondary). Local CI logs stay in native Actions.
After cloning a starter, verify the badge URL uses the new repository ID and confirm it in JSON when an outcome exists; sync refreshes inherited badge IDs. [Live progress and log delivery](https://github.com/HereLiesAz/workflows/blob/main/docs/WORKFLOW_OUTCOMES.md#live-progress-subscriptions) are relayed by the Worker without a reporting Actions run.
Central hand-off tracker runs do not count as execution. Reusable workflows are reported by their callers.
A grey unknown badge means no recorded outcome. No logs are stored in this README.

| Workflow | Execution | Outcome |
| --- | --- | --- |
| Android CI | Local | [![Latest outcome](https://workflows.hereliesaz.workers.dev/outcome/1495600748?workflow=.github%2Fworkflows%2Fandroid-ci.yml)](https://workflows.hereliesaz.workers.dev/outcome/1495600748?workflow=.github%2Fworkflows%2Fandroid-ci.yml&view=run) |
| Android GitHub Release | Central | [![Latest outcome](https://workflows.hereliesaz.workers.dev/outcome/1495600748?workflow=.github%2Fworkflows%2Fandroid-github-release.yml)](https://workflows.hereliesaz.workers.dev/outcome/1495600748?workflow=.github%2Fworkflows%2Fandroid-github-release.yml&view=run) |

<!-- central-workflow-outcomes:end -->

## How to read the table

- **Local** means the workflow runs in this repository and the badge reports a real execution (Android CI: clean Frida trace dependency install/compile with byte-for-byte asset verification, JVM tests, debug and fixture builds, instrumentation APK compilation, lint, and an unsigned release-configuration build). The instrumented tests on x86_64 emulators run automatically on every push and pull request.
- **Central** means the workflow is bound to the controller in `HereLiesAz/workflows`: runs here are trackers of work done there, and the real log is on the `workflow-outcomes` branch. The release also runs a post-release APK smoke test (download, SHA-256 check, `apksigner verify`, install and launch on an emulator) defined in `HereLiesAz/workflows`.
- The emulator tests run automatically on every push and pull request, across every supported API level (24, 29, 31, 34, 36). The Frida trace agent is verified as a job step in the same local Android CI workflow, keeping the repository's one-local-CI policy intact. Emulators on the runners are x86_64 only; arm64 devices are not covered by CI.
- The `ci-report` action is pinned to a commit of `HereLiesAz/workflows`; bump it deliberately.
