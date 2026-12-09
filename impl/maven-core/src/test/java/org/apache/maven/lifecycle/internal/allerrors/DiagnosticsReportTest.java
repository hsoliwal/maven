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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiagnosticsReportTest {
    private static final ReportIdentity IDENTITY = new ReportIdentity(
            "c0ffee",
            "5eed",
            true,
            false,
            "simple",
            "FLOW",
            "off",
            "sorted",
            "${rootDirectory}",
            "maven-allerrors2-r6",
            "D:/w/my tree");
    private static final String IDENTITY_PAIRS = "; identity.commit=c0ffee; identity.distId=5eed"
            + "; identity.allErrors=true; identity.lint=false; identity.compilePolicy=simple; identity.shouldStop=FLOW"
            + "; identity.doclint=off; identity.sourceOrder=sorted; identity.checkoutRoot=${rootDirectory}"
            + "; info.distDir=maven-allerrors2-r6; info.checkoutPath=D:/w/my_tree";

    private static DiagnosticRecord record(String key, String phase, String file, int line, String message) {
        return new DiagnosticRecord(
                key,
                key,
                phase,
                "javac",
                file,
                line,
                2,
                DiagnosticRecord.ERROR,
                "compiler.err.x",
                message,
                false,
                null,
                null);
    }

    private static DiagnosticRecord tagged(String pkg, String code, String severity, boolean cascade, String... ids) {
        return new DiagnosticRecord(
                "k", "core", "compile", "javac", "F.java", 1, 1, severity, code, "m", cascade, pkg, List.of(ids));
    }

    @Test
    void ordersByReactorThenPhaseThenPosition() {
        List<DiagnosticRecord> records = new ArrayList<>(List.of(
                record("b", "compile", "B.java", 1, "m"),
                record("a", "test-compile", "A.java", 1, "m"),
                record("a", "compile", "A.java", 9, "m"),
                record("a", "compile", "A.java", 3, "m")));
        records.sort(DiagnosticsReport.order(Map.of("a", 0, "b", 1)));
        assertEquals(
                List.of("a/compile/3", "a/compile/9", "a/test-compile/1", "b/compile/1"),
                records.stream()
                        .map(r -> r.module() + '/' + r.phase() + '/' + r.line())
                        .toList());
    }

    @Test
    void tsvHasSelectorLineHeaderPackageAndPatternColumns(@TempDir Path dir) throws IOException {
        DiagnosticRecord r = new DiagnosticRecord(
                "k",
                "core",
                "compile",
                "javac",
                null,
                0,
                0,
                DiagnosticRecord.WARNING,
                null,
                "a\tb\nc \"q\" \\",
                true,
                "com.acme",
                List.of("B01", "B04"));
        DiagnosticsReport.Summary summary = new DiagnosticsReport.Summary(1, 0, 1, 0, 0, 0, 0, 1, 2, 3);
        Map<String, String> selectors =
                new ReportScope(List.of("com.acme.**"), List.of(), List.of(), List.of(), null).describe();
        DiagnosticsReport.write(
                dir,
                summary,
                selectors,
                IDENTITY,
                List.of(new DiagnosticsReport.ModuleStatus("core", "k", ".", "FAILED", false, List.of(), 0, 1)),
                List.of(r),
                PatternRules.NONE);

        List<String> tsv = Files.readAllLines(dir.resolve(DiagnosticsReport.TSV));
        assertEquals(
                "# maven-all-errors/2 selectors: packages=com.acme.**; includes=; excludes=; keys=; patterns="
                        + IDENTITY_PAIRS,
                tsv.get(0));
        assertEquals(DiagnosticsReport.HEADER, tsv.get(1));
        assertEquals(
                "core\tcom.acme\tcompile\tjavac\t-\t-\t-\twarning\t-\ta\\tb\\nc \"q\" \\\\\ttrue\tB01,B04", tsv.get(2));
        assertEquals(3, tsv.size());
        String json = Files.readString(dir.resolve(DiagnosticsReport.JSON));
        assertTrue(json.contains("\"message\": \"a\\tb\\nc \\\"q\\\" \\\\\""), json);
        assertTrue(json.contains("\"selectors\": {\"packages\": \"com.acme.**\""), json);
        assertTrue(
                json.contains("\"identity\": {\"commit\": \"c0ffee\", \"distId\": \"5eed\", "
                        + "\"allErrors\": \"true\", \"lint\": \"false\", \"compilePolicy\": \"simple\", "
                        + "\"shouldStop\": \"FLOW\", \"doclint\": \"off\", \"sourceOrder\": \"sorted\", "
                        + "\"checkoutRoot\": \"${rootDirectory}\"},"
                        + "\n  \"info\": {\"distDir\": \"maven-allerrors2-r6\", \"checkoutPath\": \"D:/w/my_tree\"},"),
                json);
        assertEquals(
                List.of(tsv.get(0), DiagnosticsReport.COUNTS_HEADER, "core\tFAILED\t0\t0\t1\t0\t0"),
                Files.readAllLines(dir.resolve(DiagnosticsReport.COUNTS)));
        assertTrue(json.contains("\"errorsOutOfScope\": 2, \"warningsOutOfScope\": 3"), json);
        assertTrue(json.contains("\"patterns\": [\"B01\", \"B04\"]"), json);
        assertTrue(Files.exists(dir.resolve(DiagnosticsReport.BY_PACKAGE)));
        assertFalse(Files.exists(dir.resolve(DiagnosticsReport.BY_PATTERN)), "only with a rule table");
        assertTrue(summary.line(dir).startsWith("all-errors: modules reached=1 built=0 failed=1"));
        assertTrue(summary.line(dir).contains("out of scope: errors=2 warnings=3"));
    }

    /** Round 5: the identity is appended to the selector line; a reader of the round-4 line still works. */
    @Test
    void roundFourSelectorLineReadersStillWork() {
        Map<String, String> selectors =
                new ReportScope(List.of("com.acme.**"), List.of(), List.of(), List.of(), null).describe();
        ReportIdentity odd = new ReportIdentity(
                "c0ffee", "my dist; r5", true, true, null, null, "pass", "sorted", "none", null, null);
        String line = DiagnosticsReport.selectorLine(selectors, odd);
        String roundFour =
                "# maven-all-errors/2 selectors: packages=com.acme.**; includes=; excludes=; keys=; patterns=";

        assertTrue(line.startsWith(roundFour + "; identity.commit=c0ffee; "), line);
        assertFalse(line.contains("\t") || line.contains("\n"), line);
        Map<String, String> read = new LinkedHashMap<>();
        for (String pair :
                line.substring("# maven-all-errors/2 selectors: ".length()).split("; ")) {
            int equals = pair.indexOf('=');
            assertTrue(equals > 0, pair);
            read.put(pair.substring(0, equals), pair.substring(equals + 1));
        }
        assertEquals(
                List.of("packages", "includes", "excludes", "keys", "patterns"),
                List.copyOf(read.keySet()).subList(0, 5),
                "selectors first, in their order");
        selectors.forEach((key, value) -> assertEquals(value, read.get(key), key));
        assertEquals("my_dist__r5", read.get("identity.distId"));
        assertEquals(ReportIdentity.UNKNOWN, read.get(ReportIdentity.DIST_DIR), "info pairs come last");
        assertEquals("none", read.get("identity.compilePolicy"));
        assertEquals(DiagnosticsCompare.pairs(line), read, "the compare tool reads the same pairs");
    }

    @Test
    void countsRootsCascadesAndWarningsPerModule() {
        List<DiagnosticsReport.ModuleStatus> modules = List.of(
                new DiagnosticsReport.ModuleStatus("core", "k", "core", "FAILED", false, List.of(), 3, 1),
                new DiagnosticsReport.ModuleStatus("app", "a", "app", "SUCCESS", false, List.of(), 0, 0));
        List<DiagnosticRecord> records = List.of(
                tagged(null, "compiler.err.x", DiagnosticRecord.ERROR, false),
                tagged(null, "compiler.err.x", DiagnosticRecord.ERROR, true),
                tagged(null, "compiler.warn.y", DiagnosticRecord.WARNING, false),
                new DiagnosticRecord(
                        "k", "core", "validate", "pmd", "F.java", 1, 1, "error", "R", "m", false, null, null),
                new DiagnosticRecord(
                        "x", "other", "validate", "pmd", "F.java", 1, 1, "note", "R", "m", false, null, null));

        assertEquals(
                List.of(
                        "# line 1",
                        DiagnosticsReport.COUNTS_HEADER,
                        "core\tFAILED\t2\t1\t1\t1\t1",
                        "app\tSUCCESS\t0\t0\t0\t0\t0",
                        "other\t-\t0\t0\t0\t0\t0"),
                DiagnosticsReport.counts("# line 1", modules, records).lines().toList());
    }

    @Test
    void aggregatesPerPackageKeyAndPattern() {
        List<DiagnosticRecord> records = List.of(
                tagged("a.b", "compiler.err.x", DiagnosticRecord.ERROR, true, "B01"),
                tagged("a.b", "compiler.err.x", DiagnosticRecord.ERROR, false),
                tagged("a.c", "compiler.err.x", DiagnosticRecord.ERROR, false, "B01"),
                tagged("a.c", "compiler.warn.y", DiagnosticRecord.WARNING, false));

        assertEquals(
                List.of(
                        "package\tmodule\tkey\tseverity\tcount\tcascade",
                        "a.b\tcore\tcompiler.err.x\terror\t2\t1",
                        "a.c\tcore\tcompiler.err.x\terror\t1\t0",
                        "a.c\tcore\tcompiler.warn.y\twarning\t1\t0"),
                DiagnosticsReport.byPackage(records).lines().toList());
        assertEquals(
                List.of(
                        "key\tseverity\tcount\tcascade\tpackages\tmodules",
                        "compiler.err.x\terror\t3\t1\t2\t1",
                        "compiler.warn.y\twarning\t1\t0\t1\t1"),
                DiagnosticsReport.byKey(records).lines().toList());
        PatternRules rules = new PatternRules(
                List.of(
                        new PatternRules.Rule("B01", "bit", "IS_POW2", Pattern.compile("x"), "bitCount", "x==0"),
                        new PatternRules.Rule("B02", "bit", "POPCOUNT", Pattern.compile("y"), "bitCount", "exact")),
                List.of());
        assertEquals(
                List.of(
                        "pattern\tcategory\tname\tcount\terrors\twarnings\tpackages\tcanonical_candidate\tcaveat",
                        "B01\tbit\tIS_POW2\t2\t2\t0\t2\tbitCount\tx==0",
                        "B02\tbit\tPOPCOUNT\t0\t0\t0\t0\tbitCount\texact"),
                DiagnosticsReport.byPattern(records, rules).lines().toList());
    }
}
