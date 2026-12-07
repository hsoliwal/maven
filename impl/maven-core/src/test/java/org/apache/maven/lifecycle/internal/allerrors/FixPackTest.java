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
package org.apache.maven.lifecycle.internal.allerrors;

// SPDX-FileCopyrightText: 2026 Hitesh Soliwal and Contributors to the Synexia Project
// SPDX-License-Identifier: Apache-2.0

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FixPackTest {
    @TempDir
    Path root;

    private static DiagnosticRecord record(
            String key, String module, String file, int line, String severity, String message, boolean cascade) {
        return new DiagnosticRecord(
                key,
                module,
                "compile",
                "javac",
                file,
                line,
                3,
                severity,
                "compiler.err.x",
                message,
                cascade,
                "p",
                null);
    }

    private static List<String> lines(Path file) throws Exception {
        return Files.readAllLines(file, StandardCharsets.UTF_8);
    }

    @Test
    void rootsFirstRankedByExplainedCascadesWithContextAndChunkChecksums() throws Exception {
        Files.createDirectories(root.resolve("core/src"));
        Files.writeString(
                root.resolve("core/src/Base.java"),
                IntStream.rangeClosed(1, 20).mapToObj(i -> "line " + i).collect(Collectors.joining("\n")));
        List<FixPack.Entry> entries = List.of(
                new FixPack.Entry(
                        record("g:core:1", "core", "core/src/Other.java", 2, "error", "x", false), null, null),
                new FixPack.Entry(
                        record("g:core:1", "core", "core/src/Base.java", 10, "error", "cannot find Gone", false),
                        null,
                        null),
                new FixPack.Entry(
                        record("g:app:1", "app", "app/src/App.java", 5, "error", "Base missing", true),
                        "g:core:1",
                        "Base"),
                new FixPack.Entry(
                        record("g:app:1", "app", "app/src/App2.java", 7, "error", "Base again", true),
                        "g:core:1",
                        "Base"),
                new FixPack.Entry(record("g:app:1", "app", "app/src/App.java", 9, "warning", "w", false), null, null),
                new FixPack.Entry(record("g:mod:1", "mod", "-", 0, "error", "enforcer failed", false), null, null));
        FixPack.Summary summary = FixPack.write(
                root.resolve("out"),
                root,
                entries,
                Map.of("g:mod:1", "mod"),
                new FixPack.Settings(Set.of("error"), 60_000, 3));

        assertEquals(1, summary.chunks());
        assertEquals(3, summary.roots(), "the warning is not selected");
        assertEquals(2, summary.cascades());
        List<String> jsonl = lines(root.resolve("out/FIXPACK.jsonl"));
        assertTrue(jsonl.get(0).startsWith("{\"type\": \"fixpack\""));
        assertTrue(jsonl.get(1).startsWith("{\"type\": \"chunk\", \"chunk\": 1"));
        assertTrue(jsonl.get(2).contains("\"file\": \"core/src/Base.java\""), "root explaining 2 cascades first");
        assertTrue(jsonl.get(2).contains("\"explains\": 2"));
        assertTrue(jsonl.get(2).contains("\"start\": 7, \"lines\": [\"line 7\""), "+-3 lines of context");
        assertTrue(jsonl.get(3).contains("core/src/Other.java"));
        assertTrue(jsonl.get(4).contains("\"file\": \"mod/pom.xml\""), "module-level row goes to the module pom");
        assertTrue(jsonl.get(5).contains("\"kind\": \"CASCADE\""), "cascade-only files last");

        byte[] chunk = Files.readAllBytes(root.resolve("out/chunks/FIXPACK-0001.jsonl"));
        assertTrue(jsonl.get(1).contains("\"sha256\": \"" + FixPack.sha256(chunk) + "\""));
        assertTrue(jsonl.get(1).contains("\"files\": [\"core/src/Base.java\", \"core/src/Other.java\""));
        assertTrue(Files.readString(root.resolve("out/FIXPACK.md")).contains("| 2 | 0 | `core/src/Base.java:10`"));
        assertTrue(Files.isRegularFile(root.resolve("out/chunks/FIXPACK-0001.md")));
    }

    @Test
    void chunksStayWithinTheBoundAndSplitLargeFiles() throws Exception {
        List<FixPack.Entry> entries = new ArrayList<>();
        for (int i = 1; i <= 60; i++) {
            entries.add(new FixPack.Entry(
                    record("g:a:1", "a", "a/F" + (i % 3) + ".java", i, "error", "m".repeat(150), false), null, null));
        }
        FixPack.Summary summary = FixPack.write(
                root.resolve("small"), root, entries, Map.of(), new FixPack.Settings(Set.of("error"), 2048, 3));
        assertTrue(summary.chunks() > 3);
        try (var chunks = Files.list(root.resolve("small/chunks"))) {
            for (Path chunk :
                    chunks.filter(p -> p.toString().endsWith(".jsonl")).toList()) {
                assertTrue(Files.size(chunk) <= 2048, chunk + " exceeds the bound");
            }
        }
        long records = lines(root.resolve("small/FIXPACK.jsonl")).stream()
                .filter(l -> l.startsWith("{\"type\": \"file\""))
                .mapToLong(l -> l.split("\"kind\"", -1).length - 1)
                .sum();
        assertEquals(60, records, "every record is in exactly one chunk");
    }

    @Test
    void lintRowsNeverExplainCascadesAndChunksShowContext() throws Exception {
        Files.createDirectories(root.resolve("core"));
        Files.writeString(root.resolve("core/Base.java"), "a\nb\nc\nd\ne\n");
        DiagnosticRecord lint = new DiagnosticRecord(
                "g:core:1",
                "core",
                "validate",
                "checkstyle",
                "core/Base.java",
                2,
                1,
                "error",
                "X",
                "s",
                false,
                "p",
                null);
        List<FixPack.Entry> entries = List.of(
                new FixPack.Entry(lint, null, null),
                new FixPack.Entry(
                        record("g:app:1", "app", "app/App.java", 1, "error", "Base", true), "g:core:1", "Base"));
        FixPack.write(root.resolve("lint"), root, entries, Map.of(), new FixPack.Settings(Set.of("error"), 60_000, 1));
        List<String> jsonl = lines(root.resolve("lint/FIXPACK.jsonl"));
        assertTrue(jsonl.get(2).contains("\"tool\": \"checkstyle\"")
                && jsonl.get(2).contains("\"explains\": 0"));
        String chunk = Files.readString(root.resolve("lint/chunks/FIXPACK-0001.md"));
        assertTrue(chunk.contains(">    2| b"), "the record's line is marked in its context block");
        assertTrue(chunk.contains("     1| a") && chunk.contains("     3| c"));
    }
}
