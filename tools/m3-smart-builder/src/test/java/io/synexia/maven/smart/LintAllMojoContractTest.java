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

import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import org.apache.maven.plugin.MojoExecutionException;

/** End-to-end goal-contract fixture using Maven API stubs or a real Maven plugin classpath. */
public final class LintAllMojoContractTest {
    private LintAllMojoContractTest() { }

    public static void main(String[] args) throws Exception {
        Path project = Files.createTempDirectory("m3-mojo-scope-");
        try {
            Path src = Files.createDirectories(project.resolve("src"));
            Files.writeString(src.resolve("A.java"), "package com.acme; class A { int bad = ; }");
            Files.writeString(src.resolve("B.java"), "package org.other; class B { int bad = ; }");
            Files.writeString(src.resolve("Unknown.java"), "package ; class Unknown { int bad = ; }");
            Files.writeString(src.resolve("Clean.java"), "class Clean { }");
            Path output = project.resolve("target/m3-smart");
            LintAllMojo mojo = new LintAllMojo();
            set(mojo, "baseDir", project.toFile());
            set(mojo, "buildDir", project.resolve("target").toFile());
            set(mojo, "sourceRoot", new File("src"));
            set(mojo, "batchSize", 2);
            set(mojo, "focusPackages", "com.acme");
            set(mojo, "codePatterns", "compiler.err.*");
            set(mojo, "severities", "ERROR");
            mojo.execute();
            String full = Files.readString(output.resolve("lint-all.json"), StandardCharsets.UTF_8);
            String view = Files.readString(output.resolve("lint-all-triage.json"), StandardCharsets.UTF_8);
            @SuppressWarnings("unchecked")
            Map<String, Object> f = (Map<String, Object>) TinyJson.parse(full);
            @SuppressWarnings("unchecked")
            Map<String, Object> v = (Map<String, Object>) TinyJson.parse(view);
            require("4".equals(f.get("scannedFiles")), "relative src should scan all four Java files");
            require(((java.util.List<?>) f.get("diagnostics")).size() >= 4,
                    "full report must include all independently broken sources");
            require("1".equals(v.get("selectedDiagnostics")), "only one focused compiler error expected");
            require("1".equals(v.get("outsideFocusDiagnostics")), "unrelated module must be OUTSIDE");
            require("2".equals(v.get("unknownFocusDiagnostics")),
                    "malformed package's errors must remain UNKNOWN, not discarded");
            require(Hashes.sha256(full.getBytes(StandardCharsets.UTF_8)).equals(v.get("sourceReportSha256")),
                    "repair view must cryptographically bind full report");
            require("false".equals(String.valueOf(f.get("completeSemanticAnalysis"))),
                    "syntax-only view cannot assert semantic completeness");
            set(mojo, "failOnError", true);
            expectMojoRefusal(mojo);
            require(full.equals(Files.readString(output.resolve("lint-all.json"))),
                    "fail-on-error must preserve original diagnostics");
            set(mojo, "failOnError", false);
            set(mojo, "includes", "../escape/**/*.java");
            expectMojoRefusal(mojo);
            require(full.equals(Files.readString(output.resolve("lint-all.json"))),
                    "invalid selector must not overwrite the previously verified report");
            System.out.println("M3_LINT_ALL_MOJO_CONTRACT_PASS");
        } finally {
            try (var paths = Files.walk(project)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
            }
        }
    }

    private static void set(Object target, String fieldName, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static void expectMojoRefusal(LintAllMojo mojo) throws Exception {
        try {
            mojo.execute();
            throw new AssertionError("expected Maven goal refusal");
        } catch (MojoExecutionException expected) {
            // Expected explicit failure, not a skipped diagnostic pass.
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
