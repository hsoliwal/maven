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

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Reads the failing and erroring test cases of surefire/failsafe XML reports ({@code TEST-*.xml}) written at or after
 * a given time, so that reports of earlier builds are not reported again. Parsing is DTD- and entity-free.
 */
final class TestReportReader {
    private static final Pattern FRAME = Pattern.compile("at\\s+([\\w$.]+)\\.[\\w$<>]+\\(([^:()]+):(\\d+)\\)");

    /**
     * One failing test case.
     *
     * @param className the test class
     * @param testName the test method
     * @param kind {@code failure} or {@code error}
     * @param type the exception type, or {@code null}
     * @param message the failure message, or {@code null}
     * @param line the line of the first stack frame in the test class, or 0
     */
    record Failure(String className, String testName, String kind, String type, String message, int line) {}

    private TestReportReader() {}

    /**
     * Reads the reports of a directory.
     *
     * @param directory the reports directory
     * @param sinceMillis only report files modified at or after this time are read
     * @return the failures, in file name order
     * @throws IOException if the directory cannot be listed
     */
    static List<Failure> read(Path directory, long sinceMillis) throws IOException {
        List<Failure> failures = new ArrayList<>();
        if (directory == null || !Files.isDirectory(directory)) {
            return failures;
        }
        List<Path> reports;
        try (Stream<Path> files = Files.list(directory)) {
            reports = files.filter(file -> {
                        String name = file.getFileName().toString();
                        return name.startsWith("TEST-") && name.endsWith(".xml") && modifiedSince(file, sinceMillis);
                    })
                    .sorted()
                    .toList();
        }
        for (Path report : reports) {
            failures.addAll(readReport(report));
        }
        return failures;
    }

    private static boolean modifiedSince(Path file, long sinceMillis) {
        try {
            return Files.getLastModifiedTime(file).toMillis() >= sinceMillis;
        } catch (IOException e) {
            return false;
        }
    }

    static List<Failure> readReport(Path report) throws IOException {
        Document document;
        try (InputStream in = Files.newInputStream(report)) {
            document = builder().parse(in);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Cannot parse test report " + report + ": " + e.getMessage(), e);
        }
        List<Failure> failures = new ArrayList<>();
        NodeList testCases = document.getElementsByTagName("testcase");
        for (int i = 0; i < testCases.getLength(); i++) {
            Element testCase = (Element) testCases.item(i);
            for (Node child = testCase.getFirstChild(); child != null; child = child.getNextSibling()) {
                if (child instanceof Element element
                        && (element.getTagName().equals("failure")
                                || element.getTagName().equals("error"))) {
                    String className = testCase.getAttribute("classname");
                    failures.add(new Failure(
                            className,
                            testCase.getAttribute("name"),
                            element.getTagName(),
                            emptyToNull(element.getAttribute("type")),
                            emptyToNull(element.getAttribute("message")),
                            line(className, element.getTextContent())));
                }
            }
        }
        return failures;
    }

    /** {@return the line of the first stack frame of the test class (or a nested class of it), or 0} */
    static int line(String className, String stackTrace) {
        if (className == null || className.isEmpty() || stackTrace == null) {
            return 0;
        }
        Matcher frame = FRAME.matcher(stackTrace);
        while (frame.find()) {
            String frameClass = frame.group(1);
            if (frameClass.equals(className) || frameClass.startsWith(className + "$")) {
                return Integer.parseInt(frame.group(3));
            }
        }
        return 0;
    }

    private static DocumentBuilder builder() throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setExpandEntityReferences(false);
        factory.setXIncludeAware(false);
        factory.setNamespaceAware(false);
        return factory.newDocumentBuilder();
    }

    private static String emptyToNull(String value) {
        return value == null || value.isEmpty() ? null : value;
    }
}
