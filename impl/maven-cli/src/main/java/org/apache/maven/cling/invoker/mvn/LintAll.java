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
package org.apache.maven.cling.invoker.mvn;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Collectors;

/**
 * The one owner of the {@code --lint-all} property names and of the lenient plugin defaults it applies.
 * <p>
 * {@code --lint-all} makes one build report every compile diagnostic: the reactor keeps going past failed
 * modules, the compiler records every diagnostic of a module instead of stopping at the first failure, and
 * verification plugins report instead of failing. The lenient defaults below are applied only to keys that the
 * user did not set as a user or system property, so an explicit value always wins.
 */
public final class LintAll {

    /** User property that tells plugins lint-all mode is active. */
    public static final String ENABLED = "maven.lintAll";

    /** Comma-separated package filters: {@code pkg} (that package) or {@code pkg.**} (package and subpackages). */
    public static final String PACKAGES = "maven.lintAll.packages";

    /** Comma-separated Ant-style file globs, relative to the module base directory, to record. */
    public static final String INCLUDES = "maven.lintAll.includes";

    /** Comma-separated Ant-style file globs, relative to the module base directory, not to record. */
    public static final String EXCLUDES = "maven.lintAll.excludes";

    /** Comma-separated globs on the javac diagnostic code, e.g. {@code compiler.err.cant.resolve*}. */
    public static final String CODES = "maven.lintAll.codes";

    /** Opt-in javac lint categories, e.g. {@code all}: adds {@code -Xlint:<value>}; off by default. */
    public static final String JAVAC_LINT = "maven.lintAll.javacLint";

    /** Cap for javac {@code -Xmaxerrs}/{@code -Xmaxwarns}; {@code m3.quality.maxdiags} is honoured too. */
    public static final String MAX_DIAGNOSTICS = "maven.lintAll.maxDiagnostics";

    /** The filter keys, in the order they are echoed in the reports. */
    public static final List<String> FILTER_KEYS = List.of(PACKAGES, INCLUDES, EXCLUDES, CODES);

    /**
     * Lenient defaults for common verification plugins. Each entry is set as a user property only when the user
     * has not set that key, so these plugins report every finding and let the build continue. Extend this table to
     * cover more plugins; it is the only place that lists them.
     */
    public static final Map<String, String> LENIENT_DEFAULTS = lenientDefaults();

    private LintAll() {}

    private static Map<String, String> lenientDefaults() {
        Map<String, String> defaults = new LinkedHashMap<>();
        defaults.put("maven.compiler.failOnError", "false");
        defaults.put("maven.test.failure.ignore", "true");
        defaults.put("checkstyle.failOnViolation", "false");
        defaults.put("checkstyle.failsOnError", "false");
        defaults.put("pmd.failOnViolation", "false");
        defaults.put("cpd.failOnViolation", "false");
        defaults.put("maven.javadoc.failOnError", "false");
        defaults.put("enforcer.fail", "false");
        defaults.put("rat.ignoreErrors", "true");
        defaults.put("spotbugs.failOnError", "false");
        return Collections.unmodifiableMap(defaults);
    }

    /**
     * Applies lint-all mode to the request properties: sets {@link #ENABLED} and every
     * {@linkplain #LENIENT_DEFAULTS lenient default} whose key is neither a user nor a system property.
     *
     * @param userProperties the request user properties, changed in place
     * @param systemProperties the request system properties, only read
     * @return the keys of the lenient defaults that were applied, in table order
     */
    public static List<String> apply(Properties userProperties, Properties systemProperties) {
        userProperties.setProperty(ENABLED, Boolean.TRUE.toString());
        List<String> applied = new ArrayList<>();
        for (Map.Entry<String, String> entry : LENIENT_DEFAULTS.entrySet()) {
            String key = entry.getKey();
            if (!userProperties.containsKey(key) && !systemProperties.containsKey(key)) {
                userProperties.setProperty(key, entry.getValue());
                applied.add(key);
            }
        }
        return applied;
    }

    /**
     * Rejects explicit Maven publishing goals before lenient diagnostic options are applied.
     *
     * <p>Check the effective goal list after Maven settings alias expansion. This protects
     * explicit install/deploy/site-deploy invocations (including plugin-qualified goals and
     * execution ids), regardless of -fn or whether diagnostic mode was enabled with a flag
     * or a compiler property. It is not a model of arbitrary POM-bound plugin side effects.
     */
    public static void rejectPublicationGoals(List<String> goals) {
        for (String goal : goals) {
            if (goal == null || goal.isBlank()) {
                throw new IllegalArgumentException("--lint-all requires a nonempty Maven goal");
            }
            String normalized = goal.strip().toLowerCase(Locale.ROOT);
            int executionId = normalized.indexOf('@');
            if (executionId >= 0) {
                normalized = normalized.substring(0, executionId);
            }
            String action = normalized.substring(normalized.lastIndexOf(':') + 1);
            boolean publication =
                    switch (action) {
                        case "install", "install-file", "deploy", "deploy-file", "site-deploy" -> true;
                        default -> false;
                    };
            boolean release = ("prepare".equals(action) || "perform".equals(action))
                    && (normalized.startsWith("release:") || normalized.contains(":maven-release-plugin:"));
            if (publication || release) {
                throw new IllegalArgumentException("--lint-all is diagnostic-only; publishing goal is prohibited: "
                        + goal + ". Run a separate verified build without --lint-all.");
            }
        }
    }

    /**
     * Returns the active filters as {@code key=value} pairs, or an empty list when the report is unfiltered.
     */
    public static List<String> activeFilters(Properties userProperties, Properties systemProperties) {
        List<String> filters = new ArrayList<>();
        for (String key : FILTER_KEYS) {
            String value = property(userProperties, systemProperties, key);
            if (value != null && !value.isBlank()) {
                filters.add(key + "=" + value.trim());
            }
        }
        return filters;
    }

    static String property(Properties userProperties, Properties systemProperties, String key) {
        String value = userProperties != null ? userProperties.getProperty(key) : null;
        if (value == null && systemProperties != null) {
            value = systemProperties.getProperty(key);
        }
        return value;
    }

    /**
     * The {@code --lint-all} help text, generated from this class so the documented defaults cannot drift.
     */
    public static String helpText() {
        return "Lint all sources in one build: continue past failed modules (fail-never unless -ff, -fae or -fn"
                + " is given), have the compiler record every diagnostic of each module in"
                + " target/lint-all/javac-diagnostics.tsv, and write target/lint-all/REPORT.tsv and REPORT.md under"
                + " the top-level project. Sets -D" + ENABLED + "=true and, unless already set, "
                + LENIENT_DEFAULTS.entrySet().stream()
                        .map(e -> e.getKey() + "=" + e.getValue())
                        .collect(Collectors.joining(", "))
                + ". Optional: -D" + PACKAGES + "=a.b,a.c.** -D" + INCLUDES + "=**/*Foo*.java -D" + EXCLUDES
                + "=... -D" + CODES + "=compiler.err.cant.resolve* select what is recorded (javac still compiles"
                + " every source); -D" + JAVAC_LINT + "=all adds -Xlint:all.";
    }
}
