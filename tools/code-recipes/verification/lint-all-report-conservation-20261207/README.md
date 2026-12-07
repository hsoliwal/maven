<!-- SPDX-License-Identifier: Apache-2.0 -->
# PR #368: source-bound reporter correction — exact-source local proof

**Review-only / HOLD.** This directory is the actual Maven fork's immutable
source-custody and local witness deposit, separate from prior Synexia source
archives and from Maven's original compiler/analyzer providers.

- Code PR: https://github.com/hsoliwal/maven/pull/368
- Native CLI/compiler owner: merged PR #367, master merge
  `be265dfddafab45d3480df1e398fabbc4689295c`.
- Independent syntax/repair-focus owner: draft PR #366, unmerged.
- Donor and broader convergence owner: https://github.com/hsoliwal/com.synexia/pull/20579
- **Scoped source and evidence ZIP v5:**
  https://drive.google.com/file/d/1c-KSpPXiR_lDF98yd18EMzPn9He4Qihi/view
  SHA-256 `49c8a434b64d68f12e6901daba6e54fe14a84d7c8ce51628dad89f66fbffdcb5`,
  4,793,145 bytes. This is a *companion* nested v4+PR368 archive, not the
  broader Synexia V13 M3 Smart Build master.
- Broader existing Synexia production/receipt plan: `v5` producer,
  `v6` host-event ledger, `v6-publication-isolation`,
  `v13-planned-receipts`; their sources remain separate research candidates
  and are not silently spliced into PR368.

**Actually executed**: original merged source and postimage Git blob verified;
actual candidate, Maven ten type-only API stubs and JUnit bridge compiled with
Java21 strict `-Xlint:all -Werror`, 20/20 source-level cases; same JDK21 host
compiled Java17 target and ran another 20/20. Source-bound replay produced the
exact candidate. A separate YAML parser simulation applied 28 case-sensitive
OpenRewrite text atoms and verified exact postimage and second-pass fixed point.
This is **not actual OpenRewrite execution**, not full Maven, and not JDK17
host proof. The actual Maven JUnit and RewriteTest tests run only in the hosted
workflow when it executes successfully.

The patch does **not** complete original full unfiltered producer results,
per-invocation/source/toolchain freshness, or no-invalid-artifact-publication.
Native `--lint-all install/deploy` behavior requires isolated negative proof.
Pending source-context and release gates are recorded in `STATUS.tsv` and
`P0_DEFECT_AND_ADMISSION.tsv`. Preserve public interfaces, original analyzer
owners, append-only develop history and review-only PR state.
