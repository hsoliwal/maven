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

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.maven.api.plugin.testing.InjectMojo;
import org.apache.maven.api.plugin.testing.MojoTest;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.logging.Log;
import org.apache.maven.plugin.testing.stubs.ArtifactStub;
import org.apache.maven.project.MavenProject;
import org.junit.jupiter.api.Test;

import static org.apache.maven.api.plugin.testing.MojoExtension.getVariableValueFromObject;
import static org.apache.maven.api.plugin.testing.MojoExtension.setVariableValueToObject;
import static org.apache.maven.plugin.compiler.MojoTestUtils.getMockMavenProject;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Lint-all mode on a fixture with a syntax error (lint.syntax, written by {@code setUp}), a type error and an
 * unresolved symbol (lint.types) and 120 type errors (lint.many).
 */
@MojoTest
class LintAllCompilerMojoTest {

    private static final String COMPILE = "compile";
    private static final String POM = "classpath:/unit/compiler-lint-all-test/plugin-config.xml";
    private static final int ALL_ERRORS = 1 + 2 + 120;

    @Test
    @InjectMojo(goal = COMPILE, pom = POM)
    void lintAllRecordsEveryDiagnosticAndDoesNotFail(CompilerMojo mojo) throws Exception {
        Path build = setUp(mojo, properties(LintAllMode.ENABLED, "true"));

        mojo.execute();

        List<String[]> rows = rows(build.resolve("lint-all/javac-diagnostics.tsv"), LintAllMode.DIAGNOSTICS_HEADER);
        List<String[]> errors = rows.stream().filter(r -> "ERROR".equals(r[2])).collect(Collectors.toList());
        assertEquals(ALL_ERRORS, errors.size(), "the syntax error, the type errors and all 120 errors of Many");
        Set<String> codes = errors.stream().map(r -> r[3]).collect(Collectors.toSet());
        assertTrue(codes.contains("compiler.err.illegal.start.of.expr"), codes::toString);
        assertTrue(codes.contains("compiler.err.prob.found.req"), codes::toString);
        assertTrue(codes.contains("compiler.err.cant.resolve.location"), codes::toString);
        assertEquals(
                120,
                errors.stream()
                        .filter(r -> r[4].endsWith("lint/many/Many.java"))
                        .count());
        String[] unresolved = errors.stream()
                .filter(r -> "compiler.err.cant.resolve.location".equals(r[3]))
                .findFirst()
                .get();
        assertEquals("org.example:lint", unresolved[0]);
        assertEquals("main", unresolved[1]);
        assertTrue(unresolved[4].endsWith("lint/types/Types.java"), unresolved[4]);
        assertEquals("25", unresolved[5]);
        assertEquals("cannot find symbol", unresolved[7]);
        assertTrue(unresolved[8].contains("Missing"), unresolved[8]);
        assertFalse(unresolved[8].contains("  "), "javac's column alignment is collapsed: " + unresolved[8]);

        List<String[]> summary = rows(build.resolve("lint-all/javac-summary.tsv"), LintAllMode.SUMMARY_HEADER);
        assertEquals(1, summary.size());
        assertEquals("3", summary.get(0)[2], "sources");
        assertEquals("3", summary.get(0)[3], "matched sources");
        assertEquals(String.valueOf(rows.size()), summary.get(0)[5], "recorded");
        assertEquals("javax.tools", summary.get(0)[6], "captured with diagnostic codes");
    }

    @Test
    @InjectMojo(goal = COMPILE, pom = POM)
    void withoutLintAllTheBuildStillFailsAtTheFirstSyntaxError(CompilerMojo mojo) throws Exception {
        Path build = setUp(mojo, new Properties());
        Log log = mock(Log.class);
        mojo.setLog(log);

        CompilationFailureException failure = assertThrows(CompilationFailureException.class, mojo::execute);

        String message = failure.getLongMessage();
        assertTrue(message.contains("illegal start of expression"), message);
        assertFalse(message.contains("incompatible types"), "javac stops before attribution by default");
        assertFalse(Files.exists(build.resolve("lint-all")), "nothing is written without lint-all");
        verify(log, never()).info(startsWith("lint-all"));
    }

    @Test
    @InjectMojo(goal = COMPILE, pom = POM)
    void parameterEnablesLintAllToo(CompilerMojo mojo) throws Exception {
        Path build = setUp(mojo, new Properties());
        setVariableValueToObject(mojo, "lintAll", true);

        mojo.execute();

        assertEquals(
                ALL_ERRORS,
                rows(build.resolve("lint-all/javac-diagnostics.tsv"), LintAllMode.DIAGNOSTICS_HEADER).stream()
                        .filter(r -> "ERROR".equals(r[2]))
                        .count());
    }

    @Test
    @InjectMojo(goal = COMPILE, pom = POM)
    void filtersSelectWhatIsRecordedWhileEverySourceIsCompiled(CompilerMojo mojo) throws Exception {
        Properties properties = properties(LintAllMode.ENABLED, "true");
        properties.setProperty(LintAllMode.PACKAGES, "lint.**");
        properties.setProperty(LintAllMode.EXCLUDES, "**/many/**");
        properties.setProperty(LintAllMode.CODES, "compiler.err.prob.found.req,compiler.err.cant.resolve*");
        Path build = setUp(mojo, properties);

        mojo.execute();

        List<String[]> rows = rows(build.resolve("lint-all/javac-diagnostics.tsv"), LintAllMode.DIAGNOSTICS_HEADER);
        Set<String> recorded = new HashSet<>();
        for (String[] row : rows) {
            recorded.add(row[3] + " " + row[4].substring(row[4].lastIndexOf('/') + 1));
        }
        Set<String> expected = new HashSet<>();
        expected.add("compiler.err.prob.found.req Types.java");
        expected.add("compiler.err.cant.resolve.location Types.java");
        assertEquals(expected, recorded, "package, exclude and code filters combined");

        String[] summary = rows(build.resolve("lint-all/javac-summary.tsv"), LintAllMode.SUMMARY_HEADER)
                .get(0);
        assertEquals("3", summary[2], "every source is still compiled");
        assertEquals("2", summary[3], "Many.java is excluded");
        assertTrue(Integer.parseInt(summary[4]) >= ALL_ERRORS, "javac still reported every diagnostic");
        assertEquals("2", summary[5]);
    }

    @Test
    @InjectMojo(goal = COMPILE, pom = POM)
    void aModuleWithoutMatchingSourcesRecordsNoSourceDiagnostics(CompilerMojo mojo) throws Exception {
        Properties properties = properties(LintAllMode.ENABLED, "true");
        properties.setProperty(LintAllMode.PACKAGES, "com.elsewhere.**");
        Path build = setUp(mojo, properties);

        mojo.execute();

        for (String[] row : rows(build.resolve("lint-all/javac-diagnostics.tsv"), LintAllMode.DIAGNOSTICS_HEADER)) {
            assertEquals("", row[4], "only diagnostics without a source file can remain: " + String.join(" ", row));
        }
        String[] summary = rows(build.resolve("lint-all/javac-summary.tsv"), LintAllMode.SUMMARY_HEADER)
                .get(0);
        assertEquals("3", summary[2]);
        assertEquals("0", summary[3], "the reactor report marks this module SKIPPED_NO_MATCH");
    }

    private static Properties properties(String key, String value) {
        Properties properties = new Properties();
        properties.setProperty(key, value);
        return properties;
    }

    private static Path setUp(CompilerMojo mojo, Properties userProperties) throws Exception {
        MavenProject project = getMockMavenProject();
        project.setGroupId("org.example");
        project.setArtifactId("lint");
        MavenSession session = mock(MavenSession.class);
        when(session.getCurrentProject()).thenReturn(project);
        when(session.getUserProperties()).thenReturn(userProperties);
        when(session.getSystemProperties()).thenReturn(new Properties());
        setVariableValueToObject(mojo, "projectArtifact", new ArtifactStub());
        setVariableValueToObject(mojo, "session", session);
        setVariableValueToObject(mojo, "project", project);
        File buildDirectory = getVariableValueFromObject(mojo, "buildDirectory");
        delete(buildDirectory.toPath());
        // the syntax error is written at test time: source formatters parse fixtures kept in the source tree
        List<String> roots = getVariableValueFromObject(mojo, "compileSourceRoots");
        Path syntax = Paths.get(roots.get(0), "lint", "syntax", "Syntax.java");
        Files.createDirectories(syntax.getParent());
        Files.write(
                syntax,
                ("package lint.syntax;\n\npublic class Syntax {\n    void f() {\n        int x = ;\n    }\n}\n")
                        .getBytes(StandardCharsets.UTF_8));
        return buildDirectory.toPath();
    }

    private static void delete(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(directory)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).collect(Collectors.toList())) {
                Files.delete(path);
            }
        }
    }

    private static List<String[]> rows(Path file, String header) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        assertEquals(header, lines.get(0));
        List<String[]> rows = new ArrayList<>();
        for (String line : lines.subList(1, lines.size())) {
            rows.add(line.split("\t", -1));
        }
        return rows;
    }
}
