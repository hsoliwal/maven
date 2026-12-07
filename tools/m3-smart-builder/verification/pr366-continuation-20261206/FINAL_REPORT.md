# Maven M3 lint-all PR #366 — M3Scale continuation evidence (2026-12-06)

Disposition: HOLD. Draft PR #366 is open, not merged, and is not a full release or complete semantic error-collection implementation.

## Source and scope

Canonical source https://github.com/hsoliwal/maven/pull/366, branch feature/m3-lint-all-source-diagnostics-20261206, base master. Exact pre-ledger head 90a2a4e06e8341c14a74540b81b98f7ba10d0f27. Publishing this evidence advances the commit and must not turn earlier CI into current-head proof.

The opt-in m3:lint-all independently parses Java source files; package and project-relative glob filters select scope; code/severity filters create bounded review-only repair batches, preserving the complete original selected-scope findings.

This pass added per-file SHA256 and bytes to syntax coverage, a deterministic sourceDigestSha256, a pre/post parser source-identity guard, explicit javac -Xmaxerrs/-Xmaxwarns 100000, wired the existing JDK-only verification script and Maven-stub adapter tests, and added a dedicated exact-head real Maven host workflow.

## Observed proof

The separate Synexia candidate ZIP (SHA256 ec7facdd37d89e41cfbf5e5c4b1ab7ccc8f17759293668f290606c2cb65f5d5c) passed its internal SHA256 ledger, selector fixture with 32 assertions, and source witness showing javac default 100 versus expanded 130 and one semantic error. An isolated Java21 JavacTask.parse options program reported all 140 synthetic syntax errors.

These tests do NOT compile the actual Maven plugin PR source. Maven is not installed in the local container; hosted Maven clean install/goal proof remains QUEUED/NOT_RUN until the exact-head job succeeds. Original OpenRewrite execution, Maven full reactor, all eight original analyzers, JNI and ABI parity are also NOT_RUN.

## Owners and doctrine

Original analyzer adapter: tools/m3-analyzer-report-adapter; do not duplicate original Checkstyle, PMD, SpotBugs, CPD, SARIF, Semgrep, ECJ or javac engines.
Locked canon M3Scale v3.0 (SHA256 5ec31d51207bda02d2f1f9a7fcd940f2ae5e1bfc9f0ef9358139fe62b47f393b) requires inventory, documentation, source diff, linter, compiler, tests, runtime, evidence and serial promotion. No LLM can self-certify a patch. No root writes, develop rebase, goal/cache skip or private credentials in public PR.
Donor candidate https://github.com/hsoliwal/com.synexia/pull/20551 remains open/HOLD; no equivalence to Maven source is inferred.

## Outstanding work

Complete exact-head Maven-host testing; qualified OpenRewrite recipe replay; semantic javac/ECJ with effective module DAG and explicit BLOCKED status; original analyzer bridge; test/JNI/ABI evidence; proof-gated per-file LLM repair batches.

Current truth: syntax plane only; completeSemanticAnalysis=false, no all-errors or release claim.
