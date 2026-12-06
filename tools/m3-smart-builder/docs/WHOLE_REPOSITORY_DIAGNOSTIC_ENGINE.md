<!-- SPDX-License-Identifier: Apache-2.0 -->
# M3 Smart Maven: whole-repository diagnostic graph and repair planner

Status: design contract plus a deliberately narrow first implementation.
The implementation currently produces independent Java parser diagnostics and
review-only package+code repair batches. **Do not describe semantic, native,
security, test or whole-build coverage as implemented**.

## Objective

Maximize distinct, actionable defects discovered per Maven invocation and
verified repairs per LLM iteration, without weakening the original build or
public API/ABI contracts. An early failure must not suppress independent
diagnostic work; a blocked semantic check must never be reported as clean.

**Principle: collect broadly -> attribute with provenance -> patternize ->
propose bounded recipe batches -> test -> promote only with proof.**

## Four distinct diagnostic planes

1. **Syntax**: enumerate eligible sources regardless of Maven module build
   status. Parse independently per source in bounded parallel workers; classify
   syntax, language level and lexical problems. Output per-file coverage.
2. **Compiler semantics**: derive the effective module DAG, toolchain, module
   path, processor path and source/test roots from Maven's resolved projects.
   In separate scratch destinations, compile each module with javac/ECJ and
   record its full command provenance, exit status, diagnostics and blockers.
   Continue across independent modules; dependent modules whose classpath is
   unresolved emit BLOCKED_BY_DEPENDENCY, not a fabricated zero error count.
   Re-run blocked nodes after root causes are repaired.
3. **External analyzers**: accept original Checkstyle, PMD, SpotBugs, CPD,
   Semgrep, SARIF, ECJ and javac receipts through the existing
   m3-analyzer-report-adapter. Preserve original producer, version, ruleset,
   invocation, source identity, COMPLETED/PARTIAL/FAILED and coverage.
   Do not duplicate their parsers or infer producer execution from a file.
4. **Dynamic/native/contract**: collect JUnit/Surefire/Failsafe failures,
   JNI header and linkage errors, C/C++/Clang diagnostics, API/ABI regressions,
   behavior-parity results and benchmark regressions. A test that did not run
   is NOT_RUN; build failure is not equivalent to tests passing.

Maven still owns the ordinary lifecycle and is authoritative for build success.
A separate diagnostic pass may continue independent work but may not turn a
failure into a successful build.

## Hierarchical selectors (desired DSL, NOT all implemented)

| Dimension | Example | Semantics |
| --- | --- | --- |
| Repository/module | module:M3String | Select the declared Maven module identity |
| Maven DAG | depends-on:M3String, reverse-depends-on:M3String | Include dependencies or downstream consumers for impact |
| Source set | source:main, source:test, source:generated | Select actual resolved roots; generated files require a dedicated policy |
| Package | package:com.synexia.index.** | Declared Java package tree, not filesystem inference |
| File | file:**/src/main/java/**/*.java | Wildcards, bounded and path-rooted |
| Symbol | symbol:com.synexia.M3String#substring | Resolved class/member (requires compiler attribution) |
| AST/operator | atom:INDEX_MASK, operator:FILTER, kind:METHOD | Match attributed structural patterns, with evidence source and ambiguity |
| Diagnostic rule | rule:compiler.err.*, rule:spotbugs.* | Select normalized original analyzer rules |
| Severity/status | severity:ERROR, status:BLOCKED | Find actionable failures and missing evidence |
| Change impact | changed-since:baseSha, related-to:atomId | Content-digest-bound graph neighborhood |
| Repair risk | risk:local, contract:unchanged | Planning policy, never proof |
| Test scope | tests:failed, tests:affected | Use actual test and dependency evidence |

Current v2 scope selectors: m3.smart.lintPackages, lintIncludes, lintExcludes
and lintRoot. Current triage view selectors: lintCodePatterns, lintSeverities,
lintBatchSize. Future selectors must be implemented on canonical AST/project
metadata; regex on raw source strings is not a substitute for typed matching.

Set operations should allow union inside a dimension, intersection across
dimensions, explicit subtraction, dependency-closure operators and a finite
budget. Reject ambiguous queries and record requested vs completed coverage.

## One-run diagnostic bundle

Plan eventual immutable artifacts under target/m3-smart:

- syntax.json: full syntax diagnostics and source coverage, never filtered away.
- semantic.json: per-module status, effective toolchain, origin and blockers.
- analyzer-normalized.tsv: existing adapter's findings with source attestation.
- tests.json: actual test discovery/execution/skip/failure evidence.
- failure-graph.json: inferred edges labelled PROVEN, HEURISTIC or UNKNOWN;
  no invented root causes, including cascades from a missing dependency.
- triage.json: deterministic groups and source-report hashes, with index
  references to full findings and bounded LLM context subsets.
- verification.json: initial source hashes, recipe hashes, per-atom contracts,
  exact test commands, postimage hashes and replay outcome.

The v2 syntax implementation currently writes lint-all.json and
lint-all-triage.json, not the full bundle above.

Every producer records status COMPLETE, PARTIAL, FAILED, BLOCKED, or NOT_RUN.
Even COMPLETE means the named producer ran over its declared scope, not that
all possible program defects have been found. Source changes during collection
must invalidate the input receipt. Source identity must be SHA-256-bound, not
timestamps alone.

## Candidate failure graph and batching algorithm

1. Identify each distinct original finding by producer+version, rule, source
   digest, path, syntactic coordinates and message normalization.
2. Preserve every original finding. Group identical compiler codes/package
   neighborhoods as **co-occurrence hints**, never as proof of same root cause.
3. Infer candidate upstream blockers using resolved symbol references, Maven
   project dependencies, processor availability and error families; record
   evidence and uncertainty. Prioritize failures whose correction may unblock
   more nodes.
4. Partition into bounded file/atom-level work packages with token, diagnostic,
   execution-time and contract-risk budgets. Preserve DAG order for promotions:
   per-file work may be parallel; integration is serial and proof-gated.
5. For each batch, nominate only existing licensed/provenanced M3/OpenRewrite
   recipes. Generate/change a recipe and its fixtures if none qualifies.
   Do not replace manual contract judgments with LLM suggestions.
6. Run recipe dryRun, source/ABI/API parity and differential tests, then a
   staged recipe run, compilation, native linkage where applicable, and
   idempotent replay. Fail closed if evidence is missing.
7. Re-scan newly unblocked modules; produce baseline versus postimage deltas.
   Count FIXED only when the original finding is absent under comparable
   completed coverage, no regression is introduced and required gates pass.

**Never automatically run model-returned shell commands.** LLMs receive a
sanitized bounded context slice and emit only review candidates.

## Performance and evidence constraints

- Cache parsed per-file ASTs and diagnostic receipts by content, source-path
  identity, javac/JDK version, flags, effective classpath, processor path and
  analyzer version/ruleset. Reuse existing MIndexDB contracts; do not add a
  parallel cache backend.
- For compiler-semantic, generated-code and cross-module analyses, a source-only
  hash is insufficient: include transitive dependencies and toolchain inputs.
- Parallelize independent scanning/analysis, not higher-level promotion or
  provenance ledger commits. Bounded worker count, memory, files, diagnostics,
  graph edges and output size must fail explicitly on overflow.
- Keep a human-readable short summary, a complete report, and focused query
  slices. Never optimize for small LLM output by silently dropping findings.
- Distinguish intentional suppressions/baselines from an analyzer not executed.
  Allow time-bounded suppressions with provenance, not blanket 'ignore all'.
- When a fixed issue is replayed, compare diagnostic identities and coverage,
  including differences caused by compiler, rule-set or toolchain versions.

## Staged acceptance

A. **Implemented in draft PR 366**: independent Java parser scan, package/path
filters, compiler-code grouped full syntax report, review-only bounded triage,
safe receipt allowlisting and executable fixtures.

B. **Next**: real Maven-host plugin packaging/goal tests, safe output checks,
then AST selectors for class/method/annotation with contract tests.

C. **Then**: actual Maven reactor graph + javac/ECJ compilation with isolation
and blocked-node statuses, analyzer adapter binding, SARIF/index projection.

D. **Then**: LLM repair planner integrated with qualified OpenRewrite recipes
and observable behavior tests, MIndexDB incremental caching, JNI/native and
downstream contract checks.

No stage may be called verified until a real host has produced its receipts.
