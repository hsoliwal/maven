/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

// SPDX-License-Identifier: Apache-2.0
package io.synexia.maven.smart;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Immutable, bounded package and Maven-style file glob selection for lint-all. */
public final class AllSourceSelection {
    private static final int MAX_RULES = 64;
    private static final int MAX_RULE_LENGTH = 256;

    private final List<String> packages;
    private final List<String> includes;
    private final List<String> excludes;
    private final List<Pattern> includeMatchers;
    private final List<Pattern> excludeMatchers;

    private AllSourceSelection(List<String> packages, List<String> includes, List<String> excludes) {
        this.packages = List.copyOf(packages);
        this.includes = List.copyOf(includes);
        this.excludes = List.copyOf(excludes);
        this.includeMatchers = compile(includes);
        this.excludeMatchers = compile(excludes);
    }

    public static AllSourceSelection of(String packagePrefixes, String includes, String excludes) {
        List<String> pkg = split(packagePrefixes);
        List<String> in = split(includes);
        List<String> ex = split(excludes);
        for (String name : pkg) validatePackage(name);
        for (String glob : in) validateGlob(glob);
        for (String glob : ex) validateGlob(glob);
        return new AllSourceSelection(pkg, in, ex);
    }

    private static List<String> split(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        String[] parts = raw.split(",", -1);
        if (parts.length > MAX_RULES) throw new IllegalArgumentException("too many lint selectors");
        List<String> out = new ArrayList<>();
        for (String part : parts) {
            String rule = part.trim();
            if (rule.isEmpty() || rule.length() > MAX_RULE_LENGTH || rule.chars().anyMatch(c -> c < 32 || c == 127)) {
                throw new IllegalArgumentException("invalid lint selector");
            }
            out.add(rule);
        }
        return List.copyOf(out);
    }

    private static void validatePackage(String raw) {
        if (raw.equals("*") || raw.equals("(default)")) return;
        String prefix = raw.endsWith(".*") ? raw.substring(0, raw.length() - 2) : raw;
        for (String segment : prefix.split("\\.", -1)) {
            if (segment.isEmpty() || !Character.isJavaIdentifierStart(segment.codePointAt(0))) {
                throw new IllegalArgumentException("invalid Java package prefix: " + raw);
            }
            for (int i = Character.charCount(segment.codePointAt(0)); i < segment.length();) {
                int cp = segment.codePointAt(i);
                if (!Character.isJavaIdentifierPart(cp)) throw new IllegalArgumentException("invalid Java package prefix: " + raw);
                i += Character.charCount(cp);
            }
        }
    }

    private static void validateGlob(String glob) {
        if (glob.startsWith("/") || glob.contains("\\") || glob.contains(":")
                || glob.contains("..") || glob.contains("//") || glob.contains("{") || glob.contains("}")) {
            throw new IllegalArgumentException("invalid project-relative lint glob: " + glob);
        }
        if (glob.startsWith("./") || glob.endsWith("/")) {
            throw new IllegalArgumentException("lint globs must name files: " + glob);
        }
    }

    private static List<Pattern> compile(List<String> globs) {
        List<Pattern> out = new ArrayList<>();
        for (String glob : globs) {
            StringBuilder regex = new StringBuilder("^");
            for (int i = 0; i < glob.length(); i++) {
                char c = glob.charAt(i);
                if (c == '*') {
                    if (i + 1 < glob.length() && glob.charAt(i + 1) == '*') {
                        i++;
                        if (i + 1 < glob.length() && glob.charAt(i + 1) == '/') {
                            regex.append("(?:.*/)?");
                            i++;
                        } else regex.append(".*");
                    } else regex.append("[^/]*");
                } else if (c == '?') regex.append("[^/]");
                else {
                    if (".[]()^$+|".indexOf(c) >= 0) regex.append('\\');
                    regex.append(c);
                }
            }
            out.add(Pattern.compile(regex.append('$').toString()));
        }
        return List.copyOf(out);
    }

    public boolean includesPath(String slashRelativePath) {
        return (includeMatchers.isEmpty() || matches(includeMatchers, slashRelativePath))
                && !matches(excludeMatchers, slashRelativePath);
    }

    public boolean includesPackage(String declaredPackage) {
        if (packages.isEmpty() || packages.contains("*")) return true;
        for (String raw : packages) {
            if (raw.equals("(default)")) {
                if (declaredPackage.isEmpty()) return true;
                continue;
            }
            String prefix = raw.endsWith(".*") ? raw.substring(0, raw.length() - 2) : raw;
            if (declaredPackage.equals(prefix) || declaredPackage.startsWith(prefix + ".")) return true;
        }
        return false;
    }

    public boolean restrictsPackages() {
        return !packages.isEmpty() && !packages.contains("*");
    }

    private static boolean matches(List<Pattern> matchers, String path) {
        for (Pattern matcher : matchers) if (matcher.matcher(path).matches()) return true;
        return false;
    }

    public String json() {
        return "{\"packages\":" + array(packages) + ",\"includes\":" + array(includes)
                + ",\"excludes\":" + array(excludes) + "}";
    }

    private static String array(List<String> rules) {
        StringBuilder out = new StringBuilder("[");
        for (String rule : rules) {
            if (out.length() > 1) out.append(',');
            out.append(TinyJson.quote(rule));
        }
        return out.append(']').toString();
    }
}
