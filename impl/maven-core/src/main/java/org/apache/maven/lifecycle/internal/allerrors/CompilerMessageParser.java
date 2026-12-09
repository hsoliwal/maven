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

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads one compiler message as maven-compiler-plugin logs it: {@code CompilerMessage.toString()}, which is
 * {@code file:[line,column] message}, {@code file:[line] message}, {@code file: message} or the bare message. With
 * {@code -XDrawDiagnostics} the message starts with javac's key, e.g.
 * {@code compiler.err.cant.resolve.location: kindname.class, Missing, , , (...)}; the key becomes the code and the
 * rest the message. The Maven-4-API compiler plugin logs {@code message} followed by a line
 * {@code at path[line,column]} (path relative to the root directory, possibly with ANSI styles); that form is read
 * too, unless the last line is a stack frame ({@code at java.base/...Foo.bar(Foo.java:1)}: a javac crash report).
 * Text that has neither a source position nor a javac key is not a diagnostic. javac's capture numbers
 * ({@code capture#N of ?}) are renumbered by first appearance ({@link #stableCaptures(String)}).
 */
final class CompilerMessageParser {
    private static final Pattern POSITIONED = Pattern.compile("^(.+?):\\[(\\d+)(?:,(\\d+))?] (.*)$", Pattern.DOTALL);
    private static final Pattern FILE_ONLY = Pattern.compile("^(.+?\\.java): (.*)$", Pattern.DOTALL);
    private static final Pattern RAW =
            Pattern.compile("^(compiler\\.(err|warn|note|misc)\\.[A-Za-z0-9_.\\-]+)(?::\\s?(.*))?$", Pattern.DOTALL);
    private static final Pattern WINDOWS_URI_PATH = Pattern.compile("^/[A-Za-z]:/.*");
    private static final Pattern ANSI = Pattern.compile("\\x1B\\[[0-9;]*m");
    private static final Pattern V4 =
            Pattern.compile("^(.*?)\\R[ \\t]+at ([^\\r\\n]+?)(?:\\[(\\d*)(?:,(\\d+))?])?\\s*$", Pattern.DOTALL);
    private static final Pattern STACK_FRAME = Pattern.compile("^\\S+\\([^()]*\\)$");
    private static final Pattern CAPTURE = Pattern.compile("\\bcapture#(\\d+)");

    /**
     * One parsed compiler message.
     *
     * @param file the path as printed, {@code /}-separated, or {@code null}
     * @param line the line or 0
     * @param column the column or 0
     * @param severity the severity from the javac key, or the log level's
     * @param code the javac key or {@code null}
     * @param message the message without key
     */
    record Parsed(String file, int line, int column, String severity, String code, String message) {}

    private CompilerMessageParser() {}

    /**
     * Parses a message the compiler mojo logged at error or warning level.
     *
     * @param text the logged text
     * @param levelSeverity {@link DiagnosticRecord#ERROR} or {@link DiagnosticRecord#WARNING}
     * @return the diagnostic, or empty when the text is not one
     */
    static Optional<Parsed> parse(String text, String levelSeverity) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        String body = ANSI.matcher(text).replaceAll("").strip();
        String file = null;
        int line = 0;
        int column = 0;
        Matcher v4 = V4.matcher(body);
        Matcher positioned = POSITIONED.matcher(body);
        Matcher fileOnly = FILE_ONLY.matcher(body);
        if (v4.matches() && !STACK_FRAME.matcher(v4.group(2).strip()).matches()) {
            file = v4.group(2).strip();
            line = v4.group(3) != null && !v4.group(3).isEmpty() ? Integer.parseInt(v4.group(3)) : 0;
            column = v4.group(4) != null ? Integer.parseInt(v4.group(4)) : 0;
            body = v4.group(1).strip();
        } else if (positioned.matches()) {
            file = positioned.group(1);
            line = Integer.parseInt(positioned.group(2));
            column = positioned.group(3) != null ? Integer.parseInt(positioned.group(3)) : 0;
            body = positioned.group(4).strip();
        } else if (fileOnly.matches()) {
            file = fileOnly.group(1);
            body = fileOnly.group(2).strip();
        }
        String code = null;
        String severity = levelSeverity;
        Matcher raw = RAW.matcher(body);
        if (raw.matches()) {
            code = raw.group(1);
            severity = severityOf(raw.group(2), levelSeverity);
            body = raw.group(3) != null ? raw.group(3).strip() : "";
        }
        if (file == null && code == null) {
            return Optional.empty();
        }
        return Optional.of(new Parsed(normalize(file), line, column, severity, code, stableCaptures(body)));
    }

    /**
     * {@return the message with javac's capture numbers renumbered 1, 2, ... by first appearance} javac's default
     * printer numbers a captured wildcard by its identity hash code modulo 997, so the same diagnostic read
     * {@code capture#3 of ?} or {@code capture#4 of ?} depending on the order javac met the sources (and with it the
     * checkout path).
     */
    static String stableCaptures(String message) {
        Matcher capture = CAPTURE.matcher(message);
        if (!capture.find()) {
            return message;
        }
        Map<String, String> ids = new HashMap<>();
        StringBuilder out = new StringBuilder();
        do {
            String id = ids.computeIfAbsent(capture.group(1), k -> Integer.toString(ids.size() + 1));
            capture.appendReplacement(out, "capture#" + id);
        } while (capture.find());
        capture.appendTail(out);
        return out.toString();
    }

    private static String severityOf(String kind, String levelSeverity) {
        return switch (kind) {
            case "err" -> DiagnosticRecord.ERROR;
            case "warn" -> DiagnosticRecord.WARNING;
            case "note" -> DiagnosticRecord.NOTE;
            default -> levelSeverity;
        };
    }

    /** {@return the path with {@code /} separators and without the URI slash before a drive letter} */
    static String normalize(String file) {
        if (file == null) {
            return null;
        }
        String path = file.strip().replace('\\', '/');
        return WINDOWS_URI_PATH.matcher(path).matches() ? path.substring(1) : path;
    }
}
