<!--
Licensed to the Apache Software Foundation (ASF) under one
or more contributor license agreements. See the NOTICE file
distributed with this work for additional information
regarding copyright ownership. The ASF licenses this file
to you under the Apache License, Version 2.0 (the
"License"); you may not use this file except in compliance
with the License. You may obtain a copy of the License at

  http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing,
software distributed under the License is distributed on an
"AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
KIND, either express or implied. See the License for the
specific language governing permissions and limitations
under the License.
-->

# `mvn --lint-all`: every compile diagnostic in one build

A normal build stops at the first failing module, javac caps its output at 100 errors, and one syntax error
makes javac stop before attribution, which hides every type error. `--lint-all` makes one build report
everything, in files a person or a tool can read in one pass.

```sh
mvn --lint-all verify                                   # everything
mvn --lint-all -Dmaven.lintAll.packages=com.acme.foo.** verify   # only record one slice
```

Without `--lint-all` nothing changes: same compiler arguments, same failure behaviour, same output.

## What the option does

- Reactor failure behaviour becomes fail-never, so downstream modules still build. An explicit `-ff`, `-fae`
  or `-fn` wins.
- **Publication guard:** explicit `install`, `deploy`, `site-deploy`, matching plugin-qualified
  publishing goals and Maven release `prepare`/`perform` are rejected before execution. The same guard
  runs for direct `maven.lintAll=true` and `maven.compiler.lintAll=true` property opt-ins, even with
  `-fn`. Diagnostic mode should never be used to publish suspect outputs. The guard covers explicit
  goals after settings-alias expansion; custom plugins bound to otherwise safe phases still require
  independent publication auditing. Run a separate normal `mvn verify` and then `mvn deploy`.
- The user property `maven.lintAll=true` is set; plugins read it.
- Lenient defaults are set for keys the user did not set as a user or system property. The table is
  `LintAll.LENIENT_DEFAULTS` in `impl/maven-cli`, the only place that lists them; `mvn --help` prints it.
  At the time of writing: `maven.compiler.failOnError=false`, `maven.test.failure.ignore=true`,
  `checkstyle.failOnViolation=false`, `checkstyle.failsOnError=false`, `pmd.failOnViolation=false`,
  `cpd.failOnViolation=false`, `maven.javadoc.failOnError=false`, `enforcer.fail=false`,
  `rat.ignoreErrors=true`, `spotbugs.failOnError=false`. As user properties they also override the same keys
  in POM `<properties>`; an explicit plugin `<configuration>` value still wins.
- At the end, `target/lint-all/REPORT.tsv` and `REPORT.md` are written under the top-level project and a
  short summary is printed last in the log.
- Exit status: 1 when an error diagnostic was recorded or a module failed, otherwise 0. With an explicit
  `-fn` it stays 0, as before.

## The compiler plugin in lint-all mode

The inline `maven-compiler-plugin` (`plugins/maven-compiler-plugin`) enters lint-all mode when
`maven.lintAll=true`, or with its parameter `lintAll` (`-Dmaven.compiler.lintAll=true`). Then it:

- adds `--should-stop=ifError=FLOW` so javac attributes and flow-checks every file despite errors, unless a
  should-stop option is configured. Both `--should-stop=ifError=FLOW` and `-XDshould-stop.ifError=FLOW` are
  accepted by the in-process `javax.tools` compiler (JDK 21, `LintAllModeTest`); the first is used in process,
  the second for a forked javac, where older javac ignores it instead of rejecting it;
- adds `-Xmaxerrs`/`-Xmaxwarns` 100000 unless configured (`maven.lintAll.maxDiagnostics`, or the
  `m3.quality.maxdiags` property of the Synexia `m3-quality` profile);
- adds `-Xlint:<value>` only when `maven.lintAll.javacLint` is set, for example `all`;
- recompiles every source of the module in incremental mode (the default), since the up-to-date check would
  hide diagnostics; with `useIncrementalCompilation=false` only stale sources are compiled, as before;
- does not fail the module on compile errors, logs every message as usual and one `lint-all:` error line
  per module with errors;
- records every diagnostic, errors and warnings, in `target/lint-all/javac-diagnostics.tsv`.

The mojo wraps the compiler it looks up in a lint-all decorator (`LintAllCompiler`); its only other changes are
"do not throw for this compiler" and the rebuild cause, so `AbstractCompilerMojo` stays within its size limit.
An in-process javac runs through a tee on the `javax.tools` diagnostic listener, which keeps
`Diagnostic.getCode()`. Only the exact plexus `javac` compiler is wrapped, so subclasses such as Error Prone
integrations keep their behaviour. A forked javac, `forceJavacCompilerUse` or another compiler id still records
every message, with an empty `code`.

### `javac-diagnostics.tsv`

UTF-8, LF, tab-separated, one header row. Tabs and line breaks inside values become spaces.

| Column | Content |
|---|---|
| module | `groupId:artifactId` |
| scope | `main` or `test` |
| kind | `ERROR`, `WARNING`, `MANDATORY_WARNING`, `NOTE`, `OTHER` |
| code | `Diagnostic.getCode()`, for example `compiler.err.cant.resolve.location` |
| file | path relative to the reactor root, `/` separators; empty for diagnostics without a file |
| line, column | 1-based; 0 when unknown |
| message | first line of the message (`Locale.ROOT`) |
| detail | the remaining message lines, whitespace collapsed, joined with ` \| `, for example `symbol: class Foo \| location: class B` |

`javac-summary.tsv` has one row per compilation: `module, scope, sources, matched_sources, diagnostics,
recorded, capture`, where `capture` is `javax.tools`, `compiler-messages` or `failed` (the compiler threw).
The first lint-all compiler execution of a project in a session truncates both files to their headers; later
compilations (for example `testCompile`) append. Consumers locate columns by header name, so columns may be appended.

## Filters

Filters select what is recorded and reported. javac still compiles every source of the module, because types
need their closure.

| Property | Meaning |
|---|---|
| `maven.lintAll.packages` | `a.b` = that package only, `a.b.**` = the package and its subpackages; matched against the package derived from the file's directory under its source root |
| `maven.lintAll.includes` / `maven.lintAll.excludes` | Ant-style globs (`**`, `*`, `?`) on the path relative to the module directory, for example `**/*Recipe*.java` |
| `maven.lintAll.codes` | globs on the diagnostic code, for example `compiler.err.cant.resolve*` |

All given filters must match. A diagnostic without a source file is recorded whenever its code passes.
A module that has sources but none matches is `SKIPPED_NO_MATCH` in `REPORT.tsv`; it still builds normally.
The active filters are echoed at the top of `REPORT.tsv` and `REPORT.md`, so a filtered report cannot be
mistaken for a full one. A compact `--lint-all=<packages>` form was not added: an optional option argument
would consume the next goal in `mvn --lint-all verify`.

## Reactor report

`REPORT.tsv` starts with `# lint-all report v1`, `# filters`, `# totals` comment rows, then one row per module
in reactor order:

`module, status, build, errors, warnings, other, main_errors, test_errors, upstream_with_errors, diagnostics,
outputs`

- `status`: `ERRORS`, `WARNINGS`, `CLEAN`, `SKIPPED_NO_MATCH`, `NO_SOURCES`, `NOT_COMPILED` (the compiler ran
  in lint-all mode but compiled nothing: up to date or no sources; use `clean` to lint it again) or
  `NO_LINT_DATA` (no compiler lint output, for example a `pom` module, a module that failed before compiling,
  or a compiler plugin without lint-all support);
- `build`: `SUCCESS`, `FAILURE` or `NOT_BUILT`;
- `upstream_with_errors`: reactor upstream modules (transitive, from the project dependency graph) that have
  errors or failed: a cascade hint, fix those first;
- `outputs`: machine-readable outputs of other plugins in the module's build directory, with counts that
  are cheap to read: `surefire-reports` and `failsafe-reports` (`TEST-*.xml` files and their totals),
  `checkstyle-result.xml`, `pmd.xml`, `cpd.xml`, `spotbugsXml.xml`, `rat.txt`. Full parsing is left to
  their own consumers.

`REPORT.md` is the summary for a reader with a small context window, capped at 400 lines with the totals
always first: the filters, totals, the fix order (modules whose upstream has no errors first, then possible
cascades), errors and warnings grouped by diagnostic code with counts and up to five `file:line:column`
examples each, the other modules and the other tool outputs.

## Related owners

- Synexia `tools/m3scale/quality`, profile `m3-quality` / `m3-quality-llm-log`: the same idea as a POM
  profile per repository (every analyzer logs every finding, caps 100000, test failures ignored) and BLLSE
  log extraction. `--lint-all` is the fork-native, any-project form; it honours `m3.quality.maxdiags`.
- Draft #366 (`m3:lint-all` goal of the Smart Builder): a per-file parse-only scan into
  `target/m3-smart/lint-all.json`, which also works when the build cannot run. `--lint-all` gives the
  compiler-attributed diagnostics (types, symbols, flow) of a real build. The two are complementary.
- The canon gate's log extraction (`tools/m3-smart-builder/docs/CANON_GATE.md`, `BUILD_LOG.tsv`) is the existing
  per-diagnostic record: `stage, file, line, column, severity, message`. `javac-diagnostics.tsv` extends it: the
  same `file`, `line`, `column` and `message` columns, `scope` for the stage, `kind` for the severity (upper-case
  `Diagnostic.Kind` names), plus `module`, `code` and `detail`, which a log line does not carry.
- `tools/m3-smart-builder/docs/DIAGNOSE_CONTRACT.md` (`m3:diagnose`) defines category counts, not per-diagnostic
  records; its `compiler` category corresponds to the rows of `javac-diagnostics.tsv`.
- `M3-STATIC-ANALYSIS.md` defines the normalized V1 findings report (`rule, severity, path, line, column,
  message64`). The TSV maps onto it: `code` to `rule`, `kind` to `severity`, `file` to `path`, `message` to
  `message64`. Publishing lint-all results as V1 receipts is a follow-up.

## Current invocation receipts

The native CLI writes a separate `INDEX.tsv` under `target/lint-all/invocation-<id>/` and prints its path.
Each row describes one compiler goal Maven started in that invocation. `OBSERVED` links the current compiler
summary and diagnostics, with their receipt hash. A forked compiler still uses the existing
`compiler-messages` capture route. `NO_CURRENT_RECEIPT` means the goal supplied no receipt, which also applies
to a stock compiler plugin. These files describe observed executions and preserve the active diagnostic filters.
The existing reactor report, its exit status and the legacy compiler TSVs keep their current behavior.

For the supported Plexus javac compiler, each execution attachment also records the explicit source-file list
and the SHA-256 of those files before and after the compiler call. These observations cover Maven's selected
compiler inputs, including when selection is incremental. An empty explicit list, unsupported compiler,
unreadable input, or observation that exceeds the recorded budget is marked unverified. Replacing a file
without changing its bytes is detectable when the filesystem supplies file keys at both boundaries.
The attachment reports boundary observations. Compiler-discovered inputs, generated inputs outside that list,
the classpath, and the bytes read during compilation are outside this evidence.

In these comments, each source path is unpadded Base64URL of its UTF-8, reactor-relative path using `/`
separators. Each `source-boundary` line records the phase, status, file count, byte count, and manifest hash.
The hash covers the path, file size, and file SHA-256 of each `source-file` row in relative-path order, with
tab separators and LF terminators. Each boundary admits up to 4,096 files and 128 MiB of source bytes.

## Known limits

- A module with an error produces no class files (javac stops before generation), so its downstream modules
  report cascade errors; `upstream_with_errors` and the fix order point at the root causes.
- The TSV is written by the inline compiler plugin (`4.2.0-SNAPSHOT`), which the default lifecycle uses in a
  distribution built with `-Pplugins` or when a project pins it. With a stock compiler plugin,
  `maven.compiler.failOnError=false` still lets modules continue, but javac stops early and the module is
  reported as `NO_LINT_DATA`.
- Recompiling every source makes lint-all builds slower than incremental builds. A module whose sources are all
  up to date with `useIncrementalCompilation=false` is `NOT_COMPILED`; run `mvn --lint-all clean verify`.
- Other languages (Kotlin, Groovy, native code) are not covered.
