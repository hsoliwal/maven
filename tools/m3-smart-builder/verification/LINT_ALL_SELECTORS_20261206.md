<!-- SPDX-License-Identifier: Apache-2.0 -->
# M3 whole-source and triage: isolated Java 21 execution evidence

Date: 2026-12-06. Review-only PR: hsoliwal/maven#366.

## What actually ran

Host: OpenJDK 21.0.12.1. Actual shell commands:

~~~sh
javac --release 21 -Xlint:all -d /mnt/data/m3lint-classes \
  /mnt/data/m3lint-src/io/synexia/maven/smart/*.java
java -cp /mnt/data/m3lint-classes io.synexia.maven.smart.AllSourceLintTest
~~~

Final result: both exited 0; test printed
ALL SOURCE/LINT/TRIAGE/SAFE-WRITER TEST PASS.

The isolated compilation used the exact repository source bytes for
AllSourceLint, AllSourceSelection, AllSourceTriage, SafeBuildOutput, and
AllSourceLintTest. The local minimal helper TinyJson implements only quote();
the local Hashes helper implements only sha256(byte[]). These helper substitutes
were *not* checked against the full Maven repository implementations.
This is **not** a Maven packaging test, plugin invocation test, module reactor
build, GitHub Actions host proof or original analyzer run.

## Positive fixture coverage

- Files across three Maven-shaped modules with three independent syntax errors;
- Selection by original Java declared package, nested package prefixes, file
  globs, combined include and exclude patterns and whole-root scan;
- Explicit exclusion of generated target subtree;
- Invalid package/glob selectors rejected;
- Full syntax findings remain intact when a repair view selects warnings only;
- View by compiler.err.* and ERROR severity selects all three broken sources;
- Batch cap of one finding and deterministic batch ordering;
- Report SHA-256 and explicit grouping-is-not-root-cause-proof markers;
- Source/triage reports successfully written and read back through the
  original fixed-path, symlink-refusing SafeBuildOutput guard;
- Source report and triage JSON are byte-identical across repeated inputs.

The fixture also caught and corrected two actual changeset defects: an
invalid lambda variable shadowing the module fixture, and a compiler-code
glob matcher that incorrectly duplicated dot characters in the generated
regex. The final run passed after fixing both in the GitHub PR.

## Exact file identity (Git blob SHA-1)

These five files' local bytes matched the committed Git blob IDs:

| Source file | Verified Git blob SHA-1 |
| --- | --- |
| AllSourceLint.java | babe07f17c1ad4799271ba706103fb562e7cda02 |
| AllSourceSelection.java | 2b3db853bdf3f52514e395f211afdfa5b9965099 |
| AllSourceTriage.java | b8d680b5c8a525048473d755760d671a81046837 |
| SafeBuildOutput.java | b9605ac77aae24af39406650fdb161c67673c6bb |
| AllSourceLintTest.java | a4ae423102c387108cdde97730752f7307e13192 |

## Not yet proven

- Real Maven plugin packaging and invocation of the actual lint-all Mojo;
- OpenRewrite recipe execution and idempotence on an effective Maven model;
- Full Maven core test suite and GitHub host workflow completion;
- Producer invocation and results from Checkstyle, PMD, SpotBugs, ECJ,
  Javac semantics, SARIF, JUnit, C/C++/JNI scanners;
- Complete semantic diagnostics and source-digest-bound multi-module DAG;
- LLM-driven recipe application, contract proof and promotion.

The syntax plane intentionally marks completeSemanticAnalysis:false. Neither
the fixture nor the source hashes establish general behavioral equivalence.
