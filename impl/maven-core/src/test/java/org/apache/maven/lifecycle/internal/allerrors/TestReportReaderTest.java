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
import java.nio.file.attribute.FileTime;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TestReportReaderTest {
    private static final String REPORT = """
            <?xml version="1.0" encoding="UTF-8"?>
            <testsuite name="com.acme.CalcTest" tests="3" failures="1" errors="1">
              <testcase name="adds" classname="com.acme.CalcTest" time="0.01"/>
              <testcase name="subtracts" classname="com.acme.CalcTest" time="0.01">
                <failure message="expected: &lt;1&gt; but was: &lt;2&gt;" type="org.opentest4j.AssertionFailedError">org.opentest4j.AssertionFailedError: expected
                    at org.junit.jupiter.api.Assertions.assertEquals(Assertions.java:150)
                    at com.acme.CalcTest$Inner.helper(CalcTest.java:12)
                    at com.acme.CalcTest.subtracts(CalcTest.java:21)
                </failure>
              </testcase>
              <testcase name="divides" classname="com.acme.CalcTest" time="0.01">
                <error type="java.lang.ArithmeticException">java.lang.ArithmeticException
                    at com.acme.Calc.div(Calc.java:5)
                </error>
              </testcase>
            </testsuite>
            """;

    @Test
    void readsFailuresAndErrorsWithTestClassLine(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("TEST-com.acme.CalcTest.xml"), REPORT);
        Files.writeString(dir.resolve("com.acme.CalcTest.txt"), "ignored");

        List<TestReportReader.Failure> failures = TestReportReader.read(dir, 0);

        assertEquals(2, failures.size());
        TestReportReader.Failure failure = failures.get(0);
        assertEquals("subtracts", failure.testName());
        assertEquals("failure", failure.kind());
        assertEquals("org.opentest4j.AssertionFailedError", failure.type());
        assertEquals("expected: <1> but was: <2>", failure.message());
        assertEquals(12, failure.line(), "first frame of the test class or a nested class");
        TestReportReader.Failure error = failures.get(1);
        assertEquals("error", error.kind());
        assertNull(error.message());
        assertEquals(0, error.line(), "no frame in the test class");
    }

    @Test
    void reportsOlderThanTheExecutionAreIgnored(@TempDir Path dir) throws IOException {
        Path report = Files.writeString(dir.resolve("TEST-old.xml"), REPORT);
        Files.setLastModifiedTime(report, FileTime.fromMillis(1_000));
        assertEquals(0, TestReportReader.read(dir, 2_000).size());
        assertEquals(0, TestReportReader.read(dir.resolve("missing"), 0).size());
    }

    @Test
    void doctypeIsRejected(@TempDir Path dir) throws IOException {
        Path report = Files.writeString(
                dir.resolve("TEST-x.xml"),
                "<?xml version=\"1.0\"?><!DOCTYPE t [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><testsuite>&e;</testsuite>");
        assertThrows(IOException.class, () -> TestReportReader.readReport(report));
    }
}
