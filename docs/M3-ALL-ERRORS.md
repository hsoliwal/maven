<!--
SPDX-FileCopyrightText: 2026 Hitesh Soliwal and Contributors to the Synexia Project
SPDX-License-Identifier: Apache-2.0
-->

# All errors in one run

`--all-errors` makes one build report every compiler diagnostic and test failure of the whole reactor, so that
many defects can be fixed per iteration instead of one module at a time. It is opt-in; without it the build is
unchanged.

```sh
mvn --all-errors -T 1C test-compile
mvn --lint-all test-compile                      # also -Xlint:all -Xdoclint:all
mvn -Dmaven.allErrors=true verify                # same core behaviour without the CLI option
```

| Behaviour | Stock Maven | `--all-errors` |
|---|---|---|
| Module downstream of a failed module | skipped (also with `-fae`) | built against whatever upstream output exists; its errors naming failed-upstream symbols are marked `cascade` |
| javac error/warning limit | 100 each | unlimited (`-Xmaxerrs`/`-Xmaxwarns 2147483647`) |
| javac after a syntax/attribution error | stops before flow analysis | `-XDshould-stop.ifError=FLOW`: flow errors (missing return, unreachable code) are reported too |
| Compiler failure | aborts the module at `compile` | deferred: `test-compile` still runs; the module fails before its first mojo after `test-compile` or at its end |
| Diagnostics | log lines | `target/all-errors/DIAGNOSTICS.tsv` and `.json` of the top-level project, plus `BY_PACKAGE.tsv` and `BY_KEY.tsv` |
| Exit code | 1 on failure | 1 if any error (in or out of the report scope) |

Each record has `module, package, phase, tool, file, line, column, severity, code, message, cascade, patterns`.
`code` is javac's diagnostic key (for example `compiler.err.cant.resolve.location`), recovered from the running
JDK's own message templates because maven-compiler-plugin 3.x does not pass `Diagnostic.getCode()` on.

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

## Limits

The `singlethreaded` and `multithreaded` (`-T`) builders are covered; `-b concurrent` keeps stock fail-at-end.
Compiler output is captured from Maven-3-API compiler mojos (maven-compiler-plugin 3.x); other compilers still
fail their module normally and appear as `maven` records. Cascade marking compares message identifiers with the
package and top-level type names of failed upstream modules; it can mark an unrelated type of the same simple name.
