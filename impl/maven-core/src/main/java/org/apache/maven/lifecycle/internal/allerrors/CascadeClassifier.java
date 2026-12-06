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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Marks records CASCADE when they name a symbol of a failed module they depend on. A record of module M is checked
 * against the failed upstream modules of M and, for test-source phases, against M's own main sources when M's
 * {@code compile} had errors. A module's symbols are the package names and top-level type names of its
 * {@code *.java} files (from their paths); names also declared by M itself are not counted. Records of tool
 * {@code maven} (no source position) are CASCADE when they name a suspect's artifactId.
 */
final class CascadeClassifier {
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)*");
    private static final Set<String> TEST_PHASES =
            Set.of("process-test-classes", "test-compile", "test", "integration-test");
    private static final int MAX_DEPTH = 64;

    /** Package names, top-level type FQNs and their simple names of one module. */
    record SymbolIndex(Set<String> packages, Set<String> types, Set<String> simpleNames) {
        static final SymbolIndex EMPTY = new SymbolIndex(Set.of(), Set.of(), Set.of());

        /** {@return the index of the {@code *.java} files under the roots; missing roots are skipped} */
        static SymbolIndex of(Collection<Path> roots) {
            Set<String> packages = new HashSet<>();
            Set<String> types = new HashSet<>();
            Set<String> simpleNames = new HashSet<>();
            for (Path root : roots) {
                if (root == null || !Files.isDirectory(root)) {
                    continue;
                }
                try (Stream<Path> files = Files.walk(root, MAX_DEPTH)) {
                    files.filter(file -> file.getFileName().toString().endsWith(".java"))
                            .forEach(file -> add(root.relativize(file), packages, types, simpleNames));
                } catch (IOException | UncheckedIOException e) {
                    // an unreadable root contributes no symbols
                }
            }
            return new SymbolIndex(Set.copyOf(packages), Set.copyOf(types), Set.copyOf(simpleNames));
        }

        private static void add(Path relative, Set<String> packages, Set<String> types, Set<String> simpleNames) {
            String file = relative.getFileName().toString();
            String simple = file.substring(0, file.length() - ".java".length());
            if (simple.equals("package-info") || simple.equals("module-info")) {
                return;
            }
            StringBuilder name = new StringBuilder();
            for (int i = 0; i < relative.getNameCount() - 1; i++) {
                name.append(i > 0 ? "." : "").append(relative.getName(i));
            }
            String pkg = name.toString();
            if (!pkg.isEmpty()) {
                packages.add(pkg);
            }
            types.add(pkg.isEmpty() ? simple : pkg + '.' + simple);
            simpleNames.add(simple);
        }

        /** {@return whether the token names a symbol of this index and not one of {@code own}} */
        boolean names(String token, SymbolIndex own) {
            if (token.indexOf('.') < 0) {
                return simpleNames.contains(token) && !own.simpleNames.contains(token);
            }
            if (packages.contains(token) && !own.packages.contains(token)) {
                return true;
            }
            for (int end = token.length(); end > 0; end = token.lastIndexOf('.', end - 1)) {
                String prefix = token.substring(0, end);
                if (types.contains(prefix)) {
                    return !own.types.contains(prefix);
                }
            }
            return false;
        }
    }

    private final Function<String, Collection<Path>> mainSourceRoots;
    private final Function<String, String> artifactIds;
    private final Map<String, SymbolIndex> indexes = new HashMap<>();

    /**
     * @param mainSourceRoots main compile source roots of a project key
     * @param artifactIds artifactId of a project key
     */
    CascadeClassifier(Function<String, Collection<Path>> mainSourceRoots, Function<String, String> artifactIds) {
        this.mainSourceRoots = mainSourceRoots;
        this.artifactIds = artifactIds;
    }

    /**
     * Classifies records.
     *
     * @param records the records
     * @param failedUpstreams the failed upstream project keys of a project key
     * @param mainCompileFailed project keys whose {@code compile} phase had errors
     * @return the records with their cascade flag set, in input order
     */
    List<DiagnosticRecord> classify(
            List<DiagnosticRecord> records,
            Function<String, Set<String>> failedUpstreams,
            Set<String> mainCompileFailed) {
        List<DiagnosticRecord> result = new ArrayList<>(records.size());
        for (DiagnosticRecord record : records) {
            Set<String> suspects = new LinkedHashSet<>(failedUpstreams.apply(record.projectKey()));
            boolean self = TEST_PHASES.contains(record.phase()) && mainCompileFailed.contains(record.projectKey());
            if (self) {
                suspects.add(record.projectKey());
            }
            result.add(record.withCascade(!suspects.isEmpty() && cascade(record, suspects, self)));
        }
        return result;
    }

    private boolean cascade(DiagnosticRecord record, Set<String> suspects, boolean self) {
        if (record.tool().equals("maven")) {
            return suspects.stream()
                    .map(artifactIds)
                    .anyMatch(artifactId -> artifactId != null
                            && Pattern.compile("(?<![\\w.-])" + Pattern.quote(artifactId) + "(?![\\w-])")
                                    .matcher(record.message())
                                    .find());
        }
        SymbolIndex own = self ? SymbolIndex.EMPTY : index(record.projectKey());
        List<SymbolIndex> suspectIndexes = suspects.stream().map(this::index).toList();
        Matcher token = TOKEN.matcher(record.message());
        while (token.find()) {
            String name = token.group();
            if (name.startsWith("compiler.") || name.startsWith("kindname.")) {
                continue;
            }
            for (SymbolIndex suspect : suspectIndexes) {
                if (suspect.names(name, own)) {
                    return true;
                }
            }
        }
        return false;
    }

    SymbolIndex index(String projectKey) {
        return indexes.computeIfAbsent(projectKey, key -> {
            Collection<Path> roots = mainSourceRoots.apply(key);
            return roots == null ? SymbolIndex.EMPTY : SymbolIndex.of(roots);
        });
    }
}
