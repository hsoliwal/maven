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
2. `upstream_archive_sha256<TAB>d96c2cc1736f4eb7fa43cb9bbdf56d93551a9ae0a9aadb9c99c3c3b2b712a234`;
3. six `tool<TAB>lowercase-sha256<TAB>absolute-selected-executable` lines for
   `clang`, `clang++`, `llc`, `opt`, `llvm-as`, `llvm-link`;
4. `windows_msvc_stl_cpp20_compile_link_run<TAB>PASS`.

The new **read-only, standard-library** `verify-m3-llvm-windows-receipt.py`
requires this exact ordered receipt, a real absolute installation home and
all six files at their expected `bin/<tool>.exe` paths. It hashes current
bytes in bounded chunks, rejects duplicate/malformed/incomplete records,
missing tools, unexpected paths, symlinks escaping the selected installation,
version/archive changes and missing real C++20 proof. It accepts canonical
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
and stays separate from upstream former package manager Windows LLVM 22.1.8. None of these
receipts authorizes native task output caching, M3DB reuse, a source/binary
ABI equivalence claim, Fortran runtime qualification or cross-SDK validation.

This is a bounded CI/evidence-only receiving diff. No canonical Synexia Java
source transformation was applied, no full repository/branch/PR history audit
is claimed, and merge must remain **DRAFT/HOLD** pending exact receiving-head
CI and the existing source/rights gates.

## Proven alias-path and bounded-memory follow-through (30 November)

The merged verifier from PR #336 checked only symlinks at the **leaf** receipt
and LLVM-home paths. Exact-source negative controls reproduced false success
for both an **aliased receipt parent directory** and an **aliased LLVM
installation parent directory**. A relative receipt also passed. A fourth
control simulated a Windows junction parent. After adding four refusal test
methods, the unchanged source failed exactly those four new cases; the
original 17 cases still executed.

The corrected verifier requires an **absolute receipt path** and inspects
*every ancestor component* of both the receipt and selected LLVM installation.
It refuses symbolic links, Python-recognized Windows junctions, and Windows
reparse points through `st_file_attributes & 0x400` as a compatibility
fallback for Python versions without `Path.is_junction`. An **executable file**
symlink contained wholly within the selected installation remains permitted
when its actual SHA-256 matches the recorded digest. Failed/inaccessible path
inspection cannot authorize a success.

Another independent negative control proved that the original verifier called
`Path.read_bytes()` before checking `MAX_RECEIPT_BYTES`. That allowed
unbounded allocation for an attacker-controlled oversized receipt. Its read
is now **bounded at 32 KiB + one refusal byte**. Executable hashing remains
streamed in 1 MiB chunks. Two additional tests verify the reparse-attribute
fallback and that a sparse multi-megabyte receipt is refused without calling
`Path.read_bytes()`.

The full **23-method** synthetic test suite passed three complete serial
runs under Python 3.13, with no skips, errors or failures and unchanged source
hashes between runs. The control captures include the original failure modes,
the new source's exact Git blob identities and repeated read-only results.
This is local path/memory contract verification, **not** Windows-hosted
PowerShell, LLVM binary provenance, or a full native Maven build. Those gates
remain **NOT_RUN / HOLD** while Actions checks are not available. A merge
does not retroactively qualify the earlier missing runtime evidence, and this
change makes no native cache/M3DB admission decision.

## Original LLVM tool role and `bin` directory alias custody (30 November)

After PR #338 merged, the exact source verifier (Git blob
`5521cee6de9b3b55037ad5f3021dc6a9785ff01d`) still checked aliases
for the **installation root**, but did not inspect the selected **`bin`
directory** or restrict **individual executable file symlinks** by LLVM role.
Matching preflight SHA-256 values alone could not detect a tool-selection
identity error when the receipt consistently described an unexpected alias.

Two genuinely observed false accepts on the unchanged merged code:

- A `bin` directory symlink pointing to another directory **inside** the
  same LLVM home; all six canonical paths, digest records and native-smoke
  fields still matched.
- A forged `opt.exe` file symlink to `clang.exe`, with the recorded
  `opt` digest recalculated to match Clang's bytes. The original verifier
  returned six successful digests, although the optimizer's executable
  identity had been replaced by a compiler. Likewise, `clang++.exe` pointing
  to an unrelated original LLVM tool was accepted.

The verifier now calls the existing symlink/junction/reparse-point ancestor
guard on the **actual executable parent directory** before hashing. It
rejects unapproved **file symlinks** for every role except the existing
documented `clang++.exe` → `clang.exe` same-installation alias. That
narrow compatibility is preserved: Clang's driver dispatch uses
`argv[0]`; no flag or command vector is rewritten. Unexpected Windows
file reparse points, including non-symlink native aliases, fail closed.
The original `clang++.exe` symlink-outside-home refusal remains unchanged.

Six new negative tests cover the real in-home `bin` directory alias, real
`opt` → `clang` substitution, real `clang++` → `opt` substitution,
simulated Windows tool-file reparse attribute, simulated Windows `bin`
junction/reparse attribute and an actual subprocess test refusing a
misaliased optimizer without printing a false PASS transcript.

**Prepatch negative control:** exact merged source, new 29-method suite:
**6 FAIL / 23 PASS**; every failure was an unintended false acceptance.
**Postpatch:** all **29/29 tests PASS**, three complete serial Python 3.13
runs, retaining the original 23 source test methods and the legitimate
in-home `clang++` → `clang` positive contract. Both tested source files
were independently matched to the merged Git blobs before modification;
the code diff affects only the path-admission atom. No standard LLVM
binaries, C++/JNI, Maven core, TaskRunner, native output-cache, M3DB,
public ABI, tool selectors or CI matrix are modified.

**Admission remains HOLD:** Linux simulation of Windows reparse-point flags
is not a real NTFS junction execution, and neither this proof nor the
historical LLVM fork source-build test qualifies Clang 22/MSVC, Windows
native Maven execution, updated source-built ORC/JNI or the full reactor.
Actions currently has no receiving-head check run. This is an additive
read-only verifier improvement, not artifact-origin attestation or a
guarantee against concurrent file replacement.

## Cross-role hard links and canonical path admission (1 December 2026)

A later exact-source audit of the merged [PR #341](https://github.com/hsoliwal/maven/pull/341)
receipt verifier reproduced two further successful admissions of incorrect
native tool roles, despite the symlink and Windows junction guards:

- `opt.exe` was a **hard link** to `clang.exe`, and `llvm-as.exe` could be a
  hard link to `llvm-link.exe`. Neither hard link has the symlink/reparse
  attribute; both were accepted when their self-consistent receipt digests
  were recalculated. These represent different original LLVM operations
  and must never be treated as interchangeable native executables.
- An absolute receipt path containing `..` was accepted. An LLVM-home path
  containing `..` was only rejected later as a mismatched compiler path
  rather than by an explicit canonical-location admission rule.

The bounded correction keeps the previously supported source, API and
native contracts: after validating each original `bin/<role>.exe` path it
uses `stat().st_dev` and `stat().st_ino` to refuse **two selected LLVM
roles with the same filesystem file ID**, except the one documented
`clang`/`clang++` driver pair. If file IDs are unavailable and a
non-Clang tool reports multiple hard links, it fails closed rather than
asserting unverified role uniqueness. It also rejects `..` path
components in the absolute receipt and LLVM installation-root spellings
before inspecting either file tree.

The existing legitimate `clang++.exe` → `clang.exe` **file symlink**
remains admitted under the previous exact-target condition, and its new
**hard-link** equivalent is also explicitly tested and retained.
The original selected paths, six exact SHA-256 checks, bounded receipt
read, Windows junction/reparse restrictions, test command vectors,
native-cache exclusion and upstream installer pin are unchanged.

The local test-first negative control ran the merged byte-exact Python
verifier with five additional cases (four negative, one positive). It
reproduced **four original failures / 30 successes**; both unintended
hard links passed the old verifier, and noncanonical paths were not
refused by their explicit path-admission gate. After the correction the
full **34/34** suite passed in **three consecutive serial** Python 3.13
runs, without removing any of the existing 29 cases. The exact verified
candidate Git blobs and test logs are recorded in the receiving PR.

**Limit:** inode comparison detects cross-role identity sharing among
the six selected tools, not hard links to unrelated/unselected files,
tool functionality, executable origin, signatures, changes between
the verification and the eventual native run, or arbitrary filesystem
races. It is not a signed Windows LLVM source/binary provenance proof.
A real Windows NTFS/Clang 22.1.8/MSVC execution, Maven native tests,
the current reactor, complete history/rights audit and Synexia recipe
qualification remain **NOT_RUN / HOLD** until actually executed.

## File-ID availability and unselected external hard links — 1 December 2026

The earlier six-tool role comparison was scoped to **hard links among six
selected LLVM names**. A test-first review of that exact proposed verifier
also found a non-Clang `opt.exe` hard-linked to a **seventh, unselected
file outside the chosen installation** was admitted with a self-consistent
digest. The same verifier admitted a simulated `st_ino=0` (unknown file
identity) and `st_nlink=0` (no linked directory entry) for an otherwise
valid `opt.exe`. These three cases are **false accepts under the
fail-closed source/role identity contract**, not evidence of a compromised
GitHub runner or a verified third-party binary signature.

The canonical owner is [Synexia recipe PR #19808](https://github.com/hsoliwal/com.synexia/pull/19808),
packet `m3-llvm-windows-receipt-file-id-20261201`, reusing the existing
`M3HashPinnedTextSnapshotRecipe`. The exact two-source hash-pinned
preimages are the product PR #344 Git blobs
`27feb9b52277790fa4b0ec1fe6b2b4ac27034bd8` (tests) and
`0bac865336b9601e77cf7a9e82813e136fad60d5` (verifier). Its reviewed
postimages are `e1b3d2a6be3f0306af86a4e70e30e544ed67fa43` (37 tests)
and `f82183b34eeafb868a0692fa236617da15d1e01a` (verifier). The
sorted SHA-256 manifest, complete before/postimage templates, and an
OpenRewrite Java21 fixed-point/atomic-refusal JUnit test are stored with
that canonical recipe, **not** as another Maven production rewriter.

The verifier now refuses `st_ino <= 0` and `st_nlink < 1` for every
selected executable. **Non-Clang roles must report exactly one hard link.**
The existing `clang.exe` / `clang++.exe` role-sharing exception remains
unchanged, including their real hardlink and documented compatible symlink
cases. Every existing tool path, SHA-256 digest and native output-cache
refusal remains authoritative. This is conservative: a legitimate extra
hard link on an otherwise sound non-Clang Windows installation will now
require separate qualification rather than silent acceptance.

**Executed local controls:** 34 original tests passed; adding three
negative cases gave exactly **3 failures / 34 passes** on the unchanged
source. After the narrow correction, **37/37 passed three consecutive
Python 3.13 runs**, with both local source Git identities unchanged
through replay. **NOT_RUN:** canonical Java21 OpenRewrite SDK/JUnit,
actual Windows NTFS/Clang22.1.8/MSVC compiler/linker, original Maven
native integration, full reactor and the complete history/rights gate.
GitHub Actions has no newly observed qualifying run. A receipt validated
against locally generated hashes is **not** independent source-to-binary
attestation, and neither this correction nor synthetic tests authorizes
M3DB/native task reuse. Keep receiving PR #344 and canonical PR #19808
**DRAFT/HOLD** until those gates actually pass.

## 2 December 2026 source-only receiving qualification

**Observed Maven master:** `b9f0eee85d86db3a68c9d49cc6a8cdc486847712`.
**Receiver before this evidence-only update:** `829945805df617498f5ee416083af123c6a1eb8e`.
**Canonical recipe owner:** [Synexia PR #19808](https://github.com/hsoliwal/com.synexia/pull/19808),
packet `m3-llvm-windows-receipt-file-id-20261201`.

The exact archived Maven receiver Python postimages were extracted again on
2 December and independently hashed:

- `.github/scripts/test_verify_m3_llvm_windows_receipt.py`:
  SHA-256 `5b05f02d1a427230a03b355847136c5af3e4401905aed530a5d9ae1f0d1bdd59`,
  Git blob `e1b3d2a6be3f0306af86a4e70e30e544ed67fa43`.
- `.github/scripts/verify-m3-llvm-windows-receipt.py`:
  SHA-256 `f04b094c1dcb8133cdeacb80bf382e939b3b988d965533cdde43cb4ac5ae4bc2`,
  Git blob `f82183b34eeafb868a0692fa236617da15d1e01a`.

A fresh `python3 -B -m unittest -v test_verify_m3_llvm_windows_receipt.py`
executed all **37/37 tests** against these exact unmodified source bytes,
including the extra-external-hardlink refusal, zero-inode and zero-link
negatives, the Clang/Clang++ compatibility positives, and the original
bounded-read, directory-symlink and subprocess refusal contracts.
The local environment was Python 3.13.5 / Linux. It does **not**
qualify Windows native filesystem behavior.

The 2 December Maven `master` Java CI was observed **queued** (run
[46862548949](https://github.com/hsoliwal/maven/actions/runs/46862548949));
its `initial-build` job was still queued, not passed. As of this source
check, PR #344 itself had **zero** check runs and workflow runs on its
then-current head. This evidence-only update intentionally leaves the two
exact Python source images, Synexia two-file hash manifest, and native
cache/M3DB restrictions unchanged. It is also a new pull-request synchronize
event requesting native qualification, not a substitute for it.

**HOLD** until the reviewed receiving-branch CI actually executes the
Windows Clang22/MSVC/native Maven path, the canonical OpenRewrite Java21
recipe executes and verifies exact fixed-point emission, and complete
cross-runtime/source/rights checks are available. A queued or skipped
Actions job is not a passing result. No merge is approved by this note.

## December 2 hosted Windows receipt fixture cross-drive regression

Maven PR #343 executed the original Windows LLVM22/MSVC proof
[run 46884246561](https://github.com/hsoliwal/maven/actions/runs/46884246561),
job 143471067500. Checkout and native owner-trigger checks passed.
The Windows binary receipt negative-test suite failed in
`test_relative_receipt_path_refused` **before calling the actual verifier**:
the temporary receipt was on drive `D:` but `Path.cwd()` was on
a different Windows drive `C:`. Python's
`os.path.relpath(self.receipt, Path.cwd())` cannot compute a
relative path between two volumes and raised
`ValueError: path is on mount 'C:', start on mount 'D:'`
(or reversed drive order depending on runner paths).

The candidate test uses `Path(self.receipt.name)`, a portable
relative basename that exercises **the same** actual
`GATE.verify(relative, self.home)` and keeps
`assertFalse(relative.is_absolute())` and
`assertRaisesRegex(ValueError, "relative")`. It removes no
method, changes no real binary, does not alter working directory,
and does not change the fail-closed receipt-verification code.
Other tests still use `os.link` to prove hard-link refusals.

Because this preflight unit test failed, CI correctly skipped the
original LLVM22/Clang/MSVC installation and Maven native runtime.
The workflow's `if: always()` post-native identity step
subsequently refused a missing native receipt; this is expected
and must not be mistaken for a second independent compiler defect.
The prior Linux Python 37/37 pass does not qualify Windows.
Real Windows reexecution, original ABI/TaskRunner test and
canonical OpenRewrite Java21 SDK are still **HOLD/NOT_QUALIFIED**.

## Full Windows distribution archive correction (8 December 2026)

The December 4 Windows qualification exposed a concrete tool-inventory mismatch:
the pinned LLVM-22.1.8-win64.exe package installation completed, but
C:\\Program Files\\LLVM\\bin\\llc.exe was absent. The native receipt
therefore correctly failed closed before Maven TaskRunner execution. This was
not repaired by relaxing the six-tool receipt contract.

The receiver now uses the official full upstream Windows archive
[clang+llvm-22.1.8-x86_64-pc-windows-msvc.tar.xz](https://github.com/llvm/llvm-project/releases/download/llvmorg-22.1.8/clang%2Bllvm-22.1.8-x86_64-pc-windows-msvc.tar.xz).
Its pinned SHA-256 is
d96c2cc1736f4eb7fa43cb9bbdf56d93551a9ae0a9aadb9c99c3c3b2b712a234. The workflow downloads the archive, verifies its digest
before extraction, checks the expected extracted directory and all six
executables, then performs the original real C++20/MSVC STL compile/link/run.
The receipt records upstream_archive_sha256; the verifier rejects the old
installer record and any archive digest other than the pinned release value.

The selected extracted home is exported as both M3_LLVM_WINDOWS_HOME (for
post-native receipt verification) and M3_POLYGLOT_LLVM_TEST_HOME (for the
original Maven native TaskRunner). The receipt verifier remains read-only and
continues checking exact ordered records, absolute selected paths, hashes,
path aliases, file identities and the C++20 execution witness. A synthetic
pass or archive digest alone is not Windows native qualification; the hosted
Windows job must still complete the real native tests and post-native receipt
closure.
