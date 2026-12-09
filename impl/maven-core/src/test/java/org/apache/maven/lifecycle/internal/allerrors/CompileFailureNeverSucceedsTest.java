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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.maven.execution.BuildFailure;
import org.apache.maven.execution.BuildSuccess;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.project.MavenProject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A module whose compile failed never reports SUCCESS: not in the reactor summary, the report or the exit code. */
class CompileFailureNeverSucceedsTest {
    @TempDir
    Path root;

    /** A compiler mojo that only logs: errors at error level, the rest at warning level. */
    static final class LoggingMojo extends AbstractMojo {
        private final List<String> errors;
        private final List<String> warnings;

        LoggingMojo(List<String> errors, List<String> warnings) {
            this.errors = errors;
            this.warnings = warnings;
        }

        @Override
        public void execute() {
            warnings.forEach(getLog()::warn);
            errors.forEach(getLog()::error);
        }
    }

    /** {@return the module's status in DIAGNOSTICS.json} */
    static String status(AllErrorsHarness harness, String module) throws IOException {
        String json = Files.readString(harness.report(DiagnosticsReport.JSON), StandardCharsets.UTF_8);
        Matcher m = Pattern.compile("\\{\"module\": \"" + Pattern.quote(module) + "\", [^}]*\"status\": \"(\\w+)\"")
                .matcher(json);
        assertTrue(m.find(), json);
        return m.group(1);
    }

    @Test
    void compileErrorUnrealisedByItsBuilderStillFailsTheModule() throws Exception {
        AllErrorsHarness h = new AllErrorsHarness(root, Map.of(), "m1", "m2");
        MavenProject m1 = h.module("m1");
        MavenProject m2 = h.module("m2");
        String diagnostic = root.resolve("m1/src/main/java/A.java")
                + ":[3,5] compiler.err.cant.resolve.location: kindname.class, Missing, , , null";
        h.start(m1);
        h.run(m1, AllErrorsHarness.compiler("compile"), new LoggingMojo(List.of(diagnostic), List.of()));
        h.succeedWithoutRealising(m1);
        h.start(m2);
        h.run(m2, AllErrorsHarness.compiler("compile"), new LoggingMojo(List.of(), List.of()));
        h.succeedWithoutRealising(m2);
        h.endSession();

        assertInstanceOf(BuildFailure.class, h.result.getBuildSummary(m1), "reactor summary of m1");
        assertInstanceOf(BuildSuccess.class, h.result.getBuildSummary(m2), "m2 compiled");
        assertTrue(h.result.hasExceptions(), "exit code");
        assertEquals("FAILED", status(h, "m1"));
        assertEquals("SUCCESS", status(h, "m2"));
        assertTrue(Files.readString(h.report(DiagnosticsReport.BY_TOOL)).contains("javac\terror\t1\t"));
    }

    @Test
    void crashUnrealisedByItsBuilderStillFailsTheModule() throws Exception {
        AllErrorsHarness h = new AllErrorsHarness(root, Map.of(), "m1");
        MavenProject m1 = h.module("m1");
        h.start(m1);
        h.run(
                m1,
                AllErrorsHarness.compiler("compile"),
                new LoggingMojo(List.of("An unknown compilation problem occurred"), List.of()));
        assertThrows(AllErrorsDeferredException.class, () -> h.collector.realize(h.session, m1), "the module end");
        h.succeedWithoutRealising(m1);
        h.endSession();

        assertInstanceOf(BuildFailure.class, h.result.getBuildSummary(m1));
        assertEquals("FAILED", status(h, "m1"));
        List<String[]> rows = h.rows();
        assertEquals(1, rows.size());
        assertEquals("javac", rows.get(0)[3]);
        assertEquals("error", rows.get(0)[7]);
        assertEquals(CompilerCrash.CODE, rows.get(0)[8]);
        assertEquals("An unknown compilation problem occurred", rows.get(0)[9]);
    }

    @Test
    void testCompileFailureCountsToo() throws Exception {
        AllErrorsHarness h = new AllErrorsHarness(root, Map.of(), "m1");
        MavenProject m1 = h.module("m1");
        h.start(m1);
        h.run(m1, AllErrorsHarness.compiler("compile"), new LoggingMojo(List.of(), List.of()));
        h.run(
                m1,
                AllErrorsHarness.compiler("testCompile"),
                new LoggingMojo(
                        List.of(root.resolve("m1/src/test/java/T.java") + ":[1,1] compiler.err.expected: ';'"),
                        List.of()));
        h.succeedWithoutRealising(m1);
        h.endSession();

        assertInstanceOf(BuildFailure.class, h.result.getBuildSummary(m1));
        assertEquals("FAILED", status(h, "m1"));
    }

    @Test
    void warningsAndNonDiagnosticWarningsKeepASuccess() throws Exception {
        AllErrorsHarness h = new AllErrorsHarness(root, Map.of(), "m1");
        MavenProject m1 = h.module("m1");
        String warning = root.resolve("m1/src/main/java/A.java") + ":[2,1] compiler.warn.possible.loss.of.precision";
        h.start(m1);
        h.run(
                m1,
                AllErrorsHarness.compiler("compile"),
                new LoggingMojo(List.of(), List.of(warning, "Some input files use unchecked operations.")));
        h.collector.realize(h.session, m1);
        h.succeedWithoutRealising(m1);
        h.endSession();

        assertInstanceOf(BuildSuccess.class, h.result.getBuildSummary(m1));
        assertFalse(h.result.hasExceptions());
        assertEquals("SUCCESS", status(h, "m1"));
        assertEquals(1, h.rows().size(), "the warning, no crash record");
        assertEquals("warning", h.rows().get(0)[7]);
    }
}
