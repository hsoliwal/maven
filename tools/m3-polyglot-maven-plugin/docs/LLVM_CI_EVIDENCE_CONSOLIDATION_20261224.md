<!-- SPDX-FileCopyrightText: 2026 Contributors to the Synexia Project -->
<!-- SPDX-License-Identifier: Apache-2.0 -->

# Maven LLVM and CI evidence consolidation

**Record ID:** M3-MAVEN-CI-CONSOLIDATION-20261224-001  
**Snapshot date:** 2026-12-24 (Asia/Kolkata)  
**Repository / receiver:** hsoliwal/maven, branch master  
**Reviewed master commit:** 8919d76a3d5d17de0bb3ed054dadfb681823abb4  
**Canonical recipe owner:** hsoliwal/com.synexia  
**Status:** Current Windows native and lint/report-conservation gates PASS; Java CI PARTIAL (cancelled matrix); exact-fork LLVM24 promotion HOLD.

This is an evidence index, not a new implementation. It records hosted results at the exact commit above and preserves older failures as historical evidence. A successful workflow on a later commit does not rewrite a failed earlier run or automatically qualify an unrelated toolchain.

## 1. Current master: exact-head workflow results

| Gate | Run / job | Exact result | Interpretation |
|---|---|---|---|
| Windows LLVM22/MSVC STL native qualification | [Run #51281514693](https://github.com/hsoliwal/maven/actions/runs/51281514693), job windows-msvc-llvm | **PASS** | Full job success on master 8919d76a… |
| Native lint/report-conservation | [Run #51281514794](https://github.com/hsoliwal/maven/actions/runs/51281514794), job exact-head-maven-qualify | **PASS** | Source-bound replay, pinned dependency checksums, actual OpenRewrite Maven recipe test, Maven CLI/test closure and named receipt conservation all completed. |
| Maven Java CI | [Run #51281514689](https://github.com/hsoliwal/maven/actions/runs/51281514689) | **PARTIAL / workflow conclusion FAILURE** | 14 jobs succeeded, 5 macOS matrix jobs were cancelled, 1 cache-consolidation job was skipped; no individual job in the returned job list had conclusion failure. Do not call this a full matrix pass. |

### 1.1 Windows LLVM22/MSVC evidence

The successful Windows job executed the original trigger and receipt negative tests, installed the official LLVM 22.1.8 full Windows distribution, compiled/linked/ran C++20 against the real MSVC STL, compiled original Maven native contract owners, and ran the original Maven TaskRunner native regression.

The logs report:
- PASS: Windows LLVM trigger self-test, 45 negative mutations rejected.
- PASS: 24 literal native owners, read-only CI, SHA-256 and required native execution.
- PASS: pinned LLVM 22.1.8 full distribution compiles, links and runs C++20 against the real MSVC STL.
- PASS: 46 LLVM native integration assertions.
- PASS: Windows LLVM 22.1.8 receipt, six unchanged executables and real MSVC C++20 proof.

The six tool digests recorded by the run are:

| Tool | SHA-256 |
|---|---|
| clang | 8bbe086dfb0f9543a41ec470eefffe42fe15a29d40e88d4ba5dd068b0a05c63d |
| clang++ | 8bbe086dfb0f9543a41ec470eefffe42fe15a29d40e88d4ba5dd068b0a05c63d |
| llc | 7e8eb7e1195a5117671e65338a89d0ef5ed2f06410e89eb3e792cbbe56f40bbc |
| opt | 16b38f8adc25d3eb879af52a8b64eb5266f762eb42fbd172d7299b950ba1da7d |
| llvm-as | 32df9e5cfd3e9af276ad1e64102b376ab13bf72c8689d2aece9ff2bf92b3fd42 |
| llvm-link | a9e2dcf668ff795952cd41994fe135e50ec546852277e9542349b06d15a95d28 |

**Retained artifact:** [m3-windows-llvm22-msvc-stl-native, artifact 17639983421](https://github.com/hsoliwal/maven/actions/runs/51281514693/artifacts/17639983421)  
Size: 143,489 bytes. Artifact ZIP SHA-256: 8074a0d25f28dbf50ce705823b933896f3a691e540288184fd512f42fbdba0dc. Created 2026-12-23 08:01:21 UTC; expiry 2027-01-06 08:01:20 UTC.

**Boundary:** this proves the pinned upstream LLVM 22.1.8 Windows host distribution and the observed MSVC runner path. It is not a source-built LLVM24 fork proof. The run explicitly records NOT_RUN: Fortran compile/link/run (flang driver unavailable); Objective-C checks do not qualify an Apple SDK/runtime.

### 1.2 Lint/report-conservation evidence

[Run #51281514794](https://github.com/hsoliwal/maven/actions/runs/51281514794), job exact-head-maven-qualify, passed on the same master SHA. The job completed:
- exact source-bound mechanical recipe replay;
- no-preexisting-report and fail-closed receipt-verifier checks;
- Maven Central endpoint model checksum verification;
- the actual LintAllReportConservationRecipeTest OpenRewrite Maven test;
- Maven CLI compilation and original test closure;
- exact named native JUnit receipt conservation; and
- review-only artifact publication controls.

**Retained artifact:** [m3-lint-report-conservation-1, artifact 17641270949](https://github.com/hsoliwal/maven/actions/runs/51281514794/artifacts/17641270949)  
Size: 134,186 bytes. Artifact ZIP SHA-256: dc48b26e6e6027f2e4ea3782563f090bee689e4ad913e117d7003e5f04ec2055. Created 2026-12-23 08:05:02 UTC; expiry 2027-01-06 08:05:01 UTC.

### 1.3 Java CI matrix accounting

[Run #51281514689](https://github.com/hsoliwal/maven/actions/runs/51281514689) ended with GitHub workflow conclusion failure, but its job-level accounting is:
- 14 success
- 5 cancelled — macOS integration/full-build matrix jobs
- 1 skipped — consolidate-caches
- 0 job conclusions failure in the fetched 20-job list

The initial build passed. The completed Ubuntu and Windows JDK lanes include JDK 21, 25 and 27; completed full-build lanes include Ubuntu/Windows and the returned macOS JDK 27 lane. The cancelled macOS jobs mean this remains partial, not a clean all-platform matrix. Do not convert cancellation to success or assume a test failure where none was recorded.

## 2. Exact-fork LLVM24: outstanding source-built proof

The separate source-built LLVM24 proof remains a distinct gate. The pinned donor is hsoliwal/llvm-project at 591f3d1edf0a9ee718d17a0ee70dd013b3c01908. The required source-built driver and LLD evidence must come from the exact fork build and be independently audited; the upstream Windows LLVM22 result above cannot substitute.

### 2.1 Source-closure repair chain

- [Synexia #19900](https://github.com/hsoliwal/com.synexia/pull/19900) supplied the serial, three-file libunwind/Mach-O header source-closure repair. Its exact source packet and Git blob transfer were recorded in the PR.
- [Maven #358](https://github.com/hsoliwal/maven/pull/358) added the missing pinned header to the synthetic source-closure fixture. This was a test-only additive repair; it did not change the source verifier or native build workflow.
- The source-closure tests explicitly cover refusal when libunwind/include/mach-o/compact_unwind_encoding.h is absent.

This closes the previously observed fixture defect. It does not qualify the native build by itself.

### 2.2 Newer exact-head runs and remaining failures

| Run | Result | What the logs establish |
|---|---|---|
| [#47339966788](https://github.com/hsoliwal/maven/actions/runs/47339966788) — Maven #358 PR head | **FAIL at independent receipt audit** | Exact-fork Clang/Clang++/llc build and original Maven TaskRunner passed on JDK21 and JDK17; LLD WASM/COFF pipelines passed on both lanes. The independent nine-tool receipt verifier then rejected “wrong source-built driver coverage: jdk17”. The uploaded artifact is evidence of the attempted run, not a qualification PASS. |
| [#47358755929](https://github.com/hsoliwal/maven/actions/runs/47358755929) — Maven #358 merge commit | **FAIL before native completion** | Maven Central HTTP 429 dependency resolution exhausted the configured retries during the compile prerequisite. Native LLVM execution and downstream receipt admission were not completed on this run. |
| [#47263366242](https://github.com/hsoliwal/maven/actions/runs/47263366242) — earlier Maven #345 PR head | **FAIL, historical** | The older source sparse checkout omitted the pinned Mach-O/libunwind header; that source-closure issue was subsequently repaired in the serial Synexia recipe chain and Maven receiver. |

The newer #473399 run demonstrates substantial native execution progress, but its final independent JDK17 coverage audit is a hard failure. The merge run's Maven Central 429 is a separate prerequisite/network failure; it is not evidence of a compiler defect and is not a successful retry.

### 2.3 Windows receipt PR-head history

- [Maven #343 exact-head Windows run #47270650986](https://github.com/hsoliwal/maven/actions/runs/47270650986) failed in the cross-drive relative-receipt test fixture (ValueError: path is on mount C:, start on mount D:). The post-native receipt audit then correctly refused the absent receipt.
- [Maven #344 exact-head Windows run #47270688246](https://github.com/hsoliwal/maven/actions/runs/47270688246) failed because the runner could not find C:\Program Files\LLVM\bin\llc.exe; the native receipt audit correctly refused the missing/aliased receipt.
- [Synexia #19808](https://github.com/hsoliwal/com.synexia/pull/19808) is the canonical source-recipe owner for the Windows receipt/file-identity work. Its workflow definition is active on develop, but no execution for its reviewed head, merge commit or current develop SHA was returned in the commit-run queries used for this snapshot.

These exact PR-head failures remain historical failures. The later December 23 master Windows job is a separate passing current-master run, not a retroactive pass of those PR-head runs.

## 3. Canonical recipe execution status

The canonical source recipe remains in hsoliwal/com.synexia; Maven is the bounded receiver. Relevant owners:
- [Synexia #19770](https://github.com/hsoliwal/com.synexia/pull/19770) — LLVM capability-owner trigger packet.
- [Synexia #19808](https://github.com/hsoliwal/com.synexia/pull/19808) — Windows receipt/file-identity packet.
- [Synexia #19900](https://github.com/hsoliwal/com.synexia/pull/19900) — pinned libunwind/LLD Mach-O source-closure packet.

The active .github/workflows/m3-llvm-windows-receipt-identity-recipe.yml is registered as workflow ID 440463245 and contains a Java 21 Maven invocation of M3MavenLlvmWindowsReceiptIdentityRecipeTest, with Surefire receipt retention. The workflow definition exists; no run was found for the Synexia #19808 head, its merge commit or the current develop commit during this check.

The existing .github/workflows/m3-maven-llvm-fork-source-recipe.yml on develop contains the Python sparse-source-closure regression followed by five named Java21 OpenRewrite SDK recipe tests:
M3MavenLlvmForkSourceProofRecipeTest, M3MavenLlvmCapabilityOwnerRecipeTest, M3MavenLlvmLldLibunwindSourceRecipeTest, M3MavenLlvmJdk17ReceiptLaneRecipeTest, and M3MavenLlvmWindowsFullArchiveRecipeTest.

That workflow's push filter targets branch recipe/m3-llvm-ci-receipts-20261208; it also exposes workflow_dispatch. The Actions runs query for that recipe branch returned zero runs at the time of this snapshot. Do not describe the SDK tests as hosted-PASS until the actual named workflow executes on the exact reviewed source.

## 4. Promotion gates and next serial work

| ID | Required work | Current state |
|---|---|---|
| M3-LLVM24-GATE-01 | Repair the JDK17 source-built driver coverage receipt mismatch, preserving the strict independent nine-tool auditor. | **FAIL / OPEN** |
| M3-LLVM24-GATE-02 | Re-run the exact pinned LLVM24 CMake/Ninja build, original Maven TaskRunner and LLD WASM/COFF lanes on JDK21 and JDK17; require independent nine-tool and six-stage receipt audit PASS. | **NOT_RUN as a clean current-master full proof** |
| M3-LLVM24-GATE-03 | Execute the canonical Java21 Synexia source-recipe workflow on the reviewed recipe branch and retain Surefire reports. | **NOT_RUN** |
| M3-LLVM24-GATE-04 | Re-run the Maven compile prerequisite without HTTP 429 exhaustion; preserve each attempt and distinguish transport failure from source/compiler failure. | **BLOCKED / NETWORK-DEPENDENT** |
| M3-WIN-FORTRAN-01 | Qualify Flang/Fortran separately if it is part of the required language set. | **NOT_RUN** |
| M3-JAVA-CI-01 | Complete the cancelled macOS matrix jobs on the current master revision. | **PARTIAL** |

**Promotion rule:** keep exact-fork LLVM24 native-output reuse/cache admission and release qualification on HOLD until the applicable current-head source, Java21 recipe, JDK17/21 native and independent receipt gates pass. Do not promote the upstream LLVM22 Windows result as LLVM24 evidence. Do not drop the receipt audit, change a failed result to PASS, or infer a complete platform matrix from cancelled jobs.

## 5. Provenance and verification notes

- This file is a dated consolidation of existing GitHub Actions runs and canonical PR/recipe owners; it adds no production source, runtime behavior, Java API, JNI contract, cache policy or release coordinate.
- Run IDs, commit SHAs, job-level conclusions, log messages, artifact IDs and ZIP digests are taken from live GitHub readbacks made for this snapshot.
- Artifact hashes identify the uploaded ZIP bytes reported by GitHub. This document does not claim the artifact contents have been locally re-executed.
- A later passing run is scoped to its own exact commit and workflow. Older failures remain in the record.
- Recheck current branch heads and Actions runs before any future promotion decision.
