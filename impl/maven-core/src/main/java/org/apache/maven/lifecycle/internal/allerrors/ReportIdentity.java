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
import java.io.InputStream;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

/**
 * The build that wrote a report and the switches that shape its rows, so that reports of different builds are not
 * compared by mistake ({@link DiagnosticsCompare}). The selector line of {@code DIAGNOSTICS.tsv} and
 * {@code COUNTS.tsv} carries it as {@code identity.<name>=<value>} pairs after the selectors, {@code DIAGNOSTICS.json}
 * as its {@code identity} object. No value holds a path, so the report stays the same in every checkout directory.
 *
 * @param commit the commit maven-core was built from ({@code buildNumber} of its {@code build.properties}:
 *     {@code NON_CANONICAL} when built outside a git checkout without {@code -DbuildNumber}), else {@code unknown}
 * @param dist the directory name of {@code maven.home}, else {@code unknown}
 * @param allErrors whether the all-errors mode is on
 * @param lint whether lint-all is on
 * @param compilePolicy the javac compile policy passed, {@code none} for javac's default
 * @param shouldStop the javac should-stop policy passed, {@code none} for javac's default
 * @param doclint where DocLint runs: {@code pass}, {@code inline} or {@code off}
 * @param checkoutRoot how messages are made independent of the checkout directory ({@link CheckoutRoot#describe()})
 */
record ReportIdentity(
        String commit,
        String dist,
        boolean allErrors,
        boolean lint,
        String compilePolicy,
        String shouldStop,
        String doclint,
        String checkoutRoot) {
    static final String PREFIX = "identity.";
    static final String CHECKOUT_ROOT = PREFIX + "checkoutRoot";
    static final String COMMIT = PREFIX + "commit";
    static final String UNKNOWN = "unknown";
    static final String NONE = "none";
    static final String NON_CANONICAL = "NON_CANONICAL";
    private static final String BUILD_PROPERTIES = "/org/apache/maven/messages/build.properties";

    /** {@return the pairs in report order; values hold no {@code ;} and no white space} */
    Map<String, String> pairs() {
        Map<String, String> pairs = new LinkedHashMap<>();
        pairs.put(COMMIT, token(commit));
        pairs.put(PREFIX + "dist", token(dist));
        pairs.put(PREFIX + "allErrors", Boolean.toString(allErrors));
        pairs.put(PREFIX + "lint", Boolean.toString(lint));
        pairs.put(PREFIX + "compilePolicy", token(compilePolicy != null ? compilePolicy : NONE));
        pairs.put(PREFIX + "shouldStop", token(shouldStop != null ? shouldStop : NONE));
        pairs.put(PREFIX + "doclint", token(doclint));
        pairs.put(CHECKOUT_ROOT, token(checkoutRoot));
        return pairs;
    }

    /** {@return the commit maven-core was built from, {@code unknown} without a filtered build.properties} */
    static String buildCommit() {
        try (InputStream in = ReportIdentity.class.getResourceAsStream(BUILD_PROPERTIES)) {
            if (in == null) {
                return UNKNOWN;
            }
            Properties properties = new Properties();
            properties.load(in);
            String value = properties.getProperty("buildNumber");
            return value == null || value.isBlank() || value.startsWith("${") ? UNKNOWN : value.trim();
        } catch (IOException e) {
            return UNKNOWN;
        }
    }

    /** {@return the directory name of a Maven home, {@code unknown} without one} */
    static String distName(String mavenHome) {
        if (mavenHome == null || mavenHome.isBlank()) {
            return UNKNOWN;
        }
        try {
            Path name = Paths.get(mavenHome.trim()).normalize().getFileName();
            return name != null ? name.toString() : UNKNOWN;
        } catch (InvalidPathException e) {
            return UNKNOWN;
        }
    }

    /** {@return the value with {@code ;} and white space replaced by {@code _}, so that {@code "; "} splits pairs} */
    static String token(String value) {
        return value == null || value.isBlank() ? UNKNOWN : value.trim().replaceAll("[;\\s]", "_");
    }
}
