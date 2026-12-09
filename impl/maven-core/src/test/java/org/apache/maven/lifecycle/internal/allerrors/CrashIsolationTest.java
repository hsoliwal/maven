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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.apache.maven.api.xml.XmlNode;
import org.apache.maven.execution.DefaultMavenExecutionRequest;
import org.apache.maven.execution.DefaultMavenExecutionResult;
import org.apache.maven.execution.MavenExecutionRequest;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.execution.MojoExecutionEvent;
import org.apache.maven.plugin.BuildPluginManager;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.descriptor.MojoDescriptor;
import org.apache.maven.plugin.descriptor.Parameter;
import org.apache.maven.plugin.descriptor.PluginDescriptor;
import org.apache.maven.project.MavenProject;
import org.eclipse.aether.RepositorySystemSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

/** Round 9: crash isolation finds the files javac crashes on and reports the diagnostics of the other sources. */
class CrashIsolationTest {
    @TempDir
    Path root;

    private PrintStream originalErr;
    private final ByteArrayOutputStream stderr = new ByteArrayOutputStream();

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

    // ---- the search

    private static List<String> sources(int count) {
        return IntStream.range(0, count)
                .mapToObj(i -> String.format("f%04d", i))
                .toList();
    }

    /** A runner whose javac crashes when the probe holds a crash file; records one row per source it got. */
    private static final class Simulated implements CrashIsolation.Runner {
        final Predicate<List<String>> crashes;
        final List<List<String>> probes = new ArrayList<>();

        Simulated(Predicate<List<String>> crashes) {
            this.crashes = crashes;
        }

        static Simulated crashingOn(String... files) {
            Set<String> crash = Set.of(files);
            return new Simulated(sources -> sources.stream().anyMatch(crash::contains));
        }

        @Override
        public CrashIsolation.Probe run(List<String> sources) {
            probes.add(sources);
            return new CrashIsolation.Probe(
                    crashes.test(sources),
                    sources.stream().map(CrashIsolationTest::row).toList());
        }
    }

    private static DiagnosticRecord row(String file) {
        return new DiagnosticRecord(
                "g:m:1", "m", "compile", "javac", file, 1, 1, DiagnosticRecord.ERROR, "k", "m", false, null, null);
    }

    @Test
    void findsTheCrashFileByBinarySearchAndRunsTheOthers() {
        Simulated runner = Simulated.crashingOn("f0005");
        CrashIsolation.Outcome outcome = CrashIsolation.isolate(sources(16), runner);
        assertNull(outcome.failure());
        assertEquals(List.of("f0005"), outcome.crashFiles());
        // prefixes of 8, 4, 6 and 5 sources, the 10 after f0005, then the 15 others
        assertEquals(
                List.of(8, 4, 6, 5, 10, 15),
                runner.probes.stream().map(List::size).toList());
        assertEquals(6, outcome.probes());
        assertEquals(
                sources(16).stream().filter(s -> !s.equals("f0005")).toList(),
                outcome.rest().records().stream().map(DiagnosticRecord::file).toList());
        assertFalse(outcome.rest().crashed());
    }

    @Test
    void findsEveryCrashFileInSortedOrder() {
        Simulated runner = Simulated.crashingOn("f0011", "f0003");
        CrashIsolation.Outcome outcome = CrashIsolation.isolate(sources(16), runner);
        assertNull(outcome.failure());
        assertEquals(List.of("f0003", "f0011"), outcome.crashFiles());
        assertEquals(11, outcome.probes());
    }

    @Test
    void sameSourcesGiveTheSameProbes() {
        Simulated first = Simulated.crashingOn("f0003", "f0011");
        Simulated second = Simulated.crashingOn("f0003", "f0011");
        CrashIsolation.isolate(sources(16), first);
        CrashIsolation.isolate(sources(16), second);
        assertEquals(first.probes, second.probes);
    }

    @Test
    void aCrashFileFirstNeedsACleanProbeAfterIt() {
        Simulated runner = Simulated.crashingOn("f0000");
        CrashIsolation.Outcome outcome = CrashIsolation.isolate(sources(8), runner);
        assertNull(outcome.failure());
        assertEquals(List.of("f0000"), outcome.crashFiles());
        // prefixes of 4, 2, 1; the 7 others once (the run without the crash file reuses it)
        assertEquals(List.of(4, 2, 1, 7), runner.probes.stream().map(List::size).toList());
    }

    @Test
    void givesUpWhenEveryProbeCrashes() {
        Simulated runner = new Simulated(sources -> true);
        CrashIsolation.Outcome outcome = CrashIsolation.isolate(sources(8), runner);
        assertEquals(CrashIsolation.NOT_THE_SOURCES, outcome.failure());
        assertEquals(List.of(), outcome.crashFiles());
        assertNull(outcome.rest());
        assertEquals(6, outcome.probes());
    }

    @Test
    void givesUpOnASingleSourceWithoutAProbe() {
        Simulated runner = Simulated.crashingOn("f0000");
        CrashIsolation.Outcome outcome = CrashIsolation.isolate(sources(1), runner);
        assertEquals("a single source: nothing to isolate", outcome.failure());
        assertEquals(0, outcome.probes());
        assertEquals("no sources", CrashIsolation.isolate(List.of(), runner).failure());
    }

    @Test
    void givesUpAfterTooManyCrashFiles() {
        List<String> sources = sources(18);
        String[] even = IntStream.range(0, 9).mapToObj(i -> sources.get(2 * i)).toArray(String[]::new);
        CrashIsolation.Outcome outcome = CrashIsolation.isolate(sources, Simulated.crashingOn(even));
        assertEquals("javac crashes on more than " + CrashIsolation.MAX_CRASH_FILES + " files", outcome.failure());
        assertTrue(outcome.probes() < CrashIsolation.MAX_PROBES, () -> outcome.probes() + " probes");
    }

    @Test
    void givesUpAfterTooManyProbes() {
        List<String> sources = sources(4096);
        String[] spread =
                IntStream.range(0, 8).mapToObj(i -> sources.get(500 * i + 7)).toArray(String[]::new);
        CrashIsolation.Outcome outcome = CrashIsolation.isolate(sources, Simulated.crashingOn(spread));
        assertEquals("more than " + CrashIsolation.MAX_PROBES + " probes", outcome.failure());
        assertEquals(CrashIsolation.MAX_PROBES, outcome.probes());
    }

    @Test
    void givesUpWhenTheOthersStillCrash() {
        Simulated runner = new Simulated(
                sources -> sources.contains("f0005") || sources.contains("f0000") && sources.contains("f0015"));
        CrashIsolation.Outcome outcome = CrashIsolation.isolate(sources(16), runner);
        assertEquals("the sources without the 1 crash file(s) still crash javac", outcome.failure());
    }

    @Test
    void givesUpWhenAProbeFails() {
        CrashIsolation.Outcome outcome = CrashIsolation.isolate(sources(4), sources -> {
            throw new IllegalStateException("boom");
        });
        assertEquals("a probe failed: java.lang.IllegalStateException: boom", outcome.failure());
    }

    @Test
    void unreportedIsTheMultisetDifferenceOfTheRows() {
        DiagnosticRecord a = row("A.java");
        DiagnosticRecord z = row("Z.java");
        assertEquals(List.of(a, z), CrashIsolation.unreported(List.of(a, row("Y.java")), List.of(a, a, z)));
        assertEquals(List.of(), CrashIsolation.unreported(List.of(a, z), List.of(z, a)));
        assertEquals(
                List.of(z),
                CrashIsolation.unreported(
                        List.of(a), List.of(a.withCascade(true).withIsolated(true), z)));
    }

    // ---- the compiler execution

    @Test
    void probeConfigurationReplacesTheIncludesAndAppendsTheProbeArguments() {
        XmlNode configuration = XmlNode.newInstance(
                "configuration",
                null,
                null,
                List.of(
                        XmlNode.newInstance("release", "21"),
                        XmlNode.newInstance(
                                "includes", null, null, List.of(XmlNode.newInstance("include", "**/*.java")), null),
                        XmlNode.newInstance(
                                "compilerArgs", null, null, List.of(XmlNode.newInstance("arg", "-XDdev")), null)),
                null);
        XmlNode probe = CrashIsolation.configuration(configuration, "includes", List.of("p/A.java", "p/B.java"));
        assertEquals(
                List.of("release", "compilerArgs", "includes"),
                probe.children().stream().map(XmlNode::name).toList());
        assertEquals(
                List.of("-XDdev", "-implicit:none", "-XDshould-stop.ifNoError=FLOW"),
                probe.child("compilerArgs").children().stream()
                        .map(XmlNode::value)
                        .toList());
        assertEquals(
                List.of("p/A.java", "p/B.java"),
                probe.child("includes").children().stream().map(XmlNode::value).toList());
        XmlNode bare =
                CrashIsolation.configuration(XmlNode.newInstance("configuration"), "testIncludes", List.of("T.java"));
        assertEquals(
                List.of("compilerArgs", "testIncludes"),
                bare.children().stream().map(XmlNode::name).toList());
    }

    @Test
    @SuppressWarnings("deprecation") // the string source roots maven-compiler-plugin 3.x reads
    void sourcesComeFromTheIncrementalSourceListSortedByTheirPathInTheirRoot() throws Exception {
        MavenProject project = project("m1");
        Path main = root.resolve("m1/src/main/java");
        Path generated = root.resolve("m1/target/generated-sources/x");
        project.addCompileSourceRoot(main.toString());
        project.addCompileSourceRoot(generated.toString());
        MojoExecution execution = compilerExecution("compile");
        Path list = Files.createDirectories(
                root.resolve("m1/target/maven-status/maven-compiler-plugin/compile/default-compile"));
        Files.write(
                list.resolve("inputFiles.lst"),
                List.of(
                        main.resolve("p/b/B.java").toString(),
                        generated.resolve("p/A.java").toString(),
                        main.resolve("p/C.java").toString()),
                StandardCharsets.UTF_8);
        Map<String, String> includes = CrashIsolation.includes(project, execution);
        assertEquals(List.of("p/A.java", "p/C.java", "p/b/B.java"), List.copyOf(includes.values()));
        assertEquals(
                generated.resolve("p/A.java").toString(),
                includes.keySet().iterator().next());

        Files.write(
                list.resolve("inputFiles.lst"),
                List.of(root.resolve("elsewhere/D.java").toString()));
        CrashIsolation.Outcome outcome = CrashIsolation.isolate(
                mock(BuildPluginManager.class), null, project, execution, (s, t) -> java.util.Optional.empty());
        assertTrue(outcome.failure().startsWith("no source list: "), outcome.failure());
        assertTrue(outcome.failure().endsWith(" is in no source root of the execution"), outcome.failure());
    }

    @Test
    void givesUpWithoutAPluginManagerOrForAMaven4Plugin() {
        MojoExecution execution = compilerExecution("compile");
        assertEquals(
                "no plugin manager",
                CrashIsolation.isolate(null, null, project("m1"), execution, (s, t) -> java.util.Optional.empty())
                        .failure());
        assertEquals(
                "needs maven-compiler-plugin 3.x",
                CrashIsolation.isolate(
                                mock(BuildPluginManager.class),
                                null,
                                project("m1"),
                                AllErrorsHarness.compiler("compile"),
                                (s, t) -> java.util.Optional.empty())
                        .failure());
    }

    @Test
    void quietCaptureKeepsStandardErrorWithoutForwardingIt() {
        StderrCapture.begin(true);
        System.err.print("probe crash report");
        assertEquals("probe crash report", StderrCapture.end());
        StderrCapture.begin();
        System.err.print("crash report");
        assertEquals("crash report", StderrCapture.end());
        assertEquals("crash report", stderr.toString(StandardCharsets.UTF_8));
    }

    // ---- the report

    private static ReportIdentity identity(boolean crashIsolation) {
        return new ReportIdentity(
                "1715dc4b1978e064e5a903a09d5eaddbec671107",
                "maven-allerrors2-r9",
                true,
                false,
                "simple",
                "FLOW",
                "off",
                "sorted",
                CheckoutRoot.TOKEN,
                null,
                null,
                crashIsolation);
    }

    private static final Map<String, String> SELECTORS =
            new ReportScope(List.of(), List.of(), List.of(), List.of(), null).describe();

    @Test
    void identityAndReportHaveTheIsolatedColumnOnlyWithCrashIsolationOn() {
        assertFalse(identity(false).pairs().containsKey(ReportIdentity.CRASH_ISOLATION));
        assertEquals("true", identity(true).pairs().get(ReportIdentity.CRASH_ISOLATION));
        List<DiagnosticRecord> records = List.of(row("A.java"), row("Z.java").withIsolated(true));
        List<String> off = DiagnosticsReport.tsv(SELECTORS, identity(false), records)
                .lines()
                .toList();
        assertEquals(DiagnosticsReport.HEADER, off.get(1));
        assertEquals(12, off.get(3).split("\t", -1).length);
        List<String> on = DiagnosticsReport.tsv(SELECTORS, identity(true), records)
                .lines()
                .toList();
        assertTrue(on.get(0).contains("; identity.crashIsolation=true; info."), on.get(0));
        assertEquals(DiagnosticsReport.HEADER_ISOLATED, on.get(1));
        assertTrue(on.get(2).endsWith("\tfalse"), on.get(2));
        assertTrue(on.get(3).endsWith("\ttrue"), on.get(3));
        DiagnosticsReport.Summary summary = new DiagnosticsReport.Summary(0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        String jsonOff =
                DiagnosticsReport.json(summary, SELECTORS, identity(false), List.of(), records, PatternRules.NONE);
        String jsonOn =
                DiagnosticsReport.json(summary, SELECTORS, identity(true), List.of(), records, PatternRules.NONE);
        assertFalse(jsonOff.contains("isolated"));
        assertTrue(jsonOn.contains("\"patterns\": [], \"isolated\": true}"), jsonOn);
        assertTrue(jsonOn.contains("\"crashIsolation\": \"true\""), jsonOn);
    }

    private Path report(String name, ReportIdentity identity, DiagnosticRecord... rows) throws IOException {
        Path directory = root.resolve(name);
        DiagnosticsReport.write(
                directory,
                new DiagnosticsReport.Summary(0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
                SELECTORS,
                identity,
                List.of(new DiagnosticsReport.ModuleStatus("m", "m", "m", "FAILED", false, List.of(), 0, 0)),
                List.of(rows),
                PatternRules.NONE);
        return directory;
    }

    private static int compare(ByteArrayOutputStream err, String... args) {
        return DiagnosticsCompare.run(
                args, new PrintStream(new ByteArrayOutputStream()), new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    @Test
    void compareRefusesMixedCrashIsolationAlsoWithAllowLegacy() throws IOException {
        Path off = report("off", identity(false), row("A.java"));
        Path on = report("on", identity(true), row("A.java"), row("Z.java").withIsolated(true));
        Path on2 = report("on2", identity(true), row("A.java"), row("Z.java").withIsolated(true));
        for (String[] args : List.of(
                new String[] {off.toString(), on.toString()},
                new String[] {DiagnosticsCompare.ALLOW_LEGACY, off.toString(), on.toString()},
                new String[] {DiagnosticsCompare.PER_MODULE, on.toString(), off.toString()})) {
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            assertEquals(DiagnosticsCompare.REFUSED, compare(err, args));
            assertTrue(
                    err.toString(StandardCharsets.UTF_8)
                            .contains("refused: crash isolation differs: identity.crashIsolation"),
                    err::toString);
        }
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        assertEquals(DiagnosticsCompare.SAME, compare(err, on.toString(), on2.toString()), err::toString);
        assertEquals(
                DiagnosticsCompare.SAME,
                compare(err, DiagnosticsCompare.PER_MODULE, on.toString(), on2.toString()),
                err::toString);
    }

    // ---- through the collector, with the real javac

    private MavenProject project(String artifactId) {
        return new AllErrorsHarness(root, Map.of(), artifactId).module(artifactId);
    }

    /** {@return a maven-compiler-plugin 3.x execution with a descriptor that declares its sources and arguments} */
    private static MojoExecution compilerExecution(String goal) {
        PluginDescriptor plugin = new PluginDescriptor();
        plugin.setGroupId("org.apache.maven.plugins");
        plugin.setArtifactId("maven-compiler-plugin");
        plugin.setVersion("3.12.1");
        MojoDescriptor mojo = new MojoDescriptor();
        mojo.setGoal(goal);
        mojo.setPluginDescriptor(plugin);
        try {
            for (String name : List.of("includes", "testIncludes", "compilerArgs")) {
                Parameter parameter = new Parameter();
                parameter.setName(name);
                mojo.addParameter(parameter);
            }
        } catch (org.apache.maven.plugin.descriptor.DuplicateParameterException e) {
            throw new IllegalStateException(e);
        }
        MojoExecution execution = new MojoExecution(mojo, "default-" + goal, MojoExecution.Source.LIFECYCLE);
        execution.setLifecyclePhase("compile".equals(goal) ? "compile" : "test-compile");
        List<String> arguments = AllErrorsMojoConfigurer.javacArguments(
                new AllErrorsMojoConfigurer.Options(true, false, "FLOW", false, "simple"));
        execution.setConfiguration(XmlNode.newInstance(
                "configuration",
                null,
                null,
                List.of(XmlNode.newInstance(
                        "compilerArgs",
                        null,
                        null,
                        arguments.stream()
                                .map(a -> XmlNode.newInstance("arg", a))
                                .toList(),
                        null)),
                null));
        return execution;
    }

    private Path source(String type, String body) throws IOException {
        Path file = root.resolve("m1/src/main/java/com/acme").resolve(type + ".java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "package com.acme;\n\npublic class " + type + " {\n" + body + "}\n");
        return file;
    }

    /**
     * The compiler mojo of an execution as maven-compiler-plugin 3.x runs it: the sources its includes select (all
     * without includes), in sorted order, javac options from its {@code compilerArgs}; writes its source list.
     */
    private JavacCrashReproducerTest.InProcessJavacMojo mojo(MojoExecution execution, List<Path> all)
            throws IOException {
        XmlNode configuration = execution.getConfiguration().getDom();
        Path module = root.resolve("m1");
        Path sources = module.resolve("src/main/java");
        XmlNode includes = configuration.child("includes");
        List<Path> selected = includes == null
                ? all
                : includes.children().stream()
                        .map(XmlNode::value)
                        .map(sources::resolve)
                        .toList();
        Path status = Files.createDirectories(
                module.resolve("target/maven-status/maven-compiler-plugin/compile/default-compile"));
        Files.write(
                status.resolve("inputFiles.lst"),
                selected.stream().map(Path::toString).toList());
        List<String> options = new ArrayList<>(List.of(
                "-d",
                Files.createDirectories(module.resolve("target/classes")).toString(),
                "-sourcepath",
                sources.toString(),
                "-proc:none"));
        configuration.child("compilerArgs").children().forEach(arg -> options.add(arg.value()));
        return new JavacCrashReproducerTest.InProcessJavacMojo(
                options, selected.stream().sorted().toList(), null);
    }

    @SuppressWarnings("deprecation") // the string source roots maven-compiler-plugin 3.x reads
    private List<String[]> isolatedRun(Map<String, String> properties, List<MojoExecution> probes) throws Exception {
        Path a = source("A", "    int a() {\n        return \"a\";\n    }\n");
        Path y = source(
                "Y",
                "    Missing f(int i) {\n        return switch (i) {\n            default -> x;\n        };\n    }\n");
        Path z = source("Z", "    int z() {\n        return \"z\";\n    }\n");
        List<Path> all = List.of(a, y, z);
        BuildPluginManager plugins = mock(BuildPluginManager.class);
        AllErrorsCollector collector = new AllErrorsCollector(() -> plugins);
        AllErrorsHarness h = new AllErrorsHarness(root, collector, properties, "m1");
        MavenProject m1 = h.module("m1");
        m1.addCompileSourceRoot(root.resolve("m1/src/main/java").toString());
        doAnswer(invocation -> {
                    MavenSession session = invocation.getArgument(0);
                    MojoExecution probe = invocation.getArgument(1);
                    probes.add(probe);
                    JavacCrashReproducerTest.InProcessJavacMojo mojo = mojo(probe, all);
                    MojoExecutionEvent event = new MojoExecutionEvent(session, m1, probe, mojo);
                    collector.beforeMojoExecution(event);
                    mojo.execute();
                    collector.afterMojoExecutionSuccess(event);
                    return null;
                })
                .when(plugins)
                .executeMojo(any(MavenSession.class), any(MojoExecution.class));
        MojoExecution execution = compilerExecution("compile");
        h.start(m1);
        assertNull(h.run(m1, execution, mojo(execution, all)));
        h.endSession();
        return h.rows();
    }

    private static String cells(String[] row) {
        return String.join("|", Stream.of(row).toList());
    }

    @Test
    void isolatesTheYieldCrashOfARealJavacAndReportsTheSourceAfterIt() throws Exception {
        List<MojoExecution> probes = new ArrayList<>();
        List<String[]> rows = isolatedRun(Map.of(AllErrorsMode.CRASH_ISOLATION, "true"), probes);
        String y = "m1/src/main/java/com/acme/Y.java";
        List<String> crash = rows.stream()
                .filter(r -> r[8].equals(CompilerCrash.CODE))
                .map(CrashIsolationTest::cells)
                .toList();
        assertEquals(
                1, crash.size(), rows.stream().map(CrashIsolationTest::cells).toList()::toString);
        assertTrue(
                crash.get(0)
                        .startsWith(
                                "m1|com.acme|compile|javac|" + y + "|-|-|error|compiler.crash|"
                                        + "crash isolation: javac crashes on this file; the other sources were compiled without it | "),
                crash.get(0));
        assertTrue(crash.get(0).endsWith("|false|-|true"), crash.get(0));
        // A and Y report what the crashed run reported; Z only through isolation
        assertEquals(
                List.of("A.java:false", "Y.java:false", "Y.java:false", "Z.java:true"),
                rows.stream()
                        .filter(r -> r[7].equals("error") && !r[8].equals(CompilerCrash.CODE))
                        .map(r -> r[4].substring(r[4].lastIndexOf('/') + 1) + ":" + r[12])
                        .toList());
        // prefixes [A] and [A, Y], then [Z], then the others [A, Z]
        assertEquals(
                List.of(
                        List.of("com/acme/A.java"),
                        List.of("com/acme/A.java", "com/acme/Y.java"),
                        List.of("com/acme/Z.java"),
                        List.of("com/acme/A.java", "com/acme/Z.java")),
                probes.stream()
                        .map(p -> p.getConfiguration().getDom().child("includes").children().stream()
                                .map(XmlNode::value)
                                .toList())
                        .toList());
        assertFalse(stderr.toString(StandardCharsets.UTF_8).isEmpty());
        assertEquals(
                1,
                stderr.toString(StandardCharsets.UTF_8)
                        .lines()
                        .filter(l -> l.contains("An exception has occurred in the compiler"))
                        .count(),
                "only the crashed run prints its crash report; the probes are quiet");
    }

    @Test
    void withoutCrashIsolationTheCrashStaysOneRowAndNothingRunsAgain() throws Exception {
        List<MojoExecution> probes = new ArrayList<>();
        List<String[]> rows = isolatedRun(Map.of(), probes);
        assertEquals(List.of(), probes);
        assertTrue(rows.stream().allMatch(r -> r.length == 12));
        List<String[]> crash =
                rows.stream().filter(r -> r[8].equals(CompilerCrash.CODE)).toList();
        assertEquals(1, crash.size());
        assertEquals("-", crash.get(0)[4]);
        assertTrue(crash.get(0)[9].startsWith("javac stopped after 3 errors;"), crash.get(0)[9]);
        assertEquals(
                List.of("A.java", "Y.java", "Y.java"),
                rows.stream()
                        .filter(r -> r[7].equals("error") && !r[8].equals(CompilerCrash.CODE))
                        .map(r -> r[4].substring(r[4].lastIndexOf('/') + 1))
                        .toList());
    }

    @Test
    void crashIsolationNeedsTheAllErrorsMode() {
        MavenExecutionRequest request = new DefaultMavenExecutionRequest();
        request.getUserProperties().setProperty(AllErrorsMode.CRASH_ISOLATION, "true");
        MavenSession session =
                new MavenSession(mock(RepositorySystemSession.class), request, new DefaultMavenExecutionResult());
        assertFalse(AllErrorsMode.isCrashIsolation(session));
        request.getUserProperties().setProperty(AllErrorsMode.ENABLED, "true");
        assertTrue(AllErrorsMode.isCrashIsolation(session));
    }
}
