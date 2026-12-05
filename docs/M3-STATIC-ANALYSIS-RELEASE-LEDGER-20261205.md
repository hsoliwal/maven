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

# M3 static analysis — Maven / Gradle source-custody and admission ledger

Source snapshot: 2026-12-05, Asia/Kolkata. This is a **review ledger**, not a
current-release certificate, and must not supersede existing historical receipts.

## Verified master source identities

| Owner | Master commit | State checked |
| --- | --- | --- |
| Maven | 6fb51caeff3848bbf03bb01fdadcb6e0b2cb3270 | Core service, adapter readers, documentation, GitHub PR/CI metadata |
| Gradle | 9950a2db8032f8ed2ad90b907f768864ab26d85b | Original quality-bridge tasks and schema, GitHub PR/CI metadata |

Both repositories had zero open pull requests at this snapshot. The same
source was re-read by exact commit ref, not a moving master URL. Neither the
status of a merged PR nor a status from an older commit authorizes a claim of
passing full builds, source equivalence, independent analyzer correctness,
or native build-cache admission.

## Source-owned integration already implemented

Maven native original services:

| Source owner | Git blob at pinned Maven master | Contract |
| --- | --- | --- |
| api/maven-api-core/src/main/java/org/apache/maven/api/services/M3StaticAnalysisService.java | b1783f6a49708ed9ea54cea7995cfb7639cf650c | Additive read/aggregate, severity count and diagnostic comparison; original producer identity |
| api/maven-api-core/src/main/java/org/apache/maven/api/services/M3PluginEvidenceService.java | dc87474c31b776635d99c51e5ff1be9ef00f7354 | Original session-bound receipt/identity and byte custody |
| impl/maven-impl/src/main/java/org/apache/maven/impl/DefaultM3StaticAnalysisService.java | f92f79cb90e27fb19273ba379beafd337c478599 | Strict canonical v1 decoding; immutable parallel-array indexed findings |

Maven's separately packaged source-format adapter:

| Source owner | Git blob at pinned Maven master | Original input |
| --- | --- | --- |
| tools/m3-analyzer-report-adapter/src/main/java/io/synexia/maven/analysis/AnalyzerXmlNormalizer.java | 5b5d8b499f115279617a3f5a56100e389130f29c | Shared bounded entrypoint and canonical v1 bytes |
| tools/m3-analyzer-report-adapter/src/main/java/io/synexia/maven/analysis/CpdXmlReader.java | 31e40cc437bf810b0ccd945fed51d80cd3b953ce | PMD CPD duplication groups |
| tools/m3-analyzer-report-adapter/src/main/java/io/synexia/maven/analysis/SpotBugsXmlReader.java | 196e9ed0efcf4bda1e5d0468840216f7b7c6d7e0 | Original BugCollection XML |
| tools/m3-analyzer-report-adapter/src/main/java/io/synexia/maven/analysis/SarifJsonReader.java | 09417a388ecf483c18650fb1241afd8f66871b77 | SARIF 2.1.0 subset, including original tool identity and supported URI bases |
| tools/m3-analyzer-report-adapter/src/main/java/io/synexia/maven/analysis/SemgrepJsonReader.java | 607a22eb0dbd1618cfa70b60a20ac1b5e66a90b1 | Original Semgrep CLI JSON |
| tools/m3-analyzer-report-adapter/src/main/java/io/synexia/maven/analysis/OriginalJsonStreams.java | a91ef648d73db016764e58fefda081020e1c4b37 | Shared defensive Jackson stream settings |
| tools/m3-analyzer-report-adapter/src/main/java/io/synexia/maven/analysis/EcjXmlReader.java | fff22d3f237d1977d7ad6db1d1964c4ebd6b0711 | Source-owned Eclipse JDT/ECJ diagnostics |
| tools/m3-analyzer-report-adapter/src/main/java/io/synexia/maven/analysis/JavacLogReader.java | ba9eb10ac3f6fb848ce614abaf5a9e34c2af642c | Original javac diagnostic logs |

The actual Format enum at this source revision contains exactly:
CHECKSTYLE, PMD, SPOTBUGS, CPD, SARIF, SEMGREP, ECJ and JAVAC.
The original XML/JSON/log adapter is an explicitly invoked plugin/CLI tool,
not Maven Core and not a full replacement for any analyzer.

Gradle consumer source owners at its pinned master:

| Source owner | Git blob | Contract |
| --- | --- | --- |
| m3/quality-bridge/src/main/java/io/synexia/gradle/quality/M3AnalysisV1.java | b5a6c26ff793ace834b35a9ec449fb05812b1550 | Independent canonical reader and bounded indexed rows |
| m3/quality-bridge/src/main/java/io/synexia/gradle/quality/M3NormalizeAnalyzerXmlTask.java | 7b4ad02424abd89350470ee760dd9d94d0e605b2 | Explicit report import using externally pinned Maven adapter JAR |
| m3/quality-bridge/src/main/java/io/synexia/gradle/quality/M3ReviewAnalysisTask.java | d0acf5f8661d85e8bbd511dd4c0da432994ae7f0 | Original-report review, optional problem publication and baseline gate |
| m3/quality-bridge/src/main/java/io/synexia/gradle/quality/M3QualityPlugin.java | aabb6985ef91d67a9a77c928e200cc5931cab33b | Lazy task registration, original Gradle task ownership |

Relevant additional Gradle owners remain
M3AnalyzerAdapterCommands, M3SemgrepTask, M3CodeqlSarifTask and the existing
m3-gradle-quality-bridge.yml workflow. The source adapter JAR is identified
by a verified SHA-256 when used, rather than by trusting a Maven coordinate
or implicit download. No original Gradle task, Maven Mojo, class realm or
Maven/Gradle cache algorithm is replaced.

## Canonical report and atomization / patternization contract

M3-STATIC-ANALYSIS-V1 has strict UTF-8, LF-only, bounded tab-separated rows:
rule, original adapter display severity, project-relative path, line, column,
and unpadded Base64URL message. Ordered source findings are materialized
on demand from packed parallel arrays. Original reports carry explicitly
claimed COMPLETE, PARTIAL or FAILED. The missing-invocation state is
separately represented as MISSING by a consumer.

A complete manifest is evidence of a **producer's claim**, not evidence that
the original tool actually scanned every source, applied the expected rules,
honored every suppression or executed successfully. Differential comparison
between two source-bound reports is observational and O(n); it is not an
independent proof that the source/ruleset/toolchain/ABI inputs are equivalent.
Gradle's original task defaults are opt-in and do not attach new analyzer
work to check or authorize cache restoration.

Reusable atoms already present: input byte limits, SHA-256 receipt admission,
project-root canonical paths, bounded lexical/JSON/XML parsing, normalized
severity, deterministic ordering, duplicate refusal, original status
propagation, immutable packed indexes, missing/partial/failed preservation,
explicit source-owned producer identity, and independent build-tool output
consumers. Read and verify the original implementation before proposing any
additional source reorganization; a repeated wrapper is not an optimization.

## Historical merged pull-request provenance

Maven native service and adapters:
- #76 native static-analysis evidence; #79 private atomization;
  #81 O(1) severity summary; #83 sorted diagnostic comparison.
- #85 original Checkstyle/PMD XML; #88 SpotBugs XML; #91 PMD CPD XML;
  #94 SARIF 2.1.0; #99 Semgrep CLI JSON; #101 Semgrep negative tests;
  #104 Java compilation and Apache RAT fixture repairs.
- #178 original javac-log unreadable-input refusal.
- #320 signed source-scoped recipe admission; #330 original IDE wire check;
  #346 early over-budget refusal.

Gradle native consumer and qualification:
- #9 initial quality bridge; #10 packed severity;
  #12 and #15 incremental baseline reconciliation;
  #14 original XML; #18 SpotBugs; #19 CPD; #20 SARIF;
  #21 Semgrep; #22 Maven JAR through Gradle TestKit;
  #23 corrected immutable Maven converter source pin.
- Later merged native polyglot, IDE-wire and donor qualification includes
  #24, #33, #47, #57, #73, #82, #83, #84 and #85.

These PRs are merged as Git history, not certificates of current full
CI/release success. Original PR and CI source:
https://github.com/hsoliwal/maven/pulls?q=is%3Apr+is%3Aclosed
https://github.com/hsoliwal/gradle/pulls?q=is%3Apr+is%3Aclosed

## Exact verification state at this checkpoint

- The focused Maven original-analyzer-adapter Java 17 and Java 21 matrix
  succeeded on historical source in workflow run 43869306809, PR #104
  (November 16, 2026). It included original converter contracts and
  standalone shaded-JAR checks. It is **not** a 5 December 2026
  current-master qualification.
- The latest observed Maven master Java CI run 47447809232 was QUEUED;
  root PR Check runs 47479957641, 47452547945 and 47452161631
  were QUEUED. Do not mark them green, failed or complete.
- The most recent Gradle workflow-run list returned older October 2026
  Actions results rather than a passing, exact-9950a2db current-master
  Gradle TestKit receipt. Non-skipped current-head Gradle tests remain
  UNVERIFIED in this checkpoint.
- A historical PR Check success on another Maven commit is not a
  complete current-master Maven reactor acceptance.
- A current source/ABI/behavior/cross-platform release gate requires
  JDK17/21 original adapter verify and CLI, full Maven reactor,
  Checkstyle/Spotless/RAT, Gradle TestKit non-skipped original Maven-JAR
  execution, configuration-cache checks, real original analyzer
  differential fixtures, Windows/Linux paths, and source-owner provenance.
- No claim of a current complete Maven/Gradle release, zero findings,
  native cache eligibility, or safe build/goal skipping is supported.

## Donor licensing and source protection

The original PMD/CPD, Checkstyle, SpotBugs, Semgrep, CodeQL, javac/ECJ,
OpenRewrite and Maven/Gradle implementations retain their native owners.
The independently versioned adapter uses source/report interoperation,
not copied analyzer engines. The separate Jackson Core streaming parser
is Apache-licensed and relocated only in the standalone Java converter
JAR; its upstream license/NOTICE obligations remain.

Do not ingest historical private Gmail/security material, tokens,
credentials, source archives or unrelated personal documents into public
GitHub. Do not elevate legacy regex-only SpecGreP claims to proven
Checkstyle/PMD/Semgrep/CodeQL semantic equivalence. Regex-based prescreens
may be fast candidate checks; full AST, bytecode, taint/dataflow, dependency
and supply-chain findings require their original engines or independent
evidence of equivalence. Preserve independently proven license-scanning
and secret-scanning gates.

## Reproducible, opt-in qualification

1. Pin both receiving commit SHAs and the exact Maven adapter binary SHA.
2. Build the standalone Maven adapter on actual JDK17 and JDK21:
   mvn -B -ntp -f tools/m3-analyzer-report-adapter/pom.xml verify
3. Run the **packaged JAR** against original-versioned Checkstyle, PMD,
   CPD, SpotBugs, SARIF and Semgrep positive/negative fixtures, compare
   normalized byte SHA-256 and retain original analyzer exit statuses.
4. Build Maven's full reactor with native RAT, Checkstyle, Spotless and
   compiler/test gates. No skipped goals or weakened gates.
5. Run Gradle's actual quality-bridge JDK17/JDK21 TestKit tests and
   configuration-cache lane using the reviewed source-pinned converter.
6. Compare original versus normalized results by rule/source/severity/
   suppression/partial-failure, including absent and malformed files.
7. Qualify Windows and Unix path semantics and verify no analyzer
   task/goal execution, build-cache admission or source rewrite changed.
8. Publish exact committed source and test receipts with failure state,
   timestamps, links, and before/after hashes. Upgrade status only when
   these gates actually pass at the same source revision.

## Historical Google Drive source, intentionally preserved

The existing 4 December 2026 Drive folder includes a consolidated ZIP,
machine-readable manifest, SHA-256 ledger and a final admission Doc:
https://drive.google.com/drive/folders/1LFAHjhj6GjwGqVsoiwNGuewpGkpgpxv2

Its source references and historical receipts are preserved. This new
checkpoint adds **current** 5 December source identities rather than
overwriting the old archive, inventing hidden source bytes or assuming
that a previous day’s evidence applies to a newer HEAD.
