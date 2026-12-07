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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GateReportsTest {
    @TempDir
    Path dir;

    @Test
    void checkstyleRowsKeepRuleSeverityAndPosition() throws Exception {
        Path xml = dir.resolve("checkstyle-result.xml");
        Files.writeString(xml, """
                <?xml version="1.0" encoding="UTF-8"?>
                <checkstyle version="9.3">
                <file name="/w/m1/src/main/java/A.java">
                <error line="6" column="29" severity="error" message="Name 'lowercase' must match pattern."
                       source="com.puppycrawl.tools.checkstyle.checks.naming.ConstantNameCheck"/>
                <error line="19" severity="warning" message="Line is longer than 100 characters."
                       source="com.puppycrawl.tools.checkstyle.checks.sizes.LineLengthCheck"/>
                <error line="20" severity="ignore" message="ignored" source="x.IgnoredCheck"/>
                </file>
                <file name="/w/m1/src/main/java/B.java"/>
                </checkstyle>
                """);
        List<GateReports.Finding> rows = GateReports.checkstyle(xml);
        assertEquals(2, rows.size(), "severity ignore is not a finding");
        GateReports.Finding first = rows.get(0);
        assertEquals("checkstyle", first.tool());
        assertEquals("ConstantName", first.rule());
        assertEquals("/w/m1/src/main/java/A.java", first.file());
        assertEquals(6, first.line());
        assertEquals(29, first.column());
        assertEquals(DiagnosticRecord.ERROR, first.severity());
        assertEquals("LineLength", rows.get(1).rule());
        assertEquals(0, rows.get(1).column());
        assertEquals(DiagnosticRecord.WARNING, rows.get(1).severity());
    }

    @Test
    void pmdSeverityFollowsTheCheckFailurePriority() throws Exception {
        Path xml = dir.resolve("pmd.xml");
        Files.writeString(xml, """
                <?xml version="1.0" encoding="UTF-8"?>
                <pmd xmlns="http://pmd.sourceforge.net/report/2.0.0" version="7.17.0">
                <file name="/w/m3/src/main/java/P.java">
                <violation beginline="7" endline="7" begincolumn="13" endcolumn="19" rule="UnusedLocalVariable"
                  ruleset="Best Practices" priority="3">
                Avoid unused local variables such as 'unused'.
                </violation>
                <violation beginline="10" begincolumn="11" rule="EmptyCatchBlock" ruleset="Error Prone" priority="1">
                Avoid empty catch blocks
                </violation>
                </file>
                <error filename="/w/m3/src/main/java/Q.java" msg="ParseException: bad"/>
                </pmd>
                """);
        List<GateReports.Finding> gated = GateReports.pmd(xml, 5);
        assertEquals(3, gated.size());
        assertEquals("UnusedLocalVariable", gated.get(0).rule());
        assertEquals(7, gated.get(0).line());
        assertEquals(13, gated.get(0).column());
        assertEquals(DiagnosticRecord.ERROR, gated.get(0).severity());
        assertEquals(
                "Avoid unused local variables such as 'unused'. (priority 3)",
                gated.get(0).message());
        assertEquals("ProcessingError", gated.get(2).rule());
        assertEquals("/w/m3/src/main/java/Q.java", gated.get(2).file());

        List<GateReports.Finding> threshold = GateReports.pmd(xml, 2);
        assertEquals(DiagnosticRecord.WARNING, threshold.get(0).severity(), "priority 3 is above failurePriority 2");
        assertEquals(DiagnosticRecord.ERROR, threshold.get(1).severity());
        assertEquals(DiagnosticRecord.WARNING, GateReports.pmd(xml, 0).get(1).severity(), "no check: warnings");
    }

    @Test
    void cpdGivesOneRowPerLocationNamingTheOthers() throws Exception {
        Path xml = dir.resolve("cpd.xml");
        Files.writeString(xml, """
                <?xml version="1.0" encoding="UTF-8"?>
                <pmd-cpd>
                <duplication lines="8" tokens="64">
                <file column="9" endcolumn="21" endline="17" line="10" path="/w/m5/DocSeed.java"/>
                <file column="9" endcolumn="21" endline="13" line="6" path="/w/m5/Dup.java"/>
                <codefragment><![CDATA[int total = 0;]]></codefragment>
                </duplication>
                </pmd-cpd>
                """);
        List<GateReports.Finding> rows = GateReports.cpd(xml, DiagnosticRecord.ERROR);
        assertEquals(2, rows.size());
        assertEquals("cpd", rows.get(0).tool());
        assertEquals("CPD", rows.get(0).rule());
        assertEquals(10, rows.get(0).line());
        assertEquals(
                "duplicate of 8 lines (64 tokens) also at /w/m5/Dup.java:6",
                rows.get(0).message());
        assertEquals("/w/m5/Dup.java", rows.get(1).file());
    }

    @Test
    void spotlessMessageGivesOneRowPerFileAndHunk() {
        String message = String.join(
                "\n",
                "The following files had format violations:",
                "    src\\main\\java\\com\\acme\\core\\StyleSeed.java",
                "        @@ -20,7 +20,7 @@",
                "         ",
                "        -    public int trailing() {   ",
                "        +    public int trailing() {",
                "        @@ -40,1 +40,1 @@",
                "    pom.xml",
                "    ... (12 more lines that didn't fit)",
                "Violations also present in 3 other files.",
                "Run 'mvn spotless:apply' to fix these violations.");
        List<GateReports.Finding> rows = GateReports.spotless(message);
        assertEquals(4, rows.size());
        assertEquals(
                "src\\main\\java\\com\\acme\\core\\StyleSeed.java", rows.get(0).file());
        assertEquals(20, rows.get(0).line());
        assertEquals(40, rows.get(1).line());
        assertEquals("pom.xml", rows.get(2).file());
        assertEquals(0, rows.get(2).line(), "a file without a shown hunk");
        assertNull(rows.get(3).file(), "files spotless only counts");
        assertTrue(rows.get(3).message().contains("3 other file(s)"));
        assertTrue(GateReports.spotless("Execution failed: something else").isEmpty());
    }

    @Test
    void enforcerRulesAndToolNames() {
        String message = String.join(
                "\n",
                "Rule 0: org.apache.maven.enforcer.rules.property.RequireProperty failed with message:",
                "synth.required must be set",
                "Rule 1: org.apache.maven.enforcer.rules.version.RequireJavaVersion failed with message:",
                "too old");
        assertEquals(
                List.of(
                        "org.apache.maven.enforcer.rules.property.RequireProperty",
                        "org.apache.maven.enforcer.rules.version.RequireJavaVersion"),
                GateReports.enforcerRules(message));
        assertTrue(GateReports.enforcerRules(null).isEmpty());
        assertEquals("cpd", GateReports.tool("maven-pmd-plugin", "cpd-check"));
        assertEquals("pmd", GateReports.tool("maven-pmd-plugin", "check"));
        assertEquals("license", GateReports.tool("license-maven-plugin", "check"));
        assertEquals("my-plugin", GateReports.tool("my-plugin", "x"));
        assertEquals("MethodName", GateReports.checkstyleRule("a.b.MethodNameCheck"));
        assertEquals("Custom", GateReports.checkstyleRule("Custom"));
        assertNull(GateReports.checkstyleRule(""));
    }

    @Test
    void doctypeIsRejected() throws Exception {
        Path xml = dir.resolve("evil.xml");
        Files.writeString(
                xml,
                "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><checkstyle>&e;</checkstyle>");
        assertThrows(java.io.IOException.class, () -> GateReports.checkstyle(xml));
    }
}
