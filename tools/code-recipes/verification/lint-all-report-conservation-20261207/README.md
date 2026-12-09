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
owners, append-only develop history and review-only PR state (see immutable evidence custody below).

## Immutable evidence license and custody (2026-12-09)

The seven named log/TSV records below are original project-generated PR #368
verification evidence accompanying this Apache-2.0 contribution. They are data,
not source files, and retain the original contents, upstream names and
provenance. Adding a header would change their historical bytes and TSV
structure. The root RAT configuration therefore contains only these exact
file exceptions; the existing root Enforcer validates each normalized UTF-8
SHA-256. No source, tests, or other records are exempted by this change.

| File | Original Git blob | SHA-256 (UTF-8, UNIX line endings) |
| --- | --- | --- |
| `JAVA17_TARGET_20_CASES.log` | `ae559be240020387e632e2b27b57ca9e8040b59b` | `ff00206df6b720aad2b3d6ba17498dd5a3710bfa6fe397d3f49f3689b17a6d93` |
| `JAVA21_20_CASES.log` | `ae559be240020387e632e2b27b57ca9e8040b59b` | `ff00206df6b720aad2b3d6ba17498dd5a3710bfa6fe397d3f49f3689b17a6d93` |
| `LOCAL_JDK21_RECIPE_REPLAY.log` | `bcb3cdc733e6f8991a2897659eefccc4f85f2fcc` | `5f530ffaef257ab97491c03625a1f1e14f65d37beb0a2ef30b5d9d35b964abf8` |
| `OWNER_MATRIX.tsv` | `15105630db5497955f3c5fa551f8278b5dba0765` | `1eb41a5d53c09b59555f6079e250610fc5c132f136cb2268cb13ca82df4c161a` |
| `P0_DEFECT_AND_ADMISSION.tsv` | `c10b7561b80cfd211a71b9b5dd0c4202916ddd0e` | `9971d7c9ce7641b0936071b5bf56b2ae3a2057a7eecf139a99f31da3ff8e71a9` |
| `SOURCE_CUSTODY.tsv` | `0229110166ef0a6b2880533d684bf79231b27929` | `a7844a6e72f4f3cd77adff5d7b9a0ddffbdbe76c7c234cabe760870ca8376ac2` |
| `STATUS.tsv` | `bc2316a751d44dd07c1cc7a0525dc7cc2117fb65` | `0afc92ebad548ad86c01671b00eac01468afbf85b893a15e8cb8c5c3d1af4f6b` |

License provenance: this directory's original Apache-2.0 README and the
project's LICENSE/NOTICE, with original contribution and execution lineage
in PR #368 and the linked Synexia donor. The raw records remain unchanged.
The hosted RAT failure on PR #378 is recorded at
https://github.com/hsoliwal/maven/actions/runs/47855420375/job/146754937666.
