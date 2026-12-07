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
import javax.xml.parsers.ParserConfigurationException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * Reads the structured output of gate and lint mojos into findings: checkstyle's {@code checkstyle-result.xml}, PMD's
 * {@code pmd.xml} and {@code cpd.xml}, spotless {@code check}'s violation list (spotless writes no report file, its
 * exception message is the only structured output) and maven-enforcer's failed-rule lines. CPU only; XML is parsed
 * with doctype declarations disallowed.
 */
final class GateReports {
    static final String CHECKSTYLE = "checkstyle";
    static final String PMD = "pmd";
    static final String CPD = "cpd";
    static final String SPOTLESS = "spotless";

    /** Short tool names of well-known plugins; any other plugin is named by its artifactId. */
    static final Map<String, String> TOOLS = Map.ofEntries(
            Map.entry("maven-checkstyle-plugin", CHECKSTYLE),
            Map.entry("maven-pmd-plugin", PMD),
            Map.entry("spotless-maven-plugin", SPOTLESS),
            Map.entry("license-maven-plugin", "license"),
            Map.entry("maven-enforcer-plugin", "enforcer"),
            Map.entry("maven-antrun-plugin", "antrun"),
            Map.entry("spotbugs-maven-plugin", "spotbugs"),
            Map.entry("apache-rat-plugin", "rat"),
            Map.entry("maven-javadoc-plugin", "javadoc"),
            Map.entry("exec-maven-plugin", "exec"),
            Map.entry("maven-surefire-plugin", "surefire"),
            Map.entry("maven-failsafe-plugin", "failsafe"));

    /**
     * Tools whose rows are lint or policy findings read from reports: their messages name symbols for other reasons
     * than a broken upstream module, so they are never CASCADE.
     */
    static final List<String> REPORT_TOOLS = List.of(
            CHECKSTYLE, PMD, CPD, SPOTLESS, "license", "enforcer", "antrun", "spotbugs", "rat", "javadoc", "doclint");

    /** Tools whose failures are lint or policy findings: they never make a module's output unusable. */
    static final List<String> LINT_TOOLS = List.of(
            CHECKSTYLE,
            PMD,
            CPD,
            SPOTLESS,
            "license",
            "enforcer",
            "antrun",
            "spotbugs",
            "rat",
            "javadoc",
            DoclintPass.TOOL,
            "surefire",
            "failsafe");

    private static final Pattern SPOTLESS_HUNK = Pattern.compile("^\\s*@@ -(\\d+)(?:,\\d+)? \\+\\d+(?:,\\d+)? @@");
    private static final Pattern SPOTLESS_MORE = Pattern.compile("Violations also present in (\\d+) other files?");
    private static final Pattern ENFORCER_RULE =
            Pattern.compile("^\\s*Rule \\d+: ([\\w.$]+) failed with message:\\s*$", Pattern.MULTILINE);

    /**
     * One finding of a gate or lint tool.
     *
     * @param tool the short tool name
     * @param rule the tool's rule id
     * @param file the file as the tool reported it (absolute or relative to the module), or {@code null}
     * @param line the 1-based line, or 0
     * @param column the 1-based column, or 0
     * @param severity {@link DiagnosticRecord#ERROR}, {@link DiagnosticRecord#WARNING} or {@link DiagnosticRecord#NOTE}
     * @param message the message
     */
    record Finding(String tool, String rule, String file, int line, int column, String severity, String message) {}

    private GateReports() {}

    /** {@return the short tool name of a plugin goal: {@code cpd} for PMD's copy-paste goals} */
    static String tool(String artifactId, String goal) {
        if ("maven-pmd-plugin".equals(artifactId) && goal != null && goal.startsWith("cpd")) {
            return CPD;
        }
        return TOOLS.getOrDefault(artifactId, artifactId);
    }

    /** {@return the findings of a {@code checkstyle-result.xml}; severity {@code ignore} is dropped} */
    static List<Finding> checkstyle(Path xml) throws IOException {
        List<Finding> findings = new ArrayList<>();
        Document document = parse(xml);
        NodeList files = document.getElementsByTagName("file");
        for (int f = 0; f < files.getLength(); f++) {
            Element file = (Element) files.item(f);
            NodeList errors = file.getElementsByTagName("error");
            for (int e = 0; e < errors.getLength(); e++) {
                Element error = (Element) errors.item(e);
                String severity = severity(error.getAttribute("severity"));
                if (severity != null) {
                    findings.add(new Finding(
                            CHECKSTYLE,
                            checkstyleRule(error.getAttribute("source")),
                            file.getAttribute("name"),
                            number(error.getAttribute("line")),
                            number(error.getAttribute("column")),
                            severity,
                            error.getAttribute("message")));
                }
            }
        }
        return findings;
    }

    /**
     * {@return the findings of a PMD {@code pmd.xml}}: one per violation, an error when its priority is at most
     * {@code failurePriority} (the priority that fails {@code pmd:check}), else a warning; processing errors are
     * errors of rule {@code ProcessingError}.
     *
     * @param xml the report
     * @param failurePriority the failure priority, 0 when no check gates the report
     */
    static List<Finding> pmd(Path xml, int failurePriority) throws IOException {
        List<Finding> findings = new ArrayList<>();
        Document document = parse(xml);
        NodeList files = document.getElementsByTagName("file");
        for (int f = 0; f < files.getLength(); f++) {
            Element file = (Element) files.item(f);
            NodeList violations = file.getElementsByTagName("violation");
            for (int v = 0; v < violations.getLength(); v++) {
                Element violation = (Element) violations.item(v);
                int priority = number(violation.getAttribute("priority"));
                findings.add(new Finding(
                        PMD,
                        violation.getAttribute("rule"),
                        file.getAttribute("name"),
                        number(violation.getAttribute("beginline")),
                        number(violation.getAttribute("begincolumn")),
                        priority > 0 && priority <= failurePriority ? DiagnosticRecord.ERROR : DiagnosticRecord.WARNING,
                        violation.getTextContent().strip() + " (priority " + priority + ")"));
            }
        }
        NodeList errors = document.getElementsByTagName("error");
        for (int e = 0; e < errors.getLength(); e++) {
            Element error = (Element) errors.item(e);
            findings.add(new Finding(
                    PMD,
                    "ProcessingError",
                    error.getAttribute("filename"),
                    0,
                    0,
                    DiagnosticRecord.ERROR,
                    error.getAttribute("msg")));
        }
        return findings;
    }

    /**
     * {@return the findings of a PMD {@code cpd.xml}}: one per duplication and location, naming the other locations.
     *
     * @param xml the report
     * @param severity the severity of a duplication
     */
    static List<Finding> cpd(Path xml, String severity) throws IOException {
        List<Finding> findings = new ArrayList<>();
        Document document = parse(xml);
        NodeList duplications = document.getElementsByTagName("duplication");
        for (int d = 0; d < duplications.getLength(); d++) {
            Element duplication = (Element) duplications.item(d);
            NodeList files = duplication.getElementsByTagName("file");
            List<Element> locations = new ArrayList<>();
            for (int f = 0; f < files.getLength(); f++) {
                locations.add((Element) files.item(f));
            }
            for (Element location : locations) {
                StringBuilder others = new StringBuilder();
                for (Element other : locations) {
                    if (other != location) {
                        others.append(others.isEmpty() ? "" : ", ")
                                .append(other.getAttribute("path"))
                                .append(':')
                                .append(other.getAttribute("line"));
                    }
                }
                findings.add(new Finding(
                        CPD,
                        "CPD",
                        location.getAttribute("path"),
                        number(location.getAttribute("line")),
                        number(location.getAttribute("column")),
                        severity,
                        "duplicate of " + duplication.getAttribute("lines") + " lines ("
                                + duplication.getAttribute("tokens") + " tokens) also at " + others));
            }
        }
        return findings;
    }

    /**
     * {@return the findings of a spotless {@code check} failure message}: one per file and diff hunk (line = the
     * hunk's first original line), one per file without a shown hunk, and one module-level finding for files the
     * message only counts.
     *
     * @param message the exception message
     */
    static List<Finding> spotless(String message) {
        List<Finding> findings = new ArrayList<>();
        if (message == null || !message.contains("format violations")) {
            return findings;
        }
        String file = null;
        boolean fileHasHunk = false;
        for (String raw : message.split("\\R")) {
            String line = raw.stripTrailing();
            if (line.startsWith("    ")
                    && !line.startsWith("        ")
                    && !line.strip().startsWith("...")) {
                if (file != null && !fileHasHunk) {
                    findings.add(spotlessFinding(file, 0));
                }
                file = line.strip();
                fileHasHunk = false;
                continue;
            }
            Matcher hunk = SPOTLESS_HUNK.matcher(line);
            if (file != null && hunk.find()) {
                findings.add(spotlessFinding(file, Integer.parseInt(hunk.group(1))));
                fileHasHunk = true;
            }
        }
        if (file != null && !fileHasHunk) {
            findings.add(spotlessFinding(file, 0));
        }
        Matcher more = SPOTLESS_MORE.matcher(message);
        if (more.find()) {
            findings.add(new Finding(
                    SPOTLESS,
                    "format",
                    null,
                    0,
                    0,
                    DiagnosticRecord.ERROR,
                    "format violations also present in " + more.group(1) + " other file(s) not listed by spotless"));
        }
        return findings;
    }

    private static Finding spotlessFinding(String file, int line) {
        return new Finding(
                SPOTLESS,
                "format",
                file,
                line,
                0,
                DiagnosticRecord.ERROR,
                "format violation; run spotless:apply or format this hunk");
    }

    /** {@return the class names of the rules a maven-enforcer failure message reports as failed} */
    static List<String> enforcerRules(String message) {
        List<String> rules = new ArrayList<>();
        if (message != null) {
            Matcher rule = ENFORCER_RULE.matcher(message);
            while (rule.find()) {
                rules.add(rule.group(1));
            }
        }
        return rules;
    }

    /** {@return a checkstyle {@code source} as its module name: simple class name without {@code Check}} */
    static String checkstyleRule(String source) {
        if (source == null || source.isBlank()) {
            return null;
        }
        String simple = source.substring(source.lastIndexOf('.') + 1);
        return simple.endsWith("Check") && simple.length() > "Check".length()
                ? simple.substring(0, simple.length() - "Check".length())
                : simple;
    }

    private static String severity(String value) {
        return switch (value == null ? "" : value.toLowerCase(Locale.ROOT)) {
            case "error" -> DiagnosticRecord.ERROR;
            case "warning" -> DiagnosticRecord.WARNING;
            case "info" -> DiagnosticRecord.NOTE;
            case "ignore" -> null;
            default -> DiagnosticRecord.ERROR;
        };
    }

    private static int number(String value) {
        try {
            return value == null || value.isBlank() ? 0 : Math.max(0, Integer.parseInt(value.trim()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static Document parse(Path xml) throws IOException {
        try (InputStream in = Files.newInputStream(xml)) {
            return builder().parse(in);
        } catch (SAXException | ParserConfigurationException e) {
            throw new IOException("cannot parse " + xml + ": " + e.getMessage(), e);
        }
    }

    private static DocumentBuilder builder() throws ParserConfigurationException {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setExpandEntityReferences(false);
        factory.setXIncludeAware(false);
        return factory.newDocumentBuilder();
    }
}
