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
package org.apache.maven.plugin.compiler;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;

/** Bounded pre/post observations of the explicit Plexus javac source arguments. */
final class LintAllSourceEvidence {
    private static final int MAX_SOURCE_FILES = 4096;
    private static final long MAX_SOURCE_BYTES = 128L << 20;
    private static final int MAX_PATH_BYTES = 4096;
    private static final String HEX = "0123456789abcdef";

    private final Path reactorRoot;
    private final Supplier<Set<File>> configuredFiles;
    private final boolean supported;
    private final Snapshot before;

    LintAllSourceEvidence(Path reactorRoot, Supplier<Set<File>> configuredFiles, boolean supported) {
        this.reactorRoot = reactorRoot;
        this.configuredFiles = configuredFiles;
        this.supported = supported;
        this.before = snapshot();
    }

    String finish() {
        Snapshot after = snapshot();
        return "# source-evidence\tmaven-javac-explicit-sources-v1\t" + compare(before, after) + '\n'
                + before.render("before") + after.render("after");
    }

    private Snapshot snapshot() {
        if (!supported) {
            return Snapshot.unverified("UNSUPPORTED_COMPILER");
        }
        try {
            Set<File> files = configuredFiles.get();
            if (files == null || files.isEmpty()) {
                // Plexus can discover inputs from source locations in this case.
                return Snapshot.unverified("NO_EXPLICIT_SOURCE_LIST");
            }
            if (files.size() > MAX_SOURCE_FILES) {
                return Snapshot.unverified("FILE_BUDGET_EXCEEDED");
            }
            Path root = reactorRoot.toRealPath();
            Map<String, Stamp> entries = new TreeMap<>();
            long bytes = 0L;
            byte[] buffer = new byte[8192];
            for (File input : files) {
                Path requested = input.toPath().toAbsolutePath();
                if (!requested.equals(requested.normalize()) || !requested.startsWith(reactorRoot)) {
                    return Snapshot.unverified("UNVERIFIED_SOURCE_PATH");
                }
                Path relative = reactorRoot.relativize(requested);
                String name = relative.toString().replace(File.separatorChar, '/');
                byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
                if (!name.endsWith(".java")
                        || nameBytes.length > MAX_PATH_BYTES
                        || !root.resolve(relative).equals(requested.toRealPath())) {
                    return Snapshot.unverified("UNVERIFIED_SOURCE_PATH");
                }
                BasicFileAttributes initial = attributes(requested);
                if (!initial.isRegularFile()) {
                    return Snapshot.unverified("UNVERIFIED_SOURCE_PATH");
                }
                if (initial.size() > MAX_SOURCE_BYTES - bytes) {
                    return Snapshot.unverified("BYTE_BUDGET_EXCEEDED");
                }
                Stamp stamp = hash(requested, initial, buffer);
                if (stamp == null) {
                    return Snapshot.unverified("CHANGED_DURING_SNAPSHOT");
                }
                bytes += stamp.size;
                if (entries.put(name, stamp) != null) {
                    return Snapshot.unverified("UNVERIFIED_SOURCE_PATH");
                }
            }
            return new Snapshot(root, entries, "RECORDED", bytes);
        } catch (IOException | RuntimeException failure) {
            return Snapshot.unverified("SOURCE_INPUT_UNREADABLE");
        }
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }

    private static Stamp hash(Path path, BasicFileAttributes initial, byte[] buffer) throws IOException {
        MessageDigest digest = sha256();
        long bytes = 0L;
        try (InputStream stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            int read;
            while ((read = stream.read(buffer)) != -1) {
                bytes += read;
                if (bytes > initial.size()) {
                    return null;
                }
                digest.update(buffer, 0, read);
            }
        }
        BasicFileAttributes end = attributes(path);
        if (!end.isRegularFile()
                || initial.size() != bytes
                || end.size() != bytes
                || !initial.lastModifiedTime().equals(end.lastModifiedTime())
                || !Objects.equals(initial.fileKey(), end.fileKey())) {
            return null;
        }
        return new Stamp(bytes, hex(digest.digest()), end.fileKey());
    }

    private static String compare(Snapshot before, Snapshot after) {
        if (!"RECORDED".equals(before.status) || !"RECORDED".equals(after.status)) {
            return "UNVERIFIED";
        }
        if (!before.root.equals(after.root) || !before.entries.keySet().equals(after.entries.keySet())) {
            return "SOURCE_SET_CHANGED";
        }
        boolean fileKeysAvailable = true;
        boolean fileKeyChanged = false;
        for (Map.Entry<String, Stamp> entry : before.entries.entrySet()) {
            Stamp first = entry.getValue();
            Stamp last = after.entries.get(entry.getKey());
            if (first.size != last.size || !first.sha256.equals(last.sha256)) {
                return "SOURCE_BYTES_CHANGED";
            }
            if (first.fileKey == null || last.fileKey == null) {
                fileKeysAvailable = false;
            } else if (!first.fileKey.equals(last.fileKey)) {
                fileKeyChanged = true;
            }
        }
        if (fileKeyChanged) {
            return "SOURCE_FILE_REPLACED";
        }
        return fileKeysAvailable ? "MATCHED_BOUNDARIES" : "MATCHED_BYTES_FILE_KEYS_UNAVAILABLE";
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder encoded = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            encoded.append(HEX.charAt((value & 0xff) >>> 4)).append(HEX.charAt(value & 0x0f));
        }
        return encoded.toString();
    }

    private static final class Stamp {
        private final long size;
        private final String sha256;
        private final Object fileKey;

        private Stamp(long size, String sha256, Object fileKey) {
            this.size = size;
            this.sha256 = sha256;
            this.fileKey = fileKey;
        }
    }

    private static final class Snapshot {
        private final Path root;
        private final Map<String, Stamp> entries;
        private final String status;
        private final long bytes;

        private Snapshot(Path root, Map<String, Stamp> entries, String status, long bytes) {
            this.root = root;
            this.entries = entries;
            this.status = status;
            this.bytes = bytes;
        }

        static Snapshot unverified(String status) {
            return new Snapshot(null, Collections.emptyMap(), status, 0L);
        }

        String render(String boundary) {
            StringBuilder rows = new StringBuilder();
            MessageDigest digest = sha256();
            Base64.Encoder pathEncoder = Base64.getUrlEncoder().withoutPadding();
            for (Map.Entry<String, Stamp> entry : entries.entrySet()) {
                String path = pathEncoder.encodeToString(entry.getKey().getBytes(StandardCharsets.UTF_8));
                Stamp stamp = entry.getValue();
                String body = path + '\t' + stamp.size + '\t' + stamp.sha256 + '\n';
                digest.update(body.getBytes(StandardCharsets.US_ASCII));
                rows.append("# source-file\t").append(boundary).append('\t').append(body);
            }
            String seal = "RECORDED".equals(status) ? hex(digest.digest()) : "";
            return "# source-boundary\t" + boundary + '\t' + status + '\t' + entries.size() + '\t' + bytes + '\t' + seal
                    + '\n' + rows;
        }
    }
}
