<!--
SPDX-FileCopyrightText: 2026 Contributors to the Synexia Project
SPDX-License-Identifier: Apache-2.0
-->

# Windows MSVC C++ standard-library compatibility (separate host qualification)

The Java CI Windows `windows-latest` jobs on 25 November 2026 failed while compiling the
**unchanged** native Maven C++20 fixture with Clang 20.1.8 and Visual Studio 2026
MSVC STL 14.52: `yvals_core.h` emitted `STL1000: expected Clang 22 or newer`.
This is a native compiler / host C++ STL version conflict, not a Maven tool-provider
selection, OpenRewrite, M3DB or cache bug. Do not bypass the version check using
`_ALLOW_COMPILER_AND_STL_VERSION_MISMATCH`, remove `<iostream>`, skip the native
integration test or claim the older Clang 20 / MSVC 14.52 combination is qualified.

The dedicated `m3-llvm-windows-stl-compat.yml` workflow runs on
`windows-latest` and pins the separately obtained upstream host-toolchain
LLVM **22.1.8**, rather than assuming whichever Clang is bundled on the runner.
The preflight downloads the official full LLVM archive
`clang+llvm-22.1.8-x86_64-pc-windows-msvc.tar.xz` and checks its SHA-256
`d96c2cc1736f4eb7fa43cb9bbdf56d93551a9ae0a9aadb9c99c3c3b2b712a234`
before extraction. The host receipt records SHA-256 values for all six tools
`clang`, `clang++`, `llc`, `opt`, `llvm-as` and `llvm-link`. A real C++20 `<iostream>`
compile/link/execute smoke test must print `42`, then the **unchanged original**
`LlvmCompilerIntegrationTestMain --required` runs against that installation
through Maven's real `TaskRunner`. An absent driver, wrong version, failed
link/run or missing required native evidence is an error, not `NOT_RUN`.

This Windows host-toolchain qualification is independent from the existing
`m3-llvm-fork-source-proof.yml`, whose original Clang, `llc`, `opt`, `llvm-as`
and `llvm-link` are built from the precise source revision
`hsoliwal/llvm-project@591f3d1edf0a9ee718d17a0ee70dd013b3c01908`
under Linux. **A passing Windows host-toolchain proof does not mean LLVM 22.1.8
was built from that fork, nor does it certify a Fortran runtime, cross-target
sysroot/ABI, or full Maven Java CI.** The new workflow does not change
production Maven Core, provider cache eligibility or the full Java CI matrix.

The workflow entered `master` through PR #323 and its YAML was repaired by
PR #334; PR #333 separately installed the pinned host toolchain in Java CI.
Those merges preceded the hosted runtime proof. Each reviewed master revision
requires its own successful native job and retained test evidence. Source-built
Linux and packaged Windows toolchains have separate admission receipts.
Native output-cache reuse requires separate qualification.

## Read-only CI source-owner and trigger admission

The `.github/scripts/verify-m3-llvm-windows-triggers.py` check runs **before**
the compiler download. It admits exactly 24 literal path triggers, the master
PR destination, the explicitly enumerated opened/reopened/synchronize/review
events, every push to master, manual dispatch, and a read-only contents permission.
A master run records and checks its checkout revision before native qualification. Its Python
standard-library self-test checks refusals for invalid triggers, missing native
assertions or post-run verification, changed release identity, extraction before
archive checksum validation, missing tool names or hashes, and installer bypasses.
The standalone verifier also checks that every triggering owner file exists
and is not an escaping symlink. The validator is read-only; it neither
downloads compilers nor rewrites Maven or its code.

Run the same deterministic checks locally before reviewing this CI packet:

```sh
python3 -B .github/scripts/verify-m3-llvm-windows-triggers.py --self-test
python3 -B .github/scripts/verify-m3-llvm-windows-triggers.py
```

This source-contract verification is **not** Windows certification. The runner
must execute the real Clang/MSVC C++20 program and the original Maven native
integration assertions, preserve all six binary digest records, and report
an unskipped successful hosted job. Until then this receiver remains
**DRAFT/HOLD**; original Synexia recipe history/provenance and full available
fork-history verification remain separate unqualified admission requirements.

## Post-build executable identity closure

See [Windows LLVM binary receipt closure](LLVM_WINDOWS_BINARY_RECEIPT_CLOSURE.md)
for the shared read-only six-tool SHA-256 and exact-path verification now used
after Windows native execution in both the isolated workflow and main Java CI.
It rejects missing/altered tools, source-path substitutions and incomplete
C++20 smoke proof records; its ordered six-digest post-run transcript is
retained in `post-native-binary-identity.log` beside the original preflight
receipt. The source-contract refusal tests, real Windows/MSVC acceptance, and
required Java 27 matrix jobs each retain their own verification results.

## Windows Maven distribution entry point

On Windows, Java CI checks the `mvn.cmd --version` banner and the quiet
`mvn.cmd -qv` result against the filtered version properties in the extracted
Maven ZIP. This verifies the launcher Maven supplies to Windows consumers before
the full-build Maven commands. Native LLVM execution and binary closure retain
their own receipts.

## Windows external-provider state admission

The December 11 Windows provider run reached the Clang 20.1.8 / MSVC 14.52
`STL1000` error. The subsequent Visual Studio component lookup returned no
installation for the MSVC 14.44 fallback. See the
[Windows Java 21 provider job](https://github.com/hsoliwal/maven/actions/runs/48741686173/job/149835217678).

The Windows Java 17 and 21 provider jobs use the shared LLVM 22.1.8
preflight. It checks the archive digest before extraction and requires a real
C++20 compile, link and execution with the runner's MSVC and Windows SDK.
The original Maven provider `verify` and its build-cache/module-state
assertion then run with the selected LLVM tools.

After Maven runs, the shared receipt verifier checks the same six executable
paths and digests. The provider artifact retains the Maven transcript, the
preflight receipt, and the post-run identity transcript. Changes to either
shared script trigger provider state admission.

## Exact provider-role CI invalidation — December 1, 2026

The native Windows LLVM/MSVC STL workflow and its read-only trigger validator
previously tracked `M3ToolProvider.java` and `M3ToolProviders.java` but
omitted the directly referenced `M3ToolCapability.java` enum. A change to
its role/slug mapping could affect native command selection without starting
the required Windows compiler/ABI smoke test. The Windows workflow now
includes the exact enum owner in its literal pull-request path list, and
`.github/scripts/verify-m3-llvm-windows-triggers.py` requires the same
owner in its closed set of 24 paths. Its pre-existing self-test has an
additional negative mutation that removes this exact path and must refuse.
The original read-only and native execution gates stay unchanged.

This is **CI trigger completeness**, not a successful Windows runtime test.
The original Windows LLVM22/MSVC STL installation, binary receipts, Clang
compiler semantics and Maven TaskRunner must still execute on the reviewed
commit. Upstream `hsoliwal/llvm-project` LLVM24 source build is a separate
Linux qualification; neither gate grants a native cache reuse contract.
