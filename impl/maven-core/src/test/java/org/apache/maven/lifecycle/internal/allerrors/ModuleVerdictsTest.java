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
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Round 8: the verdict per module of a base and a head report ({@code DiagnosticsCompare --per-module}). */
class ModuleVerdictsTest {
    private static final String COMMIT = "85105a2a46bbf856fb01fb80ad5135a80fa55d28";
    private static final ReportIdentity R8 = identity("5eed");
    private static final Map<String, String> SELECTORS =
            new ReportScope(List.of(), List.of(), List.of(), List.of(), null).describe();
    private static final String LEGACY_LINE1 =
            "# maven-all-errors/2 selectors: packages=; includes=; excludes=; keys=; patterns=";
    private static final String DEPENDENCIES = "org.apache.maven.project.DependencyResolutionException";

    @TempDir
    Path temp;

    private record Result(int status, String out, String err) {}

    private static ReportIdentity identity(String distId) {
        return new ReportIdentity(
                COMMIT, distId, true, false, "simple", "FLOW", "off", "sorted", CheckoutRoot.TOKEN, null, null);
    }

    private static Result run(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int status = DiagnosticsCompare.run(
                args,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return new Result(status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private static DiagnosticRecord javac(String module, int line, boolean cascade) {
        return record(module, "javac", line, "compiler.err.cant.resolve", cascade);
    }

    private static DiagnosticRecord record(String module, String tool, int line, String code, boolean cascade) {
        return new DiagnosticRecord(
                module,
                module,
                "compile",
                tool,
                "F.java",
                line,
                1,
                DiagnosticRecord.ERROR,
                code,
                "m" + line,
                cascade,
                null,
                null);
    }

    private static DiagnosticRecord crash(String module) {
        return record(module, "javac", 0, CompilerCrash.CODE, false);
    }

    /** Writes a report whose modules have the statuses given, in that order, and the rows given. */
    private Path report(String name, ReportIdentity identity, Map<String, String> statuses, DiagnosticRecord... rows)
            throws IOException {
        Path directory = temp.resolve(name);
        List<DiagnosticsReport.ModuleStatus> modules = statuses.entrySet().stream()
                .map(e -> new DiagnosticsReport.ModuleStatus(
                        e.getKey(), e.getKey(), e.getKey(), e.getValue(), false, List.of(), 0, 0))
                .toList();
        DiagnosticsReport.write(
                directory,
                new DiagnosticsReport.Summary(0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
                SELECTORS,
                identity,
                modules,
                List.of(rows),
                PatternRules.NONE);
        return directory;
    }

    private static Map<String, String> statuses(String... moduleStatus) {
        Map<String, String> statuses = new LinkedHashMap<>();
        for (int i = 0; i < moduleStatus.length; i += 2) {
            statuses.put(moduleStatus[i], moduleStatus[i + 1]);
        }
        return statuses;
    }

    private Path base() throws IOException {
        return report(
                "base",
                R8,
                statuses(
                        "same", "FAILED", "better", "FAILED", "mixed", "FAILED", "worse", "FAILED", "deps", "FAILED",
                        "crashy", "FAILED", "clean", "SUCCESS", "broke", "SUCCESS", "fixed", "FAILED"),
                javac("same", 1, false),
                javac("better", 1, false),
                javac("better", 2, false),
                javac("mixed", 1, false),
                javac("mixed", 2, true),
                javac("mixed", 3, true),
                javac("worse", 1, false),
                record("deps", "maven", 0, DEPENDENCIES, false),
                javac("crashy", 1, false),
                crash("crashy"),
                javac("fixed", 1, false));
    }

    private Path head() throws IOException {
        return report(
                "head",
                R8,
                statuses(
                        "same", "FAILED", "better", "FAILED", "mixed", "FAILED", "worse", "FAILED", "deps", "FAILED",
                        "crashy", "FAILED", "clean", "SUCCESS", "broke", "FAILED", "fixed", "SUCCESS"),
                javac("same", 1, false),
                javac("better", 1, false),
                javac("mixed", 1, false),
                javac("mixed", 2, false),
                javac("worse", 1, false),
                javac("worse", 5, false),
                javac("deps", 1, false),
                javac("deps", 2, true),
                javac("crashy", 1, false),
                javac("crashy", 7, false),
                record("broke", "maven-surefire-plugin", 0, "test.failure", false));
    }

    @Test
    void givesEachModuleItsVerdict() throws IOException {
        Path base = base();
        Path head = head();

        Result result = run(DiagnosticsCompare.PER_MODULE, base.toString(), head.toString());
        assertEquals(DiagnosticsCompare.DIFFERENT, result.status(), result.err());
        assertEquals(
                List.of(
                        "# maven-all-errors/2 per-module: identity.commit=" + COMMIT
                                + "; identity.distId=5eed; identity.allErrors=true; identity.lint=false"
                                + "; identity.compilePolicy=simple; identity.shouldStop=FLOW; identity.doclint=off"
                                + "; identity.sourceOrder=sorted; identity.checkoutRoot=${rootDirectory}",
                        "# counted: javac error rows; crash = code compiler.crash, roots and cascades without it;"
                                + " new_rows/gone_rows: roots and cascades of B not in A / of A not in B, keyed by"
                                + " file, line, column, code, message",
                        "# status: A status from COUNTS.tsv: 9 modules, 7 not SUCCESS;"
                                + " B status from COUNTS.tsv: 9 modules, 7 not SUCCESS",
                        "# verdicts: BETTER=2; WORSE=2; SAME=2; MIXED=1; UNMASKED=2",
                        ModuleVerdicts.COLUMNS,
                        "better\t2\t0\t0\t1\t0\t0\tFAILED\tFAILED\tBETTER\t0\t1",
                        "broke\t0\t0\t0\t0\t0\t0\tSUCCESS\tFAILED\tWORSE\t0\t0",
                        "clean\t0\t0\t0\t0\t0\t0\tSUCCESS\tSUCCESS\tSAME\t0\t0",
                        "crashy\t1\t0\t1\t2\t0\t0\tFAILED\tFAILED\tUNMASKED\t1\t0",
                        "deps\t0\t0\t0\t1\t1\t0\tFAILED\tFAILED\tUNMASKED\t2\t0",
                        "fixed\t1\t0\t0\t0\t0\t0\tFAILED\tSUCCESS\tBETTER\t0\t1",
                        "mixed\t1\t2\t0\t2\t0\t0\tFAILED\tFAILED\tMIXED\t0\t1",
                        "same\t1\t0\t0\t1\t0\t0\tFAILED\tFAILED\tSAME\t0\t0",
                        "worse\t1\t0\t0\t2\t0\t0\tFAILED\tFAILED\tWORSE\t1\t0",
                        "(total)\t7\t2\t1\t9\t1\t0\t-\t-\t-\t4\t3"),
                result.out().lines().toList());
        assertEquals("", result.err());
        Result files = run(
                DiagnosticsCompare.PER_MODULE,
                base.resolve(DiagnosticsReport.TSV).toString(),
                head.resolve(DiagnosticsReport.TSV).toString());
        assertEquals(result, files, "a directory names its DIAGNOSTICS.tsv");

        Result same = run(DiagnosticsCompare.PER_MODULE, base.toString(), base.toString());
        assertEquals(DiagnosticsCompare.SAME, same.status(), same.err());
        assertTrue(same.out().contains("# verdicts: BETTER=0; WORSE=0; SAME=9; MIXED=0; UNMASKED=0\n"), same.out());
    }

    @Test
    void verdictRules() {
        long[] none = {0, 0, 0};
        assertEquals(ModuleVerdicts.UNMASKED, ModuleVerdicts.verdict(none, new long[] {0, 0, 1}, "SKIPPED", "-", 0));
        assertEquals(ModuleVerdicts.WORSE, ModuleVerdicts.verdict(none, new long[] {1, 0, 0}, "-", "FAILED", 1));
        assertEquals(ModuleVerdicts.WORSE, ModuleVerdicts.verdict(none, new long[] {1, 0, 0}, "SUCCESS", "FAILED", 1));
        assertEquals(ModuleVerdicts.SAME, ModuleVerdicts.verdict(none, none, "-", "SUCCESS", 0), "status unknown");
        assertEquals(ModuleVerdicts.WORSE, ModuleVerdicts.verdict(none, new long[] {0, 0, 1}, "-", "-", 0), "crash");
        assertEquals(
                ModuleVerdicts.BETTER,
                ModuleVerdicts.verdict(new long[] {65, 1046, 0}, new long[] {45, 0, 0}, "FAILURE", "FAILURE", 45),
                "nothing up: new rows do not make it worse");
        assertEquals(
                ModuleVerdicts.MIXED,
                ModuleVerdicts.verdict(new long[] {1, 3, 0}, new long[] {0, 4, 0}, "FAILED", "FAILED", 0),
                "a root became a cascade");
        assertEquals(
                ModuleVerdicts.WORSE,
                ModuleVerdicts.verdict(new long[] {2, 1, 0}, new long[] {3, 0, 0}, "SUCCESS", "FAILED", 0),
                "relabelled, but the status left SUCCESS");
    }

    /** A report from round 4 has no identity: R2F's CF4 census, its reactor status in a lane's REACTOR.tsv. */
    private Path legacy(String name, String reactor, DiagnosticRecord... rows) throws IOException {
        Path directory = temp.resolve(name);
        Files.createDirectories(directory);
        StringWriter tsv = new StringWriter();
        DiagnosticsReport.writeTsv(tsv, LEGACY_LINE1, List.of(rows));
        Files.writeString(directory.resolve(DiagnosticsReport.TSV), tsv.toString(), StandardCharsets.UTF_8);
        Files.writeString(
                directory.resolve(DiagnosticsReport.COUNTS),
                "module\tjavac_error_roots\tjavac_error_cascades\n",
                StandardCharsets.UTF_8);
        Files.writeString(
                directory.resolve(ModuleVerdicts.REACTOR),
                "module\treactor_status\treactor_projects\n" + reactor,
                StandardCharsets.UTF_8);
        return directory;
    }

    @Test
    void legacyReportsCompareOnlyWithAllowLegacyWhichIsPrinted() throws IOException {
        Path base = legacy(
                "cf4-base",
                "core\tFAILURE\t1\napp\tSUCCESS\t1\ntwin\tAMBIG(SUCCESS+FAILURE)\t2\n",
                javac("core", 1, false),
                javac("core", 2, true),
                javac("core", 3, true));
        Path head = legacy(
                "cf4-head",
                "core\tFAILURE\t1\napp\tSUCCESS\t1\ntwin\tAMBIG(SUCCESS+FAILURE)\t2\n",
                javac("core", 1, false),
                javac("core", 2, false));

        Result refused = run(DiagnosticsCompare.PER_MODULE, base.toString(), head.toString());
        assertEquals(DiagnosticsCompare.REFUSED, refused.status(), refused.out());
        assertEquals("", refused.out());
        assertTrue(refused.err().contains("refused: A and B have no identity.* pairs"), refused.err());

        Result result =
                run(DiagnosticsCompare.PER_MODULE, DiagnosticsCompare.ALLOW_LEGACY, base.toString(), head.toString());
        assertEquals(DiagnosticsCompare.DIFFERENT, result.status(), result.err());
        List<String> lines = result.out().lines().toList();
        assertEquals(
                List.of(
                        "# maven-all-errors/2 per-module: no identity",
                        "# --allow-legacy: on, 1 waived",
                        "# --allow-legacy: waived: A and B have no identity.* pairs in line 1 (written before the"
                                + " report identity existed)"),
                lines.subList(0, 3));
        assertEquals(
                "# status: A status from REACTOR.tsv: 3 modules, 2 not SUCCESS;"
                        + " B status from REACTOR.tsv: 3 modules, 2 not SUCCESS",
                lines.get(4));
        assertEquals(
                List.of(
                        ModuleVerdicts.COLUMNS,
                        "app\t0\t0\t0\t0\t0\t0\tSUCCESS\tSUCCESS\tSAME\t0\t0",
                        "core\t1\t2\t0\t2\t0\t0\tFAILURE\tFAILURE\tMIXED\t0\t1",
                        "twin\t0\t0\t0\t0\t0\t0\tAMBIG(SUCCESS+FAILURE)\tAMBIG(SUCCESS+FAILURE)\tSAME\t0\t0",
                        "(total)\t1\t2\t0\t2\t0\t0\t-\t-\t-\t0\t1"),
                lines.subList(6, lines.size()));

        Result counts = run(DiagnosticsCompare.ALLOW_LEGACY, base.toString(), head.toString());
        assertEquals(DiagnosticsCompare.DIFFERENT, counts.status(), counts.err());
        assertTrue(counts.out().startsWith("# maven-all-errors/2 compare: no identity\n# --allow-legacy: on"));

        Path r8 = report("r8", R8, statuses("core", "FAILED"), javac("core", 1, false));
        Result mixed =
                run(DiagnosticsCompare.PER_MODULE, DiagnosticsCompare.ALLOW_LEGACY, base.toString(), r8.toString());
        assertEquals(DiagnosticsCompare.DIFFERENT, mixed.status(), mixed.err());
        assertTrue(
                mixed.out().startsWith("# maven-all-errors/2 per-module: identity.commit=" + COMMIT + "; "),
                "the identity of B: " + mixed.out());
        assertTrue(mixed.out().contains("# --allow-legacy: waived: A has no identity.* pairs"), mixed.out());
        assertTrue(
                mixed.out().contains("A status from REACTOR.tsv: 3 modules, 2 not SUCCESS; B status from COUNTS.tsv"),
                mixed.out());
    }

    @Test
    void allowLegacyStillRefusesADifferentBuild() throws IOException {
        Path a = report("a", R8, statuses("core", "FAILED"), javac("core", 1, false));
        for (String distId : List.of("other", DistId.MODIFIED)) {
            Path b = report("b-" + distId, identity(distId), statuses("core", "FAILED"), javac("core", 1, false));
            Result result =
                    run(DiagnosticsCompare.PER_MODULE, DiagnosticsCompare.ALLOW_LEGACY, a.toString(), b.toString());
            assertEquals(DiagnosticsCompare.REFUSED, result.status(), distId + ": " + result.out());
            assertEquals("", result.out());
        }
        Path unknown = report("b-unknown", identity(ReportIdentity.UNKNOWN), statuses("core", "FAILED"));
        assertEquals(
                DiagnosticsCompare.REFUSED,
                run(DiagnosticsCompare.PER_MODULE, a.toString(), unknown.toString())
                        .status());
        Result waived = run(
                DiagnosticsCompare.PER_MODULE, DiagnosticsCompare.ALLOW_LEGACY, unknown.toString(), unknown.toString());
        assertEquals(DiagnosticsCompare.SAME, waived.status(), waived.err());
        assertTrue(
                waived.out()
                        .contains("# --allow-legacy: waived: A names no distribution content"
                                + " (identity.distId=unknown)\n"),
                waived.out());
    }

    private static DiagnosticRecord row(String module, int line, String code, String message) {
        return new DiagnosticRecord(
                module,
                module,
                "compile",
                "javac",
                "F.java",
                line,
                1,
                DiagnosticRecord.ERROR,
                code,
                message,
                false,
                null,
                null);
    }

    /** Round 9 (D): one tree, two lanes; rows that differ only in their local repository or crash details. */
    private Path lane(String name, String repository, String detail, DiagnosticRecord... more) throws IOException {
        String jar = "\\io\\x\\api\\1\\api-1.jar(/p/C.class)";
        List<DiagnosticRecord> rows = new ArrayList<>(List.of(
                row(
                        "crashy",
                        0,
                        CompilerCrash.CODE,
                        "javac crashed | caused by: java.lang.NullPointerException" + detail),
                row("rooted", 2, "compiler.err.cant.access", "cannot access D:\\w\\" + name + "\\m\\C.class"),
                row("tornado", 3, "compiler.err.preview.feature.disabled.classfile", "class " + repository + jar)));
        rows.addAll(List.of(more));
        ReportIdentity identity = new ReportIdentity(
                COMMIT,
                "5eed",
                true,
                false,
                "simple",
                "FLOW",
                "off",
                "sorted",
                CheckoutRoot.TOKEN,
                null,
                "D:/w/" + name);
        return report(
                name,
                identity,
                statuses("crashy", "FAILED", "rooted", "FAILED", "rop", "FAILED", "tornado", "FAILED"),
                rows.toArray(DiagnosticRecord[]::new));
    }

    @Test
    void normalizeKeysRowsWithoutLocalRepositoryCheckoutRootOrCrashDetail() throws IOException {
        Path a = lane(
                "a",
                "D:\\lab\\R3F\\m2repo",
                "",
                javac("rop", 10, false),
                javac("rop", 2, false),
                javac("rop", 1, false));
        Path b = lane("b", "d:/lab/r3a/m2repo", ": Cannot load from object array because \"this.hashes\" is null");

        Result plain = run(DiagnosticsCompare.PER_MODULE, a.toString(), b.toString());
        assertEquals(DiagnosticsCompare.DIFFERENT, plain.status(), plain.err());
        assertTrue(plain.out().contains("\nrooted\t1\t0\t0\t1\t0\t0\tFAILED\tFAILED\tSAME\t1\t1\n"), plain.out());
        assertTrue(plain.out().contains("\ntornado\t1\t0\t0\t1\t0\t0\tFAILED\tFAILED\tSAME\t1\t1\n"), plain.out());
        assertFalse(plain.out().contains("normaliz"), "without --normalize the output is that of round 8");

        Result normalized = run(
                DiagnosticsCompare.PER_MODULE,
                DiagnosticsCompare.NORMALIZE,
                DiagnosticsCompare.REPOSITORY + "D:/lab/R3F/m2repo",
                DiagnosticsCompare.REPOSITORY + "D:\\lab\\R3A\\m2repo",
                a.toString(),
                b.toString());
        assertEquals(DiagnosticsCompare.DIFFERENT, normalized.status(), "rop: " + normalized.err());
        List<String> lines = normalized.out().lines().toList();
        assertEquals(plain.out().lines().findFirst(), lines.stream().findFirst(), "the identity line");
        assertTrue(
                lines.contains("# --normalize: on, ${repo} = D:/lab/R3F/m2repo; D:\\lab\\R3A\\m2repo"),
                normalized.out());
        int table = lines.indexOf(ModuleVerdicts.COLUMNS);
        assertEquals(
                List.of(
                        ModuleVerdicts.COLUMNS,
                        "crashy\t0\t0\t1\t0\t0\t1\tFAILED\tFAILED\tSAME\t0\t0",
                        "rooted\t1\t0\t0\t1\t0\t0\tFAILED\tFAILED\tSAME\t0\t0",
                        "rop\t3\t0\t0\t0\t0\t0\tFAILED\tFAILED\tBETTER\t0\t3",
                        "tornado\t1\t0\t0\t1\t0\t0\tFAILED\tFAILED\tSAME\t0\t0",
                        "(total)\t5\t0\t1\t2\t0\t1\t-\t-\t-\t0\t3",
                        "# normalized: 3 rows differ with messages keyed by ${repo} for the --repo directories,"
                                + " ${rootDirectory} for each checkout root and compiler.crash exception parts without"
                                + " detail (- of A not in B, + of B not in A)",
                        "-\trop\tF.java\t1\t1\tcompiler.err.cant.resolve\tm1",
                        "-\trop\tF.java\t2\t1\tcompiler.err.cant.resolve\tm2",
                        "-\trop\tF.java\t10\t1\tcompiler.err.cant.resolve\tm10"),
                lines.subList(table, lines.size()));

        Result none = run(DiagnosticsCompare.PER_MODULE, DiagnosticsCompare.NORMALIZE, a.toString(), b.toString());
        assertTrue(none.out().contains("# --normalize: on, ${repo} = none given\n"), none.out());
        assertTrue(none.out().contains("\n+\ttornado\tF.java\t3\t1\t"), "a repository not given stays: " + none.out());
    }

    private static DiagnosticRecord at(String module, String file, int line, String message, boolean cascade) {
        return new DiagnosticRecord(
                module,
                module,
                "compile",
                "javac",
                file,
                line,
                1,
                DiagnosticRecord.ERROR,
                "compiler.err.cant.resolve",
                message,
                cascade,
                null,
                null);
    }

    /** Round 9 addendum: edits that move the lines of a file move its rows; --line-tolerant counts those as shifts. */
    @Test
    void lineTolerantCountsLineShiftsAsRelabels() throws IOException {
        Map<String, String> failed = statuses("genuine", "FAILED", "moved", "FAILED", "shift", "FAILED");
        Path a = report(
                "a",
                R8,
                failed,
                at("shift", "F.java", 10, "x", false),
                at("shift", "F.java", 20, "y", true),
                at("shift", "F.java", 30, "z", false),
                at("genuine", "F.java", 10, "x", false),
                at("genuine", "F.java", 20, "y", true),
                at("moved", "F.java", 10, "x", false),
                at("moved", "F.java", 20, "y", false));
        Path b = report(
                "b",
                R8,
                failed,
                at("shift", "F.java", 12, "x", false),
                at("shift", "F.java", 22, "y", true),
                at("shift", "F.java", 30, "z", true),
                at("genuine", "F.java", 12, "x", false),
                at("genuine", "F.java", 22, "y", true),
                at("genuine", "F.java", 40, "w", false),
                at("moved", "G.java", 10, "x", false),
                at("moved", "F.java", 20, "y", true));

        Result plain = run(DiagnosticsCompare.PER_MODULE, a.toString(), b.toString());
        assertEquals(DiagnosticsCompare.DIFFERENT, plain.status(), plain.err());
        List<String> lines = plain.out().lines().toList();
        assertEquals(
                List.of(
                        "# verdicts: BETTER=0; WORSE=3; SAME=0; MIXED=0; UNMASKED=0",
                        ModuleVerdicts.COLUMNS,
                        "genuine\t1\t1\t0\t2\t1\t0\tFAILED\tFAILED\tWORSE\t3\t2",
                        "moved\t2\t0\t0\t1\t1\t0\tFAILED\tFAILED\tWORSE\t1\t1",
                        "shift\t2\t1\t0\t1\t2\t0\tFAILED\tFAILED\tWORSE\t2\t2",
                        "(total)\t5\t2\t0\t4\t4\t0\t-\t-\t-\t6\t5"),
                lines.subList(3, lines.size()),
                "without --line-tolerant the output is that of round 8");

        Result tolerant =
                run(DiagnosticsCompare.PER_MODULE, DiagnosticsCompare.LINE_TOLERANT, a.toString(), b.toString());
        assertEquals(DiagnosticsCompare.DIFFERENT, tolerant.status(), tolerant.err());
        List<String> tolerantLines = tolerant.out().lines().toList();
        assertEquals(lines.get(0), tolerantLines.get(0), "the identity line");
        assertEquals(
                List.of(
                        "# --line-tolerant: on, relabel_rows = new rows that a gone row of the module matches at"
                                + " another line or column by file, code, message and cascade flag; the verdicts count"
                                + " only the other new rows",
                        lines.get(1),
                        lines.get(2),
                        "# verdicts: BETTER=0; WORSE=2; SAME=0; MIXED=1; UNMASKED=0",
                        ModuleVerdicts.COLUMNS + "\t" + ModuleVerdicts.RELABEL_COLUMN,
                        "genuine\t1\t1\t0\t2\t1\t0\tFAILED\tFAILED\tWORSE\t3\t2\t2",
                        "moved\t2\t0\t0\t1\t1\t0\tFAILED\tFAILED\tWORSE\t1\t1\t0",
                        "shift\t2\t1\t0\t1\t2\t0\tFAILED\tFAILED\tMIXED\t2\t2\t2",
                        "(total)\t5\t2\t0\t4\t4\t0\t-\t-\t-\t6\t5\t4"),
                tolerantLines.subList(1, tolerantLines.size()));

        Result normalized = run(
                DiagnosticsCompare.PER_MODULE,
                DiagnosticsCompare.NORMALIZE,
                DiagnosticsCompare.LINE_TOLERANT,
                a.toString(),
                b.toString());
        assertTrue(
                normalized.out().contains("\nshift\t2\t1\t0\t1\t2\t0\tFAILED\tFAILED\tMIXED\t2\t2\t2\n"),
                normalized.out());
    }

    @Test
    void relabelsPairFlagFlipsAtOnePositionBeforeShifts() {
        Map<List<String>, Long> a = Map.of(
                List.of("F.java", "1", "1", "c", "m", "false"), 2L, List.of("F.java", "5", "1", "c", "m", "true"), 1L);
        Map<List<String>, Long> b = Map.of(
                List.of("F.java", "1", "1", "c", "m", "true"), 1L, List.of("F.java", "9", "1", "c", "m", "false"), 2L);
        // position 1: one row stays false->gone, one flips to true (pairs off); 5 true gone; 9 false x2 new.
        assertEquals(1, ModuleVerdicts.relabels(a, b), "one gone false row at line 1 matches one new row at line 9");
        assertEquals(0, ModuleVerdicts.relabels(a, a));
        assertEquals(0, ModuleVerdicts.relabels(Map.of(), b), "nothing gone, nothing relabelled");
    }

    @Test
    void failsOnUsageAndOnCounts() throws IOException {
        Path a = report("a", R8, statuses("core", "FAILED"), javac("core", 1, false));
        Result option = run("--per-modul", a.toString(), a.toString());
        assertEquals(DiagnosticsCompare.FAILED, option.status());
        assertTrue(option.err().startsWith("usage: DiagnosticsCompare [--per-module] [--allow-legacy] "));
        for (List<String> usage : List.of(
                List.of(DiagnosticsCompare.NORMALIZE),
                List.of(DiagnosticsCompare.LINE_TOLERANT),
                List.of(DiagnosticsCompare.PER_MODULE, DiagnosticsCompare.REPOSITORY + "D:/r"),
                List.of(DiagnosticsCompare.PER_MODULE, DiagnosticsCompare.NORMALIZE, DiagnosticsCompare.REPOSITORY))) {
            List<String> args = new ArrayList<>(usage);
            args.addAll(List.of(a.toString(), a.toString()));
            Result result = run(args.toArray(String[]::new));
            assertEquals(DiagnosticsCompare.FAILED, result.status(), usage.toString());
            assertTrue(
                    result.err()
                            .endsWith("also [--normalize [--repo=DIR]...] [--line-tolerant]" + System.lineSeparator()),
                    usage + ": " + result.err());
        }
        Result counts = run(
                DiagnosticsCompare.PER_MODULE,
                a.resolve(DiagnosticsReport.COUNTS).toString(),
                a.resolve(DiagnosticsReport.COUNTS).toString());
        assertEquals(DiagnosticsCompare.FAILED, counts.status());
        assertTrue(counts.err().contains("line 2 is not the DIAGNOSTICS.tsv header"), counts.err());

        Path countsA = a.resolve(DiagnosticsReport.COUNTS);
        Files.writeString(countsA, Files.readString(countsA).replaceFirst("\n", "; another=run\n"));
        Result run = run(DiagnosticsCompare.PER_MODULE, a.toString(), a.toString());
        assertEquals(DiagnosticsCompare.FAILED, run.status());
        assertTrue(run.err().contains("COUNTS.tsv: line 1 differs from that of"), run.err());
        assertEquals("", run.out());
    }
}
