# Start here: M3 and MOP in one page (owner, 2026-12-20)
<!-- MOP-SIMPLE-CORE-PREAMBLE-2026-12-20-1 -->
<!-- MOP-ONE-SCOPE-PER-LLM-PASS-2026-12-20-1 -->
<!-- MOP-STUB-LOG-FILL-2026-12-20-1 -->
<!-- MOP-LOCAL-CHROME-LLM-2026-12-20-1 -->
<!-- MOP-EASE-RECORD-2026-12-20-1 -->

Everything else in this file is detail. **Consolidation is priority #1:** Before new feature work, reconcile and verify existing work in the affected scope against its canonical owner; prioritize fixes that unblock this. Preserve the compatible additive superset, record what is verified or on hold, and keep all existing acceptance gates. The work itself is one loop:
Everything else in this file is detail. **LDD (SYNEXIA-LDD-PROGRESSIVE-SCAFFOLDING-1):** Start from a chat prompt or TODO as a candidate, not an approved contract. Seal the public contract and scope, scaffold top-down (repository → project → module → package → file → class → method; inventory imports and caller/callee edges), and log each down/up review handoff and bounded observed behavior. Atomize and patternize only when behavior, effects and public interfaces are preserved. Fold code and docs upward after independent diff, lint, compile, tests and runtime checks; missing evidence stays NOT_RUN. Keep raw logs and exact source pins; MOP/M3 and CPULLM summaries are navigation only. No stub, summary, unchecked dependency or model output can approve promotion. This applies to repository, nested project and agent guidance without overriding stricter rules. The work itself is one loop:
<!-- MOP-M3-ROLES-AS-NEEDED-20261227 -->
**MOP/M3 design roles, as needed.** For every code change, identify what contract
callers depend on, what shared invariant or lifecycle needs enforcement, and
what concrete behavior must run. Reuse an interface, an abstract base or a
language-native equivalent only when it has that job. Record the roles reused,
added or not needed. Do not generate empty layers, force inheritance onto
helpers or data, or break existing contracts. Verify the selected roles and
behavior with the existing recipe and gates. This also applies when reviewing
existing code: inventory first without writing, keep justified shapes, and use
a source-pinned recipe only for an evidenced gap.
<!-- /MOP-M3-ROLES-AS-NEEDED-20261227 -->

Everything else in this file is detail. The work itself is one loop:

1. **Pick one unit:** a file, package, module, project or recipe, at a pinned revision. One LLM
   pass works on one unit and never edits a file outside it.
2. **Pack it:** the unit's bytes and hashes, its parent's public contract, the rules that apply,
   the gates, and earlier evidence for the same input.
3. **Run one pass:** an existing recipe first, the local Chrome model next, a larger model only for
   what is left. A model answer is only a candidate; the gates decide. New code/refactoring/bugs:
   recipe-scaffold missing call-logging stubs or test-only debug probes: WHAT, HOW, WHY, IN, OUT,
   EFFECTS, COST and EXAMPLES. Driver runs them; reproduce red, drill down to first divergence;
   fill/fix one method or file from logs through a recipe. Unresolved stubs HOLD, never fake success.
4. **Gate it:** a gate that did not run, for any reason (not configured, skipped, no runner), has
   the result NOT_RUN: never FAIL, never PASS. Other results are PASS or FAIL. Run diff, lint,
   compile, tests, runtime, in that order, never failing fast (Maven `-fae`).
5. **Record it:** if this input and pass were already recorded, reuse that result instead of
   rerunning; otherwise keep the new one. Summarize a log cheapest first: compiler codes first,
   then CAESAR goal classes, regex rules, Luhn ranking, and a model last.
6. **Widen** to the parent unit only when every child passed.

Recipes do two things to the code they read: they atomize it and patternize it. The same hand edit
in more than two units becomes a recipe. A recipe bug is fixed in the recipe, with a JUnit that
fails before the fix and passes after; the fixed recipe then runs on every copy of the bug, and a
second run on its own output changes nothing.
Agents: one session commits; each helper prepares one unit's candidate and never commits. Model
sessions and worker threads come from the measured CPU, RAM, GPU and VRAM, never a fixed number.
Kept easy on purpose: each way M3 was made easy for LLMs is recorded with its reason. Add to it;
never remove without the owner's dated decision. This page stays first and under 40 lines.

Full rules: owner invariants SYNEXIA-MOP-SIMPLE-CORE-1, SYNEXIA-MOP-ONE-SCOPE-PER-LLM-PASS-1,
SYNEXIA-MOP-STUB-LOG-FILL-1 and SYNEXIA-MOP-LOCAL-CHROME-LLM-1, kept with `tools/mop/mop.py` in the
owner's private Synexia workspace. This repository's own rules, licences and history stay in force;
never rebase or force-push the default branch; licensing is the owner's call. Policy record only:
not evidence that any code here has been processed or verified.

## Fix bugs from the log (owner, 2026-12-25)
<!-- MOP-LOG-FIRST-FIX-2026-12-25-1 -->
Bugs are fixed with the same drill-down logging that scaffolds new code. Reproduce the failure
(red) on the pinned revision in a scratch copy. Add test-only debug probes, log lines at the failing
unit's boundaries: entry, exit, each branch, each input and output, each dependency call. Rerun
only the failing case and summarize its log cheapest first. Fix at the first divergence, the first
logged line that breaks the contract: in the owning recipe or unit, entering the source only
through a recipe, with a test that fails before the fix and passes after. Keep the log and its
summary as evidence; remove the debug-only lines before review. A log line never changes behavior.
Unresolved stubs HOLD, never fake success. Full rule: owner invariant SYNEXIA-LDD-1,
sections 11 and 12, kept with the invariants above.

<!--
Licensed to the Apache Software Foundation (ASF) under one
or more contributor license agreements.  See the NOTICE file
distributed with this work for additional information
regarding copyright ownership.  The ASF licenses this file
to you under the Apache License, Version 2.0 (the
"License"); you may not use this file except in compliance
with the License.  You may obtain a copy of the License at

  http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing,
software distributed under the License is distributed on an
"AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
KIND, either express or implied.  See the License for the
specific language governing permissions and limitations
under the License.
-->

# Agent Guide for maven

## Apache Maven core

- Discuss public API (`api/`), user-visible behavior and dependency graph or resolution order changes first on the issue or [dev list](https://maven.apache.org/mailing-lists.html).
- Target `master`. Request applicable `maven-4.0.x` backports in the PR. Maven 3 development targets `maven-3.10.x`. Reserve `maven-3.9.x` for security fixes and migration compatibility.
- Use the first shipping release for `@since`. Name new tests under `its/core-it-suite` after the issue (`MavenITgh<N>...`).
- Iterate with `mvn verify -pl impl/maven-core -am -Dtest=ClassName -Dsurefire.failIfNoSpecifiedTests=false`.
- Before opening the PR run `mvn -P run-its clean install -Dmaven.repo.local=<new empty directory>` once. ITs need installed artifacts and a fresh repository. Report JDK and IT results.

Follow [CONTRIBUTING.md](CONTRIBUTING.md). Keep one concern per PR and show failing then passing regression tests.


## Priority 0 — universal additive superset, full-history merge and last-checked rule (2026-11-18)

Preserve the **backward-compatible optimized superset** of all applicable accepted upstream/fork capabilities, source/binary/public APIs, behavior, fixes, platform/runtime contracts and previous qualified optimizations. Compare candidate algorithms and branches on differential correctness, worst-case complexity, CPU/heap/native cost, scalability and maintainability; choose the best **proven** implementation, allowing compatible additive API extensions but no silent removal. Before merge, inspect the earliest reachable ancestors across every relevant branch/tag, old merged/closed/reverted PR, merge base and both merge parents, to identify bad commits, lost code, removed APIs and lost optimizations; never rebase `develop`. Persist last-checked date, precise ref/head SHA, scope, oldest ancestor checked, last verified SHA, branch/PR coverage, loss findings and PENDING/PARTIAL/VERIFIED/HOLD in the canonical Synexia checkpoint register. An observed HEAD is **not** an exhaustive history audit. First-party separable new work prefers Apache-2.0; preserve original upstream and derivative license/NOTICE obligations. LLM atomization/patternization does not by itself change copyright or code licensing. Source-changing work follows canonical Synexia Maven/OpenRewrite recipe/historical-proof gates; public product forks remain clean postimage-only receivers. Policy and initial explicitly **PENDING** repository inventory: [Synexia PR #18764](https://github.com/hsoliwal/com.synexia/pull/18764).


This file is read by automated agents (security scanners, code
analyzers, AI assistants) operating on this repository.

## Security

Report vulnerabilities privately via [SECURITY.md](SECURITY.md). Before reporting scan findings, read it and the linked threat model.

Security model: [SECURITY.md](./SECURITY.md)

Agents that scan this repository should consult `SECURITY.md` and the
threat model it links before reporting issues.


## Superset merge and history-audit rule (2026-11-18)

Read [.github/MERGE_RULE.md](.github/MERGE_RULE.md) before changing an existing implementation or integrating any branch or PR.
Preserve the supported additive API/behavior superset and select implementations by correctness, predictability, measured performance, then elegance.
Audit all reachable history back to every root, all branches/tags and all PR states for lost code or regressions; preserve append-only history.
Record actual UTC coverage and remaining work in [.github/HISTORY_AUDIT.tsv](.github/HISTORY_AUDIT.tsv); policy installation is not a completed source-history audit.
Prefer verified Apache-2.0 sources and independent implementations while preserving all existing third-party rights; LLM rewriting does not remove license obligations.
Detailed private recipe/proof records remain in canonical Synexia; the compact local policy and checkpoint make the rule discoverable here.
<!-- MERGE-SUPERSET-HISTORY-20261118-2 -->

## MOP SDK cross-repository agent read gate (2026-11-18)
<!-- MOP-AGENT-2026-11-18-1 -->
Before any source analysis, refactor, PR, merge, licensing decision, or history checkpoint, also read [AGENT.md](AGENT.md). It governs bidirectional atomization/patternization, documented contract-sealed atoms, additive best-of-best API supersets, complete available-history loss checks, dated last-verified proof, Apache-2.0 eligibility and upstream rights. Existing stronger project-specific and locked-canon constraints remain in force. Installation of this pointer does not establish that a source or historical audit has run.

## Owner directive: best-of-best additive convergence and full-history checkpoint (2026-11-18)

Inspect all accessible Git history to its roots, all branches/tags and paginated open/closed/merged/rejected PRs with their head/merge refs before replacing code. Compare actual pre/post source and public API/behavior/test inventories; a merged PR/ancestry alone is not proof of surviving functionality. Identify and recover lost verified optimizations, API extensions and tests via the canonical Synexia Maven/OpenRewrite recipe, not destructive rebase.

Converge the strongest compatible correct algorithms into an additive superset; retain original type identity, source/binary/reflection/serialization contracts, native/resource guarantees, regressions and build/test gates. Reusable recipes and evidence belong to `hsoliwal/com.synexia`; this repository receives only appropriate product code and tests.

Prefer Apache-2.0 for separately original and legally eligible new work; retain all upstream GPL/EPL/Apache/LLVM exception or other per-file licensing and NOTICE as applicable. A new, independently expressed implementation of an abstract algorithm may be used when permitted; LLM paraphrase cannot erase another author's code copyright or patent rights.

Write exact last-check date, repo/default SHA, root/ref/PR coverage, delivered-source loss findings and test status to `hsoliwal/com.synexia/docs/M3-SCALE/invariants/SYNEXIA-HISTORY-REVIEW-LAST-CHECKED.tsv`. Until complete, mark PARTIAL; do not claim full-history audit from a sampled head.

## MOP SDK — source-bound atoms and known/unknown algorithm registry (2026-11-18)

Read the [canonical Synexia MOP SDK invariant](https://github.com/hsoliwal/com.synexia/blob/develop/docs/M3-SCALE/invariants/SYNEXIA-MOP-SDK-BIDIRECTIONAL-LATTICE-1.md) and existing universal API atom/pattern policy before source changes. Decompose from repository -> project/module -> package -> file -> declarations -> meaningful behavioral atoms, sealing public API/ABI, state, effects, order, concurrency, native and resource contracts. Match `KNOWN_ALGORITHM`/`KNOWN_PATTERN` only to versioned, role- and applicability-qualified catalogue entries with recorded evidence. Otherwise preserve the original and create source-bound machine-readable `UNKNOWN_ALGORITHM`, `UNKNOWN_PATTERN` or `UNPROVEN_MATCH` residue with atom/owner identity, dependency/effect context, provenance, and verification status; link valid documentation or existing supported annotations, never invent noncompiling markers. Recompose and verify only the affected dependency closure upward; independent file preparation may be parallel, canonical mutation and proof remain serial. Preserve the strongest demonstrated **compatible additive API superset** after full available ancestry/branch/PR audit, and preserve inherited licenses and notices. Code/proof/recipe owners stay in Synexia, receiving products accept only source-sealed qualified postimages. This text does **not** certify a full-history scan, OpenRewrite run, compilation, tests or runtime.

<!-- m3scale-mop-lock:begin -->
## M3Scale protocol for Machine-Oriented Programming

M3Scale is the scaffolding protocol for Machine-Oriented Programming. FLLDCIM is how the machine moves through it. Apply this protocol to source transformations in this repository.

1. Inventory the project, module, package, file and code element. Identify the observable contract before editing. Extract cohesive private atoms where the caller can compose them while preserving results, effects, evaluation order, exceptions and resource ownership.
2. Prepare independent files in parallel from a sealed baseline. Apply passes serially within each file. Give each pass a bound and record its fixed point, refusal or remaining obligation.
3. Resolve dependencies and affected consumers, including same-package calls and relevant runtime bindings. Use normalized logic hashes, structural hashes and SimHash to nominate reuse. Record pattern roles and the evidence for substitution.
4. Before accepting the combined edits, check each consumer assumption against its provider’s declared guarantees. Bind the combined verification result to the exact source revisions and dependency context. Hold changes with stale or incomplete evidence. Use the repository’s existing review and verification gates for publication.

Policy ID `SYNEXIA-MOP-SDK-CORE-INVARIANTS-1`. Canonical clause SHA-256 `9e649643fd9672b47f0536c4df4394f7bf4b25cce39c4513ae2f439527e80a73` at Synexia revision `43223a4d8673a6c9325de94c28685ee19d27f562`. This local instruction records adoption. Verification of a particular transformation requires its own evidence.
<!-- m3scale-mop-lock:end -->


<!-- MOP-RDE-1 -->
## MOP-RDE-1 · Recursive design and verification

For each work item, including repairs, proposals, documentation and tests, apply these four steps at the smallest affected scope. Keep the record proportional to the change.

1. Discover the requirement, actor, nouns, verbs, constraints, source revision, open questions and acceptance conditions.
2. Structure the high-level design. Identify owners, services, interfaces, trust boundaries and affected callers.
3. Realize the detailed design. Check existing libraries, donors and recipes before adding code. Record the selected stack, middleware, algorithm, provenance, license and compatibility gaps. Preserve existing contracts.
4. Validate with positive and negative cases. Trace intent down to the changed unit and evidence back to its consumers. Record diff, lint, compile, tests and runtime results separately. Distinguish PASS, FAIL, HOLD, NOT_RUN and NOT_COVERED. Treat summaries and model suggestions as candidates.

Turn each unresolved, contradicted or withdrawn FAQ into a source-linked requirement for the next pass. Recheck affected dependents until no new questions arise. A stable list can still have open work. Respect stricter local rules, privacy, licensing and approval requirements. This guidance grants no access or release authority.
<!-- /MOP-RDE-1 -->

## Priority 0 — M3Scale / Machine-Oriented Programming code-entry invariant (owner-locked 2026-12-06)

Every change that enters this repository follows owner invariant **SYNEXIA-OWNER-LOCK-M3SCALE-MOP-1**, kept in the private Synexia convergence workspace. M3Scale is the scaffolding protocol for Machine-Oriented Programming, and FLLDCIM is how the machine moves through it.

- **Downward:** project → module → package → file → code element. Extract cohesive behavior into private atoms so each upstream method reads as a composition of private and public atoms, and keep its contract unchanged. Cohesion matters more than line count.
- **Across:** independent files may be transformed in parallel. The unit of independence is the **sealed contract**: API/ABI, behavior, exceptions, state, ordering, concurrency, serialization and resources. A change that crosses it is widened to the parent and verified there.
- **Upward:** rebuild dependencies from imports, then resolved symbols, then runtime evidence. Exact, normalized-logic, structural and SimHash fingerprints nominate reuse candidates. They never prove equivalence.
- **Code becomes protocol:** an admitted atom states what it requires, guarantees and can affect, and what evidence makes substitution safe. Unrecognized structure is recorded as typed residue, never guessed.
- **Parallel candidates, serial truth:** workers produce candidates and proofs. Only verified changes advance shared state, through serial admission and merge commits. No model or agent certifies its own output.
- **Verification order:** diff → linter → compile → tests → runtime. Results are recorded literally as PASS, FAIL, HOLD or NOT_RUN.
- **History decides:** inventory history and every PR state before changing an owner, preserve the additive superset, and restore lost code from exact history.

Existing license, provenance, custody and repository-specific rules stay in force. This pointer is a policy record, not evidence that any code has already been transformed or verified.

<!-- BEGIN SYNEXIA-LDD-INVARIANT-1 -->
## Owner invariant — LDD: Log-Driven Scaffolding Development (2026-12-24)

LDD is mandatory for new development, repair, atomization and patternization, in addition to existing M3/MOP, recipe-first, consolidation-first and acceptance rules. It applies to human and agent work. A chat prompt, TODO, issue or accepted FAQ is a work input, not evidence of an implemented contract.

1. **Establish the truth first.** Pin the source revision, prompt/TODO identity, scope, existing tests, contracts, callers/callees and known gaps. Document the business intent, interface, inputs/outputs, exceptions, effects, state/lifetime, cost and examples; mark unknowns, conflicts and assumptions explicitly. No invented behavior or automatic promotion of model output.
2. **Drill down progressively:** repository → project → module → package → file → class → function/method → imports, dependencies and atoms. Record each scope's owner, parent, requirements and source evidence. Resolve imports, symbol bindings, call boundaries and dependencies with the compiler/AST/LST, not text guesses. Scaffold from the top down in an isolated candidate/fixture; each unresolved body remains a conspicuous failing stub, never a fake successful production implementation.
3. **Log at each boundary, down and up.** All new scaffolds and changed method boundaries require structured entry/exit/failure evidence with stable scope/call/parent IDs, source revision, phase and outcome. Use the project's logging/tracing facility, bounded diagnostics and redaction; never log raw secrets, personal data or arbitrary argument/result payloads. Instrumentation must preserve semantics, performance budgets, exceptions, ordering and lifetime; no logging-induced behavior changes. Logs establish observed facts only; missing observations are UNKNOWN, not proof of correctness or absence.
4. **Make each unit self-sufficient within its contract:** document caller/callee obligations, inputs, outputs, pre/postconditions, effects, errors, dependency ownership, concurrency and examples; atomize cohesive internal logic and patternize repeated structures through qualified, reusable recipes. Preserve external signatures, public contract and behavior unless separately approved. Tests for reusable recipes and retained counterexamples are mandatory; no unresolved stubs in delivered production paths.
5. **Drill up and reconcile:** atom/method → class/file → package → module → project → repository (and consuming repositories). Keep linked documentation synchronized in both directions. Verify caller/callee and dependency closure and run diff, lint, compile, regression tests and runtime gates as applicable. Record PASS/FAIL/NOT_RUN independently; do not report an unrun gate as pass. No widening or promotion while a required child gate fails or is unrun; retain all failures and residuals.
6. **CPU-first evidence and refinement:** use the existing MOP/M3 orchestration, build-log signals and CPULLM extractive/hierarchical/Luhn summarizers where available, pinned to input/tool revisions. Keep byte/hash-indexed sources, diagnostics, coverage/residuals and append-only receipts. Summary and LLM results are candidates, never acceptance evidence on their own. Reuse exact-input receipts, refine recipes/tools from verified failures, and require deterministic replay/idempotence where applicable.
7. **Delivery:** keep scoped, additive changes and preserve existing instruction files and contracts. No force-push, rebase or squash of protected append-only development history. Reconcile with the canonical owner before publishing reusable recipes/tools; product repositories receive qualified outputs, not unverified donor code. If shared tools or gates are unavailable, record the limitation and keep work unqualified.

This invariant governs implementation and documentation; it does not supersede stricter safety, privacy, licensing, repository-specific constraints or required approval gates.
**LDD debugging and regression loop (2026-12-25).** Apply the same FLLDCIM/MOP/M3 traversal to bugs, enhancements, documentation, proposals, SDK glue and the development tools themselves. Begin with a pinned reproducible observation or a typed unresolved requirement. Record the expected outcome, actual outcome and failure fingerprint. Use the existing logger, debugger, test harness or build-log owner to place bounded, redacted diagnostic probes at the project, module, file, method and relevant atom boundaries. Follow actual callers, callees and dependencies and refine the smallest scope that distinguishes the same failure from success. Keep working behavior intact; stubs are only for missing behavior or isolated test doubles, and a reached unfinished stub fails explicitly. Retain the original failure and trace, compare the recipe-emitted candidate against the same stimulus and acceptance oracle, then re-run affected behavior, caller closure and parent gates bottom-up. Use existing MOP/M3 deterministic tools and extractive or hierarchical CPULLM summaries before sending typed residuals to a model. Debug text, assertions and summaries are observations, not independent verification. Preserve append-only receipts and counterexamples, record unobserved paths and unrun gates, and deposit authorized evidence in canonical Synexia, GitHub and Drive. Every nested agent instruction inherits this rule; repository-local stricter rules still apply.

**FAQ-Driven Development (M3-FAQDD).** Carry each work question as a stable, source-bound FAQ requirement with its answer or explicit unknown, observable acceptance and counterexamples, owning scope, dependencies, current test and evidence references. Reconcile the FAQ and documentation with execution facts from the same LDD traversal. Independent acceptance evidence is required at every affected boundary.


<!-- SYNEXIA-LDD-DEBUG-CONSOLIDATION-20261225 -->
**Consolidation-first debug and repair (2026-12-25; SYNEXIA-LDD-1).** Applies to every project and module, including bugs, docs, requirements, proposals, tests and process changes. Before new work, reconcile the local source, history, tests, recipes and catalogues; reuse/configure/bridge the qualified owner first. Fork or build only for a documented gap with compatibility and license checks. Scaffold only missing behavior; a reached stub stays unimplemented and blocks the affected callers and ancestor scopes, not unrelated passing scopes. Use the project's existing tracing/test facilities to capture a bounded, redacted, source-pinned observation at the first failing boundary. A log localizes the problem; an independent red/green test verifies the fix. Preserve local gates and contracts, replan if source or relevant dependency edges drift, and remove debug-only instrumentation before admission. Prefer an existing small Maven goal where applicable. Use deterministic M3/MOP CPU extraction/summarization first; use bounded CpuLLM only for typed residue. Deposit only permitted evidence; a policy update does not establish execution or release qualification.
<!-- END SYNEXIA-LDD-INVARIANT-1 -->


<!-- M3-DCD-LDD-1:2026-12-26 -->
## M3-DCD-LDD-1: donor-first, debug-log-driven scaffolding — all modules
For any bug, doc, enhancement, proposal, test or refactor, compare pinned qualified implementations, forks, recipes, licenses and contracts before inventing. Prefer reuse > composition > bridge > adaptation > fork > typed residue implementation. M3/MOP, FAQDD, SYNEXIA-LDD, knowledge compiler, deterministic CPU-first parsing/dedup and Luhn/Sumy; bounded untrusted CpuLLM only for unresolved typed gaps. Drill project>module>package>class>method>imports/caller/callee; scaffold typed WHAT/HOW/WHY/IN/OUT/EFFECTS/COST/EXAMPLES stubs, safe structured correlation-bound debug statements and trace comparison to find first divergence. Redact secrets, avoid production log bloat; logs are evidence not semantic authority. Preserve behavior, upstream licensing and stricter nested rules. Bottom-up independent diff/lint/compile/test/runtime/privacy/license gates; NOT_RUN!=PASS. Maven-first, OpenAPI-first only for established HTTP. Improve recipes themselves, commit permitted source/fixtures/redacted evidence to GitHub and mirror to Drive; no archives or unverified claims.
<!-- /M3-DCD-LDD-1:2026-12-26 -->

<!-- SYNEXIA-LDD-2026-12-24:BEGIN -->
## Mandatory LDD — Log-Driven Scaffolding Development

Applies to every task, repository, project and agent, including a natural-language chat prompt or TODO. Reconcile existing work and pin the contract, source, task and applicable rules first. LDD extends the existing M3/MOP stub-log-fill invariant (SYNEXIA-MOP-STUB-LOG-FILL-1); it does not replace existing laws.

- **Drill down:** repository → project → module → package → file → class → function/method → resolved imports, symbols and caller/callee contracts. Scaffold progressively and add structured entry/exit/error/effect evidence and documentation at each level, without changing existing signatures or behavior. Atomize and patternize through tested recipes. A new unimplemented stub must fail explicitly; never return fabricated success.
- **Drill up:** verify the leaf and its real callers/callees, then reconcile file → package → module → project → repository and cross-repository consumers. Update documentation and traceable summaries at every boundary. Never widen or promote over failed, missing, stale or untested required evidence.
- Each method packet is self-sufficient: identity, WHAT/HOW/WHY/IN/OUT/EFFECTS/COST/EXAMPLES, contract, resolved dependencies, caller assumptions, behavioral evidence, gate requirements and unknowns; one bounded unit per pass. Reuse MOP/M3 CPU-first tools (BLLSE, CAESAR, lexical/AST signals, regex and CPULLM/Luhn summarizers); local model for typed residue only.
- Logs are observations, not proof. Preserve original evidence and source hashes; use digests/redaction, bounded capture and test-only scaffolding; never ship instrumentation or stubs in product postimages. Model outputs remain candidates; promote through tested recipe fixed point and independent diff → lint → compile → tests → runtime gates, with NOT_RUN distinct from PASS and FAIL.
- Retain append-only source-pinned receipts, counterexamples and reviewed improvements to the process. Preserve repository-specific rules, licensing, ownership, single-writer leases, NRD and product/convergence boundaries. No history rewrite. Policy presence does not certify execution.

Canonical owner: Synexia, SYNEXIA-MOP-STUB-LOG-FILL-1, LDD extension dated 2026-12-24. This portable rule is binding even when private canonical files are inaccessible.
<!-- SYNEXIA-LDD-2026-12-24:END -->
