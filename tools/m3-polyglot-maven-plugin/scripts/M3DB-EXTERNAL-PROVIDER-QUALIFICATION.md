## Exact Java 17 source-extraction verification

For a faster no-Maven source proof in the same original checkout, run:

```bash
python3 tools/m3-polyglot-maven-plugin/scripts/verify_original_m3db_provider_source_java17.py
```

This script first refuses if any of the **six original full-source SHA-256
digests** differs from the pinned implementation. It then extracts the
original method bodies for `InputStamps.containsReservedState`,
`InputStamps.providerIdentity`, complete tree/content hashing, and the
`ModuleStateDb` / embedded/JDBC state owner classifiers. It compiles those
exact extracted methods using `javac --release 17` with isolated **test-only**
constant/type declarations and tests same-size restored-mtime mutations,
removed/added files, exact digest restoration, symlinks, watcher checkpoints,
database sidecars, and direct ordinary user config. Java and javac executable
paths may be explicitly set with `M3_JAVA_BIN` / `M3_JAVAC_BIN`.

The extraction mechanics have been tested offline against a synthetic
source-shaped fixture with 21 passing assertions plus duplicate-source
refusal. **No complete Maven compilation or original-checkout execution of
this script has been claimed.** The full Maven runner below remains the
authoritative plugin-level acceptance gate.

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

## Independent hosted preflight (when Actions service is enabled)
The separate `M3DB original-source Java17 preflight` workflow executes the
same Python extraction script under an actual Temurin 17 JDK; it asserts the
non-skipped behavior print and attaches a log. It needs no Maven plugin or
external database. This is a **source-scoped** gate, not a replacement for
`qualify-m3db-external-provider.sh` or the complete original Maven matrix.
On the current fork GitHub Actions may remain suspended; no CI success is
claimed until an exact branch-head run actually completes.

## Git line endings on Windows

The six SHA-256 pins describe **canonical LF** Git source blobs. Because
`.gitattributes` marks Java sources as text, a Windows working tree can have
CRLF checkouts with identical logical source. Both qualification scripts
normalize **only CRLF -> LF** before computing the pinned SHA-256. A UTF-8 BOM,
a stray carriage return, or any changed Java source remains a hard refusal.
The isolated extractor's synthetic fixture also tests CRLF acceptance and
source/line-ending refusals. This normalization is for custody of reviewed
Java source text; it does not permit M3DB content-cache admission by metadata.

The same extractor also supports `--self-test` for source-method parsing
mechanics (no original checkout needed): it refuses duplicate/unbalanced
method declarations and handles braces in comments and string literals. CI
runs this before the original six-source SHA-pinned execution. A self-test
alone does not qualify the original Maven implementation or its cache keys.
