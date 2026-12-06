<!-- SPDX-License-Identifier: Apache-2.0 -->
# M3 lint-all: independent full-source syntax diagnostics (v1)

The Maven fork's opt-in `m3:lint-all` goal scans all Java files under the selected
source tree, regardless of reactor failure status. It collects syntax errors from
each file independently, sorts the resulting diagnostics, and writes
`target/m3-smart/lint-all.json`. It does not modify sources.

Run (after packaging/installing the plugin):

```sh
mvn io.synexia:m3-smart-maven-plugin:0.1.0-SNAPSHOT:lint-all \
  -Dm3.smart.lintRoot=/absolute/project/path/src \
  -Dm3.smart.lintFailOnError=false
```

The root must be inside the project directory. Default: `src`. The scan excludes
`.git`, `target`, and `build` directories and rejects symbolic links. It bounds
file count (100,000), directory count (100,000), per-source size (4 MiB), and
diagnostics (100,000); an exceeded bound fails explicitly instead of silently
reporting incomplete coverage.

**Scope and completeness:** This first implementation calls the JDK compiler's
public parse API per source file with annotation processing disabled. It collects
parse-time errors (and any parse-time warnings). `-Xlint:all` does not turn this
into type-checking, Checkstyle, SpotBugs, PMD or OpenRewrite lint. Full compiler
semantic diagnostics require a subsequent dependency-aware javac/ECJ pass;
independent parser results cannot reveal missing symbols, invalid types or
downstream compiler errors. The JSON has `completeSemanticAnalysis:false`.
Native/JNI sources are not yet parsed by this goal.

Diagnostic records provide source-relative path, line, column, severity, code,
and message for one LLM repair batch. Treat messages/source paths as untrusted
input. No LLM response is executed or applied by the goal. Repair recipes,
contract tests and compiler verification remain separate proof gates.

**Acceptance:** the executable `AllSourceLintTest` checks that two independently
broken Java files are both reported and verifies stable repeat output. Actual
Maven host execution must be evidenced separately before declaring integration
verified.
