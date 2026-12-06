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
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiagnosticsReportTest {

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
                List.of(new DiagnosticsReport.ModuleStatus("core", "k", ".", "FAILED", false, List.of(), 0, 1)),
                List.of(r),
                PatternRules.NONE);

        List<String> tsv = Files.readAllLines(dir.resolve(DiagnosticsReport.TSV));
        assertEquals(
                "# maven-all-errors/2 selectors: packages=com.acme.**; includes=; excludes=; keys=; patterns=",
                tsv.get(0));
        assertEquals(DiagnosticsReport.HEADER, tsv.get(1));
        assertEquals(
                "core\tcom.acme\tcompile\tjavac\t-\t-\t-\twarning\t-\ta\\tb\\nc \"q\" \\\\\ttrue\tB01,B04", tsv.get(2));
        assertEquals(3, tsv.size());
        String json = Files.readString(dir.resolve(DiagnosticsReport.JSON));
        assertTrue(json.contains("\"message\": \"a\\tb\\nc \\\"q\\\" \\\\\""), json);
        assertTrue(json.contains("\"selectors\": {\"packages\": \"com.acme.**\""), json);
        assertTrue(json.contains("\"errorsOutOfScope\": 2, \"warningsOutOfScope\": 3"), json);
        assertTrue(json.contains("\"patterns\": [\"B01\", \"B04\"]"), json);
        assertTrue(Files.exists(dir.resolve(DiagnosticsReport.BY_PACKAGE)));
        assertFalse(Files.exists(dir.resolve(DiagnosticsReport.BY_PATTERN)), "only with a rule table");
        assertTrue(summary.line(dir).startsWith("all-errors: modules reached=1 built=0 failed=1"));
        assertTrue(summary.line(dir).contains("out of scope: errors=2 warnings=3"));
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
