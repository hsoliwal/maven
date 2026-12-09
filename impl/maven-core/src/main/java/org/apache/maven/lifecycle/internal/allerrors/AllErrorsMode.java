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

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

import org.apache.maven.execution.MavenSession;

/**
 * Switches of the opt-in all-errors mode: one build compiles every reachable module, keeps javac going past its
 * default limits, defers compiler failures to the end of each module and writes every diagnostic of the reactor to
 * one report ({@code target/all-errors/DIAGNOSTICS.tsv} and {@code .json} of the top-level project).
 *
 * <p>Every switch is a user (or system) property, so the mode also works without the {@code --all-errors} and
 * {@code --lint-all} command line options. Without {@link #ENABLED} or {@link #LINT} the build is unchanged.
 */
public final class AllErrorsMode {
    /** Enables the mode ({@code --all-errors}). */
    public static final String ENABLED = "maven.allErrors";

    /** Enables the mode and adds {@code -Xlint:all -Xdoclint:all} and {@code showWarnings} ({@code --lint-all}). */
    public static final String LINT = "maven.allErrors.lint";

    /** javac {@code should-stop.ifError} policy, {@code FLOW} by default; {@code none} leaves javac's default. */
    public static final String SHOULD_STOP = "maven.allErrors.shouldStop";

    /**
     * javac {@code compilePolicy}, {@code simple} by default: a compilation with errors writes no class file, so the
     * classes that tests and dependants see do not depend on the order javac gets the sources in (with javac's
     * default {@code bytodo}, class files are written up to the first class with an error, and some
     * maven-compiler-plugin versions pass the sources in hash order of their absolute paths). {@code none} leaves
     * javac's default.
     */
    public static final String COMPILE_POLICY = "maven.allErrors.compilePolicy";

    /**
     * Source order of maven-compiler-plugin 3.x: {@code sorted} (default) gives plugins up to 3.12.1 the plexus-compiler
     * of 3.13.0, which passes sources to javac in sorted order, so the order no longer follows the checkout directory;
     * {@code plugin} keeps each plugin's own ({@link SourceOrder}).
     */
    public static final String SOURCE_ORDER = "maven.allErrors.sourceOrder";

    /** Report scope: comma-separated package globs ({@code *} one segment, {@code **} any number of segments). */
    public static final String PACKAGES = "maven.allErrors.packages";

    /** Report scope: comma-separated Ant-style path globs a source file must match, e.g. {@code **}{@code /M3*.java}. */
    public static final String INCLUDES = "maven.allErrors.includes";

    /** Report scope: comma-separated Ant-style path globs a source file must not match. */
    public static final String EXCLUDES = "maven.allErrors.excludes";

    /** Report scope: comma-separated diagnostic key globs ({@code *} matches any text), e.g. {@code compiler.err.*}. */
    public static final String KEYS = "maven.allErrors.keys";

    /** A census rule table (id, category, name, regex, canonical_candidate, caveat) to tag diagnostics with. */
    public static final String PATTERNS = "maven.allErrors.patterns";

    /** Lines of source before and after a diagnostic's line that pattern rules are matched against (default 0). */
    public static final String PATTERN_CONTEXT = "maven.allErrors.patternContext";

    /**
     * Mojo failures deferred to the end of the module: comma-separated {@code artifactId:goal} globs ({@code *} any
     * text), {@code *} (default) for every mojo outside {@code install}/{@code deploy}, {@code none} for none.
     */
    public static final String GATES = "maven.allErrors.gates";

    /** Where DocLint runs with lint-all: {@code pass} (default, a separate javac pass), {@code inline}, {@code off}. */
    public static final String DOCLINT = "maven.allErrors.doclint";

    /** Enables the fix-pack ({@code --fix-pack[=DIR]}); the value is the directory, blank for the default one. */
    public static final String FIX_PACK = "maven.allErrors.fixPack";

    /** Upper bound of one fix-pack chunk in bytes of JSONL (default 60000). */
    public static final String FIX_PACK_CHUNK_BYTES = "maven.allErrors.fixPack.chunkBytes";

    /** Source lines before and after each fix-pack record (default 3). */
    public static final String FIX_PACK_CONTEXT = "maven.allErrors.fixPack.context";

    /** Severities in the fix-pack, comma-separated (default {@code error}, with lint-all {@code error,warning}). */
    public static final String FIX_PACK_SEVERITIES = "maven.allErrors.fixPack.severities";

    /**
     * With lint-all, whether configured linters are widened to test sources (default {@code true}); {@code false}
     * keeps each project's own test-source setting (checkstyle runs every event through its suppression filters, so
     * test sources a project suppresses wholesale can cost hours on a large module).
     */
    public static final String LINT_TESTS = "maven.allErrors.lintTests";

    /**
     * Crash isolation, off by default: when javac crashes in a compiler execution, the execution runs again on subsets
     * of its sources to find the files javac crashes on, then on all its other sources; what that run reports beyond
     * the crashed run is reported with {@code isolated=true} ({@link CrashIsolation}). The report identity records it.
     */
    public static final String CRASH_ISOLATION = "maven.allErrors.crashIsolation";

    /**
     * Supertype cascades, off by default: a javac error whose message names no symbol but that rests on a supertype,
     * argument or parameter type made erroneous by a failed upstream module is marked CASCADE
     * ({@link SupertypeCascade}). The report identity records it.
     */
    public static final String SUPERTYPE_CASCADE = "maven.allErrors.supertypeCascade";

    static final String DEFAULT_SHOULD_STOP = "FLOW";

    static final String DEFAULT_COMPILE_POLICY = "simple";

    private AllErrorsMode() {}

    /**
     * {@return whether the all-errors mode is enabled for the session}
     *
     * @param session the session, may be {@code null}
     */
    public static boolean isEnabled(MavenSession session) {
        return flag(session, ENABLED) || flag(session, LINT);
    }

    /**
     * {@return whether lint-all is enabled for the session}
     *
     * @param session the session, may be {@code null}
     */
    public static boolean isLint(MavenSession session) {
        return flag(session, LINT);
    }

    /**
     * {@return whether the fix-pack is requested for the session}
     *
     * @param session the session, may be {@code null}
     */
    public static boolean isFixPack(MavenSession session) {
        return isEnabled(session) && property(session, FIX_PACK) != null;
    }

    /** {@return whether lint-all widens configured linters to test sources; {@code false} without lint-all} */
    static boolean isLintTests(MavenSession session) {
        String value = property(session, LINT_TESTS);
        return isLint(session) && (value == null || value.isBlank() || Boolean.parseBoolean(value.trim()));
    }

    /** {@return whether crash isolation is on ({@link #CRASH_ISOLATION}); {@code false} outside the mode} */
    static boolean isCrashIsolation(MavenSession session) {
        return isEnabled(session) && flag(session, CRASH_ISOLATION);
    }

    /** {@return whether supertype cascades are on ({@link #SUPERTYPE_CASCADE}); {@code false} outside the mode} */
    static boolean isSupertypeCascade(MavenSession session) {
        return isEnabled(session) && flag(session, SUPERTYPE_CASCADE);
    }

    /** {@return the DocLint placement: {@code pass}, {@code inline} or {@code off}; {@code off} without lint-all} */
    static String doclint(MavenSession session) {
        if (!isLint(session)) {
            return "off";
        }
        String value = property(session, DOCLINT);
        String mode = value == null || value.isBlank() ? "pass" : value.trim().toLowerCase(Locale.ROOT);
        return List.of("pass", "inline", "off").contains(mode) ? mode : "pass";
    }

    /** {@return the javac should-stop policy to pass, or {@code null} to pass none} */
    static String shouldStop(MavenSession session) {
        String value = property(session, SHOULD_STOP);
        if (value == null || value.isBlank()) {
            return DEFAULT_SHOULD_STOP;
        }
        String policy = value.trim().toUpperCase(Locale.ROOT);
        return policy.equals("NONE") ? null : policy;
    }

    /** {@return the javac compile policy to pass, or {@code null} to pass none} */
    static String compilePolicy(MavenSession session) {
        String value = property(session, COMPILE_POLICY);
        if (value == null || value.isBlank()) {
            return DEFAULT_COMPILE_POLICY;
        }
        String policy = value.trim().toLowerCase(Locale.ROOT);
        return policy.equals("none") ? null : policy;
    }

    /**
     * {@return the build and switches of the session for the report header: {@code maven.home} is the distribution,
     * named by its content; its directory name and the checkout root are informational}
     *
     * @param session the session
     * @param rootPath the absolute checkout root, or {@code null}
     * @param root how messages are made independent of the checkout root
     */
    static ReportIdentity identity(MavenSession session, Path rootPath, CheckoutRoot root) {
        String mavenHome = property(session, "maven.home");
        return new ReportIdentity(
                ReportIdentity.buildCommit(),
                DistId.of(mavenHome),
                isEnabled(session),
                isLint(session),
                compilePolicy(session),
                shouldStop(session),
                doclint(session),
                SourceOrder.of(session),
                root.describe(),
                ReportIdentity.distName(mavenHome),
                rootPath != null ? rootPath.toString() : null,
                isCrashIsolation(session),
                isSupertypeCascade(session));
    }

    /** {@return the comma-separated values of a property, trimmed, without empty entries} */
    static List<String> list(MavenSession session, String key) {
        String value = property(session, key);
        if (value == null) {
            return List.of();
        }
        return Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(v -> !v.isEmpty())
                .toList();
    }

    /** {@return a non-negative integer property, or the fallback when absent or not a number} */
    static int number(MavenSession session, String key, int fallback) {
        String value = property(session, key);
        try {
            return value != null ? Math.max(0, Integer.parseInt(value.trim())) : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** {@return a user property, else a system property, else {@code null}} */
    static String property(MavenSession session, String key) {
        if (session == null) {
            return null;
        }
        String value = get(session.getUserProperties(), key);
        return value != null ? value : get(session.getSystemProperties(), key);
    }

    private static String get(Properties properties, String key) {
        return properties != null ? properties.getProperty(key) : null;
    }

    private static boolean flag(MavenSession session, String key) {
        String value = property(session, key);
        return value != null && (value.isBlank() || Boolean.parseBoolean(value.trim()));
    }
}
