<!--
SPDX-FileCopyrightText: 2026 Contributors to the Synexia Project
SPDX-License-Identifier: Apache-2.0
-->

# Windows LLVM binary receipt closure for Maven native CI

**Status: proposed, additive, no production Maven or LLVM code changes.**

## Observed gap and scope

Maven PR #323 established a pinned upstream Windows LLVM 22.1.8 preflight and
wrote a `host-binary-receipt.tsv` with the six selected executable digests. Its
separate qualification workflow rechecked tool digests after invoking the
original Maven native regression. PR #333 then reused that preflight in the
**main** Java CI full-build and integration-tests Windows lanes without the
post-build digest check. Merely selecting a tool at job start does not prove the
same executable bytes remained installed after native test execution. This is
an **evidence closure gap**, not proof of an actual binary replacement.

The canonical receipt has exactly nine records, in this order:

1. `host_toolchain<TAB>LLVM 22.1.8`;
2. `upstream_installer_sha256<TAB>16e5709785fef73c854646241c4a92c5cd574318d1b33c63330dd7721903e55c`;
3. six `tool<TAB>lowercase-sha256<TAB>absolute-selected-executable` lines for
   `clang`, `clang++`, `llc`, `opt`, `llvm-as`, `llvm-link`;
4. `windows_msvc_stl_cpp20_compile_link_run<TAB>PASS`.

The new **read-only, standard-library** `verify-m3-llvm-windows-receipt.py`
requires this exact ordered receipt, a real absolute installation home and
all six files at their expected `bin/<tool>.exe` paths. It hashes current
bytes in bounded chunks, rejects duplicate/malformed/incomplete records,
missing tools, unexpected paths, symlinks escaping the selected installation,
version/installer changes and missing real C++20 proof. It accepts canonical
LF or CRLF text, and an in-installation `clang++` symlink to `clang` when the
recorded digest matches. It never rewrites the receipt or binaries.

## Integration

- The separate Windows qualification workflow invokes its existing
  `verify-m3-llvm-windows-triggers.py` before native installation, runs the
  new 17-method synthetic/adversarial Python suite, then after the original
  `LlvmCompilerIntegrationTestMain --required` invokes the same shared receipt
  verifier. This replaces the older duplicated post-run PowerShell digest
  snippet without removing any original native assertion.
- Main Java CI `full-build` and `integration-tests` retain their original
  Windows-only pin/install and Maven commands. Both execute the synthetic
  suite before installing LLVM and **always** invoke the shared receipt
  verifier after their Maven work, including when the build fails. Each
  Windows lane captures the verifier's ordered six-tool SHA-256 output in
  `post-native-binary-identity.log`, retained alongside the original
  `host-binary-receipt.tsv` even on Maven failures. This does
  not skip, suppress or change a Maven goal. Other operating systems are
  untouched. JDK 27 remains non-blocking under the pre-existing #333 policy;
  this change does not expand the admission of that experimental leg.
- The Windows source-owner trigger inventory includes both new Python source
  files, so modifying either invalidates the Windows qualification. The
  existing trigger self-test retains its 21 original adverse mutations and
  adds three checks for always-run post-build receipt/log retention (24 total).


### Retained post-build witness

The CLI writes a fixed seven-line transcript to standard output: one
`PASS: Windows LLVM 22.1.8 ...` admission line followed by exactly six
`tool<TAB>sha256` lines in the canonical driver order. The Windows workflow
pipes this output through PowerShell `Tee-Object` to
`post-native-binary-identity.log`, next to the original preflight TSV and,
for the standalone workflow, the original Maven native execution log. The
same failure-to-success transcript is refused by two CLI subprocess tests:
a changed `llvm-link` cannot print `PASS`, and a successful run must print
the six expected hashes. The wrapper fails if the child exit code is nonzero
or the transcript file is missing; the retention step is separately
`always()`.

Two recorded SHA sets make **offline evidence review** possible; they are not
a remote signature, proof that binary files never changed between samples,
or a substitute for the original C++/IR compiler/link/run transcripts.
The preflight TSV and post-build text are kept together by each Windows
lane's GitHub Actions artifact. No generated evidence is added to the Maven
workspace or native output cache.

## Evidence and non-equivalence

All new synthetic tests execute locally without LLVM installed; they are a
mechanism/refusal qualification, **not** Windows host execution. The original
C++20/MSVC STL compile/link/run, Maven native tests, Windows post-build hashes,
full Java CI and actual optional provider ABI remain **NOT_RUN** until Actions
resumes. The previous November 25 Linux JDK 17/21 exact-source proof built
LLVM from `hsoliwal/llvm-project@591f3d1edf0a9ee718d17a0ee70dd013b3c01908`
and stays separate from upstream Chocolatey Windows LLVM 22.1.8. None of these
receipts authorizes native task output caching, M3DB reuse, a source/binary
ABI equivalence claim, Fortran runtime qualification or cross-SDK validation.

This is a bounded CI/evidence-only receiving diff. No canonical Synexia Java
source transformation was applied, no full repository/branch/PR history audit
is claimed, and merge must remain **DRAFT/HOLD** pending exact receiving-head
CI and the existing source/rights gates.
