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
package org.apache.maven.cling.invoker.mvn;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.apache.maven.api.cli.Invoker;
import org.apache.maven.api.cli.InvokerException;
import org.apache.maven.api.cli.Parser;
import org.apache.maven.api.cli.ParserRequest;
import org.apache.maven.cling.invoker.ProtoLookup;
import org.apache.maven.jline.JLineMessageBuilderFactory;
import org.codehaus.plexus.classworlds.ClassWorld;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the real parser and invoker offline on a four-module reactor ({@code b} depends on {@code a}, {@code c} on
 * {@code b}) whose module lint-all outputs are pre-seeded, as the compiler plugin writes them.
 */
class LintAllInvokerTest extends MavenInvokerTestSupport {
    private static final String G = "org.example.lint";
    private static final String DIAGNOSTICS = LintAllReport.DIAGNOSTICS_FILE;
    private static final String SUMMARY = LintAllReport.SUMMARY_FILE;
    private static final String DIAGNOSTICS_HEADER = "module\tscope\tkind\tcode\tfile\tline\tcolumn\tmessage\tdetail\n";
    private static final String SUMMARY_HEADER =
            "module\tscope\tsources\tmatched_sources\tdiagnostics\trecorded\tcapture\n";

    @TempDir
    Path temporary;

    private int sequence;

    @Override
    protected Invoker createInvoker(ClassWorld classWorld) {
        return new MavenInvoker(
                ProtoLookup.builder().addMapping(ClassWorld.class, classWorld).build(), null);
    }

    @Override
    protected Parser createParser() {
        return new MavenParser();
    }

    @AfterEach
    void forgetPushedProperties() {
        // the invoker pushes -D user properties into system properties of this JVM
        for (String key : LintAll.FILTER_KEYS) {
            System.clearProperty(key);
        }
        System.clearProperty(LintAll.ENABLED);
    }

    @Test
    void reportOrdersRootsFirstAndFlagsCascades() throws Exception {
        Path root = reactor();
        Outcome outcome = run(root, "--lint-all", "validate");

        assertEquals(1, outcome.exitCode(), "errors were recorded, so the build does not report success");
        assertTrue(outcome.output().contains("reactor failure behaviour FAIL_NEVER"), outcome.output());
        assertTrue(outcome.output().contains("lint-all: 5 errors, 2 warnings"), outcome.output());
        assertTrue(
                outcome.output()
                        .contains(G + ":b ERRORS errors=3 warnings=0 (possible cascade; fix upstream first: " + G
                                + ":a)"),
                outcome.output());

        List<String> tsv = Files.readAllLines(root.resolve("target/lint-all/REPORT.tsv"));
        assertEquals("# filters\tnone (full report)", tsv.get(1));
        assertTrue(tsv.get(2).startsWith("# totals\tmodules=6\twith_errors=2\terrors=5\twarnings=2"), tsv.get(2));
        assertTrue(tsv.get(3).startsWith("module\tstatus\tbuild\terrors"), tsv.get(3));
        String a = row(tsv, G + ":a");
        assertTrue(a.startsWith(G + ":a\tERRORS\tSUCCESS\t2\t1\t0\t2\t0\t\ta/target/lint-all/" + DIAGNOSTICS), a);
        assertTrue(a.contains("surefire-reports=1 files,tests:4,failures:1,errors:0,skipped:1"), a);
        assertTrue(a.contains("checkstyle-result.xml=errors:2"), a);
        String b = row(tsv, G + ":b");
        assertTrue(b.startsWith(G + ":b\tERRORS\tSUCCESS\t3\t0\t0\t2\t1\t" + G + ":a\t"), b);
        String c = row(tsv, G + ":c");
        assertTrue(c.startsWith(G + ":c\tOBSERVED_CLEAN_UNBOUND\t"), c);
        assertTrue(c.contains(G + ":a") && c.contains(G + ":b"), "upstream modules with errors: " + c);
        assertTrue(
                c.contains("\tUNBOUND_V1\tfalse"),
                "an observed clean compiler report is not proof of current-invocation freshness");
        assertTrue(
                row(tsv, G + ":d").startsWith(G + ":d\tPARTIAL_FILTERED\t"),
                "unrecorded findings may not be described as skipped clean");
        assertTrue(row(tsv, G + ":e").startsWith(G + ":e\tNOT_COMPILED\t"), "compiled nothing");
        assertTrue(row(tsv, G + ":root").startsWith(G + ":root\tNO_LINT_DATA\t"));

        String md = Files.readString(root.resolve("target/lint-all/REPORT.md"));
        assertTrue(md.contains("- Filters: none (full report)"), md);
        assertTrue(md.contains("- Totals: 5 errors, 2 warnings"), md);
        int first = md.indexOf("1. `" + G + ":a` (ERRORS)");
        int second = md.indexOf("3. `" + G + ":b` (ERRORS)");
        assertTrue(first > 0 && second > first, md);
        assertTrue(
                md.contains("2. `" + G + ":d` (PARTIAL_FILTERED)"),
                "filtered diagnostics must precede dependent cascades in the root-first review order");
        assertTrue(md.contains("possible cascade: upstream `" + G + ":a`"), md);
        assertTrue(md.contains("### `compiler.err.cant.resolve.location` x3"), md);
        assertTrue(md.contains("- `b/src/main/java/b/B.java:7:9` cannot find symbol (symbol: class A)"), md);
        assertTrue(md.lines().count() <= LintAllReport.MARKDOWN_LINE_CAP);
    }

    @Test
    void explicitFailNeverKeepsTheZeroExitCode() throws Exception {
        Outcome outcome = run(reactor(), "-fn", "--lint-all", "validate");
        assertEquals(0, outcome.exitCode(), outcome.output());
        assertTrue(outcome.output().contains("lint-all: 5 errors"), outcome.output());
    }

    @Test
    void explicitFailFastWinsOverLintAll() throws Exception {
        Outcome outcome = run(reactor(), "-ff", "--lint-all", "validate");
        assertTrue(outcome.output().contains("reactor failure behaviour FAIL_FAST"), outcome.output());
    }

    @Test
    void filtersAreEchoedSoAFilteredReportIsNotMistakenForAFullOne() throws Exception {
        Path root = reactor();
        Outcome outcome = run(root, "--lint-all", "-Dmaven.lintAll.packages=com.acme.**", "validate");
        assertTrue(outcome.output().contains("filters: maven.lintAll.packages=com.acme.**"), outcome.output());
        List<String> tsv = Files.readAllLines(root.resolve("target/lint-all/REPORT.tsv"));
        assertEquals("# filters\tmaven.lintAll.packages=com.acme.**", tsv.get(1));
        assertTrue(Files.readString(root.resolve("target/lint-all/REPORT.md"))
                .contains("- Filters: maven.lintAll.packages=com.acme.** (partial report"));
    }

    @Test
    void withoutLintAllNothingChanges() throws Exception {
        Path root = reactor();
        Outcome outcome = run(root, "validate");
        assertEquals(0, outcome.exitCode(), outcome.output());
        assertFalse(outcome.output().contains("lint-all"), outcome.output());
        assertFalse(Files.exists(root.resolve("target/lint-all")));
    }

    private Path reactor() throws Exception {
        Path root = temporary.resolve("reactor-" + ++sequence);
        Files.createDirectories(root.resolve(".mvn"));
        Files.writeString(root.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>org.example.lint</groupId>
                  <artifactId>root</artifactId>
                  <version>1</version>
                  <packaging>pom</packaging>
                  <modules><module>a</module><module>b</module><module>c</module><module>d</module><module>e</module></modules>
                </project>
                """);
        module(root, "a", null);
        module(root, "b", "a");
        module(root, "c", "b");
        module(root, "d", null);
        module(root, "e", null);

        seed(
                root,
                "a",
                "main\t2\t2\t3\t3\tjavax.tools",
                List.of(
                        "main\tERROR\tcompiler.err.illegal.start.of.expr\ta/src/main/java/a/A.java\t3\t17\tillegal start of expression\t",
                        "main\tERROR\tcompiler.err.prob.found.req\ta/src/main/java/a/A.java\t5\t20\tincompatible types: int cannot be converted to java.lang.String\t",
                        "main\tWARNING\tcompiler.warn.source.no.bootclasspath\t\t0\t0\t[options] bootstrap class path not set\t"));
        seed(
                root,
                "b",
                "main\t1\t1\t2\t2\tjavax.tools\ntest\t1\t1\t1\t1\tjavax.tools",
                List.of(
                        "main\tERROR\tcompiler.err.cant.resolve.location\tb/src/main/java/b/B.java\t7\t9\tcannot find symbol\tsymbol: class A",
                        "main\tERROR\tcompiler.err.cant.resolve.location\tb/src/main/java/b/B.java\t8\t9\tcannot find symbol\tsymbol: class A",
                        "test\tERROR\tcompiler.err.cant.resolve.location\tb/src/test/java/b/BTest.java\t4\t5\tcannot find symbol\tsymbol: class B"));
        seed(root, "c", "main\t1\t1\t0\t0\tjavax.tools", List.of());
        seed(
                root,
                "d",
                "main\t4\t0\t10\t1\tjavax.tools",
                List.of(
                        "main\tWARNING\tcompiler.warn.source.no.bootclasspath\t\t0\t0\t[options] bootstrap class path not set\t"));

        seed(root, "e", null, List.of());

        Path reports = Files.createDirectories(root.resolve("a/target/surefire-reports"));
        Files.writeString(reports.resolve("TEST-a.ATest.xml"), """
                <?xml version="1.0" encoding="UTF-8"?>
                <testsuite name="a.ATest" time="0.1" tests="4" errors="0" skipped="1" failures="1">
                </testsuite>
                """);
        Files.writeString(root.resolve("a/target/checkstyle-result.xml"), """
                <checkstyle><file name="A.java"><error line="1" message="x"/><error line="2" message="y"/></file></checkstyle>
                """);
        return root;
    }

    private static void module(Path root, String name, String dependency) throws Exception {
        Files.createDirectories(root.resolve(name));
        String dependencies = dependency == null
                ? ""
                : "<dependencies><dependency><groupId>" + G + "</groupId><artifactId>" + dependency
                        + "</artifactId><version>1</version><type>pom</type></dependency></dependencies>";
        Files.writeString(
                root.resolve(name).resolve("pom.xml"),
                "<project xmlns=\"http://maven.apache.org/POM/4.0.0\"><modelVersion>4.0.0</modelVersion>"
                        + "<parent><groupId>" + G
                        + "</groupId><artifactId>root</artifactId><version>1</version></parent>"
                        + "<artifactId>" + name + "</artifactId><packaging>pom</packaging>" + dependencies
                        + "</project>");
    }

    private static void seed(Path root, String module, String summary, List<String> rows) throws Exception {
        Path directory = Files.createDirectories(root.resolve(module).resolve("target/lint-all"));
        String id = G + ":" + module + "\t";
        StringBuilder summaries = new StringBuilder(SUMMARY_HEADER);
        if (summary != null) {
            for (String row : summary.split("\n")) {
                summaries.append(id).append(row).append('\n');
            }
        }
        Files.writeString(directory.resolve(SUMMARY), summaries.toString());
        StringBuilder sb = new StringBuilder(DIAGNOSTICS_HEADER);
        for (String row : rows) {
            sb.append(id).append(row).append('\n');
        }
        Files.writeString(directory.resolve(DIAGNOSTICS), sb.toString());
    }

    private static String row(List<String> tsv, String module) {
        return tsv.stream()
                .filter(line -> line.startsWith(module + "\t"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no row for " + module + " in " + tsv));
    }

    private Outcome run(Path cwd, String... arguments) throws Exception {
        Path home = temporary.resolve("home-" + sequence);
        Files.createDirectories(home);
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        List<String> args = new ArrayList<>(List.of("-B", "-ntp", "-o"));
        args.addAll(List.of(arguments));
        int exit;
        try (ClassWorld world = createClassWorld();
                Invoker invoker = createInvoker(world)) {
            try {
                exit = invoker.invoke(createParser()
                        .parseInvocation(ParserRequest.mvn(args, new JLineMessageBuilderFactory())
                                .cwd(cwd)
                                .userHome(home)
                                .stdOut(stdout)
                                .stdErr(stderr)
                                .embedded(true)
                                .build()));
            } catch (InvokerException.ExitException completed) {
                exit = completed.getExitCode();
            }
        }
        return new Outcome(exit, stdout.toString(StandardCharsets.UTF_8) + stderr.toString(StandardCharsets.UTF_8));
    }

    private record Outcome(int exitCode, String output) {}
}
