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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

/** Fixtures for multi-file, package, wildcard and diagnostic-code grouping contracts. */
public final class AllSourceLintTest {
    public static void main(String[] args) throws Exception {
        Path project = Files.createTempDirectory("m3-lint-all-");
        try {
            Path a = Files.createDirectories(project.resolve("module-a/src/main/java/com/acme"));
            Path b = Files.createDirectories(project.resolve("module-b/src/test/java/com/acme/internal"));
            Path c = Files.createDirectories(project.resolve("module-c/src/main/java/org/other"));
            Files.writeString(a.resolve("A.java"), "package com.acme; class A { int x = ; }");
            Files.writeString(a.resolve("Good.java"), "package com.acme; class Good {}");
            Files.writeString(b.resolve("BTest.java"), "package com.acme.internal; class BTest { int y = ; }");
            Files.writeString(c.resolve("C.java"), "package org.other; class C { int z = ; }");
            Path excluded = Files.createDirectories(project.resolve("module-c/target/generated"));
            Files.writeString(excluded.resolve("Skipped.java"), "class Skipped { int nope = ; }");
            var everyFile = AllSourceLint.scan(project, project);
            require(everyFile.discoveredFiles() == 4 && everyFile.scannedFiles() == 4 && everyFile.errors() >= 3,
                    "whole-reactor default must include every Java file outside build outputs");
            require(everyFile.json().equals(AllSourceLint.scan(project, project).json()), "non-deterministic report");
            require(everyFile.json().contains("\"diagnosticCodeGroups\""), "missing code grouping");
            var packages = AllSourceLint.scan(project, project, AllSourceSelection.of("com.acme.*", null, null));
            require(packages.scannedFiles() == 3 && packages.matchedPaths() == 4,
                    "package subtree selection must cover both modules, not org.other");
            require(packages.diagnostics().stream().noneMatch(d -> d.path().contains("module-c")),
                    "package selection leaked unrelated diagnostics");
            var patterns = AllSourceLint.scan(project, project,
                    AllSourceSelection.of(null, "**/src/main/java/**/*.java", "**/Good.java"));
            require(patterns.scannedFiles() == 2 && patterns.matchedPaths() == 2,
                    "include/exclude glob selection must support nested paths");
            require(patterns.diagnostics().stream().noneMatch(d -> d.path().contains("BTest")),
                    "source glob leaked test-source diagnostics");
            var combined = AllSourceLint.scan(project, project,
                    AllSourceSelection.of("com.acme", "**/src/main/java/**/*.java", "**/Good.java"));
            require(combined.scannedFiles() == 1 && combined.errors() > 0,
                    "package and file selectors must intersect");
            require(combined.diagnostics().stream().allMatch(d -> d.path().endsWith("A.java")),
                    "selector intersection leaked unrelated file");
            require(AllSourceSelection.of(null, "**/*.java", null).includesPath("Root.java"),
                    "double-star glob must match root files");
            require(AllSourceSelection.of("(default)", null, null).includesPackage(""),
                    "default package selector was rejected");
            var fullView = AllSourceTriage.plan(everyFile,
                    AllSourceTriage.Policy.of("compiler.err.*", "ERROR", 1));
            require(fullView.selectedDiagnostics() >= 3,
                    "one-pass triage must include the three independent syntax failures");
            require(fullView.batches().stream().allMatch(batch -> batch.diagnosticIndices().size() == 1),
                    "batch size must cap each repair batch");
            require(fullView.json().equals(AllSourceTriage.plan(everyFile,
                    AllSourceTriage.Policy.of("compiler.err.*", "ERROR", 1)).json()),
                    "triage batches must be deterministic");
            require(fullView.json().contains("\"sourceReportSha256\"")
                    && fullView.json().contains("\"groupIsRootCauseProof\":false"),
                    "triage cannot invent root-cause proof");
            // Full source analysis with a focused repair projection must preserve
            // every original finding, including excluded and uncertain packages.
            var focused = AllSourceTriage.plan(everyFile,
                    AllSourceTriage.Policy.of("compiler.err.*", "ERROR", 8,
                            AllSourceSelection.of("com.acme", "**/src/main/java/**/*.java", null)));
            require(focused.totalDiagnostics() == everyFile.diagnostics().size(),
                    "repair focus silently discarded full-source findings");
            require(focused.selectedDiagnostics() >= 1
                            && focused.outsideIndices().size() >= 2
                            && focused.unknownIndices().isEmpty(),
                    "selected/outside repair-focus classification must be explicit");
            require(focused.selectedDiagnostics() + focused.outsideIndices().size()
                            + focused.unknownIndices().size() == focused.totalDiagnostics(),
                    "repair-focus conservation law violated");
            require(focused.json().contains("\"outsideDiagnosticIndices\"")
                            && focused.json().contains("\"repairFocus\""),
                    "repair-focus view must describe both scope and excluded references");
            var unknownPackage = AllSourceTriage.plan(everyFile,
                    AllSourceTriage.Policy.of(null, null, 8,
                            AllSourceSelection.of("org.other", "**/*.java", null)));
            require(unknownPackage.selectedDiagnostics() >= 1,
                    "repair focus could not select other module's diagnostics");
            // Malformed package declarations are UNKNOWN, even though javac
            // renders their synthetic identifier as <error> rather than null.
            Path unknownRoot = Files.createDirectory(project.resolve("unknown-package"));
            Files.writeString(unknownRoot.resolve("Unknown.java"),
                    "package ; class Unknown { int x = ; }");
            var unknownReport = AllSourceLint.scan(project, unknownRoot);
            var unknownFocus = AllSourceTriage.plan(unknownReport,
                    AllSourceTriage.Policy.of(null, "ERROR", 8,
                            AllSourceSelection.of("com.acme", "**/*.java", null)));
            require(unknownReport.errors() > 0 && unknownFocus.selectedDiagnostics() == 0
                            && unknownFocus.outsideIndices().isEmpty()
                            && unknownFocus.unknownIndices().size() == unknownReport.diagnostics().size(),
                    "malformed package declaration must be UNKNOWN, not silently OUTSIDE");
            require(unknownReport.diagnostics().stream().allMatch(d -> !d.packageIdentityKnown()),
                    "javac synthetic <error> package is not a known declared package");
            Path unnamedRoot = Files.createDirectory(project.resolve("unnamed-package"));
            Files.writeString(unnamedRoot.resolve("Unnamed.java"), "class Unnamed { int x = ; }");
            var unnamedReport = AllSourceLint.scan(project, unnamedRoot);
            var unnamedFocus = AllSourceTriage.plan(unnamedReport,
                    AllSourceTriage.Policy.of(null, "ERROR", 8,
                            AllSourceSelection.of("com.acme", "**/*.java", null)));
            require(unnamedReport.diagnostics().stream().allMatch(AllSourceLint.Problem::packageIdentityKnown)
                            && unnamedFocus.outsideIndices().size() == unnamedReport.diagnostics().size()
                            && unnamedFocus.unknownIndices().isEmpty(),
                    "known unnamed Java package must not be conflated with unknown package identity");
            require(AllSourceSelection.globMatches("**/src/main/java/**/*.java", "src/main/java/A.java")
                            && AllSourceSelection.globMatches("**/src/main/java/**/*.java", "mod/src/main/java/a/A.java")
                            && !AllSourceSelection.globMatches("*.java", "mod/A.java")
                            && !AllSourceSelection.globMatches("?.java", "ab.java"),
                    "bounded DP glob must preserve segment and zero-directory semantics");
            String adversarial = "dir/".repeat(100) + "File.java";
            String deepGlob = "**/".repeat(45) + "File.java";
            require(AllSourceSelection.globMatches(deepGlob, adversarial),
                    "many recursive globs must be handled in polynomial work, not regex backtracking");
            var warningView = AllSourceTriage.plan(everyFile,
                    AllSourceTriage.Policy.of(null, "WARNING", 8));
            require(warningView.selectedDiagnostics() == 0
                    && warningView.totalDiagnostics() == everyFile.diagnostics().size(),
                    "view filters cannot discard original findings");
            expectInvalid(() -> AllSourceTriage.Policy.of("regex:.*", "ERROR", 32));
            expectInvalid(() -> AllSourceTriage.Policy.of(null, "FATAL", 32));
            expectInvalid(() -> AllSourceTriage.Policy.of(null, null, 0));
            expectInvalid(() -> AllSourceTriage.Policy.of(null, null, 257));
            Path safeOutput = SafeBuildOutput.directory(project, project.resolve("target"));
            SafeBuildOutput.write(safeOutput, "lint-all.json", everyFile.json());
            SafeBuildOutput.write(safeOutput, "lint-all-triage.json", fullView.json());
            require(Files.readString(safeOutput.resolve("lint-all.json")).equals(everyFile.json())
                    && Files.readString(safeOutput.resolve("lint-all-triage.json")).equals(fullView.json()),
                    "whole-source reports must survive approved atomic safe writer");
            // The default javac limit of 100 errors must not hide independent
            // parse problems within a single file.
            Path stress = Files.createDirectory(project.resolve("stress"));
            StringBuilder many = new StringBuilder("class Many {\n");
            for (int i = 0; i < 140; i++) many.append("int bad").append(i).append(" = ;\n");
            many.append("}\n");
            Path manyFile = stress.resolve("Many.java");
            Files.writeString(manyFile, many.toString());
            var stressReport = AllSourceLint.scan(project, stress);
            require(stressReport.errors() >= 140, "javac's default 100-error cap hid remaining syntax errors");
            require(stressReport.sourceFiles().size() == 1
                            && stressReport.sourceFiles().get(0).sha256().equals(Hashes.sha256(manyFile))
                            && stressReport.sourceFiles().get(0).bytes() == Files.size(manyFile),
                    "source SHA-256 manifest does not match original bytes");
            require(stressReport.json().contains("\"sourceDigestSha256\"")
                            && stressReport.json().contains("\"sourceFiles\""),
                    "source-bound report must retain coverage identity");
            require(stressReport.json().equals(AllSourceLint.scan(project, stress).json()),
                    "source digest changed without a source edit");
            Files.writeString(manyFile, many.toString().replace("bad139", "alt139"));
            require(!stressReport.sourceDigest().equals(AllSourceLint.scan(project, stress).sourceDigest()),
                    "a same-size file edit must invalidate the syntax source identity");
            expectInvalid(() -> AllSourceSelection.of("com..acme", null, null));
            expectInvalid(() -> AllSourceSelection.of(null, "../secrets/*", null));
            expectInvalid(() -> AllSourceSelection.of(null, "regex:.*", null));
        } finally {
            try (var walk = Files.walk(project)) {
                for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }
    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
    private static void expectInvalid(Runnable action) {
        try { action.run(); throw new AssertionError("expected invalid selector"); }
        catch (IllegalArgumentException expected) { /* rejected before scanning source */ }
    }
}
