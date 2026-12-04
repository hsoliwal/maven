<!--
SPDX-FileCopyrightText: 2026 Hitesh Soliwal and Contributors to the Synexia Project
SPDX-License-Identifier: Apache-2.0
-->

# Apache Maven (hsoliwal/maven fork): unreleased changes

> **Unreleased draft. This is not a release.** Nothing has been published from
> this fork. The owner has not chosen the release name, the coordinates, the
> version or where to publish (see "Open before release").
>
> - Checked against `master` at `213e8fb2ee53` (merge of #345, 2026-12-04).
>   The previous check was at `babf090e9e8c` (merge of #340, 2026-11-30).
> - GitHub lists 345 merged pull requests in this fork, #1 to #353 (2026-10-17
>   to 2026-12-04). 340 of them reached `master`. #47, #48, #55, #352 and #353
>   were merged into other branches and are not on `master`. Seven more were
>   closed without merging, and #351 and #354 are open. The changes up to #341
>   are grouped by topic, not itemised one by one; #343 to #350 are listed one
>   per line in "Changes merged from 2026-12-02 to 2026-12-04". #342 changed
>   only these notes.
> - The fork tracks apache/maven `master`. #340 merged upstream `master` at
>   `edd58872f927` (2026-11-28), the 47 upstream commits that followed the
>   previous merge base `68efb356909` (the #137 sync). On 2026-11-30 the fork
>   was 0 commits behind upstream `master`; on 2026-12-04 it was 16 commits
>   behind (merge base still `edd58872f927`). See "Changes from the upstream
>   sync".
> - Measured numbers are copied from the pull request or fork document named
>   next to them. Most of this fork's pull requests report test counts and
>   contract results, not timings. None of the numbers comes from a CI
>   benchmark.
> - **CI on the current `master` is red.** Actions workflows run on this fork
>   again since 2026-12-02 (first run 46834318371), after none had run since
>   2026-11-25. On `213e8fb2ee53`, Java CI stops in `initial-build` at a
>   Checkstyle violation in maven-core, so its full builds and integration
>   tests did not run, and the LLVM source-built proof fails its script
>   self-tests. See "Test status".

## Open before release

These owner decisions are open. These notes do not decide them.

- **CI of record.** As of 2026-11-30, no Actions workflow had run on this fork
  since 2026-11-25 14:28 UTC (run 45634377089). Of the 29 pull requests merged
  since the last Java CI run, 23 (#319 to #341, including the upstream sync)
  have no run at all, and #315 ran only on earlier commits. Workflows run
  again since 2026-12-02, but Java CI has not passed on `master` since then:
  on 2026-12-02 it failed Spotless in `maven-api-core` (run 46862548949),
  and on the current tip it fails Checkstyle in maven-core (run
  47272464059). Open: get `maven.yml` green, including its full-build and
  integration-test legs, on the release commit, or name another CI of record.
- **Coordinates and naming.** The fork still uses upstream's coordinates:
  `org.apache.maven:*:4.2.0-SNAPSHOT`, the same as upstream `master`.
  - With `-Pplugins`, the bundled plugins use the stock
    `org.apache.maven.plugins` and `org.apache.maven.surefire` coordinates at
    `4.2.0-SNAPSHOT`.
  - Five fork tools use the `org.apache.maven.plugins` groupId and "Apache
    Maven" names (see "Upgrade notes").
  - The SCM, issue, CI and site URLs in `pom.xml:121-141` still point to the
    ASF.
  - Open: keep these coordinates or choose fork coordinates or a version
    qualifier; and where to publish.
- **Default-on behaviour.** Whether a release ships these enabled by default:
  native enforcer rules (#121), the relativePath fallback (#161), the
  `lib/ext` extension with its `@Priority(100)` `MojosExecutionStrategy` (#114,
  #157) and the CLI patch preflight (#9). See "Default behaviour that differs
  from upstream".
- **Pull requests merged while marked HOLD or DRAFT.** #16, #28, #29, #267,
  #270, #271, #283, #285, #312, #313, #314, #318 and #321 have HOLD or DRAFT in
  their titles. #14, #16, #17 and #26 were merged while still marked as drafts
  on GitHub. #330's body says DRAFT/HOLD, and the bodies of many other merged
  pull requests (for example #326 to #331) ask to keep them as drafts or on
  HOLD. Of the later pull requests, #345, #348 and #350 have
  "[DRAFT/HOLD]" in their titles, and the bodies of #343, #344, #346 and
  #349 ask to keep them as drafts or on HOLD. Their content is on `master`.
  Open: accept them as released content, or revert them.
- **JDK matrix and Windows LLVM.** #333 lets the Java 27 legs of `full-build`
  and `integration-tests` fail without failing the run, and installs a pinned
  LLVM 22.1.8 on the Windows legs. It has not run (see "Test status"). Open:
  whether that is the policy for a release, or Java 27 is dropped, or the
  native contract is scoped out of the Windows legs.
- **API style after the upstream sync (option (b)).** Upstream now gives its
  `@Immutable` API interfaces abstract noun accessors and deprecates their
  `getXxx()` methods for removal
  ([apache/maven#14068](https://github.com/apache/maven/pull/14068)). #340
  adapted the fork's implementations and callers (option (a)) but left the
  fork's 26 new API types unchanged. Open: whether those types adopt upstream's
  convention. Fork code also still calls other getters that the sync deprecated
  for removal; #340 lists them, and they compile with removal warnings.
- **Licensing.** The facts are under "Licensing facts". Open: the ASF headers on
  fork-authored files, the non-Apache jars in the `-Pplugins` distribution and
  the `Apache-2.0 OR EPL-2.0` script.
- **Licence headers for 8 files in three tool modules.** #339 holds back the
  RAT gates of `tools/m3-smart-builder`, `tools/m3-polyglot-maven-plugin` and
  `tools/m3-llvm-tools-provider`, because RAT flags these files, which carry no
  licence header:
  - `tools/m3-smart-builder/verification/pr320/FINAL_REPORT.md`, and the
    `FINAL_REPORT.md` files in its `stage-binding-20261126/` and
    `strict-source-admission-20261126/` folders;
  - `tools/m3-polyglot-maven-plugin/examples/llvm-native/m3-build.tsv`,
    `tools/m3-polyglot-maven-plugin/examples/provider-reuse/m3-build.tsv` and
    `tools/m3-llvm-tools-provider/example/llvm-ir/m3-build.tsv`;
  - `tools/m3-polyglot-maven-plugin/scripts/M3DB-EXTERNAL-PROVIDER-QUALIFICATION.md`;
  - `tools/m3-polyglot-maven-plugin/src/main/resources/META-INF/M3INDEXDB-PROVENANCE.tsv`,
    which ships in the plugin jar.

  Open: add headers or exclude each file; the held gates then follow.
- **Stale provenance receipt.** `docs/M3-RESOURCES-EVIDENCE-RECEIPT.json` pins
  the SHA-256 of 16 files. At `babf090e9e8c`, 9 of them no longer match: 5
  were already stale before the sync, and #340 changed 4 more. The receipt
  records an earlier canonical execution, so it is not hand-edited. Open: a
  refreshed receipt from its canonical producer, or an owner note that marks it
  historical.
- **Files that ship.** Whether a release carries the OpenRewrite recipe sources
  and recipe YAML under `tools/` (for example `tools/code-recipes`), the
  verification receipts under `tools/*/verification`, the opt-in
  `m3-quality-*` and `chromellm-advice` profiles in the root `pom.xml`, and
  the governance files (`AGENT.md`, `AGENTS.md`, `.github/MERGE_RULE.md`,
  `.github/MERGE_GOVERNANCE.md`, `.github/HISTORY_AUDIT.tsv`).

## Default behaviour that differs from upstream `master`

These apply to every build run with the fork's distribution. You do not have to
set anything to get them.

- **Enforcer version rules are evaluated by Maven itself (#121).**
  - `NativeBuildPolicyParticipant` (maven-core) evaluates `requireMavenVersion`
    and minimum-feature `requireJavaVersion` for every project before any goal
    runs. The rules come from `maven-enforcer-plugin` executions or from
    `maven.policy.*` properties.
  - An enforcer execution whose rules all map exactly is removed, so the plugin
    is neither resolved nor run. Every other rule stays with the plugin.
  - Turn it off with `-Dmaven.policy.native=false`.
  - #121 tried 34 real repositories that use enforcer: 3 were absorbed, 4 were
    correctly left with the plugin, 9 declare enforcer only in an inactive
    profile or in pluginManagement, and 18 could not be read by Maven 4 at all.
- **A `parent.relativePath` that points at nothing is a warning again (#161).**
  - Maven 4 (upstream `master` too) makes this FATAL. The fork warns ("...;
    resolving the parent from the repositories instead") and resolves the
    parent from the repositories, as Maven 3 did.
  - `-Dmaven.model.parentRelativePath.strict=true` restores the FATAL problem.
  - A relativePath that resolves to a POM with a different groupId/artifactId
    keeps its existing handling.
- **`-N` builds tolerate missing subproject folders (#125).** A non-recursive
  build used to fail with `Child subproject X does not exist` in a sparse
  checkout. It now logs a WARNING ending with `(not built: non-recursive
  build)`. Recursive builds and POM validation still report an ERROR.
- **Inherited repository URLs that use `${project.basedir}` resolve per
  subproject (#167),** as in Maven 3. Before, an inherited repository kept the
  parent's directory.
- **POM repositories keep their declared layout (#170).** A `<repository>`
  with `<layout>p2</layout>` is built with the layout registered under that id,
  so Tycho finds its p2 sites again. In #170's egit example, stock Maven 3.9.14
  compiled 177 files; the fork before the change found no p2 site and failed.
- **The distribution ships two fork components in `lib/ext` (#114, #157).**
  `io.synexia:smart-maven-extension` and `io.synexia:m3-polyglot-maven-plugin`
  are in every bin archive. They register:
  - two lifecycle participants that do nothing unless `-Dchromellm.advice=true`
    or `-Dm3.polyglot.lifecycle=true` is set;
  - `M3LifecycleExecutionStrategy`, a `MojosExecutionStrategy` with
    `@Priority(100)`. It replaces Maven's default strategy in every build. With
    `m3.lifecycle.incremental` unset (the default), each mojo runs through
    Maven's normal runner. If a project has a `.m3` directory, the strategy
    also revokes the `lifecycle-*` receipts stored there. No property switches
    the strategy off.
- **A patch preflight runs at CLI start (#9).**
  `M3GitHubPatchBootstrap.beforeMaven` is called from the three `MavenCling`
  entry points (`MavenCling.java:56`, `:74`, `:119`). Without a
  `.m3/patch-boot.properties` file in the working directory or above it, it
  returns at once, with no network access. With `-Dm3.patch.apply` or
  `-Dm3.patch.check` and no such file, the build stops with
  `M3_PATCH_MANIFEST_MISSING`.

## Maven 4 gaps fixed for Tycho and Maven 3 extensions

Found by the fork's Eclipse census, where Eclipse builds passed on Maven 3.9.14
and failed on the fork. #163 and #165 (and #170, above) state that Maven
4.0.0-rc-7 fails the same way.

- **Plugin manager and plugin version resolver (#163).** Maven did not start
  with Tycho 4.0.12 (Guice `CanNotProxyClass` on the constructor cycle).
  `DefaultPluginVersionResolver` now takes a `Provider<MavenPluginManager>`.
- **Maven 3 model processors (#165).** Tycho pomless builds
  (`TeslaModelProcessor`) failed with `Child subproject ... does not exist`.
  The new `LegacyModelProcessorParser` lets Maven 3 `ModelProcessor`s from core
  extensions locate and read models.
- **Graph builders made with the deprecated constructor (#173).** Tycho 4.0.x
  `TychoGraphBuilder` ended in a `NullPointerException`. `DefaultGraphBuilder`
  now injects its collaborators after construction.
- **Resolver 1.x `org.eclipse.aether.impl.SyncContextFactory` (#182).** Tycho
  4.0.12 required this removed type. maven-compat provides it again as a
  deprecated interface with a delegating `LegacySyncContextFactory`.
  `maven-resolver-spi` moves from test scope to compile scope in maven-compat.
  #182 lists its maven-compat build, `LegacySyncContextFactoryTest` and the
  nebula Tycho check with the shim as NOT RUN.

## Other fixes in core

- **Reactor weighting (#36).** `SmartProjectComparator` no longer recurses once
  per downstream project, so deep graphs cannot overflow the stack (checked
  with a 20,000-project fixture). A cyclic custom graph now gets an
  `IllegalStateException`. `ConcurrencyDependencyGraph.getActiveDependencies`
  copies the graph's list before filtering, so cached or immutable lists are no
  longer changed. No build speed-up is claimed.
- **Execution request copies (#11).** `DefaultMavenExecutionRequest.copy` now
  also carries profile and project activation, concurrency, resume settings,
  toolchains and the project building configuration.

## Changes from the upstream sync (#340)

#340 is a two-parent merge of upstream `master` at `edd58872f927`: the 47
upstream commits between 2026-11-17 and 2026-11-28. #340 lists them all. The
fork's own changes are kept. In `apache-maven/src/assembly/component.xml`, the
`lib/` dependency set excludes both the fork's two `lib/ext` components and
upstream's two new `boot/` jars. The main user-visible upstream changes are
these.

- **Logging rewrite.**
  - A unified `Logger`/`LogEvent`/`LogSink` API in the new module
    `maven-api-log` (package `org.apache.maven.api.logging`)
    ([apache/maven#13832](https://github.com/apache/maven/pull/13832)).
  - The distribution's `boot/` directory, which already holds
    `maven-classworlds`, now also holds `maven-api-log` and
    `maven-logging-system`.
  - Maven core and the CLI use Commons Logging
    ([apache/maven#14136](https://github.com/apache/maven/pull/14136)). The
    distribution POM now depends on `commons-logging` instead of
    `jcl-over-slf4j`, and no longer on `jul-to-slf4j` or
    `slf4j-jdk-platform-logging`.
  - `org.apache.maven.api.plugin.Log` is deprecated for removal in favour of
    `org.apache.maven.api.logging.Logger`, and `org.apache.maven.api.cli.Logger`
    no longer exists.
- **Deprecations for removal.**
  - `@Immutable` API interfaces gain noun accessors, such as
    `Request.session()`, `Request.trace()` and `Result.request()`, and their
    `getXxx()` methods are deprecated
    ([apache/maven#14068](https://github.com/apache/maven/pull/14068)).
  - Generated model classes gain noun accessors, such as `groupId()` and
    `directory()`, and every field getter is deprecated
    ([apache/maven#14067](https://github.com/apache/maven/pull/14067)). #340
    names the model, settings, toolchains and plugin-descriptor classes.
  - `org.apache.maven.api.di.MojoExecutionScoped` is deprecated
    ([apache/maven#14147](https://github.com/apache/maven/pull/14147)).
- **Removed API:** `Profile.getSource()`, `setSource()` and the
  `SOURCE_POM`/`SOURCE_SETTINGS` constants are removed from the `Profile`
  class from model version 4.1.0 on
  ([apache/maven#12377](https://github.com/apache/maven/pull/12377),
  [apache/maven#14075](https://github.com/apache/maven/pull/14075)); only the
  4.0.0 model keeps them.
- **Fixes:**
  - the concurrent builder: an NPE when an aggregator goal is invoked alone
    ([apache/maven#14161](https://github.com/apache/maven/pull/14161)), verify
    running before package
    ([apache/maven#14156](https://github.com/apache/maven/pull/14156)), and
    install and deploy running after a test failure
    ([apache/maven#14119](https://github.com/apache/maven/pull/14119));
  - `PathSelector` glob and directory excludes
    ([apache/maven#13993](https://github.com/apache/maven/pull/13993),
    [apache/maven#14125](https://github.com/apache/maven/pull/14125));
  - empty dependency scopes are no longer resolved
    ([apache/maven#14081](https://github.com/apache/maven/issues/14081)), and
    system scope is kept on compile and test path scopes
    ([apache/maven#14094](https://github.com/apache/maven/pull/14094));
  - both repositories are kept when one mirror maps a POM repository and a
    request repository to the same id
    ([apache/maven#14139](https://github.com/apache/maven/pull/14139));
  - imported dependency management cached without locations is not reused
    ([apache/maven#14118](https://github.com/apache/maven/pull/14118));
  - executable profile activation respects `PATHEXT` and `path.separator`
    ([apache/maven#14063](https://github.com/apache/maven/pull/14063));
  - Maven Resolver 2.0.26
    ([apache/maven#14097](https://github.com/apache/maven/pull/14097)).
- **Fork adaptation.** #340 adapts the fork to apache/maven#14068.
  - `DefaultResourceFilter.Result` and `DefaultProcessLaunchResult` now supply
    `request()`.
  - Fork callers use `request()` and `session()`.
  - `tools/m3-plugin-evidence-adapter`, which compiles with `-Werror`, uses
    the noun accessors (`project.build().directory()`, `plugin.groupId()` and
    so on).
  - The fork's 26 new API types and their method names are unchanged.

## New Maven 4 API (experimental, additive)

All in `org.apache.maven.api.services` (maven-api-core), with implementations
in maven-impl. Most are documented under `docs/`; `ArtifactMatcherFactory`,
`ProcessLauncher`, `ResourceFilter` and `BuildToolchainPlan` are documented in
Javadoc only.

- **New services (26 new types in all, with their request and result types):**
  - `ArtifactMatcherFactory` (#153), `ProcessLauncher` (#152) and
    `ResourceFilter` (#150);
  - `BuildInputsService` (#62) and `BuildPolicyService` (#51);
  - `CompilerFactsService` (#7);
  - `DependencyInsightService` and `DependencyInsightsService` (#52, #54);
  - `M3BuildFingerprintService` (#61), `M3BuildToolsService` (#8),
    `M3PluginEvidenceService` (#24) and `M3StaticAnalysisService` (#76);
  - `M3ExternalBuildService` with the `M3ExternalBuildWire` codec (#78, #82);
  - `BuildToolchainPlan` (#267, a pull request titled "[DRAFT/HOLD]").
- **New default methods on existing interfaces:**
  - `ProjectManager.getUpstreamProjects` and `getDownstreamProjects`. Their
    default throws `UnsupportedOperationException`; the fork's
    `DefaultProjectManager` implements them.
  - `ToolchainManager.selectToolchain` and `planBuildToolchain`.
- maven-impl exports the new package `org.apache.maven.impl.process` to the
  same modules as its other internal packages.
- **`M3ExternalBuildWire` decoding is bounded (#329).** The packet limits are
  unchanged: 8 MiB and at most 65,536 changed-file rows. The decoder now reads
  the packet with a cursor and checks the row limit before it builds the next
  change, instead of splitting the whole packet first. Header and row lines are
  limited to 4,096 characters. #329 reports 622 passing assertions in a local
  Java 21 smoke test under `-Xmx96m` and, in a later run, 625 checks; both
  used an earlier, formatting-equivalent version of the code, not the merged
  commit. The test class's JUnit methods, including the four new ones, were run
  only through a reflective shim on that version, never under JUnit or Maven.
  #330 adds a differential test against the previous codec (5,606 cases,
  passed locally on two copies of the old code); it has not run against
  `master`.
- **`M3ExternalBuildWire.Envelope` checks its row limit before copying
  (#346).** See "Changes merged from 2026-12-02 to 2026-12-04".
- **Upstream's new convention.** The 26 types keep their `getXxx()` method
  names. Four of them (`ProcessLaunchRequest`, `ResourceFilterRequest`,
  `ProcessLaunchResult` and `ResourceFilterResult`) extend upstream's `Request`
  and `Result` interfaces, whose noun accessors are now the abstract methods (see "Changes from the upstream
  sync").

## Opt-in features (off by default)

| Feature | Turn on with | Notes |
|---|---|---|
| Continuous builds on file changes | `-Dm3.watch=true` | Needs an M3JDK21 runtime with module `org.m3jdk.file` (`docs/M3-WATCH.md`). |
| Reuse of resources, compiler and jar goal results per module | `-Dm3.lifecycle.incremental=true` | Only some plugin versions qualify; the default bindings do not (see "Known limitations"). |
| Review suggestions after a build | `-Dm3.smart.suggest=true` | Deterministic; needs no model, network or provider artifact. Adding `-Doptionllm=true` permits model commentary, which needs an operator-supplied adviser JAR and ChromeLLM JAR pinned by SHA-256 (`docs/M3_OPTIONAL_BUILD_SUGGESTIONS.md`). Downloads stay off unless `m3.smart.llmAllowDownloads=true`, and `-o` always wins (#315). |
| LLM build advice before and after each module | `-Dchromellm.advice=true` | Uses the `lib/ext` extension (#114). Advisory only; never changes the build result. When building this repository, the same property, or `-Pchromellm-advice`, also activates the root `pom.xml`'s `chromellm-advice` profile. |
| Compiler facts for javac | `-Dm3.ast=true`, `-Dm3.ast.buildFacts=true` | Applies to `org.apache.maven.plugins` compiler executions only. |
| Bundled default-lifecycle plugins | build the distribution with `-Pplugins` | See below. |
| Polyglot (Ant/Make-style) lifecycle | `-Dm3.polyglot.lifecycle=true` | Uses the polyglot plugin from `lib/ext`. |

### Bundled default-lifecycle plugins (`-Pplugins`, #174, #185)

- Seven plugin repositories are imported with full history under `plugins/`:
  clean 3.5.0, resources 3.5.0, compiler 3.16.0, jar 3.5.1, install 3.2.0,
  deploy 3.2.0 and surefire 3.6.1, the versions `impl/maven-core/pom.xml`
  binds. The plugin code is unchanged. The version is set to `4.2.0-SNAPSHOT`,
  and the parents of maven-resources-plugin and maven-surefire gain an empty
  `<relativePath />`.
- A distribution built with `-Pplugins` binds the default lifecycle to those
  `4.2.0-SNAPSHOT` copies and ships them in `repository/`, chained after the
  user's local repository through `conf/maven-boot-repository.properties`
  (`maven.repo.local.tail`). A fresh build of a jar project then needs no
  plugin download.
- Measured in `docs/INLINE-PLUGINS.md` (#174; Windows 11, JDK 21, Maven
  4.0.0-rc-7):
  - boot repository: 369 files, 22,037,391 bytes uncompressed, 19,008,248
    bytes compressed; bin zip 35,755,575 bytes. #185 then added six licence
    files to `repository/`.
  - offline `clean install` of the jar seed with an empty local repository:
    BUILD SUCCESS with 0 download lines.
- `repository/` contains six jars under licences other than, or besides,
  Apache-2.0. The distribution LICENSE lists them, and the archive ships their
  licence texts (#185). See "Licensing facts".
- Without `-Pplugins` the default lifecycle keeps the stock plugin versions.

## Fork tools under `tools/`

These are separate artifacts, not part of `mvn` itself, except the two in
`lib/ext`:

- `m3-smart-maven-plugin` and the smart-builder core extension (build hook,
  planner, code agent);
- `m3-polyglot-maven-plugin` (any-language tasks through Maven phases,
  incremental state, local build cache, LLVM provider, compilation database);
- `m3-llvm-tools-provider`, `m3-analyzer-report-adapter`,
  `m3-plugin-evidence-adapter`, `m3-ide-bridge`;
- `maven-code-clustering-plugin` with its LSP and Clang front ends,
  `maven-project-db-plugin`, `maven-code-recipes`.

Apart from #329, the most recent range (#324 to #334) changes only `tools/`,
CI and documentation:

- #325 adds a pinned, source-built LLD lane (Wasm and COFF) on JDK 17 and 21.
  #326 adds the read-only LLD receipt auditor
  `tools/m3-polyglot-maven-plugin/scripts/verify-pinned-llvm-lld-receipts.py`,
  and #327, #328 and #331 tighten it. It now refuses unknown ZIP members,
  dot-aliased ZIP paths such as `./alias.txt` (#328), unknown or symlinked
  runner evidence, contradictory build logs and incomplete CMake, Ninja,
  javac and version log sets. Each of the three follow-ups first reproduced a
  synthetic receipt that the previous auditor accepted with exit 0.
- #324 refuses Clang `-Wp` hidden depfiles and opaque plugin outputs in the
  compilation database.
- #332 documents the lifecycle-reuse limit (see "Known limitations") and stops
  `docs/M3-BUILD.md` from naming a stale version.
- #333 and #334 change CI only (see "Test status").
- #336, #337, #338 and #341 change only CI, scripts, tool documentation and
  history records; no
  change is visible to users of the distribution or the tools.
  - #336 adds a Windows LLVM host-binary receipt check to `maven.yml` and to
    the separate Windows LLVM workflow; #338 and #341 tighten its verifier.
  - #337 adds a manual, source-pinned Java 17 qualification script for the
    M3DB external provider and its workflow
    (`m3db-exact-source-java17-preflight.yml`).
- #339 adds RAT licence gates to four parentless tool modules and a Spotless
  SPDX header guard to `impl/maven-impl` (see "Licensing facts").
- #343, #344, #345 and #348 also change only `tools/` scripts, CI and tool
  documentation; #350 changes the polyglot plugin. See the next section.

## Changes merged from 2026-12-02 to 2026-12-04 (#343 to #350)

#346 and #347 were merged on 2026-12-02, the others on 2026-12-04. #348 was
merged into #345's branch and reached `master` with #345. #352 and #353 were
merged into other branches and are not on `master`. #346, #347, #349 and #350
change Java sources; the others change only verification scripts, workflows
and tool documentation.

### Fixes

- **`M3ExternalBuildWire.Envelope` refuses an oversized change list before
  copying it (#346).** A `changes` list that reports more than 65,536 rows
  now gets `IllegalArgumentException("external delta row budget exceeded")`
  before `List.copyOf` reads any element. The check after the copy stays, for
  a list that misreports its size or changes while it is copied. No public
  signature, constant or wire format changes.
- **The polyglot plugin rejects symlinks inside declared inputs again
  (#350).** `InputStamps.containsReservedState` no longer treats a symbolic
  link as reserved M3 state, so an ordinary nested symlink is refused by the
  input walk instead of being left out of the input identity. #350 states that
  #322 had brought back the behaviour that #280 removed.

### Performance

- No change in this range claims a speed-up. #346 avoids copying an oversized
  list before refusing it; it reports no measurement.

### CI and build

- #343: the Linux source-built LLVM proof and the Windows LLVM/MSVC STL
  workflow also run when `M3ToolCapability.java` changes; their trigger
  verifiers now require that path (31 and 24 exact paths).
- #344: the Windows LLVM receipt verifier refuses `..` in the receipt and LLVM
  home paths, and refuses hard links that make two different LLVM roles one
  file (for example `opt.exe` and `clang.exe`); the `clang.exe`/`clang++.exe`
  pair is still accepted.
- #345: the LLD receipt auditor requires a complete, contiguous Ninja
  `[step/total]` progress log, and refuses an HTTP 429 retry attempt whose
  log also reports `BUILD SUCCESS`.
- #348 (merged through #345): that refusal now also applies when the log uses
  CRLF or bare CR line endings.
- #346: `m3-ide-wire-contract.yml` requires at least 10 Jupiter tests with no
  failures, errors or skips, including the two new regression tests.
- #347 and #349: formatting of `M3ExternalBuildWire.java` and its test for
  `spotless:check`; no behaviour change.

### Tests

- #346 adds `refusesOversizedOwnerListWithoutAccessingAnyChange` and
  `refusesInconsistentOwnerListWhoseCopyExceedsReportedSize` (10 test
  methods in `M3ExternalBuildWireTest`).
- #344 adds five verifier tests (34 in all). The pull request reports 34/34
  passing in three local Python 3.13 runs.
- #349 reports a local `mvn -pl api/maven-api-core -am
  -Dtest=M3ExternalBuildWireTest` run with JDK 21: 11 reactor modules
  succeeded, 10 tests, 0 failures.
- #345, #348 and #350 report only focused local checks; their bodies list the
  native LLVM builds, the full Python suites and the full Maven reactor as
  NOT RUN.
- For the CI runs on `master`, see "Test status".

### Known issues and holds

- **Java CI fails on `master`:** `initial-build` stops at maven-core
  Checkstyle (`MethodLength`: `DefaultMavenPluginManager.loadV4Mojo` is 153
  lines, the limit is 150; run 47272464059). The file carries both fork
  changes and upstream changes merged by #340.
- **The LLVM source-built proof fails on `master`** (run 47272464151): cases
  in `test_verify_pinned_llvm_ir_tools.py` stop at "Missing pinned source
  closure: libunwind/include/mach-o/compact_unwind_encoding.h". The libunwind
  change in #353 was merged into another branch, not `master`; #351 and #354
  are open.
- **Windows LLVM/MSVC STL qualification** failed on the last heads of #343,
  #344 and #350 (runs 47270650986, 47270688246 and 47270795003).
- **#350 on Windows:** on #350's last head, `M3 external provider state
  admission` passed on Ubuntu (JDK 17 and 21) and failed on Windows (JDK 17
  and 21).
- #345, #348 and #350 were merged with "[DRAFT/HOLD]" in their titles (see
  "Open before release").

## Upgrade notes

- **Same coordinates as upstream.** Core artifacts are
  `org.apache.maven:*:4.2.0-SNAPSHOT`, the same as upstream `master`. With
  `-Pplugins`, the bundled plugins use the stock `org.apache.maven.plugins` and
  `org.apache.maven.surefire` coordinates at `4.2.0-SNAPSHOT`.
  `docs/INLINE-PLUGINS.md` notes the risk: a published `4.2.0-SNAPSHOT` or
  `4.2.0` with the same coordinates in your local repository wins over the boot
  repository.
- **Some fork tools use the `org.apache.maven.plugins` groupId** with "Apache
  Maven ..." names: `maven-code-clustering-plugin`, `maven-code-clustering-lsp`,
  `maven-code-clustering-clang`, `maven-code-recipes` and
  `maven-project-db-plugin`, all `0.1.0-SNAPSHOT`. The other tools use
  `io.synexia` (or `io.synexia.qualification` for
  `tools/gradle-recipe-acceptance`).
- **Do not deploy a maven-core built with `-Pplugins` on its own.** It binds
  `4.2.0-SNAPSHOT` plugins that resolve only from the distribution's boot
  repository; embedders fail to resolve them (`docs/INLINE-PLUGINS.md`).
- **A user `maven.repo.local.tail`** replaces the boot repository unless it
  appends `${maven.home}/repository`. Embedders such as m2e do not read
  `conf/maven-system.properties`.
- **Java:** Maven itself still needs Java 17. `m3-smart-maven-plugin` needs
  Java 21; below Java 21 the extension only logs why it skips.
- **Behaviour changes to check:** native enforcer rules (#121), the
  relativePath warning (#161) and the `MojosExecutionStrategy` in `lib/ext`
  (#157) are on by default. Use `-Dmaven.policy.native=false` and
  `-Dmaven.model.parentRelativePath.strict=true` for upstream behaviour. The
  strategy cannot be switched off without removing the jar from `lib/ext`.
- **Upstream deprecations.**
  - Code compiled against this fork's Maven 4 API now gets removal warnings
    for the getters upstream deprecated (apache/maven#14067,
    apache/maven#14068) and for `org.apache.maven.api.plugin.Log`.
  - A module that compiles with `-Werror` fails on them, as #340 found for
    `tools/m3-plugin-evidence-adapter`.
  - Code that uses `org.apache.maven.api.cli.Logger`, or `Profile.getSource()`
    from the 4.2.0 model, no longer compiles.
- **Distribution layout.** Upstream's logging jars `maven-api-log` and
  `maven-logging-system` are added to the distribution's existing `boot/`
  directory, and its logging jars changed (see "Changes from the upstream
  sync"). This `boot/` directory is separate from the boot repository
  (`repository/`) of a `-Pplugins` distribution.

## Known limitations

- **Lifecycle reuse never applies to the default bindings** (documented by
  #332 in `tools/m3-smart-builder/extension/README.md` and the class Javadoc).
  `M3LifecycleExecutionStrategy.known()` qualifies only maven-resources-plugin
  3.3.1, maven-compiler-plugin 3.13.0 and 3.14.1, and maven-jar-plugin 3.4.1 and
  3.4.2 (`M3LifecycleExecutionStrategy.java:227-239`). The default lifecycle
  binds resources 3.5.0, compiler 3.16.0 and jar 3.5.1
  (`impl/maven-core/pom.xml:44-53`), and `-Pplugins` binds `4.2.0-SNAPSHOT`.
  With `-Dm3.lifecycle.incremental=true`, a project gets reuse only if it pins
  one of the listed versions.
- **Bundled plugins:** they compile against the Maven 3 API and run through
  maven-compat; a compile probe against the fork's compat modules is NOT RUN.
  Batches 2a, 2b, 2c and 3 are planned, not started. The plugins' own
  integration tests (`-Prun-its`) are NOT RUN (`docs/INLINE-PLUGINS.md`).
- **JDK 27:** the bundled plugins' inherited Palantir formatter fails Spotless
  on Java 27. #316 pins Palantir 2.71.0 for Java 25 only; #316 and #319 report
  upstream palantir-java-format #1786 as still open when they were written.
  #333 lets the Java 27 legs fail without failing the run; it does not make
  them pass.
- **Windows and LLVM:** in the last Java CI run, every Windows leg failed
  because the runner's Clang 20 cannot compile the polyglot plugin's C++20
  `llvm-native-integration-contract` against the MSVC 14.52 STL
  (`STL1000: expected Clang 22 or newer`). #323 added a separate workflow with
  a pinned Clang 22.1.8, and #333 runs the same preflight in the Windows legs of
  `maven.yml`. #334 repaired #323's workflow file, which was not valid YAML on
  `master`. #336, #338 and #341 add and tighten a host-binary receipt check
  for those legs. None of this had run by 2026-11-30. Since then the separate
  Windows LLVM/MSVC STL workflow failed on the last heads of #343, #344 and
  #350, and on `master` Java CI has not reached its Windows legs, because
  `initial-build` fails first (see "Test status").
- **Upstream sync not exercised.** #340 lists these as not exercised:
  - how upstream's logging rewrite and `boot/` layout interact with the fork's
    `lib/ext` extension, the `-Pplugins` boot repository and its licence check
    script;
  - how upstream's behaviour changes (concurrent builder, repository
    mirroring, empty and system scopes, dependency-management caching) interact
    with the fork's smart builder and M3 lifecycle extensions.

## Test status at the time of writing

- **On the current `master` (`213e8fb2ee53`, 2026-12-04),** the push runs
  were:
  - `Java CI` (run 47272464059): `initial-build` failed in the step "Build and
    test Maven (stock bindings)" at maven-core Checkstyle
    (`DefaultMavenPluginManager.loadV4Mojo`, 153 lines, limit 150).
    `full-build`, `integration-tests` and `consolidate-caches` were skipped.
    Earlier in the same log, `M3ExternalBuildWireTest` ran 10 tests with 0
    failures.
  - `M3 LLVM exact-fork source-built Maven native proof` (run 47272464151):
    failed in its script self-tests (see "Known issues and holds" in the
    2026-12-02 to 2026-12-04 section).
  - Passed: `Fork checks superset` (run 47272464058; `contract-and-plugin`
    on JDK 17 and 21 passed, its other five jobs were skipped),
    `M3 project DB native Gradle evidence` (47272464087), and the CDT, Corrosion
    Cargo, Eclipse descriptor and JDT, Eclipse generic language SPI and Tycho
    FINAL p2 Maven-Gradle acceptance workflows (47272464077, 47272464086,
    47272464088, 47272464371 and 47272464038).
- **On 2026-12-02,** the first `Java CI` push run after Actions resumed (run
  46862548949, on `b9f0eee85d86`, the merge of #347) failed Spotless in
  `maven-api-core`; #349 applied the remaining formatting.
- The statements below are as of 2026-11-30.
- **Last Java CI run on `master`:** run 45548322193, 2026-11-25, on
  `6a0919e1dc4b` (#312). Of 20 jobs, 8 passed, 11 failed and 1 was skipped.
  - Passed:
    - `initial-build`: core `verify` on the stock bindings (4,625 tests, 0
      failures, 40 skipped), the M3ProjectWatch contract tests (29 tests, 0
      failures), the `-Pplugins` package, the boot repository licence check,
      and the bundled plugins' `verify` (1,703 tests, 0 failures, 16 skipped);
    - all six Linux and macOS integration-test jobs (Java 21, 25 and 27);
    - `full-build (macos-latest, 21)`.
  - Failed:
    - all six Windows jobs: the LLVM STL mismatch above;
    - the Java 25 and Java 27 full builds on Linux and macOS, in the step
      "Package with the inline plugins". The Linux Java 25 log shows Spotless
      failing with the old Palantir formatter (`NoSuchMethodError`); the other
      three logs were not downloaded;
    - the Linux Java 21 full build: Javadoc errors in
      `LlvmToolchainEvidence.java:183-184`, which #313 fixed afterwards.
- **Since that run,** 29 pull requests were merged (#313 to #341). 23 of them
  (#319 to #341) have no Actions run at all. #315 ran 12 times on earlier
  commits (the last Java CI run, 45626634356, failed) but not on the commit
  that was merged. The fixes in #313, #316, #319, #323, #333, #334, #336, #338
  and #341, and the upstream sync (#340), have not run on `master`.
- **The upstream sync (#340) was not built with Maven.** The offline local
  repository lacks its dependencies: `mvn -o validate` cannot read the root
  POM (`org.mockito:mockito-bom:pom:5.24.0` is absent), and compile, unit
  tests, RAT, japicmp and Spotless are NOT_RUN. Only partial local `javac`
  comparisons ran. In #340's lower-noise comparison of the main sources, the
  head has no error that fork `master` did not already have.
- **#339:** RAT ran locally on the four gated modules (0 unapproved files);
  its Spotless check is NOT_RUN for the same offline reason.
- No workflow had run on this fork since run 45634377089 (2026-11-25, 14:28
  UTC). Several merged pull requests (for example #332 and #333) state that
  GitHub Actions is paused on this fork; the repository's own Actions setting
  is enabled. Workflows run again since 2026-12-02 (see above).

## Versions

- **Fork:** `org.apache.maven:maven:4.2.0-SNAPSHOT` (`pom.xml:31`), parent
  `maven-parent:50`. Unchanged from upstream `master`.
- **Upstream:** last GA 3.10.2 (tag `maven-3.10.2` dated 2026-11-18; GitHub
  release published 2026-11-22); last 4.x pre-release 4.0.0-rc-7 (GitHub
  pre-release published 2026-09-24); `maven-4.0.x` branch at
  `4.0.0-SNAPSHOT`; `master` at `4.2.0-SNAPSHOT`. No 4.1.x or 4.2.x has been
  released.
- **Bundled plugins (`-Pplugins`):** all at `4.2.0-SNAPSHOT`, with code equal
  to the upstream tags listed above.
- **Fork tools:** `0.1.0-SNAPSHOT`.
- **API compatibility:** japicmp compares maven-core and seven compat modules
  with Maven 3.9.8 and fails on binary-incompatible changes. It passed in the
  last `initial-build` (run 45548322193), before the sync. The sync changed
  maven-core and compat modules that it covers (for example
  `compat/maven-model-builder`), and japicmp has not run since. The Maven 4 API
  (maven-api-core) has no baseline. The fork's own changes to it are additive
  (new types and default methods); the sync brings upstream's deprecations and
  removals (see "Changes from the upstream sync").

## Licensing facts

These are facts from files and pull requests in this repository. They are not
a licensing decision.

- The root `LICENSE` and `NOTICE` are identical to upstream `master` at
  `edd58872f927`.
- The `-Pplugins` distribution ships six third-party jars in `repository/`.
  The distribution LICENSE lists them and the archive carries their licence
  texts (#185):
  - asm 9.10.1: BSD-3-Clause;
  - zstd-jni 1.5.7-9: BSD-2-Clause;
  - xz 1.12: 0BSD;
  - slf4j-api 1.7.36: MIT;
  - javaparser-core 3.28.2: LGPL-3.0 or Apache-2.0, used under Apache-2.0;
  - org.eclipse.sisu.plexus 0.9.0.M4: EPL-2.0.
- Among the imported `plugins/` trees, only `maven-clean-plugin` and
  `maven-install-plugin` have both a LICENSE and a NOTICE file at their root;
  `maven-surefire` has a LICENSE only; the resources, compiler, jar and deploy
  plugin trees have neither.
- `tools/m3-smart-builder/scripts/gates/leaf_packet.py` declares
  `SPDX-License-Identifier: Apache-2.0 OR EPL-2.0`.
- 106 of the 109 Java files that the fork added under `api/`, `impl/` and
  `compat/` carry the ASF "Licensed to the Apache Software Foundation" header;
  the other 3 carry an SPDX `Apache-2.0` header.
- #114 recorded that a normal (non-CI) build runs Spotless apply, which
  rewrites the first-party SPDX headers of fork-added files in
  `impl/maven-impl` to the ASF header. #339 adds `maven-core`'s Spotless
  `licenseHeader` guard (`onlyIfContentMatches`) to `impl/maven-impl/pom.xml`,
  adapted to both copyright lines used there. Restoring leading SPDX headers is
  a separate owner decision (#339).
- The eight `tools/` modules in the root reactor (`pom.xml:106-117`) have no
  `<parent>`, so they inherit none of the root's RAT, Checkstyle or Spotless
  configuration.
  - Five bind RAT themselves: `tools/project-db` and, since #339,
    `tools/m3-smart-builder/extension`, `tools/code-clustering`,
    `tools/code-clustering-lsp` and `tools/code-clustering-clang`.
  - `tools/m3-smart-builder`, `tools/m3-polyglot-maven-plugin` and
    `tools/m3-llvm-tools-provider` still have no licence check. Their gates
    wait for the 8 files listed under "Open before release".
