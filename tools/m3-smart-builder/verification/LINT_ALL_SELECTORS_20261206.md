<!-- SPDX-License-Identifier: Apache-2.0 -->
# M3 lint-all package and pattern selection: isolated Java 21 evidence

Date: 2026-12-06. PR: hsoliwal/maven#366. Review-only evidence.

## Test target

The runnable AllSourceLintTest main method exercises:
- Whole-root traversal across three independent Maven-like modules;
- Three independently broken Java sources and one valid source;
- Generated target-tree exclusion;
- Package prefix selection, including subpackages and an unnamed-package selector;
- Positive and negative Ant-like source globs (including root-level double-star);
- Intersection of package selection and file-pattern selection;
- Explicit invalid-selector rejection;
- Deterministic repeat JSON bytes and diagnostic-code grouping.

## What actually ran

Host: OpenJDK 21.0.12.1. Local isolated compilation:

~~~sh
javac --release 21 -d /mnt/data/m3lint-classes \
  /mnt/data/m3lint-src/io/synexia/maven/smart/TinyJson.java \
  /mnt/data/m3lint-src/io/synexia/maven/smart/AllSourceSelection.java \
  /mnt/data/m3lint-src/io/synexia/maven/smart/AllSourceLint.java \
  /mnt/data/m3lint-src/io/synexia/maven/smart/AllSourceLintTest.java

java -cp /mnt/data/m3lint-classes io.synexia.maven.smart.AllSourceLintTest
~~~

Result: both commands exited 0; fixture main emitted no failures.
The isolated compile used a local minimal implementation of the existing
TinyJson.quote helper, not the repository's complete TinyJson class.
It was not the full Maven plugin build, goal execution, OpenRewrite execution,
or a complete Maven reactor test.

The repository versions of the three Java files independently matched the
local test inputs by Git blob object identifiers after the license headers
were normalized (in addition to matching lengths and non-cryptographic
checksums):

| Source | Git blob SHA-1 |
| --- | --- |
| AllSourceLint.java | babe07f17c1ad4799271ba706103fb562e7cda02 |
| AllSourceSelection.java | 2b3db853bdf3f52514e395f211afdfa5b9965099 |
| AllSourceLintTest.java | 388c4fef3a8009072ef6a92d57be20643c2d4bb6 |

## Unproven gates

- Real Maven packaging, plugin-goal integration, and shared SafeBuildOutput writes;
- OpenRewrite execution and idempotence of enable-lint-all.yml;
- Dependency-aware semantic/compiler diagnostics, annotation-processing,
  cross-file symbol checks, C/C++/JNI lint;
- Multi-module build failure continuation and actual LLM recipe-driven patch
  promotion.

No source patching or automation is authorized by this syntax-only feature.
