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
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads, once per file, what the report needs from a Java source: the package its declaration names and its lines.
 * The package is taken from the first {@code package} declaration outside comments; a readable {@code .java} file
 * without one is in the default package ({@link #DEFAULT_PACKAGE}). Unreadable or non-Java files have no package.
 */
final class SourceFacts {
    static final String DEFAULT_PACKAGE = "(default)";
    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);
    private static final Pattern LINE_COMMENT = Pattern.compile("//[^\\n]*");
    private static final Pattern PACKAGE =
            Pattern.compile("\\bpackage\\s+([A-Za-z_$][\\w$]*(?:\\s*\\.\\s*[A-Za-z_$][\\w$]*)*)\\s*;");
    private static final Pattern SPACE = Pattern.compile("\\s+");
    private static final Pattern FIRST_OTHER_DECLARATION =
            Pattern.compile("\\b(?:import|class|interface|enum|record)\\b");

    private record Facts(String packageName, List<String> lines) {}

    private final Map<Path, Optional<Facts>> cache = new HashMap<>();

    /** {@return the package the file declares, {@link #DEFAULT_PACKAGE}, or {@code null} if it is not readable} */
    String packageOf(Path file) {
        return facts(file).map(Facts::packageName).orElse(null);
    }

    /**
     * {@return lines {@code line - context} to {@code line + context} (1-based, clipped) joined by LF, or {@code null}}
     */
    String region(Path file, int line, int context) {
        Optional<Facts> facts = facts(file);
        if (facts.isEmpty() || line <= 0) {
            return null;
        }
        List<String> lines = facts.get().lines();
        int from = Math.max(1, line - context);
        int to = Math.min(lines.size(), line + context);
        return from > to ? null : String.join("\n", lines.subList(from - 1, to));
    }

    private Optional<Facts> facts(Path file) {
        if (file == null || !file.getFileName().toString().endsWith(".java")) {
            return Optional.empty();
        }
        return cache.computeIfAbsent(file, SourceFacts::read);
    }

    private static Optional<Facts> read(Path file) {
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (MalformedInputException e) {
            try {
                text = Files.readString(file, StandardCharsets.ISO_8859_1);
            } catch (IOException again) {
                return Optional.empty();
            }
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
        return Optional.of(new Facts(packageName(text), text.lines().toList()));
    }

    /** {@return the declared package of a compilation unit's text, or {@link #DEFAULT_PACKAGE}} */
    static String packageName(String text) {
        String code = LINE_COMMENT
                .matcher(BLOCK_COMMENT.matcher(text).replaceAll(" "))
                .replaceAll(" ");
        Matcher declaration = PACKAGE.matcher(code);
        Matcher firstOther = FIRST_OTHER_DECLARATION.matcher(code);
        int limit = firstOther.find() ? firstOther.start() : code.length();
        return declaration.find() && declaration.start() < limit
                ? SPACE.matcher(declaration.group(1)).replaceAll("")
                : DEFAULT_PACKAGE;
    }
}
