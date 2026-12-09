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

A javac crash after error diagnostics is one more `compiler.crash` record next to them. javac swallows an exception
thrown after its first error ("compensate for buggy compiler error recovery") and ends as if the compile had only
failed: the sources it had not checked yet report nothing, and nothing says so. All-errors mode passes `-XDdev`, so
javac prints its crash report in that case too (diagnostics are the same with and without it); the record message
starts with `javac stopped after N errors; the sources it had not checked yet report nothing`. Seen in com.synexia
(round 6, JDK 21.0.12.1): `java.lang.AssertionError` in `Attr.visitYield` for a switch expression whose cases name a
member of a missing type (`case MATCHES -> MIndexMultiRegexPlan.Operation.MATCHES;`), and a `NullPointerException` in
`Types` (cognix-tools). Before round 6 such a module looked complete.

The message gives what was logged and then the causes (`... | caused by: java.util.ServiceConfigurationError:
com.sun.source.util.Plugin: Provider com.acme.MissingPlugin not found`).

A module whose compile failed (any `javac` error record, including `compiler.crash`, in `compile` or `test-compile`,
or a compiler mojo failure) never reports `SUCCESS`: its deferred failure is realised at the latest at the module's
end, and if a builder still ends it as a success, the end of the session turns that into a failure in the reactor
summary, the report (`DIAGNOSTICS.json` module status) and the exit code.

### Crash isolation (`-Dmaven.allErrors.crashIsolation=true`, off by default)

With crash isolation a compiler execution of maven-compiler-plugin 3.x that crashed runs again on subsets of its
sources (probes), to report what javac would have reported without the files it crashes on:

1. The sources are the execution's `inputFiles.lst` (written by the plugin's incremental build), sorted by their path
   in their source root. A probe is a copy of the execution with `includes` (`testIncludes`) set to a subset and
   `-implicit:none -XDshould-stop.ifNoError=FLOW` appended to `compilerArgs`: javac checks only the subset (the other
   sources stay on the source path, so their types resolve) and writes no class file.
2. The first crash file ends the shortest prefix of the sources that crashes (binary search); the search goes on after
   it until the sources after the last crash file compile without a crash.
3. The execution runs on all sources but the crash files. Its rows that the crashed run had not reported (same file,
   position, severity, code and message, counted) are added with `isolated=true`; the crashed run's `compiler.crash`
   row is replaced by one `compiler.crash` row per crash file, naming it (line and column `-`), also `isolated=true`.
   The module still fails.

Isolation gives up, keeping the crashed run's single row with `| crash isolation: <reason>` appended, when no probe
compiles without a crash (the crash does not follow the sources: a compiler plugin or an annotation processor that
cannot be loaded, the synthetic seeds m6 to m9), when javac crashes on more than 8 files, after 64 probes, when the
sources without the crash files still crash, when the plugin skips a probe (`Nothing to compile`), for
maven-compiler-plugin 4.x, and without `inputFiles.lst`. Probes are quiet: their log goes to debug and their crash
reports are not printed again. One line per isolated execution says which files crash and how many rows were added.

The report identity records it (`identity.crashIsolation=true`, written only when on); `DIAGNOSTICS.tsv` then has a
13th column `isolated` and every `DIAGNOSTICS.json` record an `isolated` field. With the switch off the report is
byte-identical to before. `DiagnosticsCompare` refuses (exit 2) to compare a report with crash isolation and one
without, also with `--allow-legacy`.

## Checkout path and source order

The same sources give the same class files in every checkout directory. javac's default policy (`bytodo`) attributes,
flow-analyses and writes one class after the other and stops writing class files at the first class with an error,
so which classes of a broken module reach `target/classes` depends on the order of its sources. maven-compiler-plugin
up to 3.12.x (plexus-compiler 2.14 and older) passes the sources in `HashSet` order of their absolute paths, a
different order for every checkout directory; tests and dependants of a broken module then compiled against a
different subset of its classes and reported different errors (measured: one module 1,274 vs 457 root errors for
identical content in two directories). All-errors mode therefore passes `-XDcompilePolicy=simple`: every class is
attributed and flow-analysed first, and a compilation with errors writes no class file. Its tests and dependants find
none of its classes; their errors naming its packages or top-level types are `cascade`, errors about its nested types,
members and supertypes (for example `method does not override or implement a method from a supertype`) are not
recognised as such and stay roots (see supertype cascades below for an opt-in that marks some of them).

### Supertype cascades (`-Dmaven.allErrors.supertypeCascade=true`, off by default)

Three javac errors name no symbol, so the message-based cascade marking cannot see that they rest on a type a failed
upstream module left erroneous: `compiler.err.method.does.not.override.superclass` (an `@Override` method),
`compiler.err.does.not.override.abstract` and `compiler.err.recursive.ctor.invocation`. With the switch on, such an
error that is a root is marked `cascade` when a `cascade` javac record of the same module, phase and file lies in a
span it rests on, and takes that record's cause:

- `@Override` and abstract method: the direct supertypes of the innermost class at the error (`extends` and
  `implements` clauses, type arguments included, or the class an anonymous class instantiates). With an erroneous
  supertype javac does not know the inherited methods, so neither error is established;
- recursive constructor invocation: the arguments of the `this(...)` call and the parameters of the class's
  constructors that take that many arguments (by arity, varargs included). With an erroneous argument or parameter
  type the constructor javac picked is not established; a constructor of another arity is never picked.

The spans come from javac's parser (parse only), positions compared as javac reports them (tabs expanded to 8).
Errors that rest on an erroneous supertype of a supertype, or on a supertype whose own record is a root, stay roots.
Measured on the round-3 base censuses (JDK 21.0.12.1, offline replay): OV 986 of 1093 such roots marked, PLAIN 2741
of 2861; against R3A's oracle compiles of four modules (upstream built), all 155 marked rows vanish and 35 rows left
unmarked vanish too, none persists.

The report identity records it (`identity.supertypeCascade=true`, written only when on); `DiagnosticsCompare`
refuses (exit 2) to compare a report with it and one without, also with `--allow-legacy`. With the switch off the
report is byte-identical to before.

The order still matters for the diagnostics of a broken module, which javac reports while it checks the sources one
after the other:

- **javac stopped early** (a `compiler.crash` record after errors, see Compiler crashes): only the sources before
  the crashing one in javac's order report anything. Measured on byte-identical com.synexia sources with dist r4
  (maven-compiler-plugin 3.12.1 of `cognix-parent`): synexia-indexstring test-compile 275 vs 1,181 roots (lane R2D,
  `export/CENSUS` vs `export/CLEAN`) and 344 vs 2,114 (lane R2E, `export/FULL` vs `export/HEADCLEAN`); the crashing
  test sits at position 31 vs 484 and 61 vs 860 of 1,234 in the `HashSet` order of the two directories, and the last
  error of each log is in it. Also m3-fast-search and cognix-tools (javac crashes there too in a lane reproduction).
- **error recovery**: a class declared twice is reported as `duplicate class` on whichever file javac reads second
  (synexia-cpullm 994 vs 992 roots), and some unresolved names are reported once per use in one order and less often
  in another (synexia-code-convergence, synexia-mindex-indexstring-bridge, synexia-beam-cpullm: a few rows).

The `-pl` set, `-T` and the reactor order do not change a module's javac order: the compiler plugin decides it.
plexus-compiler 2.15.0 and later (maven-compiler-plugin 3.13.0 and later) sort the absolute paths, which is the same
order in every directory; 2.14.2 and older iterate a `HashSet` of them. All-errors mode therefore gives
maven-compiler-plugin 3.10.1 up to 3.12.x plexus-compiler-api, -manager and -javac 2.15.0 as plugin dependencies, the
set maven-compiler-plugin 3.13.0 ships, as if the POM declared them (`maven.allErrors.sourceOrder=sorted`, the
default; `plugin` keeps the plugin's own). A plugin whose POM declares a plexus-compiler dependency itself is left
alone; if the artifacts cannot be resolved the plugin keeps its own (a warning). A module javac stops in then reports
the same partial rows in every directory, and duplicate classes are reported on the same file. maven-compiler-plugin
4.x has its own order and is not changed.

Every compiler execution whose plugin still passes the sources in `HashSet` order (older than 3.10.1, a POM-declared
plexus-compiler older than 2.15.0, `sourceOrder=plugin`, or the artifacts not resolvable) gets one `maven` warning
record `source.order` naming the plugin and plexus-compiler-api versions. Rules for lanes: compare from `clean` builds
(a build without `clean` can keep class files of an earlier run in `target/classes`); counts of a module with a
`source.order` record are exact only between reports from the same checkout directory (`info.checkoutPath`; the
comparison notes both). A module with a `compiler.crash` record has partial counts in any comparison; fix what javac
crashes on first.

Long paths are not a cause: a 216-character checkout root (317-character files) gives the same report; the JDK
prefixes long Windows paths itself.

File columns are relative to the top-level project directory. A message that contains that directory (for example a
plugin failure naming `file:/D:/work/tree/module/pom.xml`) has it replaced by `${rootDirectory}`
(`file:${rootDirectory}/module/pom.xml`), with either separator and, on Windows, in any case. javac numbers a
captured wildcard by an identity hash code (`capture#3 of ?` in one order, `capture#4 of ?` in another); captures are
renumbered `capture#1`, `capture#2`, ... by first appearance in each message.

## Report identity and comparison

Line 1 of `DIAGNOSTICS.tsv` and `COUNTS.tsv` lists the selectors, then the build that wrote the report, then
informational pairs, all as `key=value` separated by `; ` (a reader of the selectors alone is unaffected;
`DIAGNOSTICS.json` has the same values as its `identity` and `info` objects). No identity value holds a path or a
directory name.

| Pair | Value |
|---|---|
| `identity.commit` | commit maven-core was built from (`buildNumber`; `NON_CANONICAL` if built outside git: build with `-Dmaven.buildNumber.skip=true -DbuildNumber=<sha>`) |
| `identity.distId` | the distribution by content: the jar digest of `maven.home` when its `DIST_ID` records the same digest; `MODIFIED` when a jar changed since; `unknown` without `DIST_ID` |
| `identity.allErrors`, `identity.lint` | whether `--all-errors` and `--lint-all` are on |
| `identity.compilePolicy`, `identity.shouldStop`, `identity.doclint` | javac policies passed (`none`: javac's default) and the DocLint placement |
| `identity.sourceOrder` | `sorted` (default) or `plugin`: whether maven-compiler-plugin 3.10.1 to 3.12.x get the sorting plexus-compiler |
| `identity.checkoutRoot` | how messages lose the checkout directory: `${rootDirectory}`, with `,ignoreCase` on Windows |
| `info.distDir` | directory name of `maven.home` (informational) |
| `info.checkoutPath` | absolute checkout root with `/` separators, so line 1 needs no escape (informational; with a `source.order` record javac's source order follows it, see Checkout path and source order); reports before round 8 wrote `\` escaped as `\\`, which the comparison reads as `/` |

`DIST_ID` sits at the root of every distribution built from this tree (`apache-maven/pom.xml`: `stage-dist-id`
assembles the distribution into `target/dist-id-stage`, `write-dist-id` runs `DistId` on it, the archives include
`target/dist-id/DIST_ID`). It holds `commit=<buildNumber>` and `jars.sha256=<digest>`; the digest is the SHA-256 of
one line `<SHA-256 of the jar>  <path>` per `*.jar` under `boot/` and `lib/` (sub-directories included, path relative
to the distribution root with `/`, lines sorted by path):

```sh
cd $MAVEN_HOME && find boot lib -name '*.jar' | LC_ALL=C sort | while read -r f; do
  printf '%s  %s\n' "$(sha256sum < "$f" | cut -c1-64)" "$f"; done | sha256sum
```

Two copies of one distribution (an unpacked archive and a renamed directory) write the same identity; a rebuild
whose jars differ in any byte (another JDK, another `buildNumber`) does not. Two builds of one commit with the same
JDK and `-DbuildNumber` write the same identity because every jar of the distribution is reproducible
(`project.build.outputTimestamp`, also set in the two parentless `tools/` modules that `lib/ext` ships).

`COUNTS.tsv` has per module `status`, `error_roots`, `error_cascades`, `warnings`, `javac_error_roots`,
`javac_error_cascades` (a root is an error not marked `cascade`). Two reports are compared with

```sh
java -cp $MAVEN_HOME/lib/maven-core-*.jar org.apache.maven.lifecycle.internal.allerrors.DiagnosticsCompare A B
```

(`A` and `B` each a `DIAGNOSTICS.tsv`, a `COUNTS.tsv` or the directory of a `DIAGNOSTICS.tsv`). It refuses with exit
status 2 when a report has no identity, names no commit, names no distribution content (`identity.distId` `unknown` or
`MODIFIED`), or differs in any identity value or in the checkout-root normalisation; `info.*` pairs never refuse.
`--allow-legacy` accepts a report written before the identity or one of its pairs existed (round 4 and older) and a
commit or distribution `unknown`, and prints `# --allow-legacy: on, <n> waived` and one `# --allow-legacy: waived: ...`
line per refusal it waived; `NON_CANONICAL`, `MODIFIED` and a value present in both reports that differs still
refuse. Otherwise it prints the shared
identity, a `# note:` per selector that differs, one when the checkout directories differ, one per module with a
`compiler.crash` record (partial counts) and one per module with a `source.order` record (its order follows the
checkout directory), both from `DIAGNOSTICS.tsv` only, and one row per module with roots, cascades
and warnings of A and B and their delta (B - A), then `(total)`. Exit status 0: same counts, 1: counts differ, 3:
usage or read error.

`DiagnosticsCompare --per-module A B` (A the base, B the head, each a `DIAGNOSTICS.tsv` or its directory) gives the
verdict per module, one row per module of either report sorted by name, then `(total)`:

```
module base_roots base_cascades base_crash head_roots head_cascades head_crash base_status head_status verdict new_rows gone_rows
```

Counted rows are javac error rows; `crash` counts those with code `compiler.crash`, roots and cascades the others.
`new_rows` / `gone_rows` compare the roots and cascades of a module as a multiset keyed by (file, line, column, code,
message), the cascade flag ignored: rows of B not in A, and of A not in B. The status comes from the `COUNTS.tsv`
beside the report (`SUCCESS`, `FAILED`, `SKIPPED`, `NOT_REACHED`); a report written before `COUNTS.tsv` had a status
column takes it from a `REACTOR.tsv` beside it (`module`, `reactor_status`, as lanes derive it from the reactor
summary), else `-`. A count is up when B has more, the status is up when it leaves `SUCCESS`. The verdict, first match:
`UNMASKED` (A has no counted row and a known status other than `SUCCESS`, e.g. a dependency resolution failure before
javac ran, and B has rows), `SAME` (nothing up or down), `BETTER` (something down, nothing up), `MIXED` (up only by
relabelling: `new_rows` 0, crash and status not up), `UNMASKED` (B has new rows where A had more `compiler.crash` rows:
javac stopped early in A), else `WORSE`. Header lines give the identity, the `--allow-legacy` lines, the counted rows,
the status source per side and the number of modules per verdict. Exit status as above: 0 when every verdict is
`SAME`.

`DiagnosticsCompare --per-module --normalize [--repo=DIR]... A B` (round 9, opt-in) compares runs of one tree whose
rows differ only in text that depends on the machine or the JVM. The reports are not changed; only the comparison key
of a row message is normalised:

- each `--repo=DIR` (the local repository of a run, as passed with `-Dmaven.repo.local`; repeat it for each run)
  becomes `${repo}`, with either separator, case ignored for a path with a drive letter. A message that names a
  dependency jar, such as `compiler.err.preview.feature.disabled.classfile`, names it under the repository of its run;
- the checkout root of each report (`info.checkoutPath`) becomes `${rootDirectory}`;
- in a `compiler.crash` row each exception part (`caused by: a.b.SomeException: detail`) keeps only its class. HotSpot
  drops the helpful `NullPointerException` text at a throw site it has optimised (`OmitStackTraceInFastThrow`), so
  the same crash can read `caused by: java.lang.NullPointerException` in one run and add `: Cannot load from object
  array because "this.hashes" is null` in the next.

`new_rows`, `gone_rows` and the verdicts that depend on new rows then use the normalised key; counts do not change.
After the identity a line `# --normalize: on, ${repo} = <dirs>` records the directories, and after the table a line
`# normalized: N rows differ ...` is followed by one line per differing row, crash rows included: `-` for a row of A
not in B, `+` for a row of B not in A, then module, file, line, column, code and the normalised message. `--normalize`
needs `--per-module`, and `--repo` needs `--normalize` (exit 3 otherwise). Without `--normalize` the output is that of
round 8.

`DiagnosticsCompare --per-module --line-tolerant A B` (round 9, opt-in, combines with `--normalize`) is for a head
that edited files: an edit moves the lines below it, so every row below it is new and gone under the key (file, line,
column, code, message), and a module whose counts go up by a relabelling turns `WORSE`. With the option the table has
a last column `relabel_rows`: the new rows that a gone row of the same module matches at another line or column by
file, code, message and cascade flag, counted as a multiset. A new row and a gone row at the same position that
differ only in the cascade flag pair off first (without the flag neither is new). The verdicts then count only
`new_rows - relabel_rows` as new, so a module whose new rows are all line shifts, with no more crash rows and no
status up, is `MIXED`. A row that moved to another file, or a new row whose message or flag no gone row of its file
has, stays new. The matching cannot tell a shifted row from a fixed one plus a new one with the same message in the
same file; that is why it is opt-in. A line `# --line-tolerant: on, ...` follows the identity. Without the option the
output is that of round 8.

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
| `maven.allErrors.sourceOrder` | `sorted` (default): maven-compiler-plugin 3.10.1 to 3.12.x get plexus-compiler 2.15.0, which sorts the sources; `plugin` keeps each plugin's own order |

## Builders and compilers

`singlethreaded`, `multithreaded` (`-T`) and `concurrent` (`-b concurrent`) are covered. A mojo that forks
(`@Execute(goal)`, e.g. maven-pmd-plugin `check`/`cpd-check`; `@Execute(phase)`, e.g. maven-source-plugin `jar`) used to
end a `-b concurrent` build with BUILD SUCCESS after the forked goal alone, or after nothing, in Maven 4 as of 177cc4a9;
the concurrent builder now calculates the forked executions when the mojo runs and the mojo executor runs them, as the
default builder does (`experiments/r8-concurrent-fork` in lane MV2). Since the fork is known only then, a forking
mojo waits for its upstream projects to be packaged, as a mojo that resolves dependencies does: maven-pmd-plugin
`check` bound to `validate` used to run its fork before them and fail to resolve them. With `-b concurrent` a
failed step would skip the dependants' steps, so compiler failures are realised like gate failures (before
`install`/`deploy` or when the project tears down); tests of a module that did not compile then find no classes.
Compiler output is captured from Maven-3-API compiler mojos (maven-compiler-plugin 3.x) and from the Maven-4-API
maven-compiler-plugin (4.0.0-beta-x, its injected log). Other compilers still fail their module and appear as
module-level rows. Cascade marking compares message identifiers with the package and top-level type names of
upstream modules whose output is broken (compile errors, failures up to `compile`; lint failures do not count); it
can mark an unrelated type of the same simple name.
