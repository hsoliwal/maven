# M3 Maven PR #366 — loss-accounted repair focus proof checkpoint

Date (UTC): 2026-12-06T15:45:25Z. Exact source HEAD before this evidence packet: `c1030f0307619e923ec74053bb68752ac82c9e5c`.
Repository: https://github.com/hsoliwal/maven/pull/366, branch `feature/m3-lint-all-source-diagnostics-20261206`. **Draft/HOLD, not merged.**

## Actual implementation

- Opt-in `m3:lint-all` preserves selected-scope whole-source Java syntax findings. The `lintPackages`/`lintIncludes`/`lintExcludes` flags restrict analysis; new `lintFocusPackages`/`lintFocusIncludes`/`lintFocusExcludes` and code/severity/batch-size selectors filter **only the repair projection**, not the base result.
- The repair view has explicit SELECTED, OUTSIDE and UNKNOWN indices. Each original diagnostic index appears in exactly one disposition; no view can present blocked or missing evidence as a zero-error success.
- `packageIdentityKnown` records whether the parsed package name is a valid Java qualified name. A malformed declaration yielding the synthetic `<error>` AST identifier is UNKNOWN, while a true unnamed package remains known.
- Project-relative `lintRoot` is resolved against Maven `project.basedir`, not the shell's CWD.
- Path glob matching is a bounded two-row DP implementation derived from the Apache-2.0 Synexia ScopedRepairView donor (PR #20550); no runtime user-provided regex. Original `*`, `?`, `**` semantics were differentially compared against 12,000 deterministic cases.
- The existing GitHub workflow exercises real Maven install, actual goal and post-collection focus, including malformed source; the original `scripts/verify.sh` and POM verify lifecycle now include all new executable fixtures.

## Independently executed results

Exact code bytes were reconstructed from GitHub, matched against Git blobs, then compiled with **actual** Maven fork `TinyJson`, `Hashes`, `SafeBuildOutput`, Java scope and triage source. Maven plugin API stubs used in the focused goal test are the unchanged source stubs from the Maven repository. Commands executed on OpenJDK21:

```
javac --release 21 -Xlint:all -Werror ... [seven original source classes and focused tests]
java -cp target/exact-jdk io.synexia.maven.smart.AllSourceLintTest
java -cp target/exact-jdk io.synexia.maven.smart.GlobEquivalenceTest
javac --release 21 -Xlint:all -Werror -cp target/exact-jdk ... [actual Maven API stubs and LintAllMojo]
java -cp target/exact-jdk:target/exact-adapter io.synexia.maven.smart.LintAllMojoContractTest
```

All above local stages **PASSED**. `GlobEquivalenceTest` covered **12,000** cases without mismatches. The goal contract observed full-scope diagnostics, one outside-focus error, two UNKNOWN malformed-package errors and a bounded selected error, source hash binding, fail-on-error receipt retention and refusal of untrusted globs. A separate relative-root regression reproduced an error prepatch and passed postpatch.

Logs and source Git/SHA-256 identities are included with this packet. The full source/test body and this report are archived in Google Drive under the existing versioned PR366 folder.

## Not performed / release block

The host does **not** have Maven installed and cannot directly clone GitHub. **No real Maven plugin packaging, original Maven reactor, OpenRewrite execution, JNI/native testing or dependency-aware semantic compiler run occurred locally.** GitHub Actions status must be checked against the exact latest PR commit after this evidence commit; queued/pending workflows are not PASS. `JavacTask.parse` is syntax-only, not exhaustive language or semantic analysis.

No default branch rebase, merge, cache/goal skipping, private credential publication, or LLM-driven source rewrite was authorized.

Locked canon: M3Scale v3.0 SHA-256 `5ec31d51207bda02d2f1f9a7fcd940f2ae5e1bfc9f0ef9358139fe62b47f393b`, order inventory -> documentation -> diff -> linter -> compiler -> tests -> runtime. Source-owned Apache2 donor: `hsoliwal/com.synexia` scoped view research.
