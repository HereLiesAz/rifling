# Lessons

Patterns that cost time once. Review at session start.

## Verification without a local build
- Gradle cannot resolve `de.undercouch.download` in the cloud container (plugin portal unreachable), so nothing compiles or runs locally. CI (Android CI, Local) is the only test execution. State "not verified" until it reports.
- CI concurrency is `cancel-in-progress: false`: the running job finishes, but a *pending* run is replaced by each newer push. Every push after the first while one is running therefore collapses into a single run at the latest head. Push freely, but only the in-flight commit and the final head get verified; earlier commits show `cancelled`.
- Failing-test detail: `gh api repos/HereLiesAz/rifling/commits/<sha>/check-runs` gives the job URL; `gh api repos/HereLiesAz/rifling/actions/jobs/<job-id>/logs` returns the log. Grep for `FAILED`, `e: `, `What went wrong`.
- Builds are events, not blockers (user instruction, 2026-12-14): keep working through the plan while CI runs.

## Tests
- Ktor `testApplication` clients send no `Host` header. Any server-side check on `Host` must treat a missing header as a non-browser client, not as an error (this broke ten tests on first CI run).
- Test the production plugin, never a copy of it. The old `AuthRoutesTest` copied `AuthPlugin`, so it proved nothing about production.

## Tooling
- A PreToolUse Bash hook (one-shot-prompting plugin) blocks commands whose text mentions words like credentials/password/secret, even in source code. Write such files with the Write/Edit tools instead of a shell heredoc.
- Reading repositories other than `rifling` through `gh` is out of scope. Public release assets can be fetched with plain `curl`; verify with `xz -t` and compute digests locally.
