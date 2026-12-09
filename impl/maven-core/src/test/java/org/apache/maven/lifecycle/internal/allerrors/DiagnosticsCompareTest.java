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
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Round 5: two reports are compared per module only when the same build and switches wrote them. */
class DiagnosticsCompareTest {
    private static final String COMMIT = "1715dc4b1978e064e5a903a09d5eaddbec671107";
    private static final ReportIdentity R5 = new ReportIdentity(
            COMMIT,
            "maven-allerrors2-r5",
            true,
            false,
            "simple",
            "FLOW",
            "off",
            "sorted",
            CheckoutRoot.TOKEN,
            null,
            null);
    private static final Map<String, String> SELECTORS =
            new ReportScope(List.of(), List.of(), List.of(), List.of(), null).describe();

    @TempDir
    Path temp;

    private record Result(int status, String out, String err) {}

    private static Result compare(Path a, Path b) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int status = DiagnosticsCompare.run(
                new String[] {a.toString(), b.toString()},
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return new Result(status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private static DiagnosticRecord row(String module, String tool, String severity, boolean cascade) {
        return new DiagnosticRecord(
                module, module, "compile", tool, "F.java", 1, 1, severity, "k", "m", cascade, null, null);
    }

    private static DiagnosticRecord root(String module) {
        return row(module, "javac", DiagnosticRecord.ERROR, false);
    }

    private static DiagnosticRecord cascade(String module) {
        return row(module, "javac", DiagnosticRecord.ERROR, true);
    }

    private Path report(String name, ReportIdentity identity, Map<String, String> selectors, DiagnosticRecord... rows)
            throws IOException {
        Path directory = temp.resolve(name);
        List<DiagnosticsReport.ModuleStatus> modules = Stream.of(rows)
                .map(DiagnosticRecord::module)
                .distinct()
                .map(m -> new DiagnosticsReport.ModuleStatus(m, m, m, "FAILED", false, List.of(), 0, 0))
                .toList();
        DiagnosticsReport.write(
                directory,
                new DiagnosticsReport.Summary(0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
                selectors,
                identity,
                modules,
                List.of(rows),
                PatternRules.NONE);
        return directory;
    }

    private Path a() throws IOException {
        return report("a", R5, SELECTORS, root("core"), root("core"), cascade("core"), root("app"));
    }

    @Test
    void printsPerModuleRootAndCascadeDeltas() throws IOException {
        Path a = a();
        Path b = report(
                "b",
                R5,
                SELECTORS,
                root("core"),
                cascade("core"),
                cascade("core"),
                cascade("core"),
                root("app"),
                row("app", "javac", DiagnosticRecord.WARNING, false),
                row("web", "pmd", DiagnosticRecord.ERROR, false));

        Result result = compare(a.resolve(DiagnosticsReport.TSV), b.resolve(DiagnosticsReport.TSV));
        assertEquals(DiagnosticsCompare.DIFFERENT, result.status(), result.err());
        assertEquals(
                List.of(
                        "# maven-all-errors/2 compare: identity.commit=" + COMMIT
                                + "; identity.distId=maven-allerrors2-r5; identity.allErrors=true; identity.lint=false"
                                + "; identity.compilePolicy=simple; identity.shouldStop=FLOW; identity.doclint=off"
                                + "; identity.sourceOrder=sorted; identity.checkoutRoot=${rootDirectory}",
                        DiagnosticsCompare.COLUMNS,
                        "core\t2\t1\t-1\t1\t3\t+2\t0\t0\t0",
                        "app\t1\t1\t0\t0\t0\t0\t0\t1\t+1",
                        "web\t0\t1\t+1\t0\t0\t0\t0\t0\t0",
                        "(total)\t3\t3\t0\t1\t3\t+2\t0\t1\t+1"),
                result.out().lines().toList());
        assertEquals("", result.err());
        Result counts = compare(a.resolve(DiagnosticsReport.COUNTS), b.resolve(DiagnosticsReport.TSV));
        assertEquals(result, counts, "COUNTS.tsv gives the same comparison");
    }

    @Test
    void sameCountsExitZero() throws IOException {
        Path a = a();
        Path b = report("b", R5, SELECTORS, root("app"), cascade("core"), root("core"), root("core"));

        Result result = compare(a.resolve(DiagnosticsReport.TSV), b.resolve(DiagnosticsReport.TSV));
        assertEquals(DiagnosticsCompare.SAME, result.status(), result.err());
        assertEquals(
                "(total)\t3\t3\t0\t1\t1\t0\t0\t0\t0",
                result.out().lines().toList().get(4));
        assertEquals(result, compare(a.resolve(DiagnosticsReport.TSV), a.resolve(DiagnosticsReport.COUNTS)));
    }

    @Test
    void refusesAMixedComparison() throws IOException {
        Path a = a().resolve(DiagnosticsReport.TSV);
        String token = CheckoutRoot.TOKEN;
        List<ReportIdentity> others = List.of(
                new ReportIdentity(
                        "e336797ae0",
                        "maven-allerrors2-r5",
                        true,
                        false,
                        "simple",
                        "FLOW",
                        "off",
                        "sorted",
                        token,
                        null,
                        null),
                new ReportIdentity(
                        COMMIT,
                        "maven-allerrors2-r4",
                        true,
                        false,
                        "simple",
                        "FLOW",
                        "off",
                        "sorted",
                        token,
                        null,
                        null),
                new ReportIdentity(
                        COMMIT,
                        "maven-allerrors2-r5",
                        true,
                        true,
                        "simple",
                        "FLOW",
                        "off",
                        "sorted",
                        token,
                        null,
                        null),
                new ReportIdentity(
                        COMMIT, "maven-allerrors2-r5", true, false, null, "FLOW", "off", "sorted", token, null, null));
        List<String> keys = List.of("identity.commit", "identity.distId", "identity.lint", "identity.compilePolicy");
        for (int i = 0; i < others.size(); i++) {
            Path b = report("b" + i, others.get(i), SELECTORS, root("core")).resolve(DiagnosticsReport.TSV);
            Result result = compare(a, b);
            assertEquals(DiagnosticsCompare.REFUSED, result.status(), result.out());
            assertEquals("", result.out(), "nothing compared");
            assertTrue(result.err().contains("refused: dist identity differs: " + keys.get(i) + " A="), result.err());
            assertEquals(DiagnosticsCompare.REFUSED, compare(b, a).status());
        }

        ReportIdentity ignoreCase = new ReportIdentity(
                COMMIT,
                "maven-allerrors2-r5",
                true,
                false,
                "simple",
                "FLOW",
                "off",
                "sorted",
                CheckoutRoot.TOKEN + ",ignoreCase",
                null,
                null);
        Result result =
                compare(a, report("c", ignoreCase, SELECTORS, root("core")).resolve(DiagnosticsReport.TSV));
        assertEquals(DiagnosticsCompare.REFUSED, result.status());
        assertTrue(
                result.err()
                        .contains("refused: checkout-root normalisation differs: identity.checkoutRoot"
                                + " A=${rootDirectory} B=${rootDirectory},ignoreCase"),
                result.err());
    }

    @Test
    void refusesReportsWithoutAKnownBuild() throws IOException {
        Path a = a().resolve(DiagnosticsReport.TSV);
        Path round4 = temp.resolve("r4.tsv");
        Files.writeString(
                round4,
                "# maven-all-errors/2 selectors: packages=; includes=; excludes=; keys=; patterns=\n"
                        + DiagnosticsReport.HEADER + "\n",
                StandardCharsets.UTF_8);
        Result result = compare(round4, a);
        assertEquals(DiagnosticsCompare.REFUSED, result.status());
        assertTrue(result.err().contains("refused: A has no identity.* pairs"), result.err());
        assertTrue(compare(round4, round4).err().contains("A and B have no identity.* pairs"));

        ReportIdentity outsideGit = new ReportIdentity(
                ReportIdentity.NON_CANONICAL,
                "maven-allerrors2-r5",
                true,
                false,
                "simple",
                "FLOW",
                "off",
                "sorted",
                "x",
                null,
                null);
        Path b = report("b", outsideGit, SELECTORS, root("core")).resolve(DiagnosticsReport.TSV);
        result = compare(b, b);
        assertEquals(DiagnosticsCompare.REFUSED, result.status());
        assertTrue(result.err().contains("refused: A names no commit (identity.commit=NON_CANONICAL)"), result.err());
    }

    /**
     * Round 6: the R2D slice and census ran in two checkout directories; a module javac stopped in is partial.
     * Round 7: a module whose plugin passed the sources in an order that follows the directory is named too.
     */
    @Test
    void infoNeverRefusesAndNotesCheckoutDirectoriesAndPartialModules() throws IOException {
        ReportIdentity atA = new ReportIdentity(
                COMMIT,
                "5eed",
                true,
                false,
                "simple",
                "FLOW",
                "off",
                "sorted",
                CheckoutRoot.TOKEN,
                "maven-allerrors2-r6",
                "D:/x/A");
        ReportIdentity atB = new ReportIdentity(
                COMMIT,
                "5eed",
                true,
                false,
                "simple",
                "FLOW",
                "off",
                "sorted",
                CheckoutRoot.TOKEN,
                "apache-maven-4",
                "D:/x/B");
        DiagnosticRecord crash = new DiagnosticRecord(
                "core",
                "core",
                "test-compile",
                "javac",
                null,
                0,
                0,
                DiagnosticRecord.ERROR,
                CompilerCrash.CODE,
                CompilerCrash.partial(1) + " | caused by: java.lang.AssertionError",
                false,
                null,
                null);
        DiagnosticRecord order = new DiagnosticRecord(
                "app",
                "app",
                "compile",
                "maven",
                null,
                0,
                0,
                DiagnosticRecord.WARNING,
                SourceOrder.CODE,
                "javac source order follows the checkout directory",
                false,
                null,
                null);
        Path a = report("a", atA, SELECTORS, root("core"), root("app"), order);
        Path b = report("b", atB, SELECTORS, root("core"), crash, root("app"), order);

        Result result = compare(a.resolve(DiagnosticsReport.TSV), b.resolve(DiagnosticsReport.TSV));
        assertEquals(DiagnosticsCompare.DIFFERENT, result.status(), result.err());
        List<String> lines = result.out().lines().toList();
        assertEquals(
                List.of(
                        "# note: checkout directories differ: info.checkoutPath A=D:/x/A B=D:/x/B"
                                + " (counts can differ only in a module with a source.order record)",
                        "# note: partial counts: core has a compiler.crash record in B: javac stopped before it"
                                + " checked every source",
                        "# note: source order follows the checkout directory: app has a source.order record in A"
                                + " and B",
                        DiagnosticsCompare.COLUMNS,
                        "core\t1\t2\t+1\t0\t0\t0\t0\t0\t0"),
                lines.subList(1, 6));
        assertTrue(lines.get(0).endsWith("identity.checkoutRoot=${rootDirectory}"), "no info in the identity");
        Result counts = compare(a.resolve(DiagnosticsReport.COUNTS), b.resolve(DiagnosticsReport.COUNTS));
        assertEquals(DiagnosticsCompare.DIFFERENT, counts.status());
        assertTrue(counts.out().lines().noneMatch(l -> l.startsWith("# note: partial")), "COUNTS.tsv has no codes");
    }

    /** Round 8: a missing pair is named as missing (not {@code =null}); --allow-legacy waives it and says so. */
    @Test
    void namesAMissingPairAndAllowLegacyWaivesIt() throws IOException {
        Path b = a().resolve(DiagnosticsReport.TSV);
        String line1 = Files.readAllLines(b).get(0);
        Path a = temp.resolve("no-dist-id.tsv");
        Files.writeString(
                a,
                line1.replace("; identity.distId=maven-allerrors2-r5", "").replace("; identity.sourceOrder=sorted", "")
                        + "\n" + DiagnosticsReport.HEADER + "\n",
                StandardCharsets.UTF_8);

        Result result = compare(a, b);
        assertEquals(DiagnosticsCompare.REFUSED, result.status(), result.out());
        assertEquals(
                List.of(
                        "refused: A has no identity.distId pair (written before the distribution had a DIST_ID)",
                        "refused: identity.sourceOrder only in B=sorted (A was written before it existed)"),
                result.err().lines().toList());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int status = DiagnosticsCompare.run(
                new String[] {DiagnosticsCompare.ALLOW_LEGACY, a.toString(), b.toString()},
                new PrintStream(out, true, StandardCharsets.UTF_8),
                System.err);
        assertEquals(DiagnosticsCompare.DIFFERENT, status);
        assertEquals(
                List.of(
                        "# --allow-legacy: on, 2 waived",
                        "# --allow-legacy: waived: A has no identity.distId pair (written before the distribution had"
                                + " a DIST_ID)",
                        "# --allow-legacy: waived: identity.sourceOrder only in B=sorted (A was written before it"
                                + " existed)"),
                out.toString(StandardCharsets.UTF_8).lines().toList().subList(1, 4));
    }

    /** Round 8: the checkout directory is written with / separators; one written with \ before still compares. */
    @Test
    void checkoutPathIsReadable() throws IOException {
        ReportIdentity windows = new ReportIdentity(
                COMMIT,
                "maven-allerrors2-r5",
                true,
                false,
                "simple",
                "FLOW",
                "off",
                "sorted",
                CheckoutRoot.TOKEN,
                "maven-allerrors2-r8",
                "D:\\x\\A");
        Path a = report("a", windows, SELECTORS, root("core")).resolve(DiagnosticsReport.TSV);
        String line1 = Files.readAllLines(a).get(0);
        assertTrue(line1.endsWith("; info.checkoutPath=D:/x/A"), line1);
        assertTrue(line1.indexOf('\\') < 0, "nothing to escape: " + line1);

        Path old = temp.resolve("r7.tsv");
        Files.writeString(
                old,
                Files.readString(a).replace("info.checkoutPath=D:/x/A", "info.checkoutPath=D:\\\\x\\\\A"),
                StandardCharsets.UTF_8);
        Result same = compare(old, a);
        assertEquals(DiagnosticsCompare.SAME, same.status(), same.err());
        assertTrue(same.out().lines().noneMatch(l -> l.startsWith("# note: checkout")), same.out());
        Path b = temp.resolve("b.tsv");
        Files.writeString(b, Files.readString(a).replace("D:/x/A", "D:/x/B"), StandardCharsets.UTF_8);
        assertTrue(
                compare(old, b)
                        .out()
                        .contains("# note: checkout directories differ: info.checkoutPath A=D:/x/A B=D:/x/B"),
                "an old path reads with /");
    }

    @Test
    void notesSelectorsThatDiffer() throws IOException {
        Map<String, String> scoped =
                new ReportScope(List.of("com.acme.**"), List.of(), List.of(), List.of(), null).describe();
        Path b = report("b", R5, scoped, root("core"));

        Result result = compare(a().resolve(DiagnosticsReport.TSV), b.resolve(DiagnosticsReport.TSV));
        assertEquals(DiagnosticsCompare.DIFFERENT, result.status(), result.err());
        assertEquals(
                "# note: selector differs: packages A= B=com.acme.**",
                result.out().lines().toList().get(1));
    }

    @Test
    void failsOnUsageAndMalformedInput() throws IOException {
        Path a = a().resolve(DiagnosticsReport.TSV);
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        PrintStream stream = new PrintStream(err, true, StandardCharsets.UTF_8);
        assertEquals(DiagnosticsCompare.FAILED, DiagnosticsCompare.run(new String[] {a.toString()}, stream, stream));
        assertTrue(err.toString(StandardCharsets.UTF_8).startsWith("usage: "));
        assertEquals(
                DiagnosticsCompare.FAILED,
                compare(a, temp.resolve("missing.tsv")).status());

        String line1 = Files.readAllLines(a).get(0) + "\n";
        Map<String, String> broken = Map.of(
                "header.tsv", line1 + "module\tcount\n",
                "columns.tsv", line1 + DiagnosticsReport.HEADER + "\ncore\tx\n",
                "cascade.tsv",
                        line1 + DiagnosticsReport.HEADER
                                + "\ncore\t-\tcompile\tjavac\tF.java\t1\t1\terror\tk\tm\tyes\t-\n",
                "line1.tsv", "module\n");
        for (Map.Entry<String, String> file : broken.entrySet()) {
            Path b = temp.resolve(file.getKey());
            Files.writeString(b, file.getValue(), StandardCharsets.UTF_8);
            Result result = compare(a, b);
            assertEquals(DiagnosticsCompare.FAILED, result.status(), file.getKey());
            assertTrue(result.err().startsWith("error: "), result.err());
        }
    }
}
