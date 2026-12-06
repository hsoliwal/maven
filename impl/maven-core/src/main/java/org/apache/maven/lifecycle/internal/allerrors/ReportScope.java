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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.apache.maven.execution.MavenSession;

/**
 * Which diagnostics an all-errors report contains. Every module and file is still compiled and linted; the scope
 * only selects the reported records. Selectors combine with AND; values of one selector with OR.
 *
 * <ul>
 *   <li>{@code packages}: globs over the package declared by the record's source file; {@code *} is one package
 *       segment, {@code **} any number (including none), so {@code a.b.**} is {@code a.b} and all its subpackages
 *       and {@code a.b.*} its direct subpackages;</li>
 *   <li>{@code includes}/{@code excludes}: Ant-style globs over the file path relative to the top-level project
 *       directory or to the module directory; {@code **}{@code /} is any number of directories;</li>
 *   <li>{@code keys}: globs over the diagnostic key, {@code *} any text, e.g. {@code compiler.err.*}.</li>
 * </ul>
 *
 * A record without a source file (a module failure) has no package or path, so it is outside a scope that has
 * package or path selectors.
 */
record ReportScope(
        List<String> packages, List<String> includes, List<String> excludes, List<String> keys, String patterns) {

    static final ReportScope ALL = new ReportScope(List.of(), List.of(), List.of(), List.of(), null);

    ReportScope {
        packages = List.copyOf(packages);
        includes = List.copyOf(includes);
        excludes = List.copyOf(excludes);
        keys = List.copyOf(keys);
    }

    /** {@return the scope given by the session's properties} */
    static ReportScope of(MavenSession session) {
        String patterns = AllErrorsMode.property(session, AllErrorsMode.PATTERNS);
        return new ReportScope(
                AllErrorsMode.list(session, AllErrorsMode.PACKAGES),
                AllErrorsMode.list(session, AllErrorsMode.INCLUDES),
                AllErrorsMode.list(session, AllErrorsMode.EXCLUDES),
                AllErrorsMode.list(session, AllErrorsMode.KEYS),
                patterns == null || patterns.isBlank() ? null : patterns.trim());
    }

    /** {@return whether the scope selects everything} */
    boolean isAll() {
        return packages.isEmpty() && includes.isEmpty() && excludes.isEmpty() && keys.isEmpty();
    }

    /**
     * Tests a record.
     *
     * @param packageName the package of the record's source file, or {@code null}
     * @param file the path relative to the top-level project directory, or {@code null}
     * @param moduleFile the path relative to the module directory, or {@code null}
     * @param key the diagnostic key, or {@code null}
     * @return whether the record is reported
     */
    boolean accepts(String packageName, String file, String moduleFile, String key) {
        if (!packages.isEmpty()
                && (packageName == null
                        || packages.stream()
                                .noneMatch(
                                        g -> packageGlob(g).matcher(packageName).matches()))) {
            return false;
        }
        boolean hasFile = file != null;
        if (!includes.isEmpty() && (!hasFile || includes.stream().noneMatch(g -> pathMatches(g, file, moduleFile)))) {
            return false;
        }
        if (!excludes.isEmpty() && (!hasFile || excludes.stream().anyMatch(g -> pathMatches(g, file, moduleFile)))) {
            return false;
        }
        return keys.isEmpty()
                || (key != null
                        && keys.stream().anyMatch(g -> keyGlob(g).matcher(key).matches()));
    }

    private static boolean pathMatches(String glob, String file, String moduleFile) {
        Pattern pattern = pathGlob(glob);
        return pattern.matcher(file).matches()
                || (moduleFile != null && pattern.matcher(moduleFile).matches());
    }

    /** {@return the selectors in report form, in a fixed order} */
    Map<String, String> describe() {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("packages", String.join(",", packages));
        out.put("includes", String.join(",", includes));
        out.put("excludes", String.join(",", excludes));
        out.put("keys", String.join(",", keys));
        out.put("patterns", patterns != null ? patterns : "");
        return out;
    }

    /** {@code *} one package segment, {@code **} any number of segments. */
    static Pattern packageGlob(String glob) {
        StringBuilder regex = new StringBuilder();
        String[] segments = glob.split("[.]", -1);
        boolean separatorNeeded = false;
        for (int i = 0; i < segments.length; i++) {
            if (!segments[i].equals("**")) {
                regex.append(separatorNeeded ? "[.]" : "").append(segmentRegex(segments[i]));
                separatorNeeded = true;
            } else if (i == 0) {
                // leading: any segments, each followed by its dot (or anything at all when alone)
                regex.append(segments.length == 1 ? ".*" : "(?:[^.]+[.])*");
            } else {
                // inner or trailing: any segments, each preceded by its dot
                regex.append("(?:[.][^.]+)*");
            }
        }
        return Pattern.compile(regex.toString());
    }

    private static String segmentRegex(String segment) {
        StringBuilder out = new StringBuilder();
        for (char c : segment.toCharArray()) {
            out.append(c == '*' ? "[^.]*" : c == '?' ? "[^.]" : Pattern.quote(String.valueOf(c)));
        }
        return out.toString();
    }

    /** Ant-style: {@code **}{@code /} any directories, {@code **} any text, {@code *} within a name, {@code ?} one character. */
    static Pattern pathGlob(String glob) {
        String text = glob.replace('\\', '/');
        StringBuilder regex = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '*' && i + 1 < text.length() && text.charAt(i + 1) == '*') {
                boolean slash = i + 2 < text.length() && text.charAt(i + 2) == '/';
                regex.append(slash ? "(?:.*/)?" : ".*");
                i += slash ? 2 : 1;
            } else if (c == '*') {
                regex.append("[^/]*");
            } else if (c == '?') {
                regex.append("[^/]");
            } else {
                regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return Pattern.compile(regex.toString());
    }

    /** {@code *} any text, {@code ?} one character. */
    static Pattern keyGlob(String glob) {
        StringBuilder regex = new StringBuilder();
        for (char c : glob.toCharArray()) {
            regex.append(c == '*' ? ".*" : c == '?' ? "." : Pattern.quote(String.valueOf(c)));
        }
        return Pattern.compile(regex.toString());
    }
}
