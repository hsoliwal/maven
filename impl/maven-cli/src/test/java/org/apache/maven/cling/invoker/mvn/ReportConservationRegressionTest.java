/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.maven.cling.invoker.mvn;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;

/** Independent, stub-backed test of the candidate's report conservation gates. */
public final class ReportConservationRegressionTest {
    private static final String HEAD = "module\tscope\tkind\tcode\tfile\tline\tcolumn\tmessage\tdetail\n";
    private static final String SUMMARY = "module\tscope\tsources\tmatched_sources\tdiagnostics\trecorded\tcapture\n";
    private static final String ERROR = "m:a\tmain\tERROR\tcompiler.err.test\tA.java\t1\t1\terror\t\n";
    private static final String WARN = "m:a\tmain\tWARNING\tcompiler.warn.test\tA.java\t1\t1\twarning\t\n";
    private static int passed;
    private ReportConservationRegressionTest() { }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("lint-conservation-regression-");
        try {
            Path build = Files.createDirectories(root.resolve("target"));
            Path lint = Files.createDirectory(build.resolve("lint-all"));
            // All fixture cases use the original report reader, not a parallel imitation.
            check(root, lint, "filtered severity unknown", "m:a\tmain\t2\t1\t1\t0\tjavax.tools\n", "", "SUCCESS", "PARTIAL_FILTERED", true);
            check(root, lint, "truncated receipt", "m:a\tmain\t2\t2\t2\t2\tjavax.tools\n", "", "SUCCESS", "INVALID_RECEIPT", true);
            check(root, lint, "stale unbuilt module", "m:a\tmain\t1\t1\t0\t0\tjavax.tools\n", "", "NOT_BUILT", "NOT_BUILT", true);
            Path tests = Files.createDirectory(build.resolve("surefire-reports"));
            Files.writeString(tests.resolve("TEST-a.xml"), "<testsuite tests=\"1\" failures=\"1\" errors=\"0\" skipped=\"0\"></testsuite>\n");
            check(root, lint, "counted test failure", "m:a\tmain\t1\t1\t0\t0\tjavax.tools\n", "", "SUCCESS", "OTHER_TOOL_PROBLEM", true);
            Files.delete(tests.resolve("TEST-a.xml")); Files.delete(tests);
            check(root, lint, "clean observation only", "m:a\tmain\t1\t1\t0\t0\tjavax.tools\n", "", "SUCCESS", "OBSERVED_CLEAN_UNBOUND", false);
            check(root, lint, "valid warning", "m:a\tmain\t1\t1\t1\t1\tjavax.tools\n", WARN, "SUCCESS", "WARNINGS", false);
            check(root, lint, "valid error", "m:a\tmain\t1\t1\t1\t1\tjavax.tools\n", ERROR, "SUCCESS", "ERRORS", true);
            check(root, lint, "bad counter", "m:a\tmain\t1\t1\tx\t0\tjavax.tools\n", "", "SUCCESS", "INVALID_RECEIPT", true);
            check(root, lint, "negative counter", "m:a\tmain\t1\t1\t-1\t0\tjavax.tools\n", "", "SUCCESS", "INVALID_RECEIPT", true);
            check(root, lint, "matched exceeds sources", "m:a\tmain\t1\t2\t0\t0\tjavax.tools\n", "", "SUCCESS", "INVALID_RECEIPT", true);
            check(root, lint, "recorded exceeds seen", "m:a\tmain\t1\t1\t0\t1\tjavax.tools\n", ERROR, "SUCCESS", "INVALID_RECEIPT", true);
            check(root, lint, "foreign module", "m:a\tmain\t1\t1\t1\t1\tjavax.tools\n", ERROR.replace("m:a", "m:b"), "SUCCESS", "INVALID_RECEIPT", true);
            check(root, lint, "unknown severity", "m:a\tmain\t1\t1\t1\t1\tjavax.tools\n", ERROR.replace("ERROR", "UNKNOWN"), "SUCCESS", "INVALID_RECEIPT", true);
            check(root, lint, "invalid scope", "m:a\tmain\t1\t1\t1\t1\tjavax.tools\n", ERROR.replace("\tmain\t", "\tinvalid\t"), "SUCCESS", "INVALID_RECEIPT", true);
            check(root, lint, "malformed row", "m:a\tmain\t1\t1\t1\t1\tjavax.tools\n", "m:a\tmain\tERROR\n", "SUCCESS", "INVALID_RECEIPT", true);
            check(root, lint, "producer capture failed", "m:a\tmain\t1\t1\t0\t0\tfailed\n", "", "SUCCESS", "INVALID_RECEIPT", true);
            check(root, lint, "no compilation", "", "", "SUCCESS", "NOT_COMPILED", false);
            Files.writeString(lint.resolve("javac-summary.tsv"), "module\tscope\tmodule\n");
            expect(root, "duplicate/missing header", "SUCCESS", "INVALID_RECEIPT", true);
            Files.delete(lint.resolve("javac-summary.tsv"));
            expect(root, "missing summary pair", "SUCCESS", "INVALID_RECEIPT", true);
            Files.delete(lint.resolve("javac-diagnostics.tsv"));
            expect(root, "absent optional evidence", "SUCCESS", "NO_LINT_DATA", false);
            System.out.println("PASS: " + passed + " report conservation cases; no real Maven invocation or producer freshness proof");
        } finally {
            try (var walk = Files.walk(root)) {
                for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
            }
        }
    }

    private static void check(Path root, Path lint, String label, String summary, String findings,
                              String build, String status, boolean problem) throws Exception {
        Files.writeString(lint.resolve("javac-summary.tsv"), SUMMARY + summary);
        Files.writeString(lint.resolve("javac-diagnostics.tsv"), HEAD + findings);
        expect(root, label, build, status, problem);
    }

    private static void expect(Path root, String label, String build, String status, boolean problem) {
        var report = LintAllReport.analyse(List.of(new LintAllReport.ModuleInput("m:a", root.resolve("target"), List.of(), build)), root, List.of());
        var m = report.modules.get(0);
        if (!status.equals(m.status) || report.hasProblems() != problem || !report.tsv().contains("\tcustody\tproblem\n")) {
            throw new AssertionError(label + ": status=" + m.status + ", problem=" + report.hasProblems());
        }
        passed++;
        System.out.println("PASS " + label + " -> " + m.status + ", problem=" + report.hasProblems() + ", custody=" + m.custody);
    }
}
