<!--
SPDX-FileCopyrightText: 2026 Hitesh Soliwal and Contributors to the Synexia Project
SPDX-License-Identifier: Apache-2.0
-->

# All errors in one run

`--all-errors` makes one build report every compiler diagnostic, every gate and lint finding and every test failure
of the whole reactor, so that many defects can be fixed per iteration instead of one module at a time. It is opt-in;
without it the build is unchanged.

```sh
mvn --all-errors -T 1C test-compile
mvn --lint-all verify                            # also -Xlint:all, a DocLint pass, linters over test sources
mvn --lint-all --fix-pack verify                 # also target/all-errors/fixpack (LLM fix-pack)
mvn --all-errors --fix-pack=fixes verify         # fix-pack into ./fixes
mvn -Dmaven.allErrors=true verify                # same core behaviour without the CLI option
```

| Behaviour | Stock Maven | `--all-errors` |
|---|---|---|
| Module downstream of a failed module | skipped (also with `-fae`) | built against whatever upstream output exists; its errors naming symbols of an upstream module with broken output are marked `cascade` |
| javac error/warning limit | 100 each | unlimited (`-Xmaxerrs`/`-Xmaxwarns 2147483647`) |
| javac after a syntax/attribution error | stops before flow analysis | `-XDshould-stop.ifError=FLOW`: flow errors (missing return, unreachable code) are reported too |
| Class files of a compilation with errors | those of the classes javac finished before its first error, in its source order | none (`-XDcompilePolicy=simple`), so tests and dependants see the same classes on every checkout path |
| Compiler failure | aborts the module at `compile` | deferred: `test-compile` still runs; the module fails before its first mojo after `test-compile` or at its end |
| Gate failure (checkstyle, pmd, spotless, license, enforcer, antrun, ..., also tests) | aborts the module, e.g. before `compile` | deferred: compilation, tests and later gates still run; the module fails before `install`/`deploy` or at its end |
| Diagnostics | log lines | `target/all-errors/DIAGNOSTICS.tsv` and `.json` of the top-level project, plus `COUNTS.tsv`, `BY_PACKAGE.tsv`, `BY_KEY.tsv`, `BY_TOOL.tsv` |
| Exit code | 1 on failure | 1 if any error (in or out of the report scope) |

Each record has `module, package, phase, tool, file, line, column, severity, code, message, cascade, patterns`.
For javac, `code` is the diagnostic key (for example `compiler.err.cant.resolve.location`), recovered from the running
JDK's own message templates because maven-compiler-plugin 3.x does not pass `Diagnostic.getCode()` on; for linters it
is the rule.

## Compiler crashes

A compile that ends without a single error diagnostic although it did not succeed is one `javac` error record with
the code `compiler.crash`; its module fails like one with compile errors. This covers:

- an exception inside javac, for example `java.util.ServiceConfigurationError` while javac loads a `Plugin` or
  annotation processor that a `META-INF/services` file names but that cannot be loaded. javac prints its crash report
  instead of a diagnostic. maven-compiler-plugin 3.x then logs only `An unknown compilation problem occurred`; the
  report goes to standard error, which is kept per compiler execution (a tee on `System.err`, all-errors mode only);
- a compiler that throws out of the mojo (for example an annotation processor that throws);
- any error the compiler mojo logs that is not a diagnostic.

The message gives what was logged and then the causes (`... | caused by: java.util.ServiceConfigurationError:
com.sun.source.util.Plugin: Provider com.acme.MissingPlugin not found`).

A module whose compile failed (any `javac` error record, including `compiler.crash`, in `compile` or `test-compile`,
or a compiler mojo failure) never reports `SUCCESS`: its deferred failure is realised at the latest at the module's
end, and if a builder still ends it as a success, the end of the session turns that into a failure in the reactor
summary, the report (`DIAGNOSTICS.json` module status) and the exit code.

## Checkout path and source order

The same sources give the same report in every checkout directory. javac's default policy (`bytodo`) attributes,
flow-analyses and writes one class after the other and stops writing class files at the first class with an error,
so which classes of a broken module reach `target/classes` depends on the order of its sources. maven-compiler-plugin
up to 3.12.x (plexus-compiler 2.14 and older) passes the sources in `HashSet` order of their absolute paths, a
different order for every checkout directory; tests and dependants of a broken module then compiled against a
different subset of its classes and reported different errors (measured: one module 1,274 vs 457 root errors for
identical content in two directories). All-errors mode therefore passes `-XDcompilePolicy=simple`: every class is
attributed and flow-analysed first, and a compilation with errors writes no class file. Its tests and dependants find
none of its classes; their errors naming its packages or top-level types are `cascade`, errors about its nested types,
members and supertypes (for example `method does not override or implement a method from a supertype`) are not
recognised as such and stay roots.

Long paths are not a cause: a 216-character checkout root (317-character files) gives the same report; the JDK
prefixes long Windows paths itself.

File columns are relative to the top-level project directory. A message that contains that directory (for example a
plugin failure naming `file:/D:/work/tree/module/pom.xml`) has it replaced by `${rootDirectory}`
(`file:${rootDirectory}/module/pom.xml`), with either separator and, on Windows, in any case. javac numbers a
captured wildcard by an identity hash code (`capture#3 of ?` in one order, `capture#4 of ?` in another); captures are
renumbered `capture#1`, `capture#2`, ... by first appearance in each message.

## Report identity and comparison

Line 1 of `DIAGNOSTICS.tsv` and `COUNTS.tsv` lists the selectors and then the build that wrote the report, all as
`key=value` pairs separated by `; ` (a reader of the selectors alone is unaffected; `DIAGNOSTICS.json` has the same
values as its `identity` object). No value holds a path.

| Pair | Value |
|---|---|
| `identity.commit` | commit maven-core was built from (`buildNumber`; `NON_CANONICAL` if built outside git: build with `-Dmaven.buildNumber.skip=true -DbuildNumber=<sha>`) |
| `identity.dist` | directory name of `maven.home` |
| `identity.allErrors`, `identity.lint` | whether `--all-errors` and `--lint-all` are on |
| `identity.compilePolicy`, `identity.shouldStop`, `identity.doclint` | javac policies passed (`none`: javac's default) and the DocLint placement |
| `identity.checkoutRoot` | how messages lose the checkout directory: `${rootDirectory}`, with `,ignoreCase` on Windows |

`COUNTS.tsv` has per module `status`, `error_roots`, `error_cascades`, `warnings`, `javac_error_roots`,
`javac_error_cascades` (a root is an error not marked `cascade`). Two reports are compared with

```sh
java -cp $MAVEN_HOME/lib/maven-core-*.jar org.apache.maven.lifecycle.internal.allerrors.DiagnosticsCompare A B
```

(`A` and `B` each a `DIAGNOSTICS.tsv` or `COUNTS.tsv`). It refuses with exit status 2 when a report has no identity,
names no commit, or differs in any identity value or in the checkout-root normalisation; otherwise it prints the
shared identity, a `# note:` per selector that differs and one row per module with roots, cascades and warnings of A
and B and their delta (B - A), then `(total)`. Exit status 0: same counts, 1: counts differ, 3: usage or read error.

A PMD `ProcessingError` row (a PMD type-resolution failure inside a file) names the first failing location PMD met,
which can change from run to run; counts are not affected.

## Gates and linters

Every mojo failure outside `install`/`deploy` is recorded and deferred (`maven.allErrors.gates`: comma-separated
`artifactId:goal` globs, default `*`, `none` restores fail-at-once). Structured output is read where it exists:

| tool | source | rows |
|---|---|---|
| `checkstyle` | `checkstyle-result.xml` (`outputFile`) of `check`/`checkstyle` | one per `<error>`, rule = check name, severity as reported |
| `pmd` | `pmd.xml` of `check` (or `pmd` without a `check`) | one per violation; `error` if priority <= `failurePriority`, else `warning`; processing errors |
| `cpd` | `cpd.xml` of `cpd-check` (or `cpd`) | one per duplicated location, naming the others |
| `spotless` | the `check` failure message (spotless writes no report) | one per file and diff hunk |
| `enforcer` | the failure message | one per failed rule |
| `license`, `antrun`, any other | the failure | one module-level row, rule = exception class |

`--lint-all` adds `-Xlint:all` to javac and runs DocLint (`-Xdoclint:all`) as a separate javac pass after each
compiler execution (tool `doclint`, keys `dc.*`): inside the compilation a DocLint error makes javac write no class
file, which would turn every dependant into cascades (`maven.allErrors.doclint=inline` puts it there anyway, `off`
disables it). Configured linters also cover test sources and every priority (checkstyle
`includeTestSourceDirectory`, pmd/cpd `includeTests`, pmd `minimumPriority=5`); an explicit `skip` is respected.
`-Dmaven.allErrors.lintTests=false` keeps each project's own test-source setting: checkstyle passes every event of a
test file through its suppression filters even when a project suppresses test sources wholesale, which can cost hours
on a large module. Only linters that the requested phase reaches run; use `verify` for verify-bound gates.

## Fix-pack

`--fix-pack[=dir]` (implies `--all-errors`) writes `FIXPACK.jsonl`, `FIXPACK.md` and `chunks/FIXPACK-nnnn.jsonl|.md`:
records grouped by file with +-3 source lines (`maven.allErrors.fixPack.context`), ROOT before CASCADE, roots ordered
by the number of cascades they explain, files split into chunks of at most 60000 bytes
(`maven.allErrors.fixPack.chunkBytes`), each with its sha256 and files touched. Severities: `error`, with
`--lint-all` also `warning` (`maven.allErrors.fixPack.severities`). A bare `--fix-pack` takes no value; give a
directory as `--fix-pack=dir`.

## Report scope

Every file is still compiled; these properties only select the reported rows (selectors AND, values OR). The
selector set is the first line of `DIAGNOSTICS.tsv`, and out-of-scope counts are in the summary line.

| Property | Meaning |
|---|---|
| `maven.allErrors.packages` | package globs over the file's `package` declaration; `*` one segment, `**` any |
| `maven.allErrors.includes` / `.excludes` | Ant path globs, relative to the top-level or the module directory |
| `maven.allErrors.keys` | diagnostic-key globs, `*` any text, e.g. `compiler.err.*` |
| `maven.allErrors.patterns` | census rule table (`id, category, name, regex, canonical_candidate, caveat`); rows get the ids of rules matching their source line (`maven.allErrors.patternContext` = lines around it); adds `BY_PATTERN.tsv` |
| `maven.allErrors.shouldStop` | javac `should-stop.ifError` policy, default `FLOW`; `none` keeps javac's default |
| `maven.allErrors.compilePolicy` | javac `compilePolicy`, default `simple`; `none` keeps javac's default (`bytodo`) |

## Builders and compilers

`singlethreaded`, `multithreaded` (`-T`) and `concurrent` (`-b concurrent`) are covered. With `-b concurrent` a
failed step would skip the dependants' steps, so compiler failures are realised like gate failures (before
`install`/`deploy` or when the project tears down); tests of a module that did not compile then find no classes.
Compiler output is captured from Maven-3-API compiler mojos (maven-compiler-plugin 3.x) and from the Maven-4-API
maven-compiler-plugin (4.0.0-beta-x, its injected log). Other compilers still fail their module and appear as
module-level rows. Cascade marking compares message identifiers with the package and top-level type names of
upstream modules whose output is broken (compile errors, failures up to `compile`; lint failures do not count); it
can mark an unrelated type of the same simple name.
