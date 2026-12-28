<!-- SPDX-License-Identifier: Apache-2.0 -->
# Using the M3 lifecycle in this fork

Use the M3 lifecycle to run selected checks before committing to a full build. Each project
binds goals to the stages it needs. An empty stage does no work. A successful invocation
only covers the goals that actually ran.

Enable the lifecycle in the Maven JVM at startup. For example, run the first ten stages
through lint and then run the normal build through verification.

```sh
MAVEN_OPTS="${MAVEN_OPTS:-} -Dmaven.m3.lifecycle.enabled=true" mvn m3-lint verify
```

You can also add `-Dmaven.m3.lifecycle.enabled=true` to `.mvn/jvm.config`. The registry
reads the system property at construction. A Maven user property passed on the command
line is insufficient. With the flag off, this execution lifecycle stays disabled.
Even when enabled, `mvn verify` alone selects the standard lifecycle.

## Phase order and suggested bindings

| Phase | Responsibility of the bound goal |
| --- | --- |
| `m3-admission` | Check allowed scope, inputs and applicable policy. |
| `m3-inventory` | Record the source, dependency and toolchain inventory. |
| `m3-extract` | Extract types, effects and fingerprints from the source. |
| `m3-atomize` | Identify units whose contracts can be tested in isolation. |
| `m3-patternize` | Match those units against known transformations. |
| `m3-resolve` | Look up reusable recipes and CPU-based CPULLM summaries. |
| `m3-nominate` | Propose remaining changes for review. |
| `m3-materialize` | Produce a candidate in an isolated worktree. |
| `m3-diff` | Compare the candidate with its baseline and declared scope. |
| `m3-lint` | Check static analysis results and account for missing checks. |
| `m3-compile` | Check the compiler result or run an explicitly configured compiler goal. |
| `m3-test` | Check test results or run the selected tests. |
| `m3-runtime` | Exercise platform-specific behavior where required. |
| `m3-ratify` | Verify required evidence against the same inputs. |
| `m3-checkpoint` | Record verified results and invalidation inputs for reuse. |
| `m3-publish` | Reserve a final hook for a separately authorized release. |

The phases form one ordered chain within each project, including in the concurrent
builder. Requesting a phase includes its predecessors. Bind `before:m3-extract` or
`after:m3-extract` in a POM for finer ordering. Use the bare phase on the command line.
Reserve the lifecycle id `m3` and these phase names when enabling this feature.

## Binding an existing goal

For a project that already configures the Maven Enforcer Plugin and pins its version,
add this execution under that plugin. Running `mvn m3-inventory` with the flag enabled
will now first check the Java version. The normal `validate` bindings remain independent.

```xml
<execution>
  <id>m3-check-toolchain</id>
  <phase>m3-admission</phase>
  <goals><goal>enforce</goal></goals>
  <configuration>
    <rules>
      <requireJavaVersion><version>[17,)</version></requireJavaVersion>
    </rules>
  </configuration>
</execution>
```

The existing smart builder can supply source inventory and machine fingerprints.
See [build advice](../tools/m3-smart-builder/docs/BUILD_ADVICE_HOOKS.md) for the optional
`m3.smart.summarizer` command. Treat summaries and proposed changes as advice. The
lifecycle supplies ordering only. It starts no model, grants no permissions, and adds
no implicit plugin, download, compiler, test, install or deploy execution.

Use the normal reactor for packaging, inter-module build dependencies, tests and
publication. For example, `mvn verify m3-checkpoint` runs the normal checks first,
then the M3 prefix. A binding that consumes their results should reject stale or missing
evidence. Reaching `m3-checkpoint` by itself proves nothing about those checks.
Keep any release execution in a separately gated profile. The name `m3-publish` carries
no authorization and a POM can bind arbitrary goals to any phase.

The [integration fixture](../its/core-it-suite/src/test/resources/m3-lifecycle/pom.xml)
shows the complete binding order using a local trace in place of external actions.

## Running M3 planning and CPU summaries

On JDK 21 with the fork's Smart Builder plugin installed, add the following plugin to
an opt-in project profile. Supply an approved local CPULLM command through
`m3.smart.summarizer` if you want CPU summaries. With that property unset, the hook
can collect build facts without starting a summarizer. Leave provider, candidate and
download settings unset for this example.

```xml
<plugin>
  <groupId>io.synexia</groupId>
  <artifactId>m3-smart-maven-plugin</artifactId>
  <version>0.1.0-SNAPSHOT</version>
  <executions>
    <execution>
      <id>m3-project-plan</id>
      <phase>m3-inventory</phase>
      <goals><goal>plan</goal></goals>
    </execution>
    <execution>
      <id>m3-cpu-summary</id>
      <phase>m3-resolve</phase>
      <goals><goal>build-hook</goal></goals>
      <configuration>
        <phase>pre-build</phase>
        <llmBackend>none</llmBackend>
      </configuration>
    </execution>
  </executions>
</plugin>
```

With that profile active and the JVM switch enabled, `mvn -o m3-resolve` runs the
planning goal before the pre-build hook. The outer `phase` is the Maven binding.
The inner `phase` selects the hook mode. Review the generated plan and the hook
receipt. Maven offline mode still allows local commands to run. Only configure
a summarizer you trust with this project's POM and any supplied log.

## Designing a change before running execution checks

The separate `m3-design` lifecycle follows the same ordering and binding rules. It is
disabled by default. Enable it in the Maven JVM. A bare phase name requests an ordered
prefix through its after hook. Each phase runs only the goals you assign to it.

```sh
MAVEN_OPTS="${MAVEN_OPTS:-} -Dmaven.m3.design.enabled=true" mvn m3-interfaces
MAVEN_OPTS="${MAVEN_OPTS:-} -Dmaven.m3.design.enabled=true -Dmaven.m3.lifecycle.enabled=true" \
  mvn m3-refine m3-checkpoint
```

The first command stops at the interface design. The second runs all 19 design phases
and then the 15 execution phases through checkpoint. Neither command selects the
standard build. Use `verify` explicitly when required. With either or both flags set,
`mvn verify` by itself still selects only the ordinary lifecycle.

| Pass | Phases in execution order | Evidence to request from the goals |
| --- | --- | --- |
| Discover | `m3-requirements`, `m3-use-cases`, `m3-nouns`, `m3-verbs`, `m3-constraints` | Identify actors, needs, behaviors and limits. Pin each source and failure example. |
| Structure | `m3-hld`, `m3-domains`, `m3-services`, `m3-interfaces` | Identify domain owners and service boundaries. Trace the call path to the smallest failing unit. |
| Realize | `m3-lld`, `m3-stack`, `m3-algorithms`, `m3-donors`, `m3-compose` | Compare existing code and recipes against the contract, license, tests and cost before composing a candidate. |
| Validate and refine | `m3-faq`, `m3-contracts`, `m3-edge-cases`, `m3-qualify`, `m3-refine` | Turn unanswered questions into the next requirements. Report missing evidence, failed checks and unresolved stubs. |

For a bug, bind a local reproduction before the failing step. Record redacted inputs,
expected and observed results, then locate the first divergence. Check the corrected
unit and each caller up to the project. For proposals and documentation changes, bind
the corresponding example, contract and evidence checks. Empty hooks do not verify
anything. An unanswered FAQ should retain its source and stable requirement ID.
Use a bounded driver to repeat only when it has new input. The registry never invokes
Maven recursively or sends input to a model.

The [trace fixture](../its/core-it-suite/src/test/resources/m3-lifecycle/pom.xml) shows
the binding syntax. For example, `before:m3-faq` and `after:m3-faq` are POM binding
positions. Run `mvn m3-faq` to include both. For a working CPU-based design driver, see
`cpullm-paroksha-superset/mop-rde/tooling/maven` in the Synexia project. Its explicit
`org.codehaus.mojo:exec-maven-plugin:3.5.0:exec` bindings are optional.

For native projects, use the [polyglot plugin](../tools/m3-polyglot-maven-plugin/README.md)
to select existing manifest tasks. Enabling the registry alone never schedules those tasks.
