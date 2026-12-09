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

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.Processor;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.TypeElement;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.apache.maven.execution.BuildFailure;
import org.apache.maven.execution.BuildSuccess;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.project.MavenProject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reproducer of the com.synexia census crash (BUILD-FIX lane, 20 crashes in 12 modules): a {@code Plugin} service
 * file names a class that cannot be loaded, the real in-process javac crashes with a
 * {@code ServiceConfigurationError}, no diagnostic exists; before, all-errors recorded nothing and the module
 * reported SUCCESS. Also a throwing annotation processor, and the ordinary {@code --all-errors} and
 * {@code --lint-all} paths, through the collector as the lifecycle drives it.
 */
class JavacCrashReproducerTest {
    private static final String PROVIDER =
            "java.util.ServiceConfigurationError: com.sun.source.util.Plugin: Provider com.acme.MissingPlugin not found";

    @TempDir
    Path root;

    private PrintStream originalErr;
    private final ByteArrayOutputStream stderr = new ByteArrayOutputStream();

    /**
     * A Maven-3-API compiler mojo that compiles in-process as maven-compiler-plugin 3.x with plexus-compiler 2.x
     * does: javac gets no writer (its crash report goes to {@code System.err}); diagnostics are logged as
     * {@code file:[line,column] message}; a failed compile without a message is logged as
     * {@code An unknown compilation problem occurred}; an exception out of javac is {@code Fatal error compiling}.
     */
    static final class InProcessJavacMojo extends AbstractMojo {
        private final List<String> options;
        private final List<Path> sources;
        private final Processor processor;

        InProcessJavacMojo(List<String> options, List<Path> sources, Processor processor) {
            this.options = options;
            this.sources = sources;
            this.processor = processor;
        }

        @Override
        public void execute() throws MojoExecutionException {
            JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
            DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
            try (StandardJavaFileManager files = javac.getStandardFileManager(diagnostics, null, null)) {
                JavaCompiler.CompilationTask task = javac.getTask(
                        null, files, diagnostics, options, null, files.getJavaFileObjectsFromPaths(sources));
                if (processor != null) {
                    task.setProcessors(List.of(processor));
                }
                boolean success = task.call();
                List<String> errors = diagnostics.getDiagnostics().stream()
                        .filter(d -> d.getKind() == Diagnostic.Kind.ERROR)
                        .map(InProcessJavacMojo::text)
                        .toList();
                diagnostics.getDiagnostics().stream()
                        .filter(d -> d.getKind() != Diagnostic.Kind.ERROR)
                        .forEach(d -> getLog().warn(text(d)));
                errors.forEach(getLog()::error);
                if (!success && errors.isEmpty()) {
                    getLog().error("An unknown compilation problem occurred");
                }
            } catch (IOException e) {
                throw new MojoExecutionException(e.getMessage(), e);
            } catch (RuntimeException e) {
                throw new MojoExecutionException("Fatal error compiling", new IllegalStateException(e.getMessage(), e));
            }
        }

        private static String text(Diagnostic<? extends JavaFileObject> d) {
            String message = d.getMessage(Locale.ROOT);
            return d.getSource() == null
                    ? message
                    : Paths.get(d.getSource().toUri()) + ":[" + d.getLineNumber() + "," + d.getColumnNumber() + "] "
                            + message;
        }
    }

    /** Throws from its first round, as a broken processor does. */
    @SupportedAnnotationTypes("*")
    static final class ThrowingProcessor extends AbstractProcessor {
        @Override
        public SourceVersion getSupportedSourceVersion() {
            return SourceVersion.latestSupported();
        }

        @Override
        public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment round) {
            throw new IllegalStateException("seeded crash: ThrowingProcessor.process");
        }
    }

    @BeforeEach
    void teeStandardError() {
        originalErr = System.err;
        System.setErr(new PrintStream(stderr, true, StandardCharsets.UTF_8));
    }

    @AfterEach
    void restoreStandardError() {
        StderrCapture.uninstall();
        System.setErr(originalErr);
    }

    private Path source(String module, String type, String body) throws IOException {
        Path file = root.resolve(module).resolve("src/main/java/com/acme").resolve(type + ".java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "package com.acme;\n\npublic class " + type + " {\n" + body + "}\n");
        return file;
    }

    private List<String> options(String module, Path classpath, String... more) throws IOException {
        Path classes = Files.createDirectories(root.resolve(module).resolve("target/classes"));
        List<String> options = new ArrayList<>(List.of("-XDrawDiagnostics", "-d", classes.toString()));
        options.addAll(List.of("-classpath", classpath != null ? classpath.toString() : classes.toString()));
        options.addAll(List.of(more));
        return options;
    }

    /** {@return a class path directory whose javac Plugin service names a class that does not exist} */
    private Path unloadablePluginService() throws IOException {
        Path services = Files.createDirectories(root.resolve("upstream/target/classes/META-INF/services"));
        Files.writeString(services.resolve("com.sun.source.util.Plugin"), "com.acme.MissingPlugin\n");
        return root.resolve("upstream/target/classes");
    }

    private static List<String[]> rowsOf(AllErrorsHarness h, String module) throws IOException {
        return h.rows().stream().filter(r -> r[0].equals(module)).toList();
    }

    @Test
    void unloadablePluginServiceIsACompilerCrashAndFailsTheModule() throws Exception {
        AllErrorsHarness h = new AllErrorsHarness(root, Map.of(), "m1");
        MavenProject m1 = h.module("m1");
        Path a = source("m1", "A", "");
        h.start(m1);
        assertNull(
                h.run(
                        m1,
                        AllErrorsHarness.compiler("compile"),
                        new InProcessJavacMojo(options("m1", unloadablePluginService()), List.of(a), null)),
                "javac returns false, the mojo does not fail (failOnError=false)");
        assertThrows(AllErrorsDeferredException.class, () -> h.collector.realize(h.session, m1));
        h.succeedWithoutRealising(m1);
        h.endSession();

        List<String[]> rows = rowsOf(h, "m1");
        assertEquals(1, rows.size(), "exactly one record for the crash");
        String[] row = rows.get(0);
        assertEquals("compile", row[2]);
        assertEquals("javac", row[3]);
        assertEquals("error", row[7]);
        assertEquals(CompilerCrash.CODE, row[8]);
        assertTrue(
                row[9].startsWith(
                        "An unknown compilation problem occurred | An exception has occurred in the" + " compiler"),
                row[9]);
        assertTrue(row[9].endsWith(" | caused by: " + PROVIDER), row[9]);
        assertInstanceOf(BuildFailure.class, h.result.getBuildSummary(m1));
        assertEquals("FAILED", CompileFailureNeverSucceedsTest.status(h, "m1"));
        assertTrue(h.result.hasExceptions(), "exit code");
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains(PROVIDER), "the crash report still reaches stderr");
    }

    @Test
    void throwingAnnotationProcessorIsACompilerCrashWithItsCause() throws Exception {
        AllErrorsHarness h = new AllErrorsHarness(root, Map.of(), "m1");
        MavenProject m1 = h.module("m1");
        Path a = source("m1", "A", "");
        h.start(m1);
        Exception failure = h.run(
                m1,
                AllErrorsHarness.compiler("compile"),
                new InProcessJavacMojo(options("m1", null), List.of(a), new ThrowingProcessor()));
        assertInstanceOf(MojoExecutionException.class, failure);
        assertThrows(AllErrorsDeferredException.class, () -> h.collector.realize(h.session, m1));
        h.succeedWithoutRealising(m1);
        h.endSession();

        List<String[]> rows = rowsOf(h, "m1");
        assertEquals(1, rows.size());
        assertEquals(CompilerCrash.CODE, rows.get(0)[8]);
        assertEquals(
                "org.apache.maven.plugin.MojoExecutionException: Fatal error compiling | caused by:"
                        + " java.lang.IllegalStateException: seeded crash: ThrowingProcessor.process",
                rows.get(0)[9]);
        assertEquals("FAILED", CompileFailureNeverSucceedsTest.status(h, "m1"));
    }

    @Test
    void allErrorsCompileErrorsStayDiagnosticsWithKeysAndPositions() throws Exception {
        AllErrorsHarness h = new AllErrorsHarness(root, Map.of(), "m1", "m2");
        MavenProject m1 = h.module("m1");
        MavenProject m2 = h.module("m2");
        Path a = source("m1", "A", "    Missing field;\n    int f() {\n    }\n");
        Path b = source("m2", "B", "    int f() {\n        return 1;\n    }\n");
        h.start(m1);
        h.run(m1, AllErrorsHarness.compiler("compile"), new InProcessJavacMojo(options("m1", null), List.of(a), null));
        assertThrows(AllErrorsDeferredException.class, () -> h.collector.realize(h.session, m1));
        h.start(m2);
        h.run(m2, AllErrorsHarness.compiler("compile"), new InProcessJavacMojo(options("m2", null), List.of(b), null));
        h.collector.realize(h.session, m2);
        h.succeedWithoutRealising(m2);
        h.endSession();

        List<String[]> rows = rowsOf(h, "m1");
        assertEquals(
                List.of("compiler.err.cant.resolve.location"),
                rows.stream().map(r -> r[8]).toList(),
                "javac stops before flow analysis here: one attribution error, no crash record");
        assertEquals("m1/src/main/java/com/acme/A.java", rows.get(0)[4]);
        assertEquals("4", rows.get(0)[5]);
        assertTrue(rowsOf(h, "m2").isEmpty());
        assertInstanceOf(BuildSuccess.class, h.result.getBuildSummary(m2));
        assertEquals("SUCCESS", CompileFailureNeverSucceedsTest.status(h, "m2"));
        assertTrue(Files.isRegularFile(root.resolve("m2/target/classes/com/acme/B.class")));
    }

    @Test
    void lintAllWarningsStayWarningsAndACrashStaysAnError() throws Exception {
        AllErrorsHarness h = new AllErrorsHarness(
                root, Map.of(AllErrorsMode.LINT, "true", AllErrorsMode.DOCLINT, "off"), "m1", "m2");
        MavenProject m1 = h.module("m1");
        MavenProject m2 = h.module("m2");
        Path a = source("m1", "A", "    java.util.List raw = new java.util.ArrayList();\n");
        Path b = source("m2", "B", "");
        h.start(m1);
        h.run(
                m1,
                AllErrorsHarness.compiler("compile"),
                new InProcessJavacMojo(options("m1", null, "-Xlint:all"), List.of(a), null));
        h.collector.realize(h.session, m1);
        h.succeedWithoutRealising(m1);
        h.start(m2);
        h.run(
                m2,
                AllErrorsHarness.compiler("compile"),
                new InProcessJavacMojo(options("m2", unloadablePluginService(), "-Xlint:all"), List.of(b), null));
        h.succeedWithoutRealising(m2);
        h.endSession();

        List<String[]> m1Rows = rowsOf(h, "m1");
        assertFalse(m1Rows.isEmpty());
        assertTrue(m1Rows.stream().allMatch(r -> r[7].equals("warning")), "lint findings are warnings");
        assertTrue(m1Rows.stream().anyMatch(r -> r[8].equals("compiler.warn.raw.class.use")));
        assertInstanceOf(BuildSuccess.class, h.result.getBuildSummary(m1));
        assertEquals("SUCCESS", CompileFailureNeverSucceedsTest.status(h, "m1"));

        List<String[]> m2Rows = rowsOf(h, "m2");
        assertEquals(1, m2Rows.size());
        assertEquals(CompilerCrash.CODE, m2Rows.get(0)[8]);
        assertNotNull(h.result.getBuildSummary(m2));
        assertInstanceOf(BuildFailure.class, h.result.getBuildSummary(m2), "never SUCCESS, also with --lint-all");
    }

    /**
     * The R2D slice-versus-census reproducer (round 6): JDK 21 javac throws an {@code AssertionError} in
     * {@code Attr.visitYield} for a switch expression whose cases name a member of a missing type, after it has
     * reported that type missing. javac swallows an exception thrown after its first error, so the compile ends as if
     * it had only failed and the sources after the crash report nothing.
     */
    private Path[] yieldCrashSources(String module) throws IOException {
        Path crash = source(
                module,
                "Yield",
                "    enum Op { A, B }\n\n    static Missing.Operation of(Op op) {\n        return switch (op) {\n"
                        + "            case A -> Missing.Operation.A;\n            case B -> Missing.Operation.B;\n"
                        + "        };\n    }\n");
        Path after = source(module, "After", "    int broken() {\n        return \"after\";\n    }\n");
        return new Path[] {crash, after};
    }

    private List<String> allErrorsOptions(String module, boolean dev) throws IOException {
        List<String> options = new ArrayList<>(options(module, null));
        AllErrorsMojoConfigurer.javacArguments(new AllErrorsMojoConfigurer.Options(
                        true, false, AllErrorsMode.DEFAULT_SHOULD_STOP, false, AllErrorsMode.DEFAULT_COMPILE_POLICY))
                .stream()
                .filter(argument -> dev || !argument.equals(AllErrorsMojoConfigurer.JAVAC_DEV))
                .forEach(options::add);
        return options;
    }

    @Test
    void javacCrashAfterErrorsIsRecordedAsPartialWithAllErrorsArguments() throws Exception {
        AllErrorsHarness h = new AllErrorsHarness(root, Map.of(), "m1");
        MavenProject m1 = h.module("m1");
        Path[] sources = yieldCrashSources("m1");
        h.start(m1);
        h.run(
                m1,
                AllErrorsHarness.compiler("compile"),
                new InProcessJavacMojo(allErrorsOptions("m1", true), List.of(sources), null));
        assertThrows(AllErrorsDeferredException.class, () -> h.collector.realize(h.session, m1));
        h.succeedWithoutRealising(m1);
        h.endSession();

        List<String[]> rows = rowsOf(h, "m1");
        assertTrue(rows.stream().noneMatch(r -> r[4].endsWith("After.java")), "javac never checked After.java");
        List<String[]> crashes =
                rows.stream().filter(r -> r[8].equals(CompilerCrash.CODE)).toList();
        assertEquals(1, crashes.size(), "one crash record next to the diagnostics");
        long errors = rows.stream().filter(r -> r[7].equals("error")).count() - 1;
        assertTrue(errors > 0, "javac reported errors before it crashed");
        String message = crashes.get(0)[9];
        assertTrue(message.startsWith(CompilerCrash.partial((int) errors) + " | An exception has occurred"), message);
        assertTrue(message.endsWith(" | caused by: java.lang.AssertionError"), message);
        assertEquals("FAILED", CompileFailureNeverSucceedsTest.status(h, "m1"));
    }

    @Test
    void withoutDevJavacSwallowsTheCrashAndTheSourceOrderDecidesTheRows() throws Exception {
        AllErrorsHarness h = new AllErrorsHarness(root, Map.of(), "m1", "m2");
        MavenProject m1 = h.module("m1");
        MavenProject m2 = h.module("m2");
        Path[] first = yieldCrashSources("m1");
        Path[] second = yieldCrashSources("m2");
        h.start(m1);
        h.run(
                m1,
                AllErrorsHarness.compiler("compile"),
                new InProcessJavacMojo(allErrorsOptions("m1", false), List.of(first[0], first[1]), null));
        h.succeedWithoutRealising(m1);
        h.start(m2);
        h.run(
                m2,
                AllErrorsHarness.compiler("compile"),
                new InProcessJavacMojo(allErrorsOptions("m2", false), List.of(second[1], second[0]), null));
        h.succeedWithoutRealising(m2);
        h.endSession();

        List<String[]> crashFirst = rowsOf(h, "m1");
        List<String[]> crashLast = rowsOf(h, "m2");
        assertTrue(crashFirst.stream().noneMatch(r -> r[8].equals(CompilerCrash.CODE)), "the crash is swallowed");
        assertTrue(crashFirst.stream().noneMatch(r -> r[4].endsWith("After.java")), "crash first: After unchecked");
        assertTrue(crashLast.stream().anyMatch(r -> r[4].endsWith("After.java")), "crash last: After reported");
        assertTrue(crashLast.size() > crashFirst.size(), "same sources, other order, other counts");
    }
}
