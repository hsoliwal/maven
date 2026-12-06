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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Selects which lint-all diagnostics are recorded. Filters never change what javac compiles: every source of
 * the module is still compiled, because types need their closure. They only choose the recorded rows.
 * <ul>
 * <li>packages: {@code a.b} selects that package only, {@code a.b.**} the package and its subpackages,
 * {@code **} every package;</li>
 * <li>includes/excludes: Ant-style globs ({@code **}, {@code *}, {@code ?}) on the file path relative to the
 * module base directory, with {@code /} separators;</li>
 * <li>codes: globs ({@code *}, {@code ?}) on {@code javax.tools.Diagnostic.getCode()}.</li>
 * </ul>
 * A source passes when it matches the package filter (if any) and the include/exclude filter (if any).
 * A diagnostic without a source file is not attributable to a slice and is recorded whenever its code passes.
 */
final class LintAllFilter {

    static final LintAllFilter NONE = new LintAllFilter(null, null, null, null);

    private final List<String> packages;
    private final List<Pattern> includes;
    private final List<Pattern> excludes;
    private final List<Pattern> codes;

    LintAllFilter(String packages, String includes, String excludes, String codes) {
        this.packages = split(packages);
        this.includes = globs(includes, true);
        this.excludes = globs(excludes, true);
        this.codes = globs(codes, false);
    }

    /** Whether any filter that restricts sources (packages, includes or excludes) is active. */
    boolean restrictsSources() {
        return !packages.isEmpty() || !includes.isEmpty() || !excludes.isEmpty();
    }

    /**
     * Whether the source file passes the source filters.
     *
     * @param modulePath path relative to the module base directory, with {@code /} separators
     * @param packageName the package derived from the path under its source root, or {@code null} if unknown
     */
    boolean matchesSource(String modulePath, String packageName) {
        if (!packages.isEmpty() && !matchesPackage(packageName)) {
            return false;
        }
        if (!includes.isEmpty() && !anyMatch(includes, modulePath)) {
            return false;
        }
        return excludes.isEmpty() || !anyMatch(excludes, modulePath);
    }

    /** Whether the diagnostic code passes the code filter; an unknown code passes only without a code filter. */
    boolean matchesCode(String code) {
        if (codes.isEmpty()) {
            return true;
        }
        return code != null && anyMatch(codes, code);
    }

    boolean matchesPackage(String packageName) {
        if (packageName == null) {
            return false;
        }
        for (String filter : packages) {
            if ("**".equals(filter)) {
                return true;
            } else if (filter.endsWith(".**")) {
                String base = filter.substring(0, filter.length() - 3);
                if (packageName.equals(base) || packageName.startsWith(base + ".")) {
                    return true;
                }
            } else if (packageName.equals(filter)) {
                return true;
            }
        }
        return false;
    }

    /** Human-readable form, used in logs. */
    String describe() {
        List<String> parts = new ArrayList<>();
        if (!packages.isEmpty()) {
            parts.add("packages=" + String.join(",", packages));
        }
        if (!includes.isEmpty()) {
            parts.add("includes=" + includes.size());
        }
        if (!excludes.isEmpty()) {
            parts.add("excludes=" + excludes.size());
        }
        if (!codes.isEmpty()) {
            parts.add("codes=" + codes.size());
        }
        return parts.isEmpty() ? "none" : String.join(" ", parts);
    }

    private static boolean anyMatch(List<Pattern> patterns, String value) {
        for (Pattern pattern : patterns) {
            if (pattern.matcher(value).matches()) {
                return true;
            }
        }
        return false;
    }

    private static List<String> split(String value) {
        if (value == null || value.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<String> parts = new ArrayList<>();
        for (String part : value.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                parts.add(trimmed);
            }
        }
        return Collections.unmodifiableList(parts);
    }

    private static List<Pattern> globs(String value, boolean paths) {
        List<Pattern> patterns = new ArrayList<>();
        for (String glob : split(value)) {
            patterns.add(Pattern.compile(paths ? pathGlob(glob) : codeGlob(glob)));
        }
        return Collections.unmodifiableList(patterns);
    }

    /** Ant-style path glob: {@code **}/ spans directories, {@code *} and {@code ?} stay within one segment. */
    static String pathGlob(String glob) {
        String g = glob.replace('\\', '/');
        if (g.endsWith("/")) {
            g = g + "**";
        }
        StringBuilder regex = new StringBuilder();
        int i = 0;
        while (i < g.length()) {
            char c = g.charAt(i);
            if (c == '*' && i + 1 < g.length() && g.charAt(i + 1) == '*') {
                if (i + 2 < g.length() && g.charAt(i + 2) == '/') {
                    regex.append("(?:.*/)?");
                    i += 3;
                } else {
                    regex.append(".*");
                    i += 2;
                }
            } else if (c == '*') {
                regex.append("[^/]*");
                i++;
            } else if (c == '?') {
                regex.append("[^/]");
                i++;
            } else {
                regex.append(Pattern.quote(String.valueOf(c)));
                i++;
            }
        }
        return regex.toString();
    }

    /** Code glob: {@code *} matches any run of characters, {@code ?} one character. */
    static String codeGlob(String glob) {
        StringBuilder regex = new StringBuilder();
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (c == '*') {
                regex.append(".*");
            } else if (c == '?') {
                regex.append('.');
            } else {
                regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return regex.toString();
    }
}
