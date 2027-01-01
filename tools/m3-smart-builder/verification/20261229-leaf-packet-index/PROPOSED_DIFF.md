<!-- SPDX-License-Identifier: Apache-2.0 -->
# Maven public-fork leaf-packet: index-preserving source discovery

Canonical owner: `hsoliwal/maven:tools/m3-smart-builder/scripts/gates/leaf_packet.py`, on public fork `master` SHA `1f6ddf1f207efec0a1fe7d5dcfa9deb7244aff07`, exact Git blob `194bcae6b6c38115adb1d3e7b4b6f83bfddc38dc`. Existing M3/MOP canon and leaf-packet owners are reused; no second parser, orchestration engine or recipe framework is admitted. No reviewed open PR was found with this specific leaf-packet/index fix on 2026-12-29.

## Defect hypothesis and RED control

The generator runs `git -C <repo> add -A -N` just before reading `git diff --name-status --no-renames <base>`. A command invoked to *inspect* changed Java source thereby alters the Git index (intent-to-add on untracked files), including non-Java paths, even when the subsequent packet is refused. The mere edit to the index violates source-custody and no-silent-mutation requirements. Capture `.git/index` SHA-256 and `git ls-files --stage` before/after an exact synthetic invocation; preserve separate diagnostic stdout and stderr, never log private file contents.

## Minimal owned leaf and contract

Replace index-mutating `git add -A -N` discovery only with read-only Git `diff --name-status -z --no-renames <base>` for tracked changes and `ls-files --others --exclude-standard -z` for genuinely untracked files. Include only added/modified `.java` paths, preserve deterministic Git-byte-order path ordering and the downstream packet schema, options, source/test classification, run/verification stages and external scripts. Refuse paths that cannot be faithfully written to the existing UTF-8 TSV packet (non-UTF8 or TAB/CR/LF) rather than silently corrupting the ledger. Do not change how `--pattern` requirements work in this bounded fix.

The old staging/index state must remain byte-identical after both successful packet generation and any refusal. Tests must cover tracked modification, untracked Java, ignored Java, non-Java untracked, existing staged changes, explicit intent-to-add entries, nested paths, Unicode and whitespace, tabs/newlines refusal, duplicate-free ordering and source-free refusal. Verify that original and amended selection return the same path roster for ordinary supported paths. Keep `M3Scale/MOP` single-writer and serial-construction → parallel-disjoint-probes → serial-join invariants intact.

## Stage and admission gates

Docs → inventory/source seals → independent RED reproduction → patch → diff → lint → Python compilation → tests → isolated runtime → fixed-point replay → source hashes → GitHub/Drive custody. No full Maven reactor or Windows/PowerShell claim without its runner. No original build/root policy or public APIs changed; no merge and no release admission. If full original source cannot be locally reproduced by its Git object, fail closed rather than claiming source-exact local validation. Final code is a draft PR only, with all unexecuted integration gates `NOT_RUN / HOLD`.

## Existing gate-stage residual (separate owning leaf)

The current packet still emits `verify.diff = git add -A -N && git diff --check` for later **explicit apply-mode** execution. That separate canon-gate stage can still write the index. This patch qualifies only read-only *proposal generation*, not end-to-end `CanonGate run` mutation freedom. Changing this later stage requires its own source-sealed downstream check (including untracked-file whitespace validation and caller expectations); it is not silently modified or claimed PASS here.
