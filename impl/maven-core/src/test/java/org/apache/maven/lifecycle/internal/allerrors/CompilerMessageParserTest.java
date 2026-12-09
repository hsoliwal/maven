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

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompilerMessageParserTest {

    @Test
    void rawDiagnosticGivesKeyPositionAndArguments() {
        CompilerMessageParser.Parsed p = CompilerMessageParser.parse(
                        "/D:/w/m3/src/main/java/com/acme/B.java:[3,5] compiler.err.cant.resolve.location: "
                                + "kindname.class, Missing, , , (compiler.misc.location: kindname.class, com.acme.B, null)",
                        DiagnosticRecord.ERROR)
                .orElseThrow();
        assertEquals("D:/w/m3/src/main/java/com/acme/B.java", p.file());
        assertEquals(3, p.line());
        assertEquals(5, p.column());
        assertEquals(DiagnosticRecord.ERROR, p.severity());
        assertEquals("compiler.err.cant.resolve.location", p.code());
        assertEquals(
                "kindname.class, Missing, , , (compiler.misc.location: kindname.class, com.acme.B, null)", p.message());
    }

    @Test
    void keyDecidesSeverityAndKeyWithoutArgumentsIsKept() {
        CompilerMessageParser.Parsed p = CompilerMessageParser.parse(
                        "C:\\w\\src\\C.java:[4,34] compiler.err.unreachable.stmt", DiagnosticRecord.WARNING)
                .orElseThrow();
        assertEquals("C:/w/src/C.java", p.file());
        assertEquals("compiler.err.unreachable.stmt", p.code());
        assertEquals(DiagnosticRecord.ERROR, p.severity());
        assertEquals("", p.message());

        CompilerMessageParser.Parsed w = CompilerMessageParser.parse(
                        "/w/A.java:[7] compiler.warn.raw.class.use: java.util.List, java.util.List<E>",
                        DiagnosticRecord.WARNING)
                .orElseThrow();
        assertEquals(7, w.line());
        assertEquals(0, w.column());
        assertEquals(DiagnosticRecord.WARNING, w.severity());
    }

    @Test
    void humanReadableMessagesKeepAllLinesAndHaveNoCode() {
        CompilerMessageParser.Parsed p = CompilerMessageParser.parse(
                        "/w/B.java:[3,5] cannot find symbol\n  symbol:   class Missing\n  location: class p.B",
                        DiagnosticRecord.ERROR)
                .orElseThrow();
        assertNull(p.code());
        assertTrue(p.message().startsWith("cannot find symbol\n  symbol:"));
    }

    @Test
    void positionlessJavacKeyIsADiagnosticButPlainTextIsNot() {
        CompilerMessageParser.Parsed p = CompilerMessageParser.parse(
                        "compiler.warn.source.no.system.modules.path: 17", DiagnosticRecord.WARNING)
                .orElseThrow();
        assertNull(p.file());
        assertEquals("17", p.message());
        assertTrue(CompilerMessageParser.parse("COMPILATION ERROR : ", DiagnosticRecord.ERROR)
                .isEmpty());
        assertTrue(CompilerMessageParser.parse("   ", DiagnosticRecord.ERROR).isEmpty());
        assertTrue(CompilerMessageParser.parse(null, DiagnosticRecord.ERROR).isEmpty());
    }

    @Test
    void maven4CompilerFormatWithStylesIsRead() {
        CompilerMessageParser.Parsed p = CompilerMessageParser.parse(
                        "cannot find symbol\n  symbol:   class Missing\n  location: class com.acme.B\n"
                                + "    at m3\\src\\main\\java\\com\\acme\\B.java\u001B[1;31m[3,5]\u001B[m",
                        DiagnosticRecord.ERROR)
                .orElseThrow();
        assertEquals("m3/src/main/java/com/acme/B.java", p.file());
        assertEquals(3, p.line());
        assertEquals(5, p.column());
        assertEquals(DiagnosticRecord.ERROR, p.severity());
        assertEquals("cannot find symbol\n  symbol:   class Missing\n  location: class com.acme.B", p.message());

        CompilerMessageParser.Parsed w = CompilerMessageParser.parse(
                        "[rawtypes] found raw type: java.util.List\n    at a/A.java[7]", DiagnosticRecord.WARNING)
                .orElseThrow();
        assertEquals("a/A.java", w.file());
        assertEquals(7, w.line());
        assertEquals(0, w.column());
    }

    @Test
    void captureNumbersAreRenumberedByFirstAppearance() {
        String atA = "/w/T.java:[18,26] cannot find symbol\n  symbol:   method adapt(java.lang.Class<capture#4 of ?>)";
        String atB = "/w/T.java:[18,26] cannot find symbol\n  symbol:   method adapt(java.lang.Class<capture#3 of ?>)";
        String expected = "cannot find symbol\n  symbol:   method adapt(java.lang.Class<capture#1 of ?>)";
        assertEquals(
                expected,
                CompilerMessageParser.parse(atA, DiagnosticRecord.ERROR)
                        .orElseThrow()
                        .message());
        assertEquals(
                expected,
                CompilerMessageParser.parse(atB, DiagnosticRecord.ERROR)
                        .orElseThrow()
                        .message());
        assertEquals(
                "Map<capture#1 of ?,capture#2 of ? extends T> vs capture#1 of ?",
                CompilerMessageParser.stableCaptures(
                        "Map<capture#912 of ?,capture#5 of ? extends T> vs capture#912 of ?"));
        assertEquals("no captures", CompilerMessageParser.stableCaptures("no captures"));
    }

    @Test
    void doclintKeysComeFromTheJdkDoclintTemplates() {
        assertEquals(
                "dc.tag.not.closed",
                JavacKeyResolver.doclint()
                        .resolve(DiagnosticRecord.ERROR, "element not closed: b")
                        .orElse(null));
        assertEquals(
                "dc.ref.not.found",
                JavacKeyResolver.doclint()
                        .resolve(DiagnosticRecord.ERROR, "reference not found")
                        .orElse(null));
    }
}
