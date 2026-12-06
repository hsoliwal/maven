/*
 * SPDX-License-Identifier: Apache-2.0
 */
package io.synexia.maven.smart;

import java.nio.file.Files;
import java.nio.file.Path;

/** Executable fixture verifying error aggregation across unrelated broken files. */
public final class AllSourceLintTest {
    public static void main(String[] args) throws Exception {
        Path project = Files.createTempDirectory("m3-lint-all-");
        try {
            Path source = Files.createDirectories(project.resolve("src"));
            Files.writeString(source.resolve("A.java"), "class A { void m( { }");
            Files.writeString(source.resolve("B.java"), "class B { int x = ; }");
            Files.writeString(source.resolve("Good.java"), "class Good {}");
            var result = AllSourceLint.scan(project, source);
            if (result.scannedFiles() != 3 || result.errors() < 2)
                throw new AssertionError("Expected diagnostics from both broken Java files");
            String json = result.json();
            if (!json.contains("A.java") || !json.contains("B.java")
                    || !json.contains("\"completeSemanticAnalysis\":false"))
                throw new AssertionError("Missing stable, honest multi-file diagnostics");
            if (!json.equals(AllSourceLint.scan(project, source).json()))
                throw new AssertionError("Non-deterministic diagnostics");
        } finally {
            try (var paths = Files.walk(project)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }
}
