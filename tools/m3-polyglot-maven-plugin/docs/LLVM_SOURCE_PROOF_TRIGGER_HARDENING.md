<!-- SPDX-FileCopyrightText: 2026 Contributors to the Synexia Project -->
<!-- SPDX-License-Identifier: Apache-2.0 -->

# Exact-fork LLVM source-proof: fail-closed trigger qualification

## Reviewed baseline and ownership

Maven receiving commit: `5f0a0f1bbc60c0d84dccdff2e27fed694881678f`.
Before-change verifier Git blob: `9c859b43e22e5d4313e9acbb94617bffb79d77d8`.
Before-change workflow Git blob: `18914a33fd101dcdd2f5eb1caf3e5af5fd76ddf0`.

This is a verification-only change to the existing
`.github/workflows/m3-llvm-fork-source-proof.yml`; it neither changes
Maven Core, the original LLVM/CMake/Ninja build, compiler arguments,
the public M3ToolProvider SPI, the Clang AST frontend, nor M3DB/CAS
cache-admission rules. The source donor stays pinned to
`hsoliwal/llvm-project@591f3d1edf0a9ee718d17a0ee70dd013b3c01908`.

## Reproduced bypass and required behavior

The original trigger verifier incorrectly accepts a duplicate top-level
`on:` mapping after `jobs:`, a non-master push branch, a restricted
pull-request branch and removal of manual dispatch. A YAML loader can
replace the earlier `on:` on duplicate input, eliminating real source
build scheduling while returning an apparent verification success.

The new verifier must require exactly one canonical top-level `on:`,
`push`, `pull_request`, and `workflow_dispatch`; only
`push.branches: [master]` is admitted, with unrestricted pull requests.
Both path lists must be identical and contain the 31 literal, required
source-owner paths, including the verifier, this document and its
negative regression test. Duplicate, negated, wildcard, aliased or
unknown syntax fails closed. Required source paths and their ancestor
directories must exist without symlinks.

The workflow runs the Python standard-library regression tests followed
by the read-only verifier **before** fetching and compiling LLVM. The
original native refusal checks, including PR #273's unreadable-directory
and failing-find cases, remain byte-identical. No second source-build
system, scheduler or provider is introduced.

## Ordered acceptance and release boundary

1. Inventory the exact Git heads and file blobs; document before code.
2. Apply the minimal patch without changing existing LLVM native steps.
3. Lint/diff check; Python syntax; negative tests; full YAML and Bash
   structural checks; read-only CLI runtime.
4. Verify pre/post SHA-256, Git blob identity and second-run idempotence.
5. Require actual hosted exact-head LLVM 24 Clang/Clang++/llc compilation
   and Maven native integration evidence before qualification or merging.

A synthetic owner-path fixture demonstrates only trigger verification,
not Maven compilation or an LLVM source-to-binary build. A queued,
cancelled or skipped GitHub workflow does not qualify native binaries.

## 2026-12-01: Provider capability owner completes the source-proof trigger closure

The original trigger registry admitted **30** literal owners and ran the genuine
LLVM build for changes to `M3ToolProvider.java` and the native tool-provider
implementations, but omitted the directly referenced
`tools/m3-polyglot-maven-plugin/src/main/java/io/synexia/maven/polyglot/M3ToolCapability.java` enum. A change to the enum's role slug
or parser could alter how `compiler`, `linker`, `optimizer`, `assembler`
and `transpiler` commands are selected without scheduling the pinned-fork
source-built native proof. This is a CI invalidation gap, not a known
production compiler defect.

This bounded additive correction makes the role enum the **31st required
source owner** in both `master` push and PR path filters and in the existing
`verify-llvm-fork-source-triggers.py` authority. Its existing Python
contract suite now rejects removal of the path from both event filters and
from the declared source-owner inventory. No new workflow, Maven tool provider,
native cache admission or compiler code is introduced.

The independent LLVM source-build run
[45626634367](https://github.com/hsoliwal/maven/actions/runs/45626634367)
passed for Maven commit `c37de95cd846c8257209e1789164e78e54f2474a`
under JDK 21 and JDK 17; the downloaded 27-file archive SHA-256
`7c6ce40acb76754bcae295ab27e353ee00f1b09e4b96081ddf67dd08a96c0a52`
was independently matched to GitHub's recorded artifact digest.
Its source-built Flang result remained `NOT_RUN`. The current receiver
baseline `03f0fd53e69c2af9d5e31e84ef55232d0f4e808e`
is 203 commits ahead of the historical tested commit, so that passing
run is **not** an exact-head release pass for the current receiver.

The upstream source pin remains
`hsoliwal/llvm-project@591f3d1edf0a9ee718d17a0ee70dd013b3c01908`;
LLVM source/build evidence and native provider cache-refusal rules are unchanged.

## 2026-12-02: Fail closed on symmetrical unregistered proof owners

The original Linux source-trigger verifier tested **missing** required owners and
cross-event symmetry, but silently admitted an additional unregistered path
when that same literal path appeared in both the push and pull-request owner
lists. Such a path was not checked by `validate_owners()`, yet the verifier
could still report `PASS: 31 mandatory owners` for a 32-path trigger set.
The Windows guard already required exact owner-set equality.

The corrected Linux validator now explicitly refuses any path outside its
31 reviewed `REQUIRED` owners, as well as missing owners. Its existing
Python unittest adds a source-specific negative fixture that injects the
*same unregistered path in both event lists*; the unmodified verifier
accepted that fixture, while the corrected guard rejects it. Legitimate
new native source owners must first be added deliberately to both workflow
path lists **and** to the reviewable registry with tests; source paths cannot
be silently admitted by YAML edits alone. No registered owner or compiler
execution contract is removed.

The authoritative sealed OpenRewrite manifest and postimage fixtures were
updated in canonical Synexia before copying the exact outputs to Maven.
This is a strict CI configuration contract correction, not a new native
compiler proof, release pass or artifact-cache admission. Current-head
Linux nine-tool LLVM24, Windows LLVM22/MSVC and Java21 SDK execution remain
subject to their independent hosted evidence gates.
