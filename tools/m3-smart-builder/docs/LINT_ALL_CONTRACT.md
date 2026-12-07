<!-- SPDX-License-Identifier: Apache-2.0 -->
# M3 lint-all: full-reactor syntax diagnostics with package and glob selection (v2)

The fork's opt-in **m3:lint-all** goal independently parses Java sources, even
when other modules would fail compilation. This is an **explicit diagnostic
pass**, not a replacement for Maven verify, Maven Compiler Plugin, Checkstyle,
PMD, SpotBugs, OpenRewrite, or dependency-aware type checking. It does not
modify sources or run an LLM.

## Explicit invocations

After packaging/installing m3-smart-maven-plugin locally, run from the
reactor root:

~~~sh
# Whole checkout (default lintRoot=the invoked project's base directory)
mvn io.synexia:m3-smart-maven-plugin:0.1.0-SNAPSHOT:lint-all

# Focus one package, including descendants, across modules
mvn io.synexia:m3-smart-maven-plugin:0.1.0-SNAPSHOT:lint-all \
  '-Dm3.smart.lintPackages=com.acme.core,com.acme.ast.*'

# Combine packages and source globs; comma-separated rule lists
mvn io.synexia:m3-smart-maven-plugin:0.1.0-SNAPSHOT:lint-all \
  '-Dm3.smart.lintPackages=io.synexia.maven.smart.*' \
  '-Dm3.smart.lintIncludes=**/src/main/java/**/*.java,**/src/test/java/**/*.java' \
  '-Dm3.smart.lintExcludes=**/*Generated.java,**/legacy/**' \
  '-Dm3.smart.lintFailOnError=false'
~~~

On Windows PowerShell, quote each -Dkey=value argument as a single string.
The m3.smart.lintRoot property optionally sets another directory **inside the
checkout** (e.g. src/main/java for a module-only scan). All include/exclude
globs are relative to that selected root with slash (/) separators, not
necessarily relative to a package or a Maven module.

## Selection contract

| Property | Default | Meaning |
| --- | --- | --- |
| m3.smart.lintRoot | Project base | Reactor or subtree root for eligible Java files |
| m3.smart.lintPackages | blank (all) | Comma-separated declared Java package prefixes; com.acme and com.acme.* both include com.acme and subpackages; * selects all; (default) selects the unnamed package |
| m3.smart.lintIncludes | blank (all) | Comma-separated positive file globs. * matches within one path segment; ? matches one character; ** matches across segments, with **/ matching zero or more directories |
| m3.smart.lintExcludes | blank (none) | Comma-separated negative globs; always applied after positive patterns |
| m3.smart.lintFailOnError | false | Fail the explicitly invoked goal after preserving the diagnostic report when parse errors are present |

Multiple includes and multiple package prefixes are unions *within* their
category. Package and path filters form an intersection, and excludes subtract
from it. Package selection examines the Java AST's declared package **after
parsing**, not directory naming. Syntax errors in a malformed package declaration
can prevent package matching. The report separately counts excluded error-bearing
files whose parsed package name is blank (unresolvedPackageFiles); this count
can include truly unnamed-package files, so it is a diagnostic cue, not proof
of unresolved package identity. Use a path-only pass for complete syntax coverage.

Selectors are limited to 64 rules per dimension, 256 characters each.
Absolute, escaping, regex, or backslash-based path patterns are refused;
recognized file patterns are bounded glob syntax, not arbitrary regexes.
The source walk never follows symbolic links. It excludes .git, target, and
build subtrees, and bounds source count (100,000), directory count (100,000),
per-source size (4 MiB), and diagnostics (100,000). Limit violations fail
explicitly rather than silently truncating evidence. A selection matching zero
Java files emits a warning, not a false claim of a clean full-source scan.

## Full observations versus targeted repair focus

The `lintPackages`, `lintIncludes` and `lintExcludes` selectors restrict **which sources are parsed**. By contrast, `lintFocusPackages`, `lintFocusIncludes` and `lintFocusExcludes` select a **post-analysis repair view**, leaving the full diagnostic collection intact. The latter is preferred for LLM repair batches. The report retains selected, outside-focus and UNKNOWN finding indices with an exact sum invariant, and resolves relative `lintRoot` values from the Maven project base. Paths use a bounded DP glob matcher rather than untrusted regex backtracking. See [scoped repair-view contract](SCOPED_REPAIR_VIEW_CONTRACT.md).

## Diagnostic views and one-iteration repair batches

The full syntax report is always distinct from its focused batch view. The
linter exposes these additional optional, post-collection properties:

| Property | Default | Effect |
| --- | --- | --- |
| m3.smart.lintCodePatterns | blank (all) | Comma-separated compiler diagnostic code globs, for example compiler.err.* |
| m3.smart.lintSeverities | blank (all) | ERROR, WARNING, MANDATORY_WARNING; multiple selections separated by commas |
| m3.smart.lintBatchSize | 64 | Number of diagnostic references in each batch, from 1 through 256 |

Example (after installing the plugin):

~~~sh
mvn io.synexia:m3-smart-maven-plugin:0.1.0-SNAPSHOT:lint-all \
  '-Dm3.smart.lintPackages=com.acme.*' \
  '-Dm3.smart.lintCodePatterns=compiler.err.*' \
  '-Dm3.smart.lintSeverities=ERROR' \
  '-Dm3.smart.lintBatchSize=32'
~~~

The first receipt, target/m3-smart/lint-all.json, retains *all* parse findings
from the source selection even if the view's code or severity rules do not match.
The second receipt, target/m3-smart/lint-all-triage.json, contains an input
report SHA-256, the view policy, total/selected/not-selected counters, and
deterministic package+code+severity batches whose diagnosticIndices refer
to the full report's zero-based diagnostics array. This reduces duplicated
messages in prompts without suppressing original evidence.

Compiler-code and package co-occurrence do NOT authenticate shared root causes.
The planner never runs a model, changes a source, chooses a command or claims
compiler semantic, runtime, JNI or API contract proofs. More structural and
semantic scopes are planned in the [whole-repository design](WHOLE_REPOSITORY_DIAGNOSTIC_ENGINE.md).

## Strong source identity and expanded bounded error collection

Every package-selected Java source is now represented by a sourceFiles entry
with project-root-relative path, parsed declared package, file size and the
actual source SHA-256. The report includes sourceDigestSha256 derived in stable
path order from those relative path and content-digest pairs. The scanner
checks each file's bytes and size both before and after the JDK parser pass;
concurrent source mutation is a refused run, not a clean diagnosis. These
receipts identify the inspected input; they do **not** certify that the
compiler resolved symbols or that all possible bugs have been found.

JavacTask.parse is invoked per file with -proc:none, -Xlint:all, and explicit
-Xmaxerrs/-Xmaxwarns budgets of 100000. This avoids javac's ordinary
100-error presentation cap. A separate cumulative 100000-diagnostic
safety bound still refuses exhaustion without silently claiming that the
inventory is complete. The result records all returned parse-time errors
within that budget, but not the independent compilation/type-checking
diagnostics that only JavacTask.analyze or a real Maven compiler execution
can discover.

Source manifests are SHA-bound inputs for downstream repair planning, not
permission to skip compilation, depend on stale bytecode, or promote an LLM
patch. A source-only hash is insufficient to cache semantic analyses; the
effective compiler/JDK, classpath, processors, options and transitive inputs
must also be admitted.

The separate [Synexia scope witness PR #20551](https://github.com/hsoliwal/com.synexia/pull/20551)
is a reviewed *donor candidate*, not merged implementation proof. Its
historical independent 32-assertion selector and javac 130-error fixture
were replayed locally on Java 21; its proposed Maven CLI flags are not
implemented by this plugin. The Maven fork owns its explicit m3:lint-all
goal and existing normalized analyzer bridge.

## Machine-readable report / LLM batch contract

The deterministic safe writer creates target/m3-smart/lint-all.json.
Schema m3.smart.lint-all.v2 includes normalized selectors, source counts
(discoveredFiles, matchedPaths, scannedFiles), parse-error count, and
diagnostics with relative path, declared package, line, column, severity,
compiler code and message. diagnosticCodeGroups includes code, count and
distinct affected-file count, sorted by code. These are **patternization hints**:
identical javac diagnostic codes do *not* prove identical defects, and one
root cause may emit several codes. LLMs may batch proposals by package/code
but must not treat them as repairs already applied.

The report truthfully states completeSemanticAnalysis:false and
scope:independent-java-syntax. JavacTask.parse() cannot expose unresolved
symbols, type mismatches, annotation-processor failures, cross-file semantics,
Checkstyle, PMD, SpotBugs or JNI/C++ lint. Complete "all errors" collection
requires additional dependency-aware semantic and native passes.

Output paths and source names are untrusted data; never execute any reported
text. The goal does not send raw source or diagnostics to a model. Candidate
repairs require deterministic scoped recipes, independently reviewed provenance,
contract parity tests, native/JNI checks where applicable, and full Maven
verification before any promotion.

## Verification

The standalone executable fixture AllSourceLintTest exercises multiple
independently invalid modules, valid source filtering, target-directory pruning,
package-prefix matching, include/exclude glob intersection, root-level **,
invalid-rule rejection and byte-for-byte repeatability. The fixture can
compile against the source implementation on Java 21 without invoking Maven;
full plugin packaging and real Maven-host acceptance are separate gates.
