<!-- SPDX-License-Identifier: Apache-2.0 -->
# M3 Maven lint-all: full-source observations and loss-accounted repair focus

Status: opt-in syntax analysis and review-only diagnostic view. Versioned additions to
`m3.smart.lint-triage.v1`; existing Maven build goals, public contracts and
source analysis defaults remain unchanged.

## Two different selections

**Analysis selection** uses `m3.smart.lintRoot`, `m3.smart.lintPackages`,
`m3.smart.lintIncludes`, and `m3.smart.lintExcludes`. These can deliberately
restrict which Java sources are parsed. Such a run represents a **partial
analysis scope** relative to the checkout. Source counts and the original
selected-scope diagnostic array are always preserved in `lint-all.json`.

**Repair focus** happens *after* that analysis and does not recompile or
prune the full report. It uses `m3.smart.lintFocusPackages`,
`m3.smart.lintFocusIncludes`, `m3.smart.lintFocusExcludes`,
`m3.smart.lintCodePatterns`, `m3.smart.lintSeverities`, and
`m3.smart.lintBatchSize` (1..256). These are triage projections, never
permissions to suppress a build failure or skip tests. An empty focus selects
all observed findings; a restrictive focus is a review-only view.

Example, after installing the plugin:

```bash
mvn io.synexia:m3-smart-maven-plugin:0.1.0-SNAPSHOT:lint-all \
  '-Dm3.smart.lintRoot=src' \
  '-Dm3.smart.lintFocusPackages=com.acme.*' \
  '-Dm3.smart.lintFocusIncludes=main/java/**/*.java' \
  '-Dm3.smart.lintCodePatterns=compiler.err.*' \
  '-Dm3.smart.lintSeverities=ERROR' \
  '-Dm3.smart.lintBatchSize=32'
```

Relative `lintRoot` values resolve beneath the Maven **project base**, not
under the executing shell's current directory. Every source and repaired view
must stay within approved project-local, symlink-free output namespaces.

## Total finding accounting

The full `lint-all.json` records file and problem source identity, including
`packageIdentityKnown`. The synthetic javac identifier `<error>` is not a
reliably declared Java package. An absent package declaration is a valid
known unnamed package and must not be conflated with malformed syntax.

`lint-all-triage.json` includes:

- `selectedDiagnostics`: findings matching code, severity, path, and a
  sufficiently known package; batches refer to indices in the full report.
- `outsideFocusDiagnostics` and `outsideDiagnosticIndices`: findings known
  to be outside the focus (including mismatched code/severity).
- `unknownFocusDiagnostics` and `unknownDiagnosticIndices`: findings whose
  malformed package identity cannot be determined for package-focused
  classification. They are never discarded or counted as a clean module.
- `totalDiagnostics` and a SHA-256 digest of the unfiltered report bytes.

The invariant is exactly:

```
totalDiagnostics == selectedDiagnostics
                  + outsideFocusDiagnostics
                  + unknownFocusDiagnostics
```

Diagnostic references are zero-based, unique across all three dispositions,
and must cover the original selected-scope problem list exactly once. A
malformed package never becomes a guaranteed outside-focus finding merely
because javac returned a synthetic `<error>` identifier.

Source globs now use a bounded two-row dynamic-programming matcher. It avoids
regex backtracking on adversarial paths and preserves `*`, `?`, and `**`
semantics, including zero-directory globstars. The implementation is an
Apache-2.0 adaptation of the approach in Synexia's research-only
`ScopedRepairView` (hsoliwal/com.synexia PR #20550), with local 12,000-case
comparison against the previous Maven glob matcher and separate project
fixtures. A pattern match is only a selector, never a semantic proof.

## Trust and proof boundary

Java 21 `JavacTask.parse` reports syntax observations, not complete
compiler semantics. Results may be blocked by invalid toolchains, parser
limits, race failures or unavailable dependencies; no view may claim all
possible program errors. Full semantic compilation requires the Maven
reactor's resolved dependency/classpath closure, javac/ECJ original engine
receipts, producer status and staged artifacts. Keep unit tests, native/JNI,
ABI, binary/source compatibility, licensing, security and runtime as separate
proof owners. Do not run LLM-generated shell commands or automatically promote
its recipe nominations.

## Verification

Executable Java21 fixtures: `AllSourceLintTest`, `GlobEquivalenceTest`, and
`LintAllMojoContractTest`. The actual Maven-host workflow remains a separate
gate and must be reported as QUEUED/FAILED/NOT_RUN until real execution passes.
