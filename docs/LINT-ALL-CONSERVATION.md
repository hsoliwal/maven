<!--
Licensed to the Apache Software Foundation (ASF) under one
or more contributor license agreements. See the NOTICE file
distributed with this work for additional information
regarding copyright ownership. The ASF licenses this file
to you under the Apache License, Version 2.0 (the
"License"); you may not use this file except in compliance
with the License. You may obtain a copy of the License at

  http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing,
software distributed under the License is distributed on an
"AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
KIND, either express or implied. See the License for the
specific language governing permissions and limitations
under the License.
-->
# Maven native lint-all: report conservation and fail-closed evidence (HOLD)

This document is for the candidate correction to the native `mvn --lint-all`
report reader, originally merged with Maven [PR #367](https://github.com/hsoliwal/maven/pull/367).
It complements the draft independent syntax-and-repair-focus `m3:lint-all`
([PR #366](https://github.com/hsoliwal/maven/pull/366)); it does not replace that
plugin or the canonical analyzer report adapter.

## Original-source witness and candidate provenance

- Original merged `LintAllReport.java` Git blob: `02bd4f077a85243bef20de7b4a15dfd349704425`.
  Source SHA-256: `eb801cd776d793d0a66ea4a6f442f88a10693d992369ae5a2145748abbed2941`.
- Candidate source from Synexia [PR #20579](https://github.com/hsoliwal/com.synexia/pull/20579),
  unmerged research, Git blob `653e9d3486372130350928de47c9b05318f09105`.
- Apache-2.0 license and donor attribution preserved. The exact original and
  expected source bytes are checked into `tools/code-recipes/src/test/resources/org/apache/maven/recipes/lintall/`.
- OpenRewrite composite:
  `org.apache.maven.recipes.RepairLintAllReportConservation20261207` with 28
  ordered, file-scoped, case-sensitive textual atoms. A separate SHA-256
  preimage-bound mechanical replay is retained in
  `tools/code-recipes/src/test/scripts/lint_all_report_conservation_source_sealed_20261207.py`.
  The OpenRewrite textual recipe changes the source LST to plaintext, so
  **run other Java LST recipes before it**. Do not infer source-safety solely
  from file-pattern matching: check the complete source SHA-256 before running.

## Four negative cases in the merged reader

| Original input | Original false-clean behavior | Candidate disposition |
| --- | --- | --- |
| Compiler reports errors before filters but no retained error row | `CLEAN`, `hasProblems=false` | `PARTIAL_FILTERED`, problem |
| Compiler summary says two records but diagnostic TSV has zero | `CLEAN` | `INVALID_RECEIPT`, problem |
| A prior clean receipt is present but reactor module is `NOT_BUILT` | `CLEAN` | `NOT_BUILT`, problem |
| Original Surefire XML reports a failing test, no compiler error | `hasProblems=false` | `OTHER_TOOL_PROBLEM`, problem |

The candidate refuses a missing receipt pair, invalid header, duplicate key,
foreign module, malformed TSV row, impossible counters, failed producer capture,
invalid severity or scope, unreadable or oversized receipt, and symlinked
receipt directory. It records `custody` and `problem` columns in the
human/machine reactor report. A zero-error original legacy receipt may be
`OBSERVED_CLEAN_UNBOUND`: **not evidence of current-invocation freshness**.

## Loss accounting and proof boundaries

The compiler's count of diagnostics *seen* before package/path/code filtering
must not be confused with rows *recorded*. Under this candidate, `seen >
recorded` is `PARTIAL_FILTERED`, not a clean verdict. For verified future
repair focus, preserve immutable full findings and partition them into
SELECTED + OUTSIDE + UNKNOWN without loss, as the independent Smart Builder
workstream already does. The candidate **does not yet make raw producer
receipts lossless or cryptographically bind them to a Maven invocation**.

Release-blocking gates include: producer invocation/source/JDK/compiler flags/
classpath identity; a completed unfiltered receipt; actual Maven reactor
acceptance; existing invoker compatibility; original analyzer producers;
canonical OpenRewrite runtime dryRun/apply/replay; and an explicit **negative
install/deploy test** establishing that diagnostic continuation cannot cache,
install or publish invalid artifacts. A build in diagnostic mode is **not** a
qualified artifact-promotion run. Explicit user `-fn` does not establish safety.

## Locally executed and pending tests

- Replayed exact candidate source with the **ten Maven type-only fixture stubs**,
  OpenJDK 21.0.12.1, `javac --release 21 -Xlint:all -Werror`: **PASS**;
  20 source-level cases passed.
- On the **same Java 21 runtime** using `--release 17 -Xlint:all -Werror`:
  **PASS**, the same 20 cases. This does not establish a JDK17-host run.
- The exact SHA-256 preimage transformation reproduced the expected postimage
  bytes, and an independent YAML parser replay of all 28 OpenRewrite text
  atoms reproduced the same postimage and a fixed point on a second pass.
- `LintAllReportConservationTest` invokes the source-bound fixture under JUnit5;
  `LintAllReportConservationRecipeTest` checks original/expected text and
  idempotence using the fork's original RewriteTest harness. **Real Maven
  execution of these new tests and the OpenRewrite engine remains NOT_RUN**
  until a full-host receipt is produced. Do not merge merely because isolated
  javac and deterministic transform tests pass.

M3Scale gate ordering is inventory → recipe/diff → compiler/lint → JUnit →
real Maven runtime → dependent JNI/ABI & release evidence. Preserve append-only
`develop` ancestry, original build defaults when the opt-in flag is absent,
original analyzer owners, and all prior source archive hashes.
