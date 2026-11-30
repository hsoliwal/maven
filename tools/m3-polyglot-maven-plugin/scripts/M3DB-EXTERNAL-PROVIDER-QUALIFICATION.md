# Source-sealed M3DB external provider acceptance (manual / Actions fallback)

This self-contained Bash runner executes the **original Maven polyglot module** and
requires real M3DB receipts, rather than running an LLM-generated substitute.
It is useful while GitHub Actions on the fork is suspended.

For each supported host/JDK (Java 17 and Java 21; Linux and Windows Git Bash),
run from a clone containing the pinned master source:

```bash
M3_PROOF_OUT=/tmp/m3-proof-jdk17 \
  bash tools/m3-polyglot-maven-plugin/scripts/qualify-m3db-external-provider.sh
```

For JDK 21 use a distinct external evidence directory. The selected Maven binary
is `M3_MAVEN_BIN` when explicitly provided, then `mvn`, then the original
checkout `mvnw` fallback. The runner records a build log, Java/Maven versions,
the observed git HEAD and UTC timestamps, **outside** the source checkout.

The gate checks all six exact SHA-256 source identities before Maven runs,
including the original InputStamps, ModuleStateDb, embedded/JDBC state stores,
writer-lock and ignore-file owners. Any source drift requires a fresh reviewed
recipe and requalified receipt; the runner never overrides the mismatch.
The real `verify` goal must succeed and must print all three mandatory original
contracts: build-cache/module-state integration, M3DB module-store assertions,
and packed SHA-256 lanes. A missing report fails.

**Dispositions:** script shell syntax and missing-module refusal can be tested
offline; original Maven build and the four OS/JDK qualifications are NOT_RUN
until executed on an authorized machine. This is **not** an authenticated
M3File journal, cross-process zero-rehash proof, complete history audit or
license/release certification. Keep the original SHA-256 content admission.

Current canonical recipe: https://github.com/hsoliwal/com.synexia/pull/19408
Current Maven receiving change: https://github.com/hsoliwal/maven/pull/322
Current source baseline: `3eef06c2efe9d587693181a91aeb261ee8655bf2`.
