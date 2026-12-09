# LLVM receipt and source-proof qualification audit

**Inspection date:** 2026-12-08  
**Scope:** Maven PRs #343, #344, #345; canonical Synexia PR #19808; requested historical Actions runs and newer runs on the reviewed PR/merge SHAs.  
**Disposition:** **HOLD / UNADMITTED**. This is an evidence index, not a source qualification or admission record.

## Safety and change boundary

This audit is documentation only. No source, build scripts, workflows, PR metadata, merge state, M3DB eligibility, or native-cache eligibility was changed by this audit. No workflow was dispatched or rerun. Existing PRs were already merged before this inspection; their merge state is not treated as proof of passing checks.

## Exact PR heads and merge commits

| PR | Reviewed head SHA | Merge commit | PR |
|---|---|---|---|
| #344 Windows LLVM receipt/source proof | `6eee184c794cba59d2ac143d6b64af2ad1395954` | `fcf22195c75c0abc95ffb553960770e33490b13c` | https://github.com/hsoliwal/maven/pull/344 |
| #343 LLVM capability trigger | `7863b9a89d47244c37475c2793fd849cc5e558ed` | `0ea20e1dfbb7a3338c74b7f94d698e7b49793ce0` | https://github.com/hsoliwal/maven/pull/343 |
| #345 LLVM24 LLD/Ninja receipts | `11929f277858950b1fd34303bc2bb07767893f29` | `213e8fb2ee5300484298bb00dd6e9ab1b6cbff76` | https://github.com/hsoliwal/maven/pull/345 |

All three PRs are closed/merged. The canonical recipe owner is Synexia PR #19808, head `7a223df035c664db69b3edd32f8ba23146e6d42d`, merge commit `49c97e5a40a5f967b86c8814a05d1c8ecff01cfb`: https://github.com/hsoliwal/com.synexia/pull/19808.

## Windows LLVM/MSVC: PR #344

### Current-head qualification

- Workflow: [run 47270688246](https://github.com/hsoliwal/maven/actions/runs/47270688246)
- Job: [windows-msvc-llvm / 144832277309](https://github.com/hsoliwal/maven/actions/runs/47270688246/job/144832277309)
- Head: `6eee184c794cba59d2ac143d6b64af2ad1395954`
- Result: **completed / failure**.

Observed successful stages: native trigger refusal tests, LLVM owner-trigger check, and Windows LLVM custody negative tests. The installer then failed its required-tool check:

```text
Required LLVM tool is absent:
C:\Program Files\LLVM\bin\llc.exe
```

The post-native receipt audit also reported:

```text
FAIL: missing or aliased Windows LLVM receipt
Original Windows LLVM native receipt failed closure.
```

**Gate assessment:** source/trigger validation passed; receipt negative-test suite passed; pinned LLVM/MSVC installation qualification failed; original Maven native compilation and TaskRunner execution were not reached; post-native receipt proof failed. This is not a native pass.

Artifact: [m3-windows-llvm22-msvc-stl-native, artifact 15813446220](https://github.com/hsoliwal/maven/actions/runs/47270688246/artifacts/15813446220), 225 bytes, SHA-256 `2dab0c233dc7f8fbf7530985ee93685a9ebf5192227e5a47df4365d6eaf1588d`, expires 2026-12-18.

### Earlier requested Windows run

- [Run 46868019724](https://github.com/hsoliwal/maven/actions/runs/46868019724)
- [Job 143414435071](https://github.com/hsoliwal/maven/actions/runs/46868019724/job/143414435071)
- Actual head: `e01d5797c843bcd70567ef1ecc8c0dc6fe81396a` (older than PR #344 current head).
- Result: **completed / failure**.

The failing assertion/setup was `test_relative_receipt_path_refused`; `os.path.relpath` raised `ValueError: path is on mount 'C:', start on mount 'D:'` before the verifier was called. Native installation, Maven native execution and receipt creation were not reached. The later #344 head fixes this fixture sufficiently for its hosted negative tests to pass, but still fails the separate missing-`llc.exe` installer qualification.

## LLVM capability trigger: PR #343

- [Windows run 47270650986](https://github.com/hsoliwal/maven/actions/runs/47270650986)
- [Job 144832159660](https://github.com/hsoliwal/maven/actions/runs/47270650986/job/144832159660)
- Head: `7863b9a89d47244c37475c2793fd849cc5e558ed`
- Result: **completed / failure**.

Native trigger refusal tests and LLVM owner-trigger validation passed. The Windows custody test suite failed at `test_relative_receipt_path_refused` with the cross-drive C:/D: `os.path.relpath` ValueError. The verifier itself was not reached for that test. The always-run receipt audit correctly failed closed because no valid receipt existed.

**Gate assessment:** capability-owner/trigger assertions passed; full receipt regression failed; LLVM/MSVC qualification and native execution were skipped/not reached. No exact-head Linux LLVM source-built native proof was observed for this PR. The successful trigger checks are not evidence of the full native owner pipeline.

## LLVM24 LLD/Ninja: PR #345

### Exact-head source-built native proof

- [Run 47263366242](https://github.com/hsoliwal/maven/actions/runs/47263366242)
- [Job 144808007715](https://github.com/hsoliwal/maven/actions/runs/47263366242/job/144808007715)
- Head: `11929f277858950b1fd34303bc2bb07767893f29`
- Result: **completed / failure**.

Source-trigger and prerequisite refusal tests progressed; LLVM compilation reached approximately 3,560/3,633 Ninja steps. LLD MachO compilation failed:

```text
FAILED: tools/lld/MachO/.../ARM64.cpp.o
fatal error: mach-o/compact_unwind_encoding.h: No such file or directory
ninja: build stopped: subcommand failed.
```

Java17 qualification and downstream nine-tool receipt/LLD WASM/COFF proof were not reached.

Artifact: [m3-llvm-fork-source-native-jdk21, artifact 15813440494](https://github.com/hsoliwal/maven/actions/runs/47263366242/artifacts/15813440494), 70,031 bytes, SHA-256 `6ada4e9bca1905c565417de25e35a8f5c3616b6f0f74b7a997ab0beb7b1e7c7c`, expires 2026-12-18.

### Related exact-head Java and contract results

- [Java CI run 47263366153](https://github.com/hsoliwal/maven/actions/runs/47263366153), job [144808007709](https://github.com/hsoliwal/maven/actions/runs/47263366153/job/144808007709): **failure** at Spotless in Maven API Core; one Java file needed formatting. Integration, full-build and cache-consolidation jobs were **skipped**.
- [Fork checks superset 47263366240](https://github.com/hsoliwal/maven/actions/runs/47263366240): **failure**. Java17/21 contract logs reported `ModuleStateContractTestMain.rejectsNestedLinks`: a nested input symlink was silently excluded from identity. Do not treat other assertions in the same run as an overall pass.
- The exact-head PR run set also recorded failures in the external provider state, project DB native, Tycho, Eclipse/JDT, CDT and Corrosion acceptance workflows. Those are independent workflow outcomes, not proof of the LLVM compiler result.

## Newer merged-master Maven runs

These are push runs on the #345 merge commit, not PR-head runs:

- [Java CI 47272464059](https://github.com/hsoliwal/maven/actions/runs/47272464059), job [144838139419](https://github.com/hsoliwal/maven/actions/runs/47272464059/job/144838139419): **failure** in Maven Core Checkstyle, exactly one violation. Full-build, integration-tests and cache-consolidation were **skipped**.
- [LLVM source proof 47272464151](https://github.com/hsoliwal/maven/actions/runs/47272464151), job [144838130015](https://github.com/hsoliwal/maven/actions/runs/47272464151/job/144838130015): **failure** in the source-prerequisite suite, 9 assertions failed because the pinned closure omitted `libunwind/include/mach-o/compact_unwind_encoding.h`. Observed exit code 66 instead of expected refusal/success codes including 1, 37, 65 and 91. Native compilation and later qualification stages were skipped.
- Seven other merged-master acceptance workflows completed successfully (Project DB, fork superset, generic language SPI, Corrosion, CDT, Tycho and Eclipse/JDT). These are scoped workflow passes only; they do not override Java CI or LLVM source-proof failures.
- PR #344 merge push [Java CI 47270705011](https://github.com/hsoliwal/maven/actions/runs/47270705011) was **cancelled**; other acceptance workflows in that push set failed. PR #343 merge push [Java CI 47270665474](https://github.com/hsoliwal/maven/actions/runs/47270665474) was **cancelled**, and its LLVM source-proof workflow [47270665318](https://github.com/hsoliwal/maven/actions/runs/47270665318) failed. Cancelled is not passed.

### Earlier requested Maven Java CI run

- [Run 46868019794](https://github.com/hsoliwal/maven/actions/runs/46868019794)
- [Job 143414436214](https://github.com/hsoliwal/maven/actions/runs/46868019794/job/143414436214)
- Actual head: `e01d5797c843bcd70567ef1ecc8c0dc6fe81396a`, older than current PR #344 head.
- Result: **completed / failure** at Spotless in Maven API Core: one file needed formatting. Integration, full-build and cache-consolidation jobs were **skipped**. It cannot be used as a current-head pass or failure attribution for the later #345 commit.

## Canonical Synexia Java21 OpenRewrite recipe: PR #19808

- PR: https://github.com/hsoliwal/com.synexia/pull/19808
- Head: `7a223df035c664db69b3edd32f8ba23146e6d42d`
- Merge commit: `49c97e5a40a5f967b86c8814a05d1c8ecff01cfb`
- Canonical workflow: [m3-llvm-windows-receipt-identity-recipe.yml](https://github.com/hsoliwal/com.synexia/blob/develop/.github/workflows/m3-llvm-windows-receipt-identity-recipe.yml)

The workflow explicitly provisions Temurin Java 21 and runs Maven with `-Dtest=M3MavenLlvmWindowsReceiptIdentityRecipeTest test`; its always-run artifact step retains Surefire reports. The recipe test source asserts exact three-file output, second/third fixed points, reversed/shuffled input-order independence, and atomic refusal for missing, duplicate and drifted source inputs.

**Hosted result:** no pull-request workflow runs were returned for exact PR head `7a223df...`; no push workflow runs were returned for merge commit `49c97e...`. Therefore the Java21 OpenRewrite recipe workflow is **NOT RUN / no hosted receipt observed**, not queued, skipped, cancelled, or passed. The packet's local Python 37/37 result and source-hash custody are not a substitute for this Java21 SDK/JUnit execution.

## Gate summary

| Gate | Evidence state |
|---|---|
| #344 source/trigger and receipt-negative tests | Passed on exact head |
| #344 pinned LLVM/MSVC installer | Failed: missing `llc.exe` |
| #344 original Windows Maven native compile/TaskRunner | Not reached |
| #343 capability-owner trigger assertions | Passed on exact head |
| #343 full receipt regression | Failed |
| #343 Linux source-built native proof | Not observed |
| #345 LLVM24 Ninja/LLD source build | Failed: missing libunwind header |
| #345 Java CI | Failed: Spotless |
| #345 Java17/21 nested-symlink contract | Failed |
| Merged-master Java CI | Failed: one Checkstyle violation |
| Merged-master LLVM source proof | Failed: 9 prerequisite assertions |
| Canonical Synexia Java21 OpenRewrite SDK/JUnit | No hosted run observed |
| Complete native receipts / LLD WASM+COFF / TaskRunner | Not qualified |
| M3DB and native output-cache admission | **Not eligible; unchanged** |

## Outstanding bounded blockers

1. Restore a complete, pinned Windows LLVM installation containing every required tool including `llc.exe`; then run the original Windows Maven native integration and verify the post-native receipt.
2. Keep the #343 trigger-owner tests, repair the portable receipt fixture on the relevant source revision, and obtain both Windows and Linux exact-source native proof.
3. Repair the pinned LLVM/libunwind source closure and rerun the LLVM24 LLD/Ninja build through Java17/21 and all required tool receipts.
4. Resolve Maven formatting and Checkstyle failures and rerun Java CI through integration and full-build jobs.
5. Obtain an actual hosted Java21 OpenRewrite SDK/JUnit receipt on the canonical Synexia workflow; verify exact emissions, fixed points and atomic refusal.
6. Keep M3DB and native cache eligibility disabled until their separate explicit gates pass.

## Google Drive deposit status

The Google Drive connector was discovered but is **DISABLED_BY_ADMIN / NOT_AVAILABLE** in this workspace. No Drive upload or permission change was possible. This report is published to GitHub only; it must not be represented as deposited in Google Drive.


## Follow-up verification — 2026-12-09

The report file was fetched again from the default branch and its content/blob identity verified. The four referenced PRs remain closed/merged; their merge commits are unchanged. The reviewed PR heads remain the exact SHAs recorded above; merge state is not a qualification signal.

Publishing this report created a documentation-only Maven commit `ae16216f2edd47b0df73b8fd3c0289c4e534e9ff`. Its Java CI workflow is [run 48089034014](https://github.com/hsoliwal/maven/actions/runs/48089034014), head SHA `ae16216f2edd47b0df73b8fd3c0289c4e534e9ff`. On the latest check (2026-12-09), workflow status is **pending** and job `initial-build` (ID `147557309172`) is **queued**. It has no conclusion yet: not passed, not failed, not skipped, not cancelled, and no build assertions have executed. This is documentation-commit CI, not a source repair or native qualification run.

Google Drive plugin discovery was repeated. The canonical Google Drive integration reports `DISABLED_BY_ADMIN`, `NOT_AVAILABLE`, and `installed=false`. No Drive upload can be performed from this workspace; no Drive deposit is claimed. No alternative cloud provider was substituted.

No source changes, PR changes, workflow dispatches/reruns, M3DB eligibility changes, or native-cache eligibility changes were made in this follow-up.
