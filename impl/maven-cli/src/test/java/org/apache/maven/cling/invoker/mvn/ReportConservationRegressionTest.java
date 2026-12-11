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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;

import org.apache.maven.execution.BuildSuccess;
import org.apache.maven.execution.DefaultMavenExecutionRequest;
import org.apache.maven.execution.DefaultMavenExecutionResult;
import org.apache.maven.model.Build;
import org.apache.maven.project.MavenProject;

/** Report conservation and real Maven API build-directory regression cases. */
public final class ReportConservationRegressionTest {
    private static final String HEAD = "module\tscope\tkind\tcode\tfile\tline\tcolumn\tmessage\tdetail\n";
    private static final String SUMMARY = "module\tscope\tsources\tmatched_sources\tdiagnostics\trecorded\tcapture\n";
    private static final String ERROR = "m:a\tmain\tERROR\tcompiler.err.test\tA.java\t1\t1\terror\t\n";
    private static final String WARN = "m:a\tmain\tWARNING\tcompiler.warn.test\tA.java\t1\t1\twarning\t\n";
    private static int passed;
    private static int skippedGroups;

    private ReportConservationRegressionTest() {}

    public static void main(String[] args) throws Exception {
        runCases();
    }

    record Result(int passed, int skippedGroups) {}

    static synchronized Result runCases() throws Exception {
        passed = 0;
        skippedGroups = 0;
        Path root = Files.createTempDirectory("lint-conservation-regression-");
        try {
            Path build = Files.createDirectories(root.resolve("target"));
            Path lint = Files.createDirectory(build.resolve("lint-all"));
            testInitialReceiptStatuses(root, build, lint);
            check(
                    root,
                    lint,
                    "bad counter",
                    "m:a\tmain\t1\t1\tx\t0\tjavax.tools\n",
                    "",
                    "SUCCESS",
                    new Expectation("INVALID_RECEIPT", true));
            check(
                    root,
                    lint,
                    "negative counter",
                    "m:a\tmain\t1\t1\t-1\t0\tjavax.tools\n",
                    "",
                    "SUCCESS",
                    new Expectation("INVALID_RECEIPT", true));
            check(
                    root,
                    lint,
                    "matched exceeds sources",
                    "m:a\tmain\t1\t2\t0\t0\tjavax.tools\n",
                    "",
                    "SUCCESS",
                    new Expectation("INVALID_RECEIPT", true));
            check(
                    root,
                    lint,
                    "recorded exceeds seen",
                    "m:a\tmain\t1\t1\t0\t1\tjavax.tools\n",
                    ERROR,
                    "SUCCESS",
                    new Expectation("INVALID_RECEIPT", true));
            check(
                    root,
                    lint,
                    "foreign module",
                    "m:a\tmain\t1\t1\t1\t1\tjavax.tools\n",
                    ERROR.replace("m:a", "m:b"),
                    "SUCCESS",
                    new Expectation("INVALID_RECEIPT", true));
            check(
                    root,
                    lint,
                    "unknown severity",
                    "m:a\tmain\t1\t1\t1\t1\tjavax.tools\n",
                    ERROR.replace("ERROR", "UNKNOWN"),
                    "SUCCESS",
                    new Expectation("INVALID_RECEIPT", true));
            check(
                    root,
                    lint,
                    "invalid scope",
                    "m:a\tmain\t1\t1\t1\t1\tjavax.tools\n",
                    ERROR.replace("\tmain\t", "\tinvalid\t"),
                    "SUCCESS",
                    new Expectation("INVALID_RECEIPT", true));
            check(
                    root,
                    lint,
                    "malformed row",
                    "m:a\tmain\t1\t1\t1\t1\tjavax.tools\n",
                    "m:a\tmain\tERROR\n",
                    "SUCCESS",
                    new Expectation("INVALID_RECEIPT", true));
            check(
                    root,
                    lint,
                    "producer capture failed",
                    "m:a\tmain\t1\t1\t0\t0\tfailed\n",
                    "",
                    "SUCCESS",
                    new Expectation("INVALID_RECEIPT", true));
            check(root, lint, "no compilation", "", "", "SUCCESS", new Expectation("NOT_COMPILED", false));
            Files.writeString(lint.resolve("javac-summary.tsv"), "module\tscope\tmodule\n");
            expect(root, "duplicate/missing header", "SUCCESS", "INVALID_RECEIPT", true);
            Files.delete(lint.resolve("javac-summary.tsv"));
            expect(root, "missing summary pair", "SUCCESS", "INVALID_RECEIPT", true);
            Files.delete(lint.resolve("javac-diagnostics.tsv"));
            expect(root, "absent optional evidence", "SUCCESS", "NO_LINT_DATA", false);
            relativeBuildDirectory(root);
            absoluteBuildDirectory(root);
            testReportHeaderAdmission(root, lint);
            scopeConservation(root, lint);
            testCounterConservation(root, lint);
            receiptDirectoryAdmission(root);
            boundedReceiptReading(root);
            publicationBoundaries(root);
            reactorConservation(root);
            System.out.println("PASS: " + passed
                    + " report conservation and path cases; no full Maven invocation or producer freshness proof");
            return new Result(passed, skippedGroups);
        } finally {
            try (var walk = Files.walk(root)) {
                for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    private static void testInitialReceiptStatuses(Path root, Path build, Path lint) throws Exception {
        // All fixture cases use the original report reader, not a parallel imitation.
        check(
                root,
                lint,
                "filtered severity unknown",
                "m:a\tmain\t2\t1\t1\t0\tjavax.tools\n",
                "",
                "SUCCESS",
                new Expectation("PARTIAL_FILTERED", true));
        check(
                root,
                lint,
                "truncated receipt",
                "m:a\tmain\t2\t2\t2\t2\tjavax.tools\n",
                "",
                "SUCCESS",
                new Expectation("INVALID_RECEIPT", true));
        check(
                root,
                lint,
                "stale unbuilt module",
                "m:a\tmain\t1\t1\t0\t0\tjavax.tools\n",
                "",
                "NOT_BUILT",
                new Expectation("NOT_BUILT", true));
        Path tests = Files.createDirectory(build.resolve("surefire-reports"));
        Files.writeString(
                tests.resolve("TEST-a.xml"),
                "<testsuite tests=\"1\" failures=\"1\" errors=\"0\" skipped=\"0\"></testsuite>\n");
        check(
                root,
                lint,
                "counted test failure",
                "m:a\tmain\t1\t1\t0\t0\tjavax.tools\n",
                "",
                "SUCCESS",
                new Expectation("OTHER_TOOL_PROBLEM", true));
        Files.delete(tests.resolve("TEST-a.xml"));
        Files.delete(tests);
        check(
                root,
                lint,
                "clean observation only",
                "m:a\tmain\t1\t1\t0\t0\tjavax.tools\n",
                "",
                "SUCCESS",
                new Expectation("OBSERVED_CLEAN_UNBOUND", false));
        check(
                root,
                lint,
                "valid warning",
                "m:a\tmain\t1\t1\t1\t1\tjavax.tools\n",
                WARN,
                "SUCCESS",
                new Expectation("WARNINGS", false));
        check(
                root,
                lint,
                "valid error",
                "m:a\tmain\t1\t1\t1\t1\tjavax.tools\n",
                ERROR,
                "SUCCESS",
                new Expectation("ERRORS", true));
    }

    /** Exercise the report reader through real Maven project/result objects. */
    private static void relativeBuildDirectory(Path root) throws Exception {
        Path topRoot = root.resolve("relative-top");
        Path childRoot = topRoot.resolve("child");
        MavenProject top = project(topRoot, "top", "target");
        MavenProject child = project(childRoot, "child", "target");
        check(topRoot.equals(top.getBaseDirectory()), "real MavenProject basedir identity");
        projectEvidence(topRoot.resolve("target"), "m:top", false);
        projectEvidence(childRoot.resolve("target"), "m:child", true);
        List<String> warnings = new ArrayList<>();
        check(
                runReport(top, List.of(top, child), warnings),
                "relative child build directory must preserve original compiler error");
        Path report = topRoot.resolve("target/lint-all/REPORT.tsv");
        check(Files.isRegularFile(report), "relative top report stays under top project");
        check(
                Files.readString(report).contains("m:child\tERRORS\tSUCCESS\t1\t"),
                "relative child error survives aggregation");
        check(warnings.isEmpty(), "relative output has no publication error");
    }

    private static void absoluteBuildDirectory(Path root) throws Exception {
        Path build = root.resolve("custom-output");
        MavenProject top = project(root.resolve("absolute-top"), "abs", build.toString());
        projectEvidence(build, "m:abs", true);
        check(runReport(top, List.of(top), new ArrayList<>()), "absolute custom output retains diagnostics");
        check(
                Files.readString(build.resolve("lint-all/REPORT.tsv")).contains("m:abs\tERRORS\tSUCCESS\t1\t"),
                "absolute custom output retained");
    }

    private static MavenProject project(Path root, String name, String directory) throws Exception {
        Files.createDirectories(root);
        Path pom = root.resolve("pom.xml");
        Files.writeString(pom, "<project/>\n");
        MavenProject project = new MavenProject();
        project.setGroupId("m");
        project.setArtifactId(name);
        project.setVersion("1");
        project.setFile(pom.toFile());
        Build build = new Build();
        build.setDirectory(directory);
        project.setBuild(build);
        return project;
    }

    private static void projectEvidence(Path build, String module, boolean error) throws Exception {
        Path directory = Files.createDirectories(build.resolve("lint-all"));
        String summary = module + "\tmain\t1\t1\t" + (error ? "1\t1" : "0\t0") + "\tjavax.tools\n";
        Files.writeString(directory.resolve("javac-summary.tsv"), SUMMARY + summary);
        Files.writeString(
                directory.resolve("javac-diagnostics.tsv"), HEAD + (error ? ERROR.replace("m:a", module) : ""));
    }

    private static boolean runReport(MavenProject top, List<MavenProject> projects, List<String> warnings) {
        var request = new DefaultMavenExecutionRequest();
        request.setTopDirectory(top.getBaseDirectory());
        request.setUserProperties(new Properties());
        request.setSystemProperties(new Properties());
        var result = new DefaultMavenExecutionResult();
        result.setTopologicallySortedProjects(projects);
        for (MavenProject project : projects) {
            result.addBuildSummary(new BuildSuccess(project, Duration.ZERO));
        }
        return new LintAllReport().report(request, result, System.out::println, warnings::add);
    }

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError(label);
        }
        passed++;
        System.out.println("PASS " + label);
    }

    private static void testReportHeaderAdmission(Path root, Path lint) throws Exception {
        Path reports = Files.createDirectory(root.resolve("target/failsafe-reports"));
        Path first = reports.resolve("TEST-first.xml");
        Path second = reports.resolve("TEST-second.xml");
        String clean = "m:a\tmain\t1\t1\t0\t0\tjavax.tools\n";
        try {
            String[] invalid = {
                "",
                "<testsuite tests=\"1\" failures=\"0\"",
                "<testsuite tests=\"1\" errors=\"0\"/>",
                "<testsuite tests=\"1\" failures=\"bogus\" errors=\"0\"/>",
                "<testsuite tests=\"1\" failures=\"-1\" errors=\"0\"/>",
                "<testsuite tests=\"1\" failures=\"0\" failures=\"1\" errors=\"0\"/>",
                "<!-- <testsuite tests=\"1\" failures=\"0\" errors=\"0\"/> --><not-a-suite/>",
                "<!DOCTYPE testsuite [<!ENTITY x SYSTEM 'file:///not-read'>]>"
                        + "<testsuite tests=\"1\" failures=\"0\" errors=\"0\"/>",
                "<testsuite " + " ".repeat(8192) + "tests=\"1\" failures=\"0\" errors=\"0\"/>",
                "<testsuite tests=\"9223372036854775808\" failures=\"0\" errors=\"0\"/>"
            };
            for (int i = 0; i < invalid.length; i++) {
                Files.writeString(first, invalid[i]);
                check(
                        root,
                        lint,
                        "invalid test header " + i,
                        clean,
                        "",
                        "SUCCESS",
                        new Expectation("OTHER_TOOL_PROBLEM", true));
            }
            Files.writeString(first, "<testsuite tests='1' failures = '1' errors='0'/>");
            check(
                    root,
                    lint,
                    "single-quoted failure counter",
                    clean,
                    "",
                    "SUCCESS",
                    new Expectation("OTHER_TOOL_PROBLEM", true));
            Files.writeString(first, "<testsuite tests='1' failures='0' errors='0'/>");
            check(
                    root,
                    lint,
                    "valid single-quoted header without skipped",
                    clean,
                    "",
                    "SUCCESS",
                    new Expectation("OBSERVED_CLEAN_UNBOUND", false));
            Files.writeString(
                    first,
                    "\uFEFF<testsuite tests='2' failures='0' errors='0' skipped='1'>" + " ".repeat(16384)
                            + "</testsuite>");
            check(
                    root,
                    lint,
                    "valid BOM and bounded long-body header",
                    clean,
                    "",
                    "SUCCESS",
                    new Expectation("OBSERVED_CLEAN_UNBOUND", false));
            check(
                    LintAllReport.otherOutputs(root.resolve("target"))
                            .contains("tests:2,failures:0,errors:0,skipped:1"),
                    "valid original suite counts preserved");
            Files.writeString(first, "<testsuite tests=\"9223372036854775807\" failures=\"0\" errors=\"0\"/>");
            Files.writeString(second, "<testsuite tests=\"1\" failures=\"0\" errors=\"0\"/>");
            check(
                    root,
                    lint,
                    "test aggregate counter overflow",
                    clean,
                    "",
                    "SUCCESS",
                    new Expectation("OTHER_TOOL_PROBLEM", true));
            Files.delete(second);
            Files.delete(first);
            Files.createDirectory(first);
            check(
                    root,
                    lint,
                    "non-regular test report",
                    clean,
                    "",
                    "SUCCESS",
                    new Expectation("OTHER_TOOL_PROBLEM", true));
        } finally {
            Files.deleteIfExists(first);
            Files.deleteIfExists(second);
            Files.deleteIfExists(reports);
        }
    }

    /** The producer writes matching summary/diagnostic scope for every execution. */
    private static void scopeConservation(Path root, Path lint) throws Exception {
        String oneMain = "m:a\tmain\t1\t1\t1\t1\tjavax.tools\n";
        String oneTest = oneMain.replace("\tmain\t", "\ttest\t");
        String testWarning = WARN.replace("\tmain\t", "\ttest\t");
        String testError = ERROR.replace("\tmain\t", "\ttest\t");
        check(
                root,
                lint,
                "foreign diagnostic scope with equal total",
                oneMain,
                testWarning,
                "SUCCESS",
                new Expectation("INVALID_RECEIPT", true));
        check(
                root,
                lint,
                "cross-scope imbalance with equal total",
                oneMain + oneTest,
                WARN + WARN,
                "SUCCESS",
                new Expectation("INVALID_RECEIPT", true));
        check(
                root,
                lint,
                "multiple main executions and test execution",
                oneMain + oneMain + oneTest,
                WARN + ERROR + testError,
                "SUCCESS",
                new Expectation("ERRORS", true));
        var report = LintAllReport.analyse(
                List.of(new LintAllReport.ModuleInput("m:a", root.resolve("target"), List.of(), "SUCCESS")),
                root,
                List.of());
        var module = report.modules.get(0);
        check(
                module.compilations == 3
                        && module.mainErrors == 1
                        && module.testErrors == 1
                        && module.warnings == 1
                        && module.recorded == 3,
                "exact separate scope totals");
        check(
                root,
                lint,
                "valid zero-count main scope with test diagnostics",
                "m:a\tmain\t1\t1\t0\t0\tjavax.tools\n" + oneTest,
                testWarning,
                "SUCCESS",
                new Expectation("WARNINGS", false));
        String noMatch = "m:a\tmain\t1\t0\t1\t1\tjavax.tools\n";
        check(
                root,
                lint,
                "fileless error despite no matched sources",
                noMatch,
                ERROR.replace("A.java", ""),
                "SUCCESS",
                new Expectation("ERRORS", true));
        check(
                root,
                lint,
                "fileless warning despite no matched sources",
                noMatch,
                WARN.replace("A.java", ""),
                "SUCCESS",
                new Expectation("WARNINGS", false));
        check(
                root,
                lint,
                "no matches and no recorded diagnostics",
                "m:a\tmain\t1\t0\t0\t0\tjavax.tools\n",
                "",
                "SUCCESS",
                new Expectation("SKIPPED_NO_MATCH", false));
        check(
                root,
                lint,
                "partial remains ahead of recorded errors",
                "m:a\tmain\t1\t0\t2\t1\tjavax.tools\n",
                ERROR.replace("A.java", ""),
                "SUCCESS",
                new Expectation("PARTIAL_FILTERED", true));
    }

    /** Impossible test counts and invalid directories must not look clean. */
    private static void testCounterConservation(Path root, Path lint) throws Exception {
        Path reports = root.resolve("target/surefire-reports");
        String clean = "m:a\tmain\t1\t1\t0\t0\tjavax.tools\n";
        check(
                root,
                lint,
                "absent optional report directory",
                clean,
                "",
                "SUCCESS",
                new Expectation("OBSERVED_CLEAN_UNBOUND", false));
        Files.writeString(reports, "not a report directory");
        try {
            check(
                    root,
                    lint,
                    "present non-directory report location",
                    clean,
                    "",
                    "SUCCESS",
                    new Expectation("OTHER_TOOL_PROBLEM", true));
        } finally {
            Files.delete(reports);
        }
        Files.createDirectory(reports);
        Path suite = reports.resolve("TEST-counts.xml");
        try {
            String[] invalid = {
                "tests='0' failures='0' errors='0' skipped='1'",
                "tests='1' failures='0' errors='0' skipped='2'",
                "tests='1' failures='2' errors='0'",
                "tests='1' failures='1' errors='1'",
                "tests='9223372036854775807' failures='9223372036854775807' errors='1'"
            };
            for (int i = 0; i < invalid.length; i++) {
                Files.writeString(suite, "<testsuite " + invalid[i] + "/>");
                check(
                        root,
                        lint,
                        "inconsistent suite counters " + i,
                        clean,
                        "",
                        "SUCCESS",
                        new Expectation("OTHER_TOOL_PROBLEM", true));
                check(
                        LintAllReport.otherOutputs(root.resolve("target")).contains("surefire-reports=unreadable"),
                        "inconsistent counters not published " + i);
            }
            Files.writeString(
                    suite,
                    "<testsuite tests='9223372036854775807' failures='0' errors='0'"
                            + " skipped='9223372036854775807'/>");
            check(
                    root,
                    lint,
                    "valid maximum suite counters without overflow",
                    clean,
                    "",
                    "SUCCESS",
                    new Expectation("OBSERVED_CLEAN_UNBOUND", false));
            Files.writeString(suite, "<testsuite tests='3' failures='1' errors='1' skipped='1'/>");
            check(
                    root,
                    lint,
                    "valid exactly accounted failing suite",
                    clean,
                    "",
                    "SUCCESS",
                    new Expectation("OTHER_TOOL_PROBLEM", true));
            check(
                    LintAllReport.otherOutputs(root.resolve("target"))
                            .contains("tests:3,failures:1,errors:1,skipped:1"),
                    "valid counter receipt retained");
        } finally {
            Files.deleteIfExists(suite);
            Files.deleteIfExists(reports);
        }
    }

    /** Absent optional receipts differ from invalid final directory entries. */
    private static void receiptDirectoryAdmission(Path root) throws Exception {
        Path build = Files.createDirectory(root.resolve("receipt-directory-case"));
        Path directory = build.resolve("lint-all");
        checkDirectory(root, build, "NO_LINT_DATA", false, "absent receipt directory");
        Files.createDirectory(directory);
        checkDirectory(root, build, "NO_LINT_DATA", false, "empty optional receipt directory");
        Files.delete(directory);
        Files.writeString(directory, "not a directory");
        checkDirectory(root, build, "INVALID_RECEIPT", true, "present invalid receipt directory");
        Files.delete(directory);
        Path target = Files.createDirectory(build.resolve("real-directory"));
        try {
            Files.createSymbolicLink(directory, target);
        } catch (UnsupportedOperationException | java.nio.file.FileSystemException unavailable) {
            if (!System.getProperty("os.name").startsWith("Windows")
                    && !(unavailable instanceof UnsupportedOperationException)) {
                throw unavailable;
            }
            skippedGroups++;
            System.out.println("SKIP receipt-directory links: link creation unavailable");
            return;
        }
        checkDirectory(root, build, "INVALID_RECEIPT", true, "linked empty receipt directory");
        Files.delete(target);
        checkDirectory(root, build, "INVALID_RECEIPT", true, "dangling receipt directory link");
        Files.delete(directory);
    }

    private static void checkDirectory(Path root, Path build, String status, boolean problem, String label) {
        var report = LintAllReport.analyse(
                List.of(new LintAllReport.ModuleInput("m:a", build, List.of(), "SUCCESS")), root, List.of());
        var module = report.modules.get(0);
        check(status.equals(module.status) && report.hasProblems() == problem, label);
    }

    private static void boundedReceiptReading(Path root) throws Exception {
        byte[] exact = "# comment\r\na\tb\t\r\nc\td\rfinal\t".getBytes(StandardCharsets.UTF_8);
        var rows = LintAllReport.readBoundedTsv(new ByteArrayInputStream(exact), exact.length, 16, 3);
        check(rows.size() == 3, "exact byte and row limits accepted");
        check(java.util.Arrays.equals(rows.get(0), new String[] {"a", "b", ""}), "CRLF and trailing empty field");
        check(java.util.Arrays.equals(rows.get(1), new String[] {"c", "d"}), "standalone CR");
        check(java.util.Arrays.equals(rows.get(2), new String[] {"final", ""}), "unterminated final line");
        byte[] utf8 = "é\t中\n".getBytes(StandardCharsets.UTF_8);
        rows = LintAllReport.readBoundedTsv(new ByteArrayInputStream(utf8), utf8.length, 3, 1);
        check(java.util.Arrays.equals(rows.get(0), new String[] {"é", "中"}), "strict multibyte UTF-8 exact byte limit");
        rows = LintAllReport.readBoundedTsv(
                new ByteArrayInputStream("1234\n".getBytes(StandardCharsets.UTF_8)), 5, 4, 1);
        check(rows.size() == 1 && rows.get(0)[0].equals("1234"), "exact line limit accepted");
        ByteArrayInputStream excess = new ByteArrayInputStream(new byte[64]);
        try {
            LintAllReport.readBoundedTsv(excess, 8, 64, 10);
            throw new AssertionError("byte budget bypassed");
        } catch (IOException expected) {
            check("receipt byte budget exceeded".equals(expected.getMessage()), "excess stream refused");
            check(excess.available() == 55, "only one byte beyond budget consumed");
        }
        refuseTsv("12345\n".getBytes(StandardCharsets.UTF_8), 32, 4, 2, "receipt line budget exceeded");
        refuseTsv("a\nb\n".getBytes(StandardCharsets.UTF_8), 32, 4, 1, "receipt row budget exceeded");
        refuseTsv(new byte[] {(byte) 0xc3, 0x28}, 32, 4, 2, null);
        Path file = root.resolve("invalid-receipt.tsv");
        Files.write(file, new byte[] {'a', '\n', (byte) 0xc3, 0x28});
        check(LintAllReport.readTsv(file).isEmpty(), "invalid final bytes publish no partial rows");
        Files.writeString(file, "#comment\n\na\t\nb\n");
        check(LintAllReport.readTsv(file).size() == 2, "path reader preserves comments and empty lines");
        Files.delete(file);
    }

    private static void refuseTsv(byte[] bytes, long maxBytes, int maxLine, int maxRows, String reason)
            throws IOException {
        try {
            LintAllReport.readBoundedTsv(new ByteArrayInputStream(bytes), maxBytes, maxLine, maxRows);
            throw new AssertionError("invalid bounded receipt accepted");
        } catch (IOException expected) {
            check(
                    reason == null || reason.equals(expected.getMessage()),
                    reason == null ? "malformed UTF-8 refused" : reason);
        }
    }

    /** Publication must not follow final directory or report-file links. */
    private static void publicationBoundaries(Path root) throws Exception {
        Path base = root.resolve("publication");
        MavenProject top = project(base, "publish", "target");
        Path directory = base.resolve("target/lint-all");
        projectEvidence(base.resolve("target"), "m:publish", false);
        Path tsv = directory.resolve(LintAllReport.REPORT_TSV);
        Path md = directory.resolve(LintAllReport.REPORT_MD);
        Files.writeString(tsv, "previous TSV");
        Files.writeString(md, "previous Markdown");
        List<String> warnings = new ArrayList<>();
        check(!runReport(top, List.of(top), warnings), "ordinary existing reports can be replaced");
        check(warnings.isEmpty(), "ordinary report publication has no warning");
        check(Files.readString(tsv).contains("m:publish\tOBSERVED_CLEAN_UNBOUND"), "ordinary TSV content");
        check(Files.readString(md).startsWith("# lint-all report"), "ordinary Markdown content");
        Files.writeString(tsv, "previous TSV");
        Files.delete(md);
        Files.createDirectory(md);
        warnings.clear();
        check(runReport(top, List.of(top), warnings), "invalid second destination refuses publication");
        check(!warnings.isEmpty(), "invalid destination reports warning");
        check(Files.readString(tsv).equals("previous TSV"), "invalid second destination preserves first report");
        check(Files.isDirectory(md), "invalid destination remains untouched");
        Files.delete(md);
        Path outside = Files.createDirectory(root.resolve("publication-sentinels"));
        Path external = Files.writeString(outside.resolve("sentinel"), "untouched sentinel");
        try {
            Files.createSymbolicLink(md, external);
        } catch (UnsupportedOperationException | java.nio.file.FileSystemException unavailable) {
            if (!System.getProperty("os.name").startsWith("Windows")
                    && !(unavailable instanceof UnsupportedOperationException)) {
                throw unavailable;
            }
            skippedGroups++;
            System.out.println("SKIP report publication links: link creation unavailable");
            return;
        }
        warnings.clear();
        check(runReport(top, List.of(top), warnings), "linked Markdown destination refused");
        check(!warnings.isEmpty(), "linked Markdown reports warning");
        check(Files.readString(external).equals("untouched sentinel"), "linked Markdown sentinel preserved");
        check(Files.readString(tsv).equals("previous TSV"), "linked second destination preserves first report");
        Files.delete(md);
        Files.writeString(md, "previous Markdown");
        Files.delete(tsv);
        Files.createSymbolicLink(tsv, external);
        warnings.clear();
        check(runReport(top, List.of(top), warnings), "linked TSV destination refused");
        check(Files.readString(external).equals("untouched sentinel"), "linked TSV sentinel preserved");
        check(Files.readString(md).equals("previous Markdown"), "linked first destination preserves second report");
        Files.delete(tsv);
        Path missing = outside.resolve("must-not-create");
        Files.createSymbolicLink(tsv, missing);
        warnings.clear();
        check(runReport(top, List.of(top), warnings), "dangling TSV destination refused");
        check(Files.notExists(missing), "dangling target not created");
        check(Files.readString(md).equals("previous Markdown"), "dangling first destination preserves second report");
        Files.delete(tsv);
        Files.delete(md);
        Files.delete(directory.resolve(LintAllReport.DIAGNOSTICS_FILE));
        Files.delete(directory.resolve(LintAllReport.SUMMARY_FILE));
        Files.delete(directory);
        Files.createSymbolicLink(directory, outside);
        warnings.clear();
        check(runReport(top, List.of(top), warnings), "linked report directory refused");
        check(!warnings.isEmpty(), "linked directory reports warning");
        check(Files.notExists(outside.resolve(LintAllReport.REPORT_TSV)), "linked directory does not publish TSV");
        check(Files.notExists(outside.resolve(LintAllReport.REPORT_MD)), "linked directory does not publish Markdown");
        check(Files.readString(external).equals("untouched sentinel"), "linked directory sentinel preserved");
        Files.delete(directory);
    }

    /** Maven distinguishes GAV projects, while legacy V1 receipts use GA. */
    private static void reactorConservation(Path root) throws Exception {
        Path base = root.resolve("reactor-identities");
        MavenProject first = project(base.resolve("first"), "same", "target");
        MavenProject second = project(base.resolve("second"), "same", "target");
        second.setVersion("2");
        var graph = new org.apache.maven.graph.DefaultProjectDependencyGraph(List.of(first, second));
        check(graph.getSortedProjects().size() == 2, "real Maven graph accepts separate GAV projects");
        check(
                !org.apache.maven.project.ProjectSorter.getId(first)
                        .equals(org.apache.maven.project.ProjectSorter.getId(second)),
                "real Maven GAV identities differ");
        Path firstBuild = first.getBaseDirectory().resolve("target");
        Path secondBuild = second.getBaseDirectory().resolve("target");
        projectEvidence(firstBuild, "m:same", true);
        projectEvidence(secondBuild, "m:same", false);
        List<String> warnings = new ArrayList<>();
        check(runReport(first, List.of(first, second), warnings), "GA collision cannot erase first version error");
        String tsv = Files.readString(firstBuild.resolve("lint-all/REPORT.tsv"));
        check(tsv.contains("modules=2\twith_errors=1\terrors=1"), "both reactor versions counted exactly");
        check(
                tsv.lines()
                                .filter(l -> l.startsWith("m:same\tINVALID_RECEIPT\t"))
                                .count()
                        == 2,
                "both ambiguous module rows retained and refused");
        check(
                tsv.lines().filter(l -> l.startsWith("m:same\t")).allMatch(l -> l.endsWith("\tINVALID\ttrue")),
                "both ambiguous identities carry invalid custody");
        check(warnings.isEmpty(), "valid destinations still publish diagnostic observations");
        String md = Files.readString(firstBuild.resolve("lint-all/REPORT.md"));
        check(md.contains("ambiguous groupId:artifactId in legacy v1 receipts"), "ambiguity explained in Markdown");
        var inputs = List.of(
                new LintAllReport.ModuleInput("m:same", firstBuild, List.of(), "SUCCESS"),
                new LintAllReport.ModuleInput("m:same", secondBuild, List.of(), "SUCCESS"),
                new LintAllReport.ModuleInput("m:dependent", null, List.of("m:same"), "SUCCESS"));
        var report = LintAllReport.analyse(inputs, base, List.of());
        check(report.modules.size() == 3 && report.errors == 1 && report.hasProblems(), "reactor rows conserved");
        check(
                report.modules.get(2).upstreamWithProblems.equals(List.of("m:same")),
                "ambiguous upstream problem retained");
        check(
                String.join("\n", report.console(null)).contains("ambiguous legacy v1 module identity"),
                "ambiguity explained on console");
        report = LintAllReport.analyse(List.of(inputs.get(1), inputs.get(0), inputs.get(2)), base, List.of());
        check(
                report.modules.size() == 3 && report.errors == 1 && report.hasProblems(),
                "reverse order conserves errors");
        check(report.modules.get(0).input.buildDirectory().equals(secondBuild), "reactor order retained");
        // Valid per-module counters can sum above the signed 32-bit range.
        Path hugeA = Files.createDirectories(base.resolve("huge-a/lint-all"));
        Path hugeB = Files.createDirectories(base.resolve("huge-b/lint-all"));
        Files.writeString(
                hugeA.resolve(LintAllReport.SUMMARY_FILE),
                SUMMARY + "m:huge-a\tmain\t1\t1\t2147483647\t0\tjavax.tools\n");
        Files.writeString(
                hugeB.resolve(LintAllReport.SUMMARY_FILE),
                SUMMARY + "m:huge-b\tmain\t1\t1\t2147483647\t0\tjavax.tools\n");
        Files.writeString(hugeA.resolve(LintAllReport.DIAGNOSTICS_FILE), HEAD);
        Files.writeString(hugeB.resolve(LintAllReport.DIAGNOSTICS_FILE), HEAD);
        report = LintAllReport.analyse(
                List.of(
                        new LintAllReport.ModuleInput("m:huge-a", hugeA.getParent(), List.of(), "SUCCESS"),
                        new LintAllReport.ModuleInput("m:huge-b", hugeB.getParent(), List.of(), "SUCCESS")),
                base,
                List.of());
        check(report.notRecorded == 4294967294L, "reactor unrecorded diagnostic total does not overflow");
        check(report.tsv().contains("not_recorded=4294967294"), "exact unsigned-range count in TSV");
        check(report.markdown().contains("4294967294 diagnostics"), "large unrecorded total explained in Markdown");
        check(
                report.hasProblems() && report.modules.stream().allMatch(m -> "PARTIAL_FILTERED".equals(m.status)),
                "partial evidence remains a problem");
    }

    private record Expectation(String status, boolean problem) {}

    /** Original report conservation fixture helper. */
    private static void check(
            Path root, Path lint, String label, String summary, String findings, String build, Expectation expected)
            throws Exception {
        Files.writeString(lint.resolve("javac-summary.tsv"), SUMMARY + summary);
        Files.writeString(lint.resolve("javac-diagnostics.tsv"), HEAD + findings);
        expect(root, label, build, expected.status(), expected.problem());
    }

    private static void expect(Path root, String label, String build, String status, boolean problem) {
        var report = LintAllReport.analyse(
                List.of(new LintAllReport.ModuleInput("m:a", root.resolve("target"), List.of(), build)),
                root,
                List.of());
        var m = report.modules.get(0);
        if (!status.equals(m.status)
                || report.hasProblems() != problem
                || !report.tsv().contains("\tcustody\tproblem\n")) {
            throw new AssertionError(label + ": status=" + m.status + ", problem=" + report.hasProblems());
        }
        passed++;
        System.out.println(
                "PASS " + label + " -> " + m.status + ", problem=" + report.hasProblems() + ", custody=" + m.custody);
    }
}
