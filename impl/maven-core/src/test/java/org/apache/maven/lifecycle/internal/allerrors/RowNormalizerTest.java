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

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Round 9 (D): the normalised message key of {@code DiagnosticsCompare --per-module --normalize}. */
class RowNormalizerTest {
    private static final String JAR = "io\\github\\beehive-lab\\tornado-api\\7.3.1-jdk21\\tornado-api-7.3.1-jdk21.jar";

    @Test
    void replacesTheGivenRepositoriesWithEitherSeparatorAndIgnoresCaseWithADrive() {
        RowNormalizer normalizer = new RowNormalizer(List.of("D:/lab/R3F/m2repo", "D:\\lab\\R3A\\m2repo"), null);
        String f = "class file for D:\\lab\\R3F\\m2repo\\" + JAR + "(/uk/IntArray.class) uses preview features";
        String a = "class file for d:/LAB/r3a/M2REPO/" + JAR.replace('\\', '/') + "(/uk/IntArray.class) uses";

        assertEquals(
                "class file for ${repo}\\" + JAR + "(/uk/IntArray.class) uses preview features",
                normalizer.message(DiagnosticsReport.cell(f), false),
                "the cell is unescaped first, as written in the report");
        assertEquals(
                "class file for ${repo}/" + JAR.replace('\\', '/') + "(/uk/IntArray.class) uses",
                normalizer.message(DiagnosticsReport.cell(a), false));
        String longer = "D:\\lab\\R3F\\m2repo2\\x.jar";
        assertEquals(longer, normalizer.message(DiagnosticsReport.cell(longer), false), "a longer directory name");
        assertEquals("a\tb\nc", new RowNormalizer(List.of(), null).message("a\\tb\\nc", false));
    }

    @Test
    void uncellUndoesCell() {
        String value = "a\\b\tc\rd\ne \\t \\\\ end\\";
        assertEquals(value, DiagnosticsReport.uncell(DiagnosticsReport.cell(value)));
        assertEquals("\\q\\", DiagnosticsReport.uncell("\\q\\"), "an unknown escape and a trailing backslash stay");
    }

    @Test
    void replacesTheCheckoutRootOfTheReport() {
        RowNormalizer normalizer = new RowNormalizer(List.of(), "D:/w/tree");
        assertEquals(
                "cannot access ${rootDirectory}\\m\\target\\classes",
                normalizer.message(DiagnosticsReport.cell("cannot access D:\\w\\tree\\m\\target\\classes"), false));
        assertEquals("D:\\w\\tree", new RowNormalizer(List.of(), "unknown").message("D:\\\\w\\\\tree", false));
    }

    @Test
    void aCrashKeepsItsPartsButOnlyTheClassOfEachException() {
        String helpful = "An exception has occurred in the compiler (21.0.12.1) | caused by:"
                + " org.apache.maven.plugin.MojoExecutionException: Fatal error compiling | caused by:"
                + " org.codehaus.plexus.compiler.CompilerException: Cannot load from object array because"
                + " \"this.hashes\" is null | caused by: java.lang.NullPointerException: Cannot load from object"
                + " array because \"this.hashes\" is null | caused by: java.lang.AssertionError";
        String fast = "An exception has occurred in the compiler (21.0.12.1) | caused by:"
                + " org.apache.maven.plugin.MojoExecutionException: Fatal error compiling | caused by:"
                + " org.codehaus.plexus.compiler.CompilerException | caused by: java.lang.NullPointerException"
                + " | caused by: java.lang.AssertionError";
        String key = "An exception has occurred in the compiler (21.0.12.1) | caused by:"
                + " org.apache.maven.plugin.MojoExecutionException | caused by:"
                + " org.codehaus.plexus.compiler.CompilerException | caused by: java.lang.NullPointerException"
                + " | caused by: java.lang.AssertionError";

        assertEquals(key, RowNormalizer.crashKey(helpful));
        assertEquals(key, RowNormalizer.crashKey(fast));
        assertEquals(
                "javac stopped after 3 errors; the sources it had not checked yet report nothing"
                        + " | a.b.Outer$Inner | crash isolation: a single source: nothing to isolate",
                RowNormalizer.crashKey("javac stopped after 3 errors; the sources it had not checked yet report"
                        + " nothing | a.b.Outer$Inner: x: y | crash isolation: a single source: nothing to isolate"));
        RowNormalizer normalizer = new RowNormalizer(List.of(), null);
        assertEquals(key, normalizer.message(DiagnosticsReport.cell(helpful), true));
        assertEquals(helpful, normalizer.message(DiagnosticsReport.cell(helpful), false), "only for a crash row");
    }
}
