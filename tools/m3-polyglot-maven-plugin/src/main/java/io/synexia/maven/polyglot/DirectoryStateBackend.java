/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package io.synexia.maven.polyglot;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Iterator;
import java.util.stream.Stream;

/**
 * The m3db (alias native) backend: an {@link IndexStore} directory {@code .m3/maven-build-db} written by the
 * runtime's own M3DB engine, never by the library copy this plugin carries. The engine is the running JDK's
 * {@code jdk.m3.db.M3DB} (current M3JDK), {@code jdk.m3.indexdb.M3IndexDB} (legacy), or an installed
 * MIndexDB runtime; without any of these the choice fails and does not fall back to another backend.
 */
final class DirectoryStateBackend implements ModuleStateBackend {
    static final String ARTIFACT = "maven-module-build-state-v1";
    static final String KIND = "maven-module-state";
    private static final int MAX_ENTRIES = 16384;
    private static final String TEST_CATALOGUE = "maven-test-compiler-catalogue-v1";
    private static final String TEST_CATALOGUE_KIND = "maven-test-compiler-catalogue";
    private static final int TEST_CATALOGUE_VERSION = 1;
    private static final int MAX_TEST_CATALOGUE = 8 * 1024 * 1024;

    private final Path path;
    private final StateFiles files;
    private final IndexStores.Engine engine;

    /** Package-private for isolated storage conformance tests with the exact library engine. */
    DirectoryStateBackend(Path path, StateFiles files, IndexStores.Engine engine) {
        this.path = path;
        this.files = files;
        this.engine = engine;
    }

    static DirectoryStateBackend open(Path path, StateFiles files) throws IOException {
        StateFiles.checkDirectory(path);
        try {
            return new DirectoryStateBackend(path, files, IndexStores.runtimeEngine(ModuleLayer.boot()));
        } catch (ReflectiveOperationException | LinkageError missing) {
            throw new M3DbModuleStore.BackendUnavailableException("the m3db backend needs jdk.m3.db or"
                    + " jdk.m3.indexdb in the running JDK, or MIndexDB on the polyglot plugin classpath", missing);
        }
    }

    @Override
    public byte[] read() throws IOException {
        check(false);
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null;
        try (IndexStore store = engine.open(path)) {
            if (!store.contains(ARTIFACT)) return null;
            byte[] payload = store.read(ARTIFACT).payload();
            if (payload.length > M3DbModuleStore.MAX_PAYLOAD) throw new IOException("invalid module artifact size");
            return payload;
        }
    }

    @Override
    public void write(byte[] image) throws IOException {
        writeArtifact(ARTIFACT, KIND, M3DbModuleStore.VERSION, image);
    }

    byte[] readTestCatalogue() throws IOException {
        check(false);
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null;
        try (IndexStore store = engine.open(path)) {
            if (!store.contains(TEST_CATALOGUE)) return null;
            return checkedArtifact(store, TEST_CATALOGUE, TEST_CATALOGUE_KIND, TEST_CATALOGUE_VERSION,
                    MAX_TEST_CATALOGUE);
        }
    }

    void writeTestCatalogue(byte[] catalogue) throws IOException {
        if (catalogue.length == 0 || catalogue.length > MAX_TEST_CATALOGUE) {
            throw new IOException("invalid Maven test compiler catalogue size");
        }
        writeArtifact(TEST_CATALOGUE, TEST_CATALOGUE_KIND, TEST_CATALOGUE_VERSION, catalogue);
    }

    private void writeArtifact(String name, String kind, int version, byte[] image) throws IOException {
        // The native blob/ref implementation is append-only: overwritten refs
        // leave unreferenced blobs. Reclaim only a completely recognized layout
        // under the existing module lease; unknown donor layouts remain untouched.
        // The initial pass also recovers orphaned blobs from interrupted writes,
        // before applying the existing bounded-directory admission check.
        M3DirectoryVacuum.compact(path);
        check(false);
        try (IndexStore store = engine.open(path)) {
            store.write(name, kind, version, image);
        }
        // Read back before reclamation: a store that failed to publish the ref
        // cannot authorize deletion of the preceding live blob.
        byte[] published;
        try (IndexStore store = engine.open(path)) {
            if (!store.contains(name)) throw new IOException("missing published M3DB module artifact");
            published = checkedArtifact(store, name, kind, version, image.length);
        }
        if (published == null || !MessageDigest.isEqual(image, published)) {
            throw new IOException("module directory artifact publication mismatch");
        }
        // Safe after ref publication and independent read-back. Reclamation is
        // idempotent and deletes nothing when the runtime uses an unknown layout.
        M3DirectoryVacuum.compact(path);
        check(true);
    }

    private static byte[] checkedArtifact(IndexStore store, String name, String kind, int version, int max)
            throws IOException {
        IndexStore.Artifact artifact = store.read(name);
        if (!kind.equals(artifact.kind()) || artifact.version() != version || artifact.payload().length > max) {
            throw new IOException("M3DB module artifact kind/version or size mismatch");
        }
        return artifact.payload();
    }

    /** Bounds entry count and bytes, refuses links and special files, and forces every file when asked. */
    private void check(boolean force) throws IOException {
        StateFiles.checkDirectory(path);
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return;
        try (Stream<Path> walk = Files.walk(path)) {
            long[] totals = new long[2];
            for (Iterator<Path> entries = walk.iterator(); entries.hasNext(); ) entry(entries.next(), totals, force);
        }
        if (force) files.forceDirectory(path);
    }

    private static void entry(Path entry, long[] totals, boolean force) throws IOException {
        if (++totals[0] > MAX_ENTRIES) throw new IOException("module directory entry limit");
        if (Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) return;
        StateFiles.checkFile(entry);
        long length = Files.size(entry);
        if (length > M3DbModuleStore.MAX_ARCHIVE || (totals[1] += length) > 4L * M3DbModuleStore.MAX_ARCHIVE) {
            throw new IOException("module directory size limit");
        }
        if (force) StateFiles.forceFile(entry);
    }
}
