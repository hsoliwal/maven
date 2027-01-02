<!--
SPDX-FileCopyrightText: 2026 Contributors to the Synexia Project
SPDX-License-Identifier: Apache-2.0
-->

# M3 Polyglot Maven — Ant + Make + compiler/analysis SPI + CodeQL + OpenRewrite

**Experimental, opt-in**. This is an additive Maven plugin, not a replacement for
Maven Core or the original Ant, Make, OpenRewrite, CodeQL, CMake, Meson, Cargo,
Gradle, MSBuild, Go, Swift and other build tools.

The original compiler/build tool remains the authority for compiling each language.
The universal task graph provides deterministic Ant-style targets and Make-style
prerequisites. **This version does not implement Make's incremental timestamp
semantics:** by default tasks execute after their dependencies every time. Explicit
incremental mode stores verified successful tasks in a persistent **M3IndexDB file per Maven module**.
A later Maven process can reuse that state after checking the declared inputs, build context,
prerequisite generations and exact output contents. Source owners declare the complete inputs
of each cacheable task. The backend choices added to this fork remain available.

## Goals and explicit lifecycle activation

- `m3-polyglot:plan` prints the requested dependency-ordered plan; no process executes.
- `m3-polyglot:run` executes the requested DAG. It has no default lifecycle phase.
- `-Dm3.polyglot.skip=true` explicitly skips the run goal.
- `-Dm3.polyglot.dryRun=true` plans instead of executing.
- `-Dm3.polyglot.approveRewriteApply=true` separately authorizes mutating OpenRewrite recipes.
- `-Dm3.polyglot.incremental=true` enables verified reuse. It remains off by default.
  A task needs separate declared input and output paths and verified prerequisite generations.
  CodeQL and OpenRewrite always execute. Pluggable M3 providers also execute unless the
  separate provider reuse contract below is explicitly enabled and qualified.
- `-Dm3.polyglot.providerReuse=true` additionally enables provider-proven reuse and owned-output
  cleanup. It requires incremental execution or a build cache and remains off by default.
- `-Dm3.polyglot.incrementalState=embedded` selects the default original M3IndexDB implementation.
  The existing `file`, `m3db`, `legacy`, `sqlite`, `h2`, `hsqldb` and `ext-*` values remain accepted
  as described below; `native` is an additional spelling for native MIndexDB.

- `-Dm3.polyglot.buildCache=<folder>` separately enables the existing local artifact output cache.
  It can restore declared outputs in another compatible checkout or after `clean`, and works with or
  without incremental reuse. With both options enabled, the module's up-to-date check runs first.
  Keep this explicit cache folder outside the workspace, for example `~/.m2/polyglot-build-cache`.

### Optional artifact output cache

The output cache preserves the fork's Gradle-inspired content-addressed storage and its
`m3.polyglot.buildCache` / `--build-cache` options. Only fully declared ordinary-tool tasks with
separate input/output paths and verified prerequisites qualify by default. Explicit provider reuse
can additionally qualify M3 tasks under the contract below. CodeQL, OpenRewrite, in-place tasks
and unverified dependents keep executing normally.

The module database and output cache have separate identities. A module receipt is bound to the
canonical workspace directory. An output-cache lookup uses a relocatable identity covering the
resolved executable bytes, arguments, inherited environment, OS/JVM and engine identity, local
Maven configuration, declared input bytes, output declarations and verified prerequisite
generations. Old weak cache keys cannot authorize new module success. A different tool,
environment or prerequisite generation produces a miss. Enabling output caching additionally
declares that the task's outputs can be relocated; a tool that embeds its absolute working directory
in its output is not eligible without an appropriate task-specific relocation contract.

On a hit, the original artifact store verifies the cached file sizes and SHA-256 digests and replaces
only the declared outputs (`FROM-CACHE`). A declared output folder is replaced as a whole, including
empty directories. Before every restore attempt, the same module lifetime lease and durable
transitive invalidation used for execution revoke the old task and dependent receipts. A failed or
partial restore leaves those old receipts invalid. With incremental reuse enabled, the runner checks
the current input/context identity and actual output bytes after restoration before recording fresh
root-bound module evidence. A cache-only run also revokes stale module receipts.

After successful execution with unchanged inputs, outputs are stored (`CACHED`).
`entries/xx/<key>.tsv` lists output folders and files; `blobs/xx/<sha256>` stores each file body once.
Malformed or out-of-scope entries and blobs whose contents no longer match their hashes are misses.
Outputs containing links or special files, and entries over 1 GiB, are not stored (`NOT-CACHED`).
There is no automatic eviction. No remote cache service or automatic toolchain download is implied.

```sh
mvn io.synexia:m3-polyglot-maven-plugin:0.1.0-SNAPSHOT:run \
    -Dm3.polyglot.incremental=true \
    -Dm3.polyglot.buildCache=/work/polyglot-build-cache
```

### Explicit provider reuse

The public `M3ToolProvider` SPI adds a default `reuseInputs(...)` method returning an empty
`Optional`. Existing implementations and all old runner overloads keep their execution behavior.
`M3ToolProviders.plan(task, workspace, includeReuse)` resolves one provider for its command and
optional `M3ToolReuseInputs` assertion. Providers remain trusted build extensions: a declaration
must include their complete input closure, including runtime dependencies and configuration.

With `--provider-reuse` or `m3.polyglot.providerReuse=true`, the original runner hashes declared
task inputs plus the provider implementation and additional files/directory trees. It binds the
contract version, cleanup policy, arguments, environment, selected toolchain and prerequisite
generations. Reuse requires exact input and output contents. After execution or restoration it
resolves the provider again and verifies the command and complete proof again. A changing command,
missing proof or changed input cannot publish a reusable generation. Timestamps never grant reuse.
An unavailable optional input identity falls back to execution without owned-output cleanup.
An unverifiable owned output tree is a miss; restoration or recompilation replaces it only after
revoking the old receipt. Existing declared-path boundary refusals remain errors.

The initial JDK provider qualifies a restricted invocation of the selected JDK's actual `javac`:

- Explicit `-proc:none`, `-implicit:none`, `-Xprefer:source`, `-encoding UTF-8`,
  `-classpath` and `-sourcepath`. The source preference is required because javac's default can
  choose source or class dependencies by modification time despite identical content hashes.
- Source files and directory-only classpath/sourcepath entries covered by declared input roots.
- One `-d` directory exactly equal to the sole declared output, separate from all inputs.
- Supported ordinary compiler flags only. Argument files, JAR classpaths, annotation processors,
  compiler plugins, module compilation, wildcard paths and unknown flags remain ordinary execution.
- The selected JDK's complete `bin`, `lib`, `conf` and `release` contents, plus provider implementation
  bytes, must be readable without symlinks or special files. Injected JVM/compiler/loader options
  decline qualification. Other installed layouts continue to compile normally.

The first contract is **local to the exact workspace**. An unchanged build reports `UP-TO-DATE`;
an explicit cache can restore deleted or altered outputs there and reports `FROM-CACHE`. A different
checkout compiles again. Local-only provider generations never authorize portable cache hits in
dependent tasks. Providers may separately assert relocatability after their own qualification.

Before an eligible compiler really runs, the runner revokes previous task/dependent receipts and
clears only the provider's declared owned output directories. This removes obsolete class files
after source deletion or rename. A failed compile cannot revive earlier successful state. Output
cleanup is part of this explicit opt-in; do not declare a directory containing unrelated files.
The existing module store, graph, artifact cache and locks remain the only execution owners.

See `examples/provider-reuse/m3-build.tsv` for a runnable Java manifest. After building this plugin,
run from this module's directory with a qualified full JDK:

```sh
java -cp target/m3-polyglot-maven-plugin-0.1.0-SNAPSHOT.jar \
  io.synexia.maven.polyglot.PolyglotCli \
  run examples/provider-reuse examples/provider-reuse/m3-build.tsv compile \
  --incremental --provider-reuse --build-cache /work/polyglot-build-cache
```

The example writes generated `.m3/` and `classes/` directories; exclude them from version control.
Run it twice to observe verified reuse. Removing the example's `classes` directory exercises
same-workspace restoration. Provider reuse is independent of CodeQL/recipe analysis and grants
no semantic equivalence claim for arbitrary languages. LLVM, ECJ and other providers keep running
until they supply and qualify their own complete contracts.

### Persistent module database

**HSQLDB portable JDBC option.** The same module-local sealed receipt image
can now be stored through HSQLDB 2.7.4, selected with
`-Dm3.polyglot.incrementalState=hsqldb`. Its `.properties`, `.script`,
`.log`, `.data`, `.backup`, and lock/recovery files remain inside `.m3`;
all sidecars are excluded from task-input fingerprints and symlink traversal
is refused. `hsqldb.write_delay=false` plus `SET FILES WRITE DELAY FALSE`
requires the transaction log to sync on each commit, and `shutdown=true`
closes a file database after its last connection. Read-side connections
add `ifexists=true` to reject a missing/corrupt catalog rather than create
an apparently new database, while the first write may create the catalog.
The local JDBC connection uses the documented default `SA`/empty-password
credentials, never external or network credentials. Strict log replay refuses
incomplete recovered statements rather than silently accepting them.
The default plugin does not bundle this JDBC driver. To execute the real
driver corruption, crash, reboot and rollback-independent state checks:

```sh
mvn -f tools/m3-polyglot-maven-plugin/pom.xml -Pm3-hsqldb verify
```

This profile adds `org.hsqldb:hsqldb:2.7.4` with test scope and runs a
require-driver contract. The existing `-Pm3-portable-engines` profile also
includes HSQLDB and requires all four optional key/value database engines
alongside this fifth JDBC database contract. Without either profile, the
offline test confirms the explicit missing-driver behavior and path
constraints, then reports NOT_RUN for real HSQLDB persistence.



By default, each module owns one **`.m3/module.m3db`** file. This ZIP contains the
**original M3IndexDB** content-addressed blob/ref format with a versioned successful-task artifact.
The plugin includes the exact eight-file Apache-2.0 implementation from a pinned public M3JDK21
revision, with the original package, license and notice. Consumers need no separate database JAR
for this default. See `src/main/resources/META-INF/M3INDEXDB-PROVENANCE.tsv` for the source seal.

| Backend | Selection | Persistent storage and requirements |
| --- | --- | --- |
| Embedded original M3IndexDB | `embedded` (default) | One `.m3/module.m3db` archive; implementation is included |
| Sealed file | `file` | Preserves `.m3/module-state-v1.bin` and atomic SHA-256-sealed publication; the file holds the same IndexStore image as `embedded`, so an image written before that change starts cold once |
| Runtime M3DB | `m3db` or `native` | Preserves `.m3/maven-build-db/`, an IndexStore directory written by the runtime's own engine: current M3JDK `jdk.m3.db.M3DB` first, legacy `jdk.m3.indexdb.M3IndexDB` next (named module or exported `java.base` package), else reflective `MIndexDB.open`, `findArtifact` and `putArtifact` on the plugin classpath; never the library fallback |
| Legacy configuration alias | `legacy` | Uses embedded M3IndexDB; old per-task stamps never authorize a skip and the first upgraded build establishes new evidence |
| SQLite JDBC | `sqlite` | Preserves `.m3/module-state.sqlite` and local transaction sidecars; requires an explicit `org.sqlite.JDBC` runtime dependency |
| H2 JDBC | `h2` | Preserves `.m3/module-state.mv.db` and H2 sidecars; requires an explicit `org.h2.Driver` runtime dependency |
| HSQLDB JDBC | `hsqldb` | Uses `.m3/module-state-hsqldb.*` local files, transaction log and `shutdown=true`; requires explicit `org.hsqldb.jdbc.JDBCDriver` (2.7.4) with write delay disabled and strict log replay |
| External portable storage | `ext-*` | Preserves the public `M3ModuleDbBackendProvider` SPI; the selected trusted provider must be installed and independently qualified |
| RocksDB JNI (optional) | `ext-rocksdb-v1` | `.m3/module-state-ext-rocksdb-v1/` with native RocksDB LSM/WAL; explicitly install `org.rocksdb:rocksdbjni`; sync-WAL put |
| MapDB (optional) | `ext-mapdb-v1` | `.m3/module-state-ext-mapdb-v1.db` with transactional MapDB file store; explicitly install `org.mapdb:mapdb`; `DB.commit()` |
| LMDB (optional) | `ext-lmdb-v1` | `.m3/module-state-ext-lmdb-v1/` with LmdbJava native mapped environment; explicitly install `org.lmdbjava:lmdbjava`; read/write transactions |
| LevelDB (pure Java, optional) | `ext-leveldb-v1` | `.m3/module-state-ext-leveldb-v1/` with Iq80 LevelDB's Java LSM/WAL engine; explicitly install `org.iq80.leveldb:leveldb:0.12`; synchronous writes |
| Apache Derby (pure Java, optional) | `ext-derby-v1` | `.m3/module-state-ext-derby-v1/` with embedded JDBC transaction log and one bounded BLOB; install **both** `org.apache.derby:derby:10.16.1.1` and `org.apache.derby:derbytools:10.16.1.1`; releases 10.17+ require Java 21 |

The optional donor engines are *real driver adapters*, not only conceptual
donors. The five optional KV/SQL choices cover a native LSM implementation
(RocksDB), a transactional Java mapped-file store (MapDB), native memory-mapped
MVCC (LMDB), a pure-Java LevelDB LSM store, and a pure-Java transactional
embedded SQL database (Apache Derby 10.16). They use the original
`M3ModuleDbBackendProvider` with a `ServiceLoader` registration, and keep
the M3 receipt image format, hashes, module generation and exclusive Maven
module lease unchanged. RocksDB writes the entire sealed
snapshot with synchronous WAL durability; MapDB explicitly enables WAL and
commits its stored `byte[]` value; LMDB copies read buffers before releasing a
read-only transaction and commits a native write transaction. Neither source
code nor native libraries from these donors are embedded in the default plugin.

**Driver installation is explicit.** For a consuming Maven plugin declaration,
add a selected database driver as a plugin dependency; for example:

```xml
<plugin>
  <groupId>io.synexia</groupId>
  <artifactId>m3-polyglot-maven-plugin</artifactId>
  <version>0.1.0-SNAPSHOT</version>
  <dependencies>
    <dependency>
      <groupId>org.rocksdb</groupId>
      <artifactId>rocksdbjni</artifactId>
      <version>11.8.1</version>
    </dependency>
  </dependencies>
</plugin>
```

Then explicitly select
`-Dm3.polyglot.incrementalState=ext-rocksdb-v1`. The separate standard Maven
lifecycle extension accepts `-Dm3.lifecycle.backend=ext-rocksdb-v1`, but in
that case the selected provider **and its runtime dependencies must be visible
to the core extension's own classloader**, not just a different plugin realm.
There is no cross-realm silent fallback. To test actual drivers
without changing the plugin's production dependency graph, run:

```sh
mvn -f tools/m3-polyglot-maven-plugin/pom.xml -Pm3-portable-engines verify
```

That profile adds test-scope RocksDB JNI 11.8.1, MapDB 3.1.0, LmdbJava
0.9.3, Iq80 LevelDB 0.12 and Derby 10.16.1.1 (the Derby engine and
derbytools driver). It requires the actual engines and persistence/restart/
revocation/backend-switch contracts to pass. The LMDB adapter targets the actual **LmdbJava 0.9.3** API:
`Env.Builder.open(File, EnvFlags...)`, `Env.openDbi(String, DbiFlags...)`,
and `Dbi.put(Txn, key, value, PutFlags...)`. The adapter selects the public
`ByteArrayProxy.PROXY_BA` through `Env.create(BufferProxy)`, rather than the
default direct-buffer proxy that reflects into JDK-internal buffers on Java 21.
The same named database, key, image bytes and synchronous transaction flags are
retained. These methods differ from the unreleased LmdbJava 1.0 builder API,
so a different runtime fails compatibility
preflight instead of silently opening an unexpected layout. MapDB and LMDB
also **open existing collections without create flags on reads**; only an
explicit write may create the store. All four donor adapters preflight their
required public method signatures before the M3 module-state generation is
opened, so incompatible runtime JARs are refused rather than admitted. Without the profile, the default JDK-only contract checks
registration and path safety, then reports `NOT_RUN` for unavailable native
runtimes. A module must never silently substitute another backend. Driver
compatibility and native crash-recovery qualification are separate from
Java source compilation.



**Derby Java 17 admission.** Choose `ext-derby-v1` and install both the Derby
10.16.1.1 engine and `derbytools` as dependencies in the *same Maven plugin
realm*. The Java 21-only Derby 10.17 line is intentionally not selected.
Reads never create a missing database. Writes replace the original sealed
receipt inside a single SQL transaction; the bounded `BLOB(32M)` prevents
oversized values and Derby's `shutdown=true` operation releases the embedded
database lock between independent Maven JVMs. Optional qualification:

```sh
mvn -f tools/m3-polyglot-maven-plugin/pom.xml -Pm3-derby verify
```

Derby also has a **process-global error log** which defaults to `derby.log`
outside the per-module database directory. Operators should explicitly route
it with `-Dderby.stream.error.field=java.lang.System.err` before the engine
boots (or configure `derby.stream.error.file` to a controlled local path).
The adapter does not silently change a JVM-wide property, including when
multiple modules build concurrently. Such diagnostic logging is distinct
from the module's transactional database files. Do not claim fully isolated
side-effect-free operation without this configuration.

For the recognized **native M3IndexDB blob/ref directory layout**, the `m3db` backend now
performs bounded, conservative mark-and-sweep compaction under the existing
module-wide lease. Replacing a successful-build artifact may leave the old
content-addressed blob unreachable; maintenance inventories *all* refs, verifies
that their artifact names, digests, sizes and live blob SHA-256 values agree,
and deletes only unreachable blobs. The pre-publish pass also reclaims orphaned
blobs from a previous interrupted update, before evaluating the native store
size budget. The post-publish pass runs only after independent artifact readback
confirms the new state. No deletion occurs if a ref is corrupt, a symbolic link
is encountered, or a future/unrecognized native layout is detected. This
does **not** implement compaction for an unknown platform/donor storage format,
nor does it change the pinned original M3IndexDB engine. If a filesystem does
not durably persist a directory deletion, an orphan may reappear after power
loss but the live reference remains intact. The isolated JDK17 test checks
orphan reclamation, several live refs, idempotence, corruption refusal and
12 consecutive real library-backed native updates.

**Scalable M3 array-lane index.** Module receipts now grow from 16 logical
slots to a hard ceiling of 65,536 entries (previously 256), all stored as
sorted parallel arrays rather than retained per-entry node/entry objects.
Updates of already-sorted task batches use a linear merge analogous to an
LSM sorted-run merge; a task's successful replacement wins over its previous
receipt. Revocation of large dependency sets and namespace prefixes uses a
single in-place compaction pass instead of one array shift per key. The
published binary receipt schema, seal, generation, existing `record` behavior,
and all backend-specific persistence APIs are unchanged. Near the hard
capacity boundary, a primitive-mask min-head sweep preserves the original
deterministic sequential eviction semantics without the old quadratic array
shifting. The 32-MiB sealed-image budget independently guards large payloads.
Tests cover 4,096 simultaneously retained tasks, the 65,536-entry limit,
immediate/transactional writes, restart persistence and a deterministic
`TreeMap` oracle (test-only).

**Packed SHA-256 lanes.** The committed and staged digest columns now retain
exactly 32 bytes per input/output receipt in contiguous primitive `byte[]`
storage, matching M3JDK21 `BuildState`'s array-backed SHA lanes. Only sorted
task identities remain `String[]` fields. The original lowercase 64-character
SHA strings are projected at the `ModuleStateDb.lookup`/`ModuleStateView` API
boundary; no per-receipt digest String objects or entry nodes are retained.
Bounded array shifts, sorted-run merges, prefix/bulk revocations and receipt
serialization move 32-byte slices directly. Incremental cache-hit admission
also compares caller-supplied lower-case SHA-256 text **against packed bytes**
without first projecting two temporary hash Strings; `lookup()` remains
unchanged for public consumers. The sealed **v2** receipt format
remains byte-for-byte unchanged, including the original SHA-256 integrity seal,
and all backend choices continue to consume the same image. A test-only
deterministic model with distinct hashes, a structural primitive-array gate,
and a manually produced v2 envelope guard against layout/format regressions.

One owner holds the module state: `M3DbModuleStore` keeps the receipt codec, lease, generation marker and
revocation; every backend is an implementation of the one `ModuleStateBackend` interface. The built-in
backends store through the one storage layer `IndexStore` (M3IndexDB: the platform form on M3jdk21, the
library form otherwise); JDBC and `ext-*` are explicit external engines verified by read-back.
`ModuleStateView` reads the active backend's receipts without publishing, revoking or rotating state, for
`tools/project-db`.

Explicit native, JDBC and SPI selections fail when their required implementation is unavailable.
They never silently fall back to another backend. Switching backends establishes a new generation so that returning
to an older image cannot revive a success predating intervening work or a failed attempt.

All backends share the same verified runner and the same module lifetime lock:

| Reuse condition | Evidence checked before skipping |
| --- | --- |
| Same module | Canonical module directory identity |
| Same task and prerequisites | Tool, arguments, working directory, output declarations and successful dependency generations, including aggregation targets |
| Same inputs | Sorted, separately framed file digests, paths, sizes and kinds; directory identity includes additions, deletions and empty directories |
| Same execution context | Resolved executable bytes/path, full inherited process environment digest, OS/JVM properties and plugin/database implementation identity |
| Same local Maven configuration | Module and ancestor POMs and manifests, plus `.mvn/maven.config`, `jvm.config`, `extensions.xml` and `toolchains.xml` |
| Valid outputs | Exact file and directory digests, including missing, added or modified output files |

Environment values are hashed in memory. Reusable task receipts contain identities and digests,
not the environment values or source/output payloads. A relocated module, incompatible schema
or corrupt state starts with a miss. Older `.m3/polyglot-stamps/*.sha256` files and weaker state
schemas are not accepted as successful evidence. Existing v1 images from the file/native/JDBC/SPI
backends start cold under the root-bound schema-2 receipt protocol; the first successful upgraded
build records fresh evidence in the selected backend. No old success is translated into a new one.

Before launching a task, the runner durably revokes its earlier success and its transitive
dependents. The reverse dependency graph is prepared **once** in M3 compact
compressed-sparse-row (CSR) arrays, rather than rediscovering every edge before
each tool invocation. A successful task stages its verified input/output receipt
in compact parallel arrays. The module publishes **one sealed database image
after the complete selected DAG succeeds**, instead of rewriting it once per
task. A later task failure discards uncommitted staged successes; affected old
receipts were already durably revoked before execution. The separate public
`ModuleStateDb.record` method keeps its immediate-commit behavior for ordinary
Maven lifecycle and project database clients. This borrows RocksDB-style batched
writes while retaining the original M3DB authority, no extra backend or format.

Failed, interrupted, timed-out and explicit nonincremental executions cannot leave
an earlier success reusable. Inputs and context are checked again after successful execution.
If they changed while the tool ran, the command is reported `UNCACHED` and later runs execute
it again. Independent unchanged tasks retain their records.

The stable `.m3/module-state.run.lock` covers validation, execution and publication across all backend
choices. A second process using the same module is refused with an explicit `already in use`
error; separate modules have independent locks. `.m3/module.m3db.state` coordinates backend and
session generations. Interrupted sessions cannot revive an old backend image. File publication
forces a temporary image before atomic replacement; a filesystem without atomic replacement
cannot publish reusable state. Coordination files are not additional task databases. Dry runs
create no state. A nonincremental real run can create coordination files and revoke earlier
state. All state and coordination paths are reserved from declared task outputs.

**Declaration contract.** Use reuse for deterministic tasks whose relevant file inputs and
outputs are completely declared. Declare dependency JARs, compiler libraries, native headers,
external settings, processors, parent POMs outside the directory ancestry, lock files and other
tool resources used by the command. The database does not infer hidden dependencies, network
state, time/randomness or non-file effects. In-place input/output tasks, overlapping output owners, an input declaration
for the whole `.m3` directory, database-owned paths below `.m3` (including
the smart builder's `.m3/maven/mindexdb` analysis store, its `.m3/maven`
parent and its `mindexdb.lock`), any
`.m3-watch` checkpoint path (including nested reactor modules), and unknown
provider dependencies remain uncached. The original command still executes
for such an input, but cannot publish an incremental success receipt.
Outputs overlapping database-owned paths or watcher checkpoints are refused
before execution. Broad directory inputs are checked for nested state owners
before cache admission; any such tree always executes through the original
tool instead of repeatedly hashing changing nested receipts. Ordinary user
files such as `.m3/user-config.json` stay readable, writable and cacheable
for compatibility. Inputs must remain stable while
the original tool runs.

A packaged Maven plugin/JDK M3 engine has one stable class realm per module run.
For packaged JAR-backed engines, the scanner now captures the **exact digest
update transcript** of the loaded engine once and replays that byte sequence
for every task fingerprint. It does not replace the engine source hash with a
different digest, so **existing local and relocatable cache keys stay bit-for-bit
identical**. Engine implementations loaded from mutable class directories
(typical of IDE/source builds) retain the original full rehash on each pass.
Task inputs and outputs are still fully rehashed independently; no filesystem
timestamp is allowed to authorize a runner cache hit.

When incremental module state and a portable build cache are both enabled, the
runner now derives their two different input keys from **one freshly observed
declared input-tree digest** before execution and from another fresh observation
after execution. This removes a redundant content traversal without changing
either existing key, the persisted per-module M3DB format, the dependency
generation checks or the output verification path. Missing files and same-time
byte edits still invalidate reuse; no watcher timestamp or old M3DB digest is
accepted as a cross-process proof of unchanged content. A later authenticated
M3File generation bridge is required to avoid all fresh-process content hashing.

The verified task runner still reads declared file contents; saved work is the tool's
compilation or generation. The existing file/native compatibility API retains its guarded
POSIX metadata digest reuse, while that metadata alone cannot authorize a runner cache hit.
Module-state backends record receipts, so missing outputs require execution unless the separately
enabled artifact output cache first restores verified bytes. M3File/M3AST ownership and the watcher's
conservative clean-build fallback remain intact.

After building and installing the plugin, a fully declared ordinary-tool graph can run directly:

```sh
mvn -f tools/m3-polyglot-maven-plugin/pom.xml install
# In the consuming module, using its m3-build.tsv target named all:
mvn io.synexia:m3-polyglot-maven-plugin:0.1.0-SNAPSHOT:run \
    -Dm3.polyglot.incremental=true
# Repeat in a later process: verified unchanged tasks report UP-TO-DATE.
```

To select preserved file storage, add `-Dm3.polyglot.incrementalState=file`.
Use `m3db` or `native` only on M3jdk21 or with the MIndexDB runtime present in the plugin realm.
Current M3JDK places `jdk.m3.db.M3DB` in `java.base`. When the package is concealed,
launch Maven with `--add-exports=java.base/jdk.m3.db=ALL-UNNAMED` in `.mvn/jvm.config`
or `MAVEN_OPTS`; the legacy package uses `jdk.m3.indexdb` in that option instead.
See [Reaching the owner](../../docs/M3-MODULE-DB.md#reaching-the-owner) for the binding order.

For a Maven 4 single-module root, also use
`-Dmaven.reactor.outputRepository=target/project-local-repo` to keep Maven's generated
project output repository under the build directory, outside the module's input tree.
Newly initialized generated source inputs may need an initial build to settle before
unchanged later builds can reuse the persisted compiler state.

The phase-binding command in the next section additionally requires the smart core extension,
the installed plugin and phase-named manifest targets. The shipped provider example is a
reviewable CodeQL/OpenRewrite plan; its providers deliberately do not demonstrate cache hits.

To adopt this in a consuming POM, run the OpenRewrite recipe `io.synexia.maven.recipe.EnableM3ModuleDb`
(`META-INF/rewrite/m3-module-db.yml`, carried from #144; see `docs/M3-MODULE-DB.md`). It adds
`m3.polyglot.incremental=true` and `m3.polyglot.incrementalState=embedded` and keeps any value the
POM already sets.

The module lease writes `.m3/.gitignore` (one line, `*`) when it creates `.m3`, so a consuming project
commits none of `.m3/module.m3db`, its lock and marker, `.m3/module-state-v1.bin`, `.m3/module-state-*`,
`.m3/module-state.*` or `.m3/maven-build-db/` even without its own ignore entries. An existing
`.m3/.gitignore` is kept as it is.
Removing cached state after all builds have stopped forces fresh execution. Never remove or
replace the lock while a process owns the module.

### Optional JDBC and portable storage providers

The `sqlite`, `h2` and `ext-*` selections keep the same content verification, success revocation,
backend generation and module lease as the embedded/file/native choices. They store the common
sealed module image; storage selection does not grant a task or lifecycle goal permission to skip.
No JDBC driver or third-party storage engine is bundled or fetched automatically.

```sh
# With org.sqlite.JDBC explicitly installed in the plugin runtime:
mvn io.synexia:m3-polyglot-maven-plugin:0.1.0-SNAPSHOT:run \
    -Dm3.polyglot.incremental=true -Dm3.polyglot.incrementalState=sqlite
# With org.h2.Driver explicitly installed in the plugin runtime:
mvn io.synexia:m3-polyglot-maven-plugin:0.1.0-SNAPSHOT:run \
    -Dm3.polyglot.incremental=true -Dm3.polyglot.incrementalState=h2
# The existing phase binding also accepts either choice:
mvn -Dm3.polyglot.lifecycle=true -Dm3.polyglot.incremental=true \
    -Dm3.polyglot.incrementalState=sqlite verify
```

The CLI accepts `--incremental --state-backend sqlite`, `h2`, or a registered name such as
`ext-storage-v1`. External provider IDs follow `ext-[a-z0-9][a-z0-9-]{0,47}` and retain the
public `id`, `read(Path)` and `write(Path, byte[])` methods. Register them through
`META-INF/services/io.synexia.maven.polyglot.M3ModuleDbBackendProvider`. Providers are trusted,
module-local persistence implementations; the caller owns cache eligibility and the whole-run lock.

SQLite uses its rollback journal; H2 retains its own file/lock naming. Driver availability and
real-engine interoperability require separate qualification. The JDK-only contract suite verifies
selection/refusal, common module coordination and the store contracts without claiming a missing
SQL engine executed. See [portable database contract](docs/M3_PORTABLE_DATABASES.md) for the
preserved provider boundary, cold migration, donor references and remaining runtime limits.

### Ordinary Maven lifecycle reuse

The existing [smart Maven core extension](../m3-smart-builder/extension/README.md) also
provides a separate opt-in strategy for standard Java lifecycle work. Load that extension
as described in its README, then use:

```sh
mvn -Dm3.lifecycle.incremental=true verify
```

This strategy shares the module database facade and backend selections with the polyglot
runner. `-Dm3.lifecycle.backend=embedded` is the default; `file`, `m3db`, `native`, `sqlite`,
`h2`, registered `ext-*` providers and the `legacy` compatibility alias are also supported. `-Dm3.lifecycle.inputs=path1,path2` adds
file or directory inputs outside the normal model, using absolute or module-relative paths.
Extra declarations add evidence for supported goals; they do not enable reuse for arbitrary
plugin code. Native lifecycle reuse requires MIndexDB and its runtime/native dependencies
in the core extension's runtime realm. JDBC drivers and SPI providers used by lifecycle goals
likewise require an explicit runtime classpath; see the extension README for its setup.

| Standard plugin | Versions admitted for reuse | Goals |
| --- | --- | --- |
| Maven Resources Plugin | 3.3.1 | `resources`, `testResources` |
| Maven Compiler Plugin | 3.13.0, 3.14.1 | `compile`, `testCompile` |
| Maven JAR Plugin | 3.4.1, 3.4.2 | `jar` |

Supported lifecycle results are checked against the effective Maven model and configuration,
resolved dependencies, plugin implementation, runtime, project inputs and goal outputs.
Test execution, installation and deployment still run through Maven. Unsupported plugin
versions, custom or forked work, annotation processors and other unqualified configurations
also retain the original execution path. The extension restores the Maven project bookkeeping
needed after an admitted hit, including the main JAR artifact where applicable. It never
restores missing artifacts from a remote store.

This option applies to ordinary Maven lifecycle goals without requiring an `m3-build.tsv`.
The `m3.polyglot.incremental` option separately controls declared external-tool tasks, while
`m3.polyglot.lifecycle` binds phase-named manifest targets as described next.

### Any language through Maven's own phases

With the Maven fork's core extension (`io.synexia:smart-maven-extension`, built into the fork's distribution,
or loaded with `-Dmaven.ext.class.path`), `-Dm3.polyglot.lifecycle=true` binds this goal into every project that
has an `m3-build.tsv`: a target named `validate`, `compile`, `test`, `package` or `verify` runs in that phase as
execution `polyglot-<phase>`. `mvn verify` then builds a reactor that mixes Java modules with modules built by
their own tools (Python, Make, Cargo, Go, CodeQL tasks, ...), and a failing native task fails the build. The
property stays explicit because a nested Maven task would otherwise bind again. A project that declares this
plugin itself keeps its own bindings.

```sh
mvn -Dm3.polyglot.lifecycle=true -Dm3.polyglot.incremental=true verify
```

Add `-Dm3.polyglot.extendedLifecycle=true` alongside `-Dm3.polyglot.lifecycle=true`
to also bind declared `initialize`, `generate-sources`, `generate-resources` and
`process-classes` tasks. The extra switch alone leaves the extension inactive.
The extended order is `validate`, `initialize`, `generate-sources`,
`generate-resources`, `compile`, `process-classes`, `test`, `package`, `verify`.
Maven still controls how far the build proceeds. Neither mode adds implicit
`clean`, `install` or `deploy` bindings. Task prerequisites still run through
the normal task runner and may repeat across phases without incremental reuse.

### Mavenizer: migrate a folder built by other tools

`m3-polyglot:mavenize` needs no Maven project. It scans the folder (and sub-folders, four levels deep; build
outputs, dependencies and hidden folders such as `node_modules`, `target`, `build`, `.git` are skipped) for the
build descriptors also known to the fork's external-build service, and writes per project folder a `pom.xml`
(packaging `pom`, its sub-projects as modules) and an `m3-build.tsv` whose targets `validate`, `compile`, `test`
and `package` run the native commands:

| Descriptor | Steps |
| --- | --- |
| `package.json` (npm, or pnpm / yarn / bun by lock file) | install (`npm ci` with a lock file); `run build` and `test` when the scripts define them (not npm's placeholder test) |
| `Cargo.toml` | `cargo build`; `cargo test --no-fail-fast` with surefire reports (below); `cargo build --release` and, for a `[package]`, `cargo package` (a `.crate` in `target/package`); `--locked` on every step when `Cargo.lock` exists |
| `go.mod` | `go build ./...`, `go test ./...` |
| `Makefile` / `GNUmakefile` | `make`, `make test` when a `test:` target exists |
| `CMakeLists.txt` | configure into `build/cmake` with `compile_commands.json`, build and `ctest` in the `Debug` configuration, CTest JUnit XML into `target/ctest`, normalised into `target/surefire-reports`; a `.clangd` pointer (below) |
| `meson.build` | `meson setup/compile/test` in `build/meson` |
| `pyproject.toml` / `setup.py` / `setup.cfg` | `compileall`; `pytest` when configured, else `unittest` over `tests/` |
| `.sln` / `.slnx` / `.csproj` / `.fsproj` / `.vbproj` | `dotnet restore` (`--locked-mode` next to `packages.lock.json`), `dotnet build`, `dotnet test` with TRX results turned into surefire reports, `dotnet pack` into `target/nuget` (see [.NET](#net-test-reports-and-nuget-packages)) |
| Gradle build or settings file | `assemble`, `test` (with `gradlew` when the wrapper is there) |
| Bazel `MODULE.bazel` / `WORKSPACE` | `bazel build //...`, `bazel test //...` |
| `Package.swift` | `swift build`, `swift test` |
| `rebar.config` (Erlide/Erlang) | `rebar3 compile`; `rebar3 eunit` only when a `test/` directory exists |
| `composer.json` (Eclipse PDT/PHP) | `composer validate --no-check-publish`; `composer exec phpunit` only for a present `phpunit.xml` / `.dist` |
| `build.xml` | `ant`, `ant test` when a `test` target exists |

For Erlide and PDT, Mavenizer emits an opt-in native tool plan only. Rebar3 may fetch its declared dependencies during an explicit original Rebar3 compile; Composer validation does not install packages, and PHPUnit execution assumes existing installed dependencies. Mavenizer does not download or compile anything on detection, does not rewrite original `rebar.config`/`composer.json`, and does not infer arbitrary scripts or PHP compilation from file extensions. The existing m2e polyglot tool registry already recognizes `rebar3` and `composer` and yields to an installed Erlide/PDT language service.

Test reports. CTest writes its JUnit XML itself (`--output-junit`, CMake 3.21+) to `target/ctest/ctest-junit.xml`,
and the `ctest-test` task runs it through `@m3:surefire:interpreter:junit`, which converts the file into
`target/surefire-reports/TEST-ctest.xml`: CTest names its suite "(empty)", writes a disabled test with no `skipped`
element (surefire readers would count it as passed) and a test it could not run as skipped; the report has the
suite `ctest`, the disabled test skipped and the test that could not run an error (`JUnitReport`, ported from the
native-build plugin). Cargo has no stable report format (libtest's JUnit and JSON formats need
nightly), so the `cargo-test` task uses the built-in `@m3:cargo:interpreter:rust` provider: it starts the
`libtest` format of the surefire report runner (`SurefireReportMain`, the same command as
`@m3:surefire:interpreter:libtest <reports> <tool> <argument>...`) in a JVM of the running JDK, which runs the
original `cargo test` (`CargoTestReport`), echoes its output, reads the
stable libtest lines (`test <name> ... ok|FAILED|ignored`, the `---- <name> stdout ----` failure sections, the
`test result:` line, cargo's `Running` and `Doc-tests` lines) and writes one surefire report per test binary
(`TEST-<crate>_<source>.xml`, `TEST-<crate>_doc-tests.xml`) into `target/surefire-reports`, next to cargo's own
`target/debug`. A binary that ends without a result line gets an error case when cargo names it in
`error: test failed, to rerun pass ...` or fails without naming any binary (a crash); a passing `[[test]]
harness = false` binary, which prints no libtest lines, is one passed case. Cargo's exit status is kept:
failing tests fail the build after their reports are written. The report writer (`SurefireXmlWriter`,
`TestSuiteReport`) is the native-build plugin's, ported here so both use one copy; it is the only surefire writer
of this plugin, for cargo test and TRX alike, and replaces each report file in one move.

clangd and CDT. A mavenized CMake folder also gets a `.clangd` file (`CompileFlags: CompilationDatabase:
build/cmake`), so clangd, and CDT's LSP editor (cdt-lsp, which reads and writes the same key), find the compile
database without a copy at the root. CMake writes `compile_commands.json` only with Makefile and Ninja generators:
set `CMAKE_GENERATOR=Ninja` where the default is Visual Studio. An existing `.clangd` is kept. CMake presets,
toolchains, MSVC environments and staging stay with the native-build plugin.

A folder with a hand-written `pom.xml` is a Maven project: listed as a module, never touched, not entered.
A folder with `settings.gradle` / `settings.gradle.kts` is one Gradle build and is not entered either: its
included projects, `buildSrc` and any build below it (test fixtures, samples with their own settings) are run by
that build, once, with its own wrapper. Eclipse buildship, mavenized per sub-folder, ran Gradle for 25 modules,
mixed the wrapper with the `gradle` on `PATH` and made `buildSrc` and its test fixtures reactor modules.
Existing files are never overwritten; a run over an already mavenized tree reports `KEEP` lines, writes files for
new sub-projects and names them `MISSING-MODULE` where the kept parent pom does not list them yet.
`-Dm3.polyglot.dryRun=true` prints `PLAN` lines and writes nothing. Bare tool names in a manifest are looked up
in the task's folder (wrappers) and on `PATH`, on Windows with the `PATHEXT` extensions (`npm.cmd`,
`gradle.bat`). Generated manifests declare no inputs, so incremental mode never skips their tasks until inputs are
added; a task without declared inputs always runs.

```sh
mvn io.synexia:m3-polyglot-maven-plugin:0.1.0-SNAPSHOT:mavenize -Dm3.polyglot.mavenize.groupId=org.example

# Using the M3 Maven fork with its explicit core extension:
mvn -Dm3.polyglot.lifecycle=true verify

# Using stock Maven 3.9+ / Maven 4 with the installed polyglot plugin:
mvn -Pm3-polyglot verify
```

Mavenizer's generated per-language POMs now include a dormant `m3-polyglot`
profile with `run` executions bound to the native `validate`, `compile`,
`test` and `package` targets present in that folder's `m3-build.tsv`.
The profile is **not** active by default. Stock Maven can execute those
installed native tools through its original reactor without loading the
fork's separate core extension. Pure aggregators have no native executions,
and existing hand-written POMs remain untouched. Install/pin the plugin
before activating the profile. Choose either the profile or the fork's
explicit extension property for a particular build, not both.

For a new POM in a detected native project, add
`-Dm3.polyglot.mavenize.extendedLifecycle=true` to the `mavenize` goal to
generate the same extended phase selection, including `verify`. If a module
already has an `m3-build.tsv`, this mode reads its declared targets. Otherwise
it binds the phase targets of the detected steps. This option neither creates
extra commands nor overwrites existing POMs or manifests. Use
`-Dm3.polyglot.dryRun=true` to preview the file decisions, then activate
the generated profile separately with `-Pm3-polyglot`.

`src/it/test_mavenize.sh` proves it on a repository of a Node app, a Go module, a Python package, a Make project
and a Rust crate, built and tested by their own tools through one `mvn verify`.

Build with Maven 3.9+ (or a compatible Maven 4 fork) on JDK 17+:

```sh
mvn -f tools/m3-polyglot-maven-plugin/pom.xml verify
mvn -f tools/m3-polyglot-maven-plugin/pom.xml install
```

Then from a project containing `m3-build.tsv`:

```sh
mvn io.synexia:m3-polyglot-maven-plugin:0.1.0-SNAPSHOT:plan
mvn io.synexia:m3-polyglot-maven-plugin:0.1.0-SNAPSHOT:run
```

Without Maven, validate the Java graph/quality planner with:

```sh
sh tools/m3-polyglot-maven-plugin/scripts/verify.sh
```

### Portable Java CLI for Gradle and other build hosts

The plugin artifact also exposes the original no-Maven-runtime entry point
`io.synexia.maven.polyglot.PolyglotCli`. Its four-argument form remains supported;
the new explicit options are accepted in any order:

```sh
java -cp /verified/m3-polyglot-maven-plugin.jar \
  io.synexia.maven.polyglot.PolyglotCli \
  plan /work/project /work/project/m3-build.tsv all

java -cp /verified/m3-polyglot-maven-plugin.jar \
  io.synexia.maven.polyglot.PolyglotCli \
  run /work/project /work/project/m3-build.tsv all \
  --timeout-seconds 900 --incremental --state-backend embedded \
  --build-cache /work/polyglot-build-cache
```

`--timeout-seconds` accepts 1–43200 (default 900). `--state-backend` is available only
with `run --incremental` and accepts `embedded|legacy|file|m3db|native|sqlite|h2|ext-id`. `--incremental`,
`--build-cache <folder>`, `--provider-reuse` and `--approve-rewrite-apply` require `run`;
provider reuse additionally requires `--incremental` or `--build-cache`, and recipe mutation
still requires the separate approval flag. Unknown, duplicate or malformed options fail before
the graph executes. The external host must SHA-256-verify the selected JAR
and retain its own task/diagnostic lifecycle. The Gradle quality-bridge fork
can invoke this exact class without loading Maven Core or copying the task
engine. Output caching requires its explicit option; toolchain downloads and CodeQL execution are never implicit.

## Eclipse (m2e)

The jar carries `META-INF/m2e/lifecycle-mapping-metadata.xml`. When Eclipse m2e imports a project, the `run`
and `plan` executions go to the m2e fork's `org.eclipse.m2e.polyglot` connector, and `mavenize` is ignored. The
connector reads the execution's `manifest` and registers an LSP4E language server for each language its tools
build: rust-analyzer, gopls, clangd, typescript-language-server, pylsp, csharp-ls and sourcekit-lsp, each when it is
on `PATH` and no installed IDE already serves that language. Eclipse never runs the tools; Maven does.

### Read-only Eclipse project model: Core, JDT, CDT, RustDT/Corrosion, PyDev

`m3-polyglot:eclipse-model` is a **new, opt-in, read-only** goal. It needs no Maven project, never executes
an Eclipse builder, compiler or LSP server, and neither edits nor generates `.project`, `.classpath`, `.cproject`,
`.pydevproject` or Maven files. It produces a stable JSON `m3-eclipse-project-v1` snapshot of:

| Eclipse owner | Maven-observable original facts | Ownership boundary |
| --- | --- | --- |
| Core/Resources | project name, ordered nature IDs and builder IDs, project references and linked-resource declarations | Keeps `IProjectDescription` and builder semantics in Eclipse; does not follow linked paths |
| JDT | every `.classpath` entry's attributes, nested access rules and extra attributes | JDT resolves classpath containers, inclusion/exclusion and compiler state |
| CDT | `.cproject` configuration identifiers and names | CDT resolves language settings, toolchains and managed build configurations |
| RustDT / Corrosion | original nature IDs and `Cargo.toml` SHA-256 if present | Rust language tooling/Cargo stays authoritative; unknown nature IDs are preserved verbatim |
| PyDev | `.pydevproject` interpreter/version properties and ordered Python source paths | PyDev resolves interpreter, PYTHONPATH and source folders |

Each present recognized descriptor also gets a per-file SHA-256 digest; optional JDT/CDT/PyDev `.settings` files
are fingerprinted without attempting to override their preferences. The parser fails closed on malformed XML,
DOCTYPE/external entities, oversized descriptors and symlinked descriptor files. It never treats a nature ID as
permission to run that builder. The model is an **interoperability surface**, not an implementation of the Eclipse
Resources API, ECJ, CDT scanner discovery or PyDev's runtime.

```sh
mvn io.synexia:m3-polyglot-maven-plugin:0.1.0-SNAPSHOT:eclipse-model \
  -Dm3.polyglot.eclipse.dir=/work/existing-eclipse-project

# Portable API/CLI, without Maven, Eclipse or OSGi on the runtime classpath:
java -cp /verified/m3-polyglot-maven-plugin.jar \
  io.synexia.maven.polyglot.EclipseModelCli /work/existing-eclipse-project
```

The opt-in OpenRewrite registration recipe `io.synexia.maven.recipe.EnableEclipseModelInspection` only adds this
plugin to a consuming POM; it does not bind goals, modify IDE metadata or install toolchains. Test full m2e/PDE,
JDT, CDT and PyDev round trips independently before treating any live workspace behavior as supported.

## Universal Eclipse language descriptor facts (additive)

The existing `EclipseProjectModel` now fingerprints additional build
**authoring descriptors** for native, interpreted, JVM and Eclipse PDE
languages. It recognizes project-local `META-INF/MANIFEST.MF`,
`plugin.xml`, `fragment.xml`, `feature.xml`, `build.properties`,
`category.xml`, `*.target`, `*.product`, CMake/Make/Meson files,
Cargo lockfiles, Go module files, Swift packages, Python project metadata,
Node/TypeScript manifests, and Maven/Gradle project declarations.

The source belongs to its original language/Eclipse plugin. The Maven
model records SHA-256 hashes of bounded, explicitly selected files only,
without running parsers for foreign languages, visiting build output trees,
following symlinks or installing SDKs. Dynamic target/product documents
are limited to 128 immediate project files, and added root descriptors have
a combined 32 MiB byte budget. Pre-existing `m3-eclipse-project-v1` JSON
fields and the existing `m3EclipseModel` Gradle proxy remain compatible;
only new entries appear in `descriptorSha256` when these files exist.

These hashes are **not** a complete fingerprint of CDT effective flags,
JDT classpaths, Rust feature resolutions, PDE/Tycho p2 target contents,
annotation processors or generated outputs. Build-cache admission still
requires independent facts from the native source owners and M3File/M3DB.

## Eclipse language-plugin build owner registry (v1)

The Maven-owned `M3EclipseBuilderProvider` is an additive, read-only
`ServiceLoader` SPI for **arbitrary** Eclipse language plugins: JDT/ECJ,
CDT, RustDT/Corrosion, PyDev, DLTK, Scala, Groovy, PDE, LSP4E and vendor
builders. An Eclipse extension ID is matched exactly; registering a
project nature never means that a compatible compiler or builder is installed.

An installed Eclipse adapter advertises its `id()`, `builderIds()` and
`natureIds()` through
`META-INF/services/io.synexia.maven.polyglot.M3EclipseBuilderProvider`.
Nature-only providers (such as LSP adapters) are supported. Unknown builders
remain `providerId:null`; ambiguous builder owners and incompatible SPI
versions fail closed. Adapters may be supplied as separately pinned JARs on
the **selected engine classpath**. The built-in Maven polyglot plugin contains
no Eclipse runtime, CDT native compiler or RustDT implementation.

```sh
# Standard model output remains m3-eclipse-project-v1:
java -cp /approved/m3-polyglot-maven-plugin.jar \
  io.synexia.maven.polyglot.EclipseModelCli /project/root

# New, read-only builder-owner report (m3-eclipse-builder-owners-v1):
java -cp /approved/m3-polyglot-maven-plugin.jar \
  io.synexia.maven.polyglot.EclipseModelCli owners /project/root
```

The same inventory is available from the normal Maven plugin without installing
Eclipse or wiring a lifecycle execution:

```sh
mvn io.synexia:m3-polyglot-maven-plugin:0.1.0-SNAPSHOT:eclipse-builders \
  -Dm3.polyglot.eclipse.dir=/project/root
```

Both reports retain original builder order, natures and descriptor SHA-256
identities. The model scanner now also hashes immediate regular files under
`.settings/`, including arbitrary language-specific preferences, with bounded
entry/byte budgets and no symlink traversal. It does **not** claim to resolve
OSGi extension registries, active build configurations or Eclipse's internal
incremental-builder state. Nested language configuration directories are opaque.

The matching Gradle task, `m3EclipseBuilders`, delegates to this same CLI and
requires the engine and each optional provider JAR to be pinned by SHA-256.
Neither task executes a language compiler, starts LSP servers, downloads tools
or skips goals. Live `IncrementalProjectBuilder`, `IResourceDelta`,
`IBuildConfiguration`, workspace markers, scheduling, progress and cancellation
must remain in Eclipse and its installed native bridge. A future qualified
m2e/PDE/CDT/Corrosion integration can exchange owner-produced facts through
the existing M3 IDE-delta API; the report by itself is not a build receipt.

### Eclipse build-configuration owner packets

Eclipse build configurations are **not** ordinary Maven profiles or CDT
configuration labels. The actual Eclipse \`IBuildConfiguration\` selected by
a builder may differ from the active one. The m2e source-owner companion
\`hsoliwal/m2e-core\` exports an explicit, versioned
\`M3-ECLIPSE-BUILD-CONTEXT-V1\` packet after a successful, opt-in original
m2e build. It preserves exact configuration, builder and project nature IDs
in Eclipse's order; default configuration names are empty strings.

The Java 17 \`M3EclipseBuildContextWire\` decoder in this plugin validates
the **original** Eclipse bytes without depending on OSGi, Maven or Gradle.
It rejects unknown versions, oversized packets, malformed UTF-8, noncanonical
Base64URL, absent selected/active configuration, duplicate configurations,
reordered record families, and symlinked packet files. The CLI exposes it:

\`\`\`sh
java -cp /approved/m3-polyglot-maven-plugin.jar \
  io.synexia.maven.polyglot.EclipseModelCli context \
  /project/root/target/ide/build-context.ide
\`\`\`

The output schema is \`m3-eclipse-build-context-v1\` JSON, distinct from
\`m3-eclipse-project-v1\` and \`m3-eclipse-builder-owners-v1\`. This report
is advisory source-owner metadata, not a cache key, a successful compiler
receipt, or a goal-skip instruction. Maven and Gradle must bind independently
verified toolchain, dependency, generation, source-root, output and ABI facts
before trusting any incremental optimization.

### One Eclipse invocation: original delta + selected build configuration

The portable Java 17 \`M3EclipseBuildHandoffWire\` reads the **single packet**
produced by \`hsoliwal/m2e-core\`'s
\`M3EclipseBuildHandoff\`. The existing opt-in original m2e builder captures
the actual \`IBuildConfiguration\` and its original \`IResourceDelta\` within
one invocation; no Eclipse runner, JDT or CDT compiler is embedded in Maven.

\`\`\`sh
java -cp /approved/m3-polyglot-maven-plugin.jar \
  io.synexia.maven.polyglot.EclipseModelCli handoff \
  /project/root/target/ide/build-handoff.ide
\`\`\`

A successful decoding result has schema \`m3-eclipse-build-handoff-v1\` and
includes source-owner/project/invocation IDs, selected and active
configuration names, the original declared configuration/builder/nature
lists, build kind, delta completeness and array-backed change records.
The file is read once with \`NOFOLLOW_LINKS\` and bounded to 12 MiB.
Malformed UTF-8, ambiguous Base64URL, noncanonical UUID, unknown change
kind, duplicate/unsorted paths, configuration contradictions, false
full/clean completeness and oversized inputs fail closed.

\`Snapshot.scopeSha256(workspaceOwnerId)\` provides a stable **advisory**
configuration scope for caller-selected, uniquely identified workspaces:
the digest frames provider, workspace ID, project and selected
configuration. It deliberately excludes the invocation UUID so repeated
builds of the *same configuration* have the same scope, while Debug and
Release or separate workspaces do not collide. It is **not** a cache key.
Never use it to skip Maven goals or restore outputs without separately
verified source, dependency graph, toolchain, environment, ABI and output
completeness.

The Maven plugin maintains the original \`EclipseModelCli owners\` and
\`context\` entry points; the new \`handoff\` subcommand is opt-in and
returns diagnostics only. The original m2e class writes packets explicitly;
nothing automatically uploads Eclipse project contents or starts build
processes. The same Maven JAR is consumed by Gradle's
\`m3EclipseBuildHandoff\` task without copying this decoder.

### Reconcile an Eclipse invocation with the current project model

\`M3EclipseBuildReconciliation\` compares an original Eclipse
\`M3-ECLIPSE-BUILD-HANDOFF-V1\` packet with the current read-only
\`EclipseProjectModel\`. It checks the exact Eclipse project identity,
ordered \`buildSpec\` builder IDs and ordered nature IDs. If the host
reported a FULL/CLEAN build or an incomplete delta, it also requires
ordinary reconciliation. The result is **not** a compiler/ABI/cache verdict.

\`\`\`sh
java -cp /approved/m3-polyglot-maven-plugin.jar \
  io.synexia.maven.polyglot.EclipseModelCli reconcile \
  /project/root /project/root/target/ide/build-handoff.ide
\`\`\`

The output schema \`m3-eclipse-reconciliation-v1\` returns one of
\`DECLARATIONS_MATCH\` or \`RECONCILE\`, with deterministic reason codes:
\`FOREIGN_PROJECT\`, \`BUILDERS_CHANGED\`, \`NATURES_CHANGED\`,
\`FULL_OR_CLEAN\` and \`INCOMPLETE_DELTA\`. The report includes exact
source-owner invocation and configuration names, original change count,
the current \`.project\` SHA-256 and the advisory disposition.

A matching declaration does **not** establish an atomic workspace
generation: builder *arguments*, CDT scanner configurations, JDT
classpath, annotation processors, Rust/Cargo targets, PDE/OSGi resolution,
toolchain identity, generated outputs and runtime inputs are still
language-owner evidence. Never treat \`DECLARATIONS_MATCH\` as a
Maven/Gradle goal skip, source transformation authorization, or artifact
cache admission. A future qualified Eclipse adapter can use the report to
decide whether to ask the original owner for a full reconciliation.

### Original JDT compiler configuration evidence

The m2e JDT bundle can optionally produce
`M3-JDT-COMPILER-FACTS-V1` from its original `IJavaProject`.
The receipt includes owner-produced SHA-256 identities of JDT's
raw and fully resolved classpaths (including source patterns, access
rules, test/export flags, attachments and entry attributes), inherited
compiler options and project output location. It is bound to the
same Eclipse invocation UUID and selected build configuration as
the original `M3-ECLIPSE-BUILD-HANDOFF-V1`.

Maven's pure Java 17 `M3JdtCompilerFactsWire` is the **sole parser**
for the canonical JDT packet; Gradle delegates to it.

```sh
java -cp /approved/m3-polyglot-maven-plugin.jar \
  io.synexia.maven.polyglot.EclipseModelCli jdt-facts \
  /project/root/target/ide/jdt-compiler-facts.ide \
  /project/root/target/ide/build-handoff.ide
```

The output schema is `m3-jdt-compiler-facts-v1`. The consumer
refuses wrong project/configuration/invocation IDs, malformed UTF-8,
noncanonical Base64URL, unknown versions, uppercase SHA values,
oversized classpath counts, symlinked packet files and invalid row
boundaries. Output includes original Eclipse build kind and delta
completeness for diagnostics, but
`authorizesBuildSkipping=false` unconditionally.

JDT/ECJ remains the sole authority for compiler behavior, and
neither Maven nor Gradle invents a second JDT classpath resolver.
The digests do **not** hash actual JAR bytes or prove annotation
processor side effects, compiler outputs, or build-cache eligibility.
Original m2e source:
`hsoliwal/m2e-core/org.eclipse.m2e.jdt`.

### Original CDT scanner and native build-configuration evidence

The CDT fork's source-owner `M3CdtCompilerFacts` captures the
explicitly selected `ICConfigurationDescription` from the original
read-only CDT project model. It does **not** infer CDT's configuration ID
from an Eclipse `IBuildConfiguration`, nor equate the selected CDT ID
with CDT's active ID.

Maven's pure Java 17 `M3CdtCompilerFactsWire` validates the strict
`M3-CDT-COMPILER-FACTS-V1` packet against the original, separate
`M3-ECLIPSE-BUILD-HANDOFF-V1` source owner. The exact project,
original invocation UUID and selected Eclipse configuration must agree.
The native CDT configuration ID/name, independently active CDT ID,
build-system ID, source roots, language scanner settings and build
output digests remain unchanged.

```sh
java -cp /approved/m3-polyglot-maven-plugin.jar \
  io.synexia.maven.polyglot.EclipseModelCli cdt-facts \
  /project/root/target/ide/cdt-compiler-facts.ide \
  /project/root/target/ide/build-handoff.ide
```

Output `m3-cdt-compiler-facts-v1` is an advisory JSON report. The
reader rejects unknown versions, row changes, incorrect field order,
non-UTF-8/noncanonical Base64URL, uppercase SHA-256, mismatched
invocation/project/Eclipse selection, oversized counts, symlinked
files and unrecognized producers. Source-owned scanner/source/build
digests do not establish the compiler binary, toolchain ABI,
macro/include file contents or source-generation completeness.
`authorizesBuildSkipping=false` always.

A shared golden v1 packet in CDT and Maven tests keeps the wire
byte-identical without copying CDT's settings model into Maven. Gradle
consumes this same Maven receiver through its independently pinned
`m3EclipseCdtFacts` task. Native CDT builds, progress/cancellation,
scanner discovery and C/C++ compile/link decisions remain with CDT.

### Original Corrosion/Cargo locked-offline build facts

The Corrosion Eclipse fork's original `M3CargoBuildEvidence` may
explicitly execute its **configured** native Cargo executable with
`metadata --format-version=1 --locked --offline`. It requires
`Cargo.toml` and `Cargo.lock`; the original Cargo tool decides the
dependency/package features, and the source owner hashes the actual
metadata bytes and optional local rust-toolchain/config files.

Maven's pure Java 17 `M3CargoBuildEvidenceWire` is the single strict
decoder of `M3-CARGO-BUILD-FACTS-V1`. It binds the original project
name, Eclipse-selected configuration, and exact build invocation UUID
to `M3-ECLIPSE-BUILD-HANDOFF-V1`:

```sh
java -cp /approved/m3-polyglot-maven-plugin.jar \
  io.synexia.maven.polyglot.EclipseModelCli cargo-facts \
  /project/target/ide/cargo-build-facts.ide \
  /project/target/ide/build-handoff.ide
```

It rejects unsupported schema, noncanonical UTF-8/Base64URL/SHA-256,
oversized packets/metadata counts, unsafe symlinks, and foreign Eclipse
generations. The output schema `m3-cargo-build-facts-v1` is
**diagnostics only**, not a Cargo compiler cache key or ABI receipt.

The original Corrosion and Maven golden packet fixtures are identical.
`M3CargoBuildEvidenceWireContractTestMain` runs in both the offline
Java 17 verification and Maven plugin `verify` lifecycle.
The existing Mavenizer Cargo builds/tests remain with native Cargo,
and Gradle invokes this **same** original Maven codec through
`m3EclipseCargoFacts`; no second JSON dependency parser is introduced.

The receipt does not prove `rustc` executable bytes, target triple,
RUSTFLAGS, features used for every build profile, build.rs effects,
native link inputs, generated artifacts, or full source completeness.
M3DB output reuse remains prohibited without independent original
owner evidence.

### Original Tycho FINAL p2 platform facts

The Tycho fork's \`M3FinalP2BuildEvidence\` reads **only** an already
resolved \`ReactorProject\` final \`P2TargetPlatform\` context.
It never uses Tycho's preliminary dependency-only target, computes
a new target, downloads p2 artifacts or guesses environment
resolution by parsing a \`*.target\` file.

The source-owner \`M3-TYCHO-FINAL-P2-FACTS-V1\` packet includes
Maven group/artifact/version/packaging, an independently supplied
Eclipse \`.project\` identity, selected original Eclipse build
configuration, original invocation UUID, explicit target os/ws/arch,
sorted actual final installable-unit ID/version SHA-256 and count.

Maven's standalone Java 17 \`M3TychoFinalP2FactsWire\` is the
single strict decoder of these bytes:

\`\`\`sh
java -cp /approved/m3-polyglot-maven-plugin.jar \
  io.synexia.maven.polyglot.EclipseModelCli tycho-final-p2 \
  /project/target/ide/tycho-final-p2-facts.ide \
  /project/target/ide/build-handoff.ide
\`\`\`

The reader requires \`stage=final\`, exact original project,
configuration and invocation equality with the independent
Eclipse \`M3-ECLIPSE-BUILD-HANDOFF-V1\` packet, canonical
UTF-8/LF/Base64URL/UUID/sha256, and bounded packet/IU counts.
It refuses preliminary stages, symlinked inputs, foreign projects
and mismatched original generations. Output schema:
\`m3-tycho-final-p2-facts-v1\`.

A golden v1 packet is byte-identical in Tycho and Maven contract
tests. The Maven no-runtime Java17 \`verify.sh\` and plugin Maven
\`verify\` both execute the decoder's strict contract suite;
Gradle's optional \`m3EclipseTychoFinalP2Facts\` task delegates
through this exact independently SHA-256-pinned Maven JAR.

The IU hash is **not** a complete target-platform or build-cache key.
It does not establish physical artifact bytes, execution environment
package closure, OSGi wiring, fragments, p2 filters, generated outputs
or successful compilation. \`authorizesBuildSkipping=false\` always.
Tycho and Eclipse retain native build and lifecycle authority.

### Generic source-owned Eclipse language evidence providers (SPI v1)

The existing \`M3EclipseBuilderProvider\` inventories arbitrary Eclipse
builders and natures. The additive **separate** Java 17
\`M3EclipseLanguageEvidenceProvider\` is the long-term entrypoint
for source-owned compiler/configuration evidence from any installed
Eclipse language plugin, without adding a new hard-coded Maven or
Gradle handler every time.

A provider is installed by an explicit, trusted JAR in the **selected
polyglot engine classpath** using Java \`ServiceLoader\`:

\`\`\`text
META-INF/services/io.synexia.maven.polyglot.M3EclipseLanguageEvidenceProvider
\`\`\`

The SPI declares a stable provider ID, original exact Eclipse builder IDs
and/or nature IDs, an API version (currently 1), and a read-only
\`decode(byte[] originalSourcePacket)\` implementation. Each original
language plugin decides its own **versioned packet schema**, validates
its native facts and returns a detached \`Evidence\` containing exact
project, original Eclipse build invocation UUID, selected configuration,
bounded observed item count and domain-specific SHA-256. It cannot
request compilation or Maven/Gradle cache admission.

The Maven host \`M3EclipseLanguageEvidenceService\`:
- fails on unsupported or duplicate provider IDs/SPI versions;
- bounds discovery to 128 installed providers and 4,096 builder/nature IDs per provider;
- rejects ambiguous ownership when two providers claim the same exact Eclipse
  incremental builder ID; nature-only observers may share a nature ID;
- requires the provider's exact builder/nature ID to match the original
  \`M3-ECLIPSE-BUILD-HANDOFF-V1\`, including nature-only plugins;
- requires matching original project/configuration/invocation;
- reads a project-owned, non-symlink input packet **once**, bounded to
  1 MiB, and independently computes its exact original byte SHA-256;
- emits versioned \`m3-eclipse-language-facts-v1\` JSON with
  \`authorizesBuildSkipping=false\` unconditionally.

\`\`\`sh
java -cp '/approved/m3-polyglot-maven-plugin.jar:/approved/language-provider.jar' \
  io.synexia.maven.polyglot.M3EclipseLanguageEvidenceCli \
  provider.id /project/target/ide/language-facts.ide \
  /project/target/ide/build-handoff.ide
\`\`\`

On Windows, replace the JVM classpath separator \`:\` with \`;\`.
The corresponding Gradle \`m3EclipseLanguageFacts\` task already
validates separate SHA-256 pins for **each** installed provider JAR.

A synthetic nature-only \`test.pydev\` provider exercises the SPI in
the offline Java 17 and Maven plugin \`verify\` suites; it is test-only,
does **not** implement PyDev interpreter, environment, LSP, or compiler
functionality, and must never be represented as operational PyDev
support. The original JDT, CDT, Corrosion/Cargo and Tycho native
readers remain intact. Other language owners can supply future
provider implementations as separately licensed/approved modules.

The SPI uses trusted Java code, **not** a security sandbox. Passing
the review only shows internal consistency of the source-owner
claims, not authenticated files, a successful compiler result,
complete dependency graph, ABI or generated output. Do not skip
builds or restore M3DB cached outputs based on this report.

## Public M3 tool provider SPI (v1)

The Maven-owned polyglot engine exposes one **opt-in, versioned** Java 17
`ServiceLoader<M3ToolProvider>` contract for these operations:

| Capability | What an extension supplies | Built in |
| --- | --- | --- |
| `compiler` | Original compiler argv and build outputs | `@m3:jdk:compiler:java` delegates to the running JDK/M3JDK's `jdk.compiler`; `@m3:ecj:compiler:java` runs ECJ's batch compiler ([ECJ](#ecj-the-eclipse-compiler-for-java)); `@m3:llvm:compiler:{c,cpp,objc,objcpp,fortran,llvm-ir}` delegates to original Clang, Flang and `llc` drivers ([LLVM toolchain](docs/LLVM_TOOLCHAIN.md), [fork configuration](#llvm-fork-compiler-toolchain)) |
| `interpreter` | Original interpreter argv, possibly with no output | `@m3:surefire:interpreter:trx` runs a test tool and reports its TRX results; `@m3:surefire:interpreter:libtest` runs cargo test and reports its output; `@m3:surefire:interpreter:junit` runs CTest and normalises its JUnit XML |
| `transpiler` | Source-to-source translation argv | `@m3:surefire:transpiler:trx` converts TRX results into surefire reports |
| `atomizer` | AST-backed atom/effect inventory argv | SPI only; provider required |
| `patternizer` | Structural, logic and pattern-evidence argv | SPI only; provider required |

The manifest `task` tool value is `@m3:<provider-id>:<capability>:<language>`.
All names are lowercase, validated and unambiguous. The registry fails closed on
unknown or duplicate IDs, unsupported capabilities/languages, incompatible SPI
versions, malformed service descriptors and invalid argv. The `plan` command
validates provider resolution without starting a subprocess. Provider tasks keep executing
by default. The separate [provider reuse opt-in](#explicit-provider-reuse) requires a complete
provider-owned input contract; an absent contract cannot authorize module or artifact reuse.

The optional [LLVM compiler adapter](docs/LLVM_TOOLCHAIN.md) selects the original
`clang`, `clang++`, `flang` or `llc` executable from PATH, or from a task's explicit
`--m3-llvm-bin=<directory>` argument. It can use a separately built, pinned
[hsoliwal/llvm-project](https://github.com/hsoliwal/llvm-project) toolchain without
bundling LLVM or overriding CMake/Ninja native build ownership. Native header,
sysroot and compiler dependency coverage is not automatically inferred.

Only the `interpreter` operation may omit output declarations. The others need
separate declared inputs and outputs, and overlapping source/output paths are
refused. This is a declaration gate, **not** an isolation boundary; installed
Java provider implementations and explicitly invoked native tools must be
trusted. A passing compiler or patternizer does not prove that generated
transformations preserve behavior: apply the canonical OpenRewrite recipe,
compiler, tests, contract-risk and semantic-evidence gates separately.

To install a third-party provider, put its jar (compiled against the public
`io.synexia.maven.polyglot` API) on the polyglot engine's **runtime classpath**
and include its class name in
`META-INF/services/io.synexia.maven.polyglot.M3ToolProvider`.
For Maven this means a declared plugin dependency; for the portable CLI or
Gradle's JavaExec host it means an explicit, version-pinned classpath entry.
Nothing is silently downloaded or introspected from an IDE. Runtime
classpath/provider provenance must be managed by the consuming build.

For example, after compiling the plugin and selecting a JDK (or M3JDK) with
`jdk.compiler`:

```text
M3-POLYGLOT-TASKS-V1
task	compile	@m3:jdk:compiler:java	.
arg	compile	-d
arg	compile	target/classes
arg	compile	src/main/java/Example.java
input	compile	src/main/java/Example.java
output	compile	target/classes/Example.class
```

`-Xplugin:M3AST` and other compiler-supported options can be forwarded as
additional `arg` records when that installed compiler actually supplies them.
The class output folder must exist or be created by an explicit predecessor.
To inspect the installed providers without running any task:

```sh
java -cp /verified/m3-polyglot-maven-plugin.jar \
  io.synexia.maven.polyglot.PolyglotCli providers
```

The output starts with `M3-POLYGLOT-PROVIDERS-V1` and then sorted, tab-separated
`provider`, ID, capability list and language list records. This is the same
Maven-owned capability contract Gradle and eventual thin Eclipse plugins can
query. **JDT/CDT/RustDT/PyDev are not replaced here**; their native compilers,
builders, language servers and Eclipse resource/event interfaces remain owners
until independently verified proxy adapters exist.

The shared fact path remains **M3File (identity/digest/deltas) → M3String
(immutable shared source atoms/ranges) → M3AST → atom/pattern evidence**.
This plugin does not claim to implement or copy those authoritative structures;
providers should exchange qualified IDs/digests and reference original source
owners. The `io.synexia.maven.recipe.EnableM3ToolProviderSPI` OpenRewrite
recipe opt-in registers this Maven plugin in a consuming POM without binding
any goal to the default lifecycle.

### LLVM Clang compilation database export

The opt-in `llvm-compile-db` Maven goal emits standard argv-based
`target/m3-llvm/compile_commands.json` for existing
`@m3:llvm:compiler` C/C++/Objective-C compile tasks, using the original
M3 graph/provider selection. The goal neither invokes Clang nor overwrites
CMake's `build/cmake/compile_commands.json`. Only materialized,
declared, unambiguous single-source compiles with an explicit
declared `-o` output are exported. Clang `-MF` depfiles, `-MJ`
fragments and diagnostic sidecars must also be declared, including
joined `-o...`, `-MF...` and `-MJ...` spellings. Opaque compiler
forwarding, response files, implicit depfile/output side effects
(e.g. `-save-temps`, `-ftime-trace`, split DWARF and module caches),
forwarded `-Wp,` dependency files, `-Wa,`/`-Wl,` and
`-mllvm` flags, Clang plugins and untracked sources fail closed.
The original Maven compiler provider still accepts unchanged native
arguments for build execution; only this bounded IDE metadata export
declines commands whose complete side-effect ownership is unproven. See
[LLVM toolchain / compilation database](docs/LLVM_TOOLCHAIN.md).

The existing `PolyglotCli` also accepts
`llvm-compile-db <workspace> <manifest.tsv> <target>` and returns
`M3-LLVM-COMPILE-DB-V1` plus a single `file<TAB><absolute path>`
record. This enables a Gradle task or Eclipse CDT consumer to request
**the same Maven-owned database** without forking a formatter, native
compilation engine or M3DB state. It never invokes Clang and never
binds itself to a default lifecycle phase.

### LLVM fork compiler toolchain

The built-in `llvm` provider delegates to installed LLVM executables; it does **not** copy LLVM sources into Maven,
compile LLVM implicitly, load LLVM into the Maven JVM, or replace the existing Clang AST atomizer. The selected
source donor is [hsoliwal/llvm-project](https://github.com/hsoliwal/llvm-project), pinned for the initial
integration to commit `591f3d1edf0a9ee718d17a0ee70dd013b3c01908` (2026-11-18). Its license is
Apache-2.0 WITH LLVM-exception. The source commit identifies the intended build input; it is **not** proof that an
arbitrary installed binary was built from that commit. Pin each actual compiler executable with its SHA-256.

Build/install the needed LLVM projects from that checked-out commit using LLVM's CMake build process, then
set `-Dm3.llvm.home=/absolute/path/to/llvm-install` or `M3_LLVM_HOME` to the toolchain root containing `bin/`.
The existing native LLVM tool aliases `-Dm3.polyglot.llvm.home=...` and `LLVM_HOME` also select that root.
For the compiler, CMake generation, LLVM/MLIR/LLD tools, and `code-clustering-clang` AST evidence, global
selection order is `m3.polyglot.llvm.home` → `m3.llvm.home` → `M3_LLVM_HOME` → `LLVM_HOME`; blank values are
ignored. A selected but missing toolchain never silently resolves to a different clang on PATH.
An individual task can override the root with `--m3-llvm-home=<root>` (relative to its workspace or absolute).
Existing tasks may instead set `--m3-llvm-bin=<directory>` to use the selected bin directory directly; that
explicit selector takes precedence over a global home and retains the original compiler flags. If no toolchain
is selected at all, the original PATH behavior is preserved. Neither Maven nor this provider fetches a toolchain
or silently falls back to a different clang on PATH when an explicitly selected home has no driver.

If `m3-polyglot:mavenize` finds an existing CMake project while the shared LLVM home is selected, its newly
generated `cmake-validate` task supplies `-DCMAKE_C_COMPILER=<llvm>/bin/clang` and
`-DCMAKE_CXX_COMPILER=<llvm>/bin/clang++`. The original `compile_commands.json` then describes the toolchain
whose AST the Clang front end reads. Without explicit LLVM selection the original CMake generator flags are
unchanged. Existing POMs, task manifests, `.clangd` files and native build descriptors are **never overwritten**;
configuration changes to an already-mavenized project require a separately reviewed recipe/change.

| Task tool | Original tool | Notes |
| --- | --- | --- |
| `@m3:llvm:compiler:c` | `bin/clang` | C compilation |
| `@m3:llvm:compiler:cpp` | `bin/clang++` | C++ compilation and linking |
| `@m3:llvm:compiler:objc` | `bin/clang` | Objective-C source (`.m`, or caller-supplied `-x objective-c`) |
| `@m3:llvm:compiler:objcpp` | `bin/clang++` | Objective-C++ source (`.mm`, or caller-supplied `-x objective-c++`) |
| `@m3:llvm:compiler:fortran` | `bin/flang` (or `flang-new`) | Available only if Flang was built |
| `@m3:llvm:compiler:llvm-ir` | `bin/llc` | LLVM IR to assembly/object; task supplies `-filetype=obj` if required |

Example `m3-build.tsv` for a source file already present in the consuming project (literal tabs between columns):

```text
M3-POLYGLOT-TASKS-V1
task	compile	@m3:llvm:compiler:c	.
arg	compile	--m3-llvm-home=/opt/m3-llvm
arg	compile	--m3-llvm-sha256=<sha256-of-bin-clang>
arg	compile	-c
arg	compile	src/main/c/example.c
arg	compile	-o
arg	compile	target/example.o
input	compile	src/main/c/example.c
output	compile	target/example.o
```

`--m3-llvm-bin`, `--m3-llvm-home` and `--m3-llvm-sha256` are provider directives consumed in planning, not
passed to Clang. Explicit home and bin selectors cannot be used together on the same task.
The digest must be 64 hexadecimal digits of the selected actual executable's bytes. Wrong digests, missing tools,
duplicate/unknown adapter directives, missing arguments and undeclared/overlapping outputs fail during `plan` as
well as `run`; execution uses a direct argument vector, never a shell. Task outputs still need their normal parent
directories and explicit source/header/library/tool dependencies. A task's compiler selection and content are
already covered by the original verified runner and its build-cache fingerprint; provider tasks do not use the
incremental task-skip shortcut. Linking, tests, ABI validation, recipe replay, contract-risk and fixed-point evidence
remain separate promotion gates. The existing
`io.synexia.maven.recipe.EnableM3ToolProviderSPI` OpenRewrite recipe is reused for opt-in POM registration.

The provider preserves the `clang++` **invocation path**, including when it is a symlink to `clang`; the
digest check follows the symlink to hash the real executable bytes. This matters because the original Clang driver
can select C++ defaults from its invoked name. The explicit real-LLVM verification suite is included in `verify`
and the dependency-free `scripts/verify.sh`:

```sh
M3_LLVM_REAL_TEST_HOME=/absolute/path/to/llvm-install \
  sh tools/m3-polyglot-maven-plugin/scripts/verify.sh
```

The [packaged Maven consumer example](examples/llvm/README.md) uses two explicit
tasks to compile a C17 source and link the object, including a tracked header
and Clang depfile. It relies on the existing `plan`/`run` goals and accepts
`m3.llvm.home`, not an implicit lifecycle binding.

It runs C, C++, Objective-C, Objective-C++, Fortran and LLVM IR **through the Maven TaskRunner**, checks that dry
runs do not create outputs, pins each compiler executable's SHA-256, and verifies actual nonempty object files.
Without that explicit variable, the suite reports `NOT RUN` rather than asserting LLVM was compiled. Cross-platform
native ABI/linking, source-to-binary provenance, and the full Maven reactor remain distinct qualification gates.

### ECJ, the Eclipse Compiler for Java

`@m3:ecj:compiler:java` compiles Java with ECJ's own batch compiler (`org.eclipse.jdt.internal.compiler.batch.Main`)
on the running JDK, the compiler JDT uses in Eclipse. ECJ is EPL-2.0: this plugin never bundles, copies or
downloads it. The build names the jar, first found:

1. a `--m3-ecj-jar=<path>` task argument, relative to the project;
2. the `m3.polyglot.ecj.jar` system property (also for the portable CLI);
3. ECJ on this plugin's own class path, as a plugin dependency, the way maven-compiler-plugin gets it for
   `compilerId=eclipse`:

```xml
<plugin>
  <groupId>io.synexia</groupId>
  <artifactId>m3-polyglot-maven-plugin</artifactId>
  <version>0.1.0-SNAPSHOT</version>
  <dependencies>
    <dependency><groupId>org.eclipse.jdt</groupId><artifactId>ecj</artifactId><version>3.45.0</version></dependency>
  </dependencies>
</plugin>
```

`--m3-ecj-sha256=<hex>` pins the jar's bytes; a mismatch fails the plan. Task arguments are javac's, mapped as
plexus-compiler-eclipse maps maven-compiler-plugin settings:

| javac | ECJ |
| --- | --- |
| `-Werror` | `-failOnWarning` |
| `-g` | `-g -preserveAllLocals` |
| `-nowarn`, `-Xlint:none` | `-warn:none` |
| `-Xlint:deprecation,-unchecked,rawtypes` | `-warn:+deprecation,-unchecked,+raw` (also `serial`, `fallthrough`, `finally`, `static`; other keys keep ECJ's defaults) |
| `-proceedOnError` | `-proceedOnError:Fatal` |
| `-Xmaxerrs <n>` | `-maxProblems <n>` |
| `--class-path`, `--source-path`, `--source`, `--target`, `--processor-path` | `-classpath`, `-sourcepath`, `-source`, `-target`, `-processorpath` |
| `-properties <file>` (JDT `org.eclipse.jdt.core.prefs`) | the same; the file must exist |
| `-Xdoclint*`, `-Xdiags:*`, `-Xmaxwarns <n>` | dropped: they shape diagnostics only |
| `-XD*`, `-implicit:*`, `-Xpkginfo:*`, `-Xprefer:*`, `-J*` | refused: no ECJ equivalent |

Every other argument (`-d`, `-cp`, `--release`, `-encoding`, `-parameters`, `-proc:*`, `--module-path`, ECJ's own
`-log`, `-warn:...`) passes unchanged. ECJ cannot load javac plugins, so the inline atomizer (`-Xplugin:M3AST`)
fails the plan under ECJ unless the task also says `--m3-atomizer=skip`, which drops it explicitly; compile with
`@m3:jdk:compiler:java` to run it. Atomizing the same sources with the code clustering plugin does not depend on the
compiler. ECJ's `-log <file>.xml` keeps its diagnostics; the analyzer report adapter's `ECJ` format turns them
into the same report rows as javac's (`JAVAC` format). A failing compile fails the task with ECJ's exit status.

```text
task	compile	@m3:ecj:compiler:java	.
arg	compile	--release
arg	compile	17
arg	compile	-d
arg	compile	target/classes
arg	compile	-log
arg	compile	target/ecj.xml
arg	compile	src/main/java/demo/Ok.java
input	compile	src/main/java/demo/Ok.java
output	compile	target/classes/demo/Ok.class
```

### .NET: test reports and NuGet packages

A mavenized .NET folder runs `dotnet test --logger trx --results-directory target/dotnet-test-results` through
`@m3:surefire:interpreter:trx`. That provider removes old `*.trx` files from the results folder, runs the tool,
converts the TRX files it wrote into `target/surefire-reports/TEST-<class>.xml`, and ends with the tool's exit
status: failing tests fail the build and still leave their reports, as with surefire. A TRX `UnitTestResult` is
one test case of its `TestMethod`'s class; `Passed`, `PassedButRunAborted`, `Completed` and `Warning` pass,
`Failed` fails, `Error`/`Timeout`/`Aborted`/`NotRunnable` are errors, `NotExecuted` and other outcomes are skipped;
MSTest data rows (`InnerResults`) are not separate cases. A failure's message is the TRX error message followed by
its stack trace: the first line is the `message` attribute, the whole text the element's text. A TRX file with a
document type declaration is refused. `@m3:surefire:transpiler:trx <results> <reports>` only converts.

`dotnet pack --output target/nuget` runs in `package`. The `m3-polyglot:attach` goal attaches every `.nupkg` and
`.snupkg` there to the project (type `nupkg`/`snupkg`, classifier the package id read from its `.nuspec`), so
`install` and `deploy` carry them with the POM; two packages of one id fail the goal. The generated profile binds
`attach` after the package run. The fork's lifecycle extension binds only `run` targets, not `attach`.

Limits: each folder with a project file is its own Maven project, so a solution folder and the project folders
below it build and test the same projects more than once. Projects on Microsoft.Testing.Platform need
`--report-trx` instead of `--logger trx`. `--locked-mode` is added only when the folder itself holds
`packages.lock.json`.

## Strict manifest v1

UTF-8, LF lines, terminal LF and a maximum 1 MiB. One row per tab-separated
instruction. Each task has one `task<TAB>name<TAB>executable<TAB>workingDir`
row. Additional rows are `dep`, `arg`, `input`, and `output` with the task name
and exactly one value. Argument boundaries are never shell interpolated.
An aggregation target uses tool `-` and has no arguments.

The graph is acyclic, sorted consistently and bounded. Only declared task outputs
are checked for existence after successful execution. Inputs and outputs are
project-relative and reject path traversal. Working directories cannot traverse
symlinks. Jobs run serially in this initial version. Timeouts, interruptions,
nonzero exits and missing outputs fail the build.

The `examples/m3-build.tsv` manifest is a **plan-only example**: replace tools,
CodeQL query packs, recipe coordinates and paths before executing. CodeQL databases
are placed outside the Maven `target/` tree (the CodeQL CLI warns against placing
its database in a directory that a build may interfere with). `.m3/` should be
ignored by Git.

## CodeQL provider (`@codeql`)

Exactly five `arg` rows, in this order:

- `create`, CLI executable, language identifier, database directory relative to
  workspace, `none` or `autobuild` build mode.
- `analyze`, CLI executable, database directory, query/suite/pack selector, SARIF
  result path relative to workspace (ending `.sarif`).
- `query`, CLI executable, database directory, source `.ql` file, binary `.bqrs`
  output. Uses original `codeql query run`, suitable for semantic inventories.
- `decode`, CLI executable, existing `.bqrs` input, literal `csv`, destination
  `.csv` path. Uses original `codeql bqrs decode` with CSV field quoting.

For M3 CodeQL's callable, call-dependency and native-boundary inventory queries,
run explicit `query`/`decode` DAG tasks instead of forcing tabular data through
SARIF alert interpretation. CSV fields require a CSV parser; never split rows
blindly on commas. Keep the query/database/CLI versions and input hashes as
provenance. This plugin does not automatically choose, merge or apply recipes
based on those records.

The provider emits `codeql database create` or `codeql database analyze` using
original CLI commands. The `analyze` format is pinned to `sarifv2.1.0`. It does
not interpret QL findings as a green security result merely from exit code 0:
that only means the query process succeeded. Read and govern SARIF separately.
CodeQL `autobuild` may invoke build commands; select it explicitly and only in
trusted projects. `manual` build tracing is **not yet implemented**. An installed
CodeQL CLI is required; this plugin does not bundle or silently fetch it.

The separate [`hsoliwal/codeql`](https://github.com/hsoliwal/codeql) fork contains
M3 Java semantic inventories and review policies. Use its QL suites with the
original CodeQL CLI, respecting the CLI's separate license. Standard security
query packs remain distinct from M3 optimization/inventory queries.

## OpenRewrite provider (`@rewrite`)

Five or six `arg` rows, in order: `preview|check|apply`, Maven executable,
project-relative `pom.xml`, exact rewrite-maven-plugin version, active recipe
identifier, and optional **pinned** `group:artifact:version` recipe artifact.

- `preview` uses the original `dryRunNoFork` and reports candidate changes.
- `check` uses the original `dryRunNoFork` and sets
  `-Drewrite.failOnDryRunResults=true` to make pending recipe changes fail CI.
- `apply` uses the original `runNoFork` and requires
  `-Dm3.polyglot.approveRewriteApply=true` (or the explicit CLI approval flag).

Each invocation also sets `rewrite.failOnInvalidActiveRecipes=true`. The plugin
is not silently upgraded to the latest release. Nested Maven invocation is
explicit and is **not bound to the standard lifecycle by default** to avoid
accidental recursion. Only the original Maven recipe plugin transforms sources.

A CodeQL finding alone cannot establish a safe rewrite. For code-changing
recipes, run diff/lint/compile/tests and compatibility checks after application.
OSS OpenRewrite does **not** support every programming language; for unsupported
languages use the appropriate original transformation provider instead of
claiming generic recipe support.

## Original authorities and license boundaries

Maven Resolver retains dependency resolution, CodeQL the semantic query engine,
OpenRewrite the recipe engine, language-native tools their compilation/linking,
and M3JDK21/M3FS their file/compiler facts. The new plugin is Apache-2.0;
it does **not** incorporate the separately licensed CodeQL CLI binary or the
original CodeQL/OpenRewrite source trees. This is an opt-in integration,
not a license waiver or a guarantee of security/semantic equivalence.

## Qualification

`verify.sh` compiles the pure Java engine with `--release 17 -Xlint:all -Werror` on a full JDK,
or with `-source 17 -target 17` on reduced JDK images without `javac`/`ct.sym`
(the fallback cannot certify Java 17 API availability). It runs standalone contract
suites covering the task graph, module-state facade, embedded store, persistent task reuse,
backend selection, portable storage SPI and leases, the preserved artifact output cache and its
module-state integration, quality providers, M3 tool SPI, Mavenizer, Eclipse model and CLI.
Provider reuse adds immutable-contract/refusal tests and real child-JVM tests for compilation,
same-size/same-mtime source and classpath changes, output corruption, rename cleanup, failed-compile
revocation, local restoration, workspace isolation, timestamp-independent source preference,
dependent generations, nested-link fallback
and changed provider proofs. Real JDK reuse
cases report `NOT_RUN` when the installed JDK layout or injected environment declines qualification.
Supplying `M3_JDBC_DRIVER_CLASSPATH` additionally runs the positive
H2 and SQLite gate described in the [portable database contract](docs/M3_PORTABLE_DATABASES.md).

`mvn -f tools/m3-polyglot-maven-plugin/pom.xml install` generates the four Maven goal descriptors
and runs those default suites in separate JVMs with their complete test classpath.
Real CodeQL extraction, real OpenRewrite application, full Maven reactor execution and m2e/PDE
behavior have separate runtime acceptance gates.

## Bind declared M3 design targets

When generating a new POM, use `-Dm3.polyglot.mavenize.designLifecycle=true` to include
the [19 design phases](../../docs/m3-lifecycle.md#designing-a-change-before-running-execution-checks)
alongside the existing native phase allowlist. For example, an existing `m3-build.tsv`
may declare `m3-requirements`, `m3-donors` and `m3-faq`. Mavenizer selects only declared
targets, including a manifest-only directory. It preserves existing POMs and manifests.
An unrecognized task adds no binding. A malformed manifest fails generation for its
project. Use the dry run first.

To run the generated bindings on this fork, enable the design registry in the Maven
JVM and select the profile. With the Smart Builder extension, use the second command
for a project without generated bindings. Review the manifest and its dependency
closure first. A native task may execute arbitrary commands.

```sh
export MAVEN_OPTS="${MAVEN_OPTS:-} -Dmaven.m3.design.enabled=true"
mvn -P m3-polyglot m3-faq
mvn -Dm3.polyglot.lifecycle=true -Dm3.polyglot.designLifecycle=true m3-faq
```

The extension requires both its own lifecycle switch and the design opt-in. The
extended native phase switch stays independent. Neither native switch automatically
opts a project into design targets.
