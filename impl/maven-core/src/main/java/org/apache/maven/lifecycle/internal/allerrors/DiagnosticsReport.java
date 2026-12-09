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
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Writes the aggregated report of an all-errors build into one directory:
 *
 * <ul>
 *   <li>{@code DIAGNOSTICS.tsv}: line 1 is a {@code #} comment with the selectors, then the
 *       {@link ReportIdentity} as {@code identity.*} pairs and its informational {@code info.*} pairs, line 2 the
 *       column header, then one record per line (backslash, tab, CR and LF escaped); with crash isolation on
 *       ({@link CrashIsolation}) a last column {@code isolated};</li>
 *   <li>{@code DIAGNOSTICS.json}: selectors, identity, info, summary, modules, diagnostics (with crash isolation on,
 *       each with {@code isolated});</li>
 *   <li>{@code COUNTS.tsv}: line 1 as in {@code DIAGNOSTICS.tsv}, then error roots, error cascades and warnings per
 *       module (all tools, and javac alone);</li>
 *   <li>{@code BY_PACKAGE.tsv}: counts per package, module, key and severity;</li>
 *   <li>{@code BY_KEY.tsv}: counts per key and severity, with the number of packages and modules;</li>
 *   <li>{@code BY_TOOL.tsv}: counts per tool and severity, with the number of modules, files and keys;</li>
 *   <li>{@code BY_PATTERN.tsv}: with a pattern rule table only, counts per rule (every rule, also unmatched).</li>
 * </ul>
 */
final class DiagnosticsReport {
    static final String TSV = "DIAGNOSTICS.tsv";
    static final String JSON = "DIAGNOSTICS.json";
    static final String BY_PACKAGE = "BY_PACKAGE.tsv";
    static final String BY_KEY = "BY_KEY.tsv";
    static final String BY_TOOL = "BY_TOOL.tsv";
    static final String BY_PATTERN = "BY_PATTERN.tsv";
    static final String COUNTS = "COUNTS.tsv";
    static final String SCHEMA = "maven-all-errors/2";
    static final String SELECTOR_PREFIX = "# " + SCHEMA + " selectors: ";
    static final String HEADER =
            "module\tpackage\tphase\ttool\tfile\tline\tcolumn\tseverity\tcode\tmessage\tcascade\tpatterns";
    /** The {@code DIAGNOSTICS.tsv} header with crash isolation on ({@link ReportIdentity#crashIsolation()}). */
    static final String HEADER_ISOLATED = HEADER + "\tisolated";

    static final String COUNTS_HEADER =
            "module\tstatus\terror_roots\terror_cascades\twarnings\tjavac_error_roots\tjavac_error_cascades";
    static final List<String> PHASES = List.of(
            "validate",
            "initialize",
            "generate-sources",
            "process-sources",
            "generate-resources",
            "process-resources",
            "compile",
            "process-classes",
            "generate-test-sources",
            "process-test-sources",
            "generate-test-resources",
            "process-test-resources",
            "test-compile",
            "process-test-classes",
            "test",
            "prepare-package",
            "package",
            "pre-integration-test",
            "integration-test",
            "post-integration-test",
            "verify",
            "install",
            "deploy");

    /**
     * Counts of one build. Error and warning counts are of reported (in-scope) records.
     *
     * @param reached modules whose build started
     * @param built modules that succeeded
     * @param failed modules that failed
     * @param cascaded failed modules with a failed upstream module and only CASCADE errors
     * @param skipped modules skipped by the reactor
     * @param errors reported error records
     * @param cascadeErrors reported error records marked CASCADE
     * @param warnings reported warning records
     * @param errorsOutOfScope error records the selectors left out
     * @param warningsOutOfScope warning records the selectors left out
     */
    record Summary(
            int reached,
            int built,
            int failed,
            int cascaded,
            int skipped,
            long errors,
            long cascadeErrors,
            long warnings,
            long errorsOutOfScope,
            long warningsOutOfScope) {
        String line(Path report) {
            return "all-errors: modules reached=" + reached + " built=" + built + " failed=" + failed + " cascaded="
                    + cascaded + " skipped=" + skipped + " | errors=" + errors + " (cascade=" + cascadeErrors
                    + ") warnings=" + warnings + " | out of scope: errors=" + errorsOutOfScope + " warnings="
                    + warningsOutOfScope + " | report=" + report;
        }
    }

    /**
     * Status of one module.
     *
     * @param module the module name in the report
     * @param id {@code groupId:artifactId:version}
     * @param path the module directory relative to the top-level project directory
     * @param status {@code SUCCESS}, {@code FAILED}, {@code SKIPPED} or {@code NOT_REACHED}
     * @param cascaded whether it failed only with CASCADE errors and has a failed upstream module
     * @param failedUpstream module names of failed upstream modules
     * @param errors reported error records
     * @param warnings reported warning records
     */
    record ModuleStatus(
            String module,
            String id,
            String path,
            String status,
            boolean cascaded,
            List<String> failedUpstream,
            long errors,
            long warnings) {}

    private DiagnosticsReport() {}

    /** {@return the number of columns of a {@code DIAGNOSTICS.tsv} header line, -1 if it is not one} */
    static int columns(String header) {
        return HEADER.equals(header) || HEADER_ISOLATED.equals(header) ? header.split("\t").length : -1;
    }

    /** {@return the order of records: reactor order, lifecycle phase, tool, file, position, severity, code, text} */
    static Comparator<DiagnosticRecord> order(Map<String, Integer> reactorOrder) {
        return Comparator.<DiagnosticRecord>comparingInt(
                        r -> reactorOrder.getOrDefault(r.projectKey(), Integer.MAX_VALUE))
                .thenComparingInt(r -> phaseIndex(r.phase()))
                .thenComparing(DiagnosticRecord::tool)
                .thenComparing(DiagnosticRecord::file)
                .thenComparingInt(DiagnosticRecord::line)
                .thenComparingInt(DiagnosticRecord::column)
                .thenComparing(DiagnosticRecord::severity)
                .thenComparing(DiagnosticRecord::code)
                .thenComparing(DiagnosticRecord::message);
    }

    private static int phaseIndex(String phase) {
        int index = PHASES.indexOf(phase);
        return index >= 0 ? index : PHASES.size();
    }

    /** Writes the report files into the directory, creating it; {@code BY_PATTERN.tsv} only with rules. */
    static void write(
            Path directory,
            Summary summary,
            Map<String, String> selectors,
            ReportIdentity identity,
            List<ModuleStatus> modules,
            List<DiagnosticRecord> records,
            PatternRules rules)
            throws IOException {
        Files.createDirectories(directory);
        String selectorLine = selectorLine(selectors, identity);
        try (Writer out = Files.newBufferedWriter(directory.resolve(TSV), StandardCharsets.UTF_8)) {
            writeTsv(out, selectorLine, records, identity.crashIsolation());
        }
        try (Writer out = Files.newBufferedWriter(directory.resolve(JSON), StandardCharsets.UTF_8)) {
            writeJson(out, summary, selectors, identity, modules, records, rules);
        }
        Files.writeString(directory.resolve(COUNTS), counts(selectorLine, modules, records), StandardCharsets.UTF_8);
        Files.writeString(directory.resolve(BY_PACKAGE), byPackage(records), StandardCharsets.UTF_8);
        Files.writeString(directory.resolve(BY_KEY), byKey(records), StandardCharsets.UTF_8);
        Files.writeString(directory.resolve(BY_TOOL), byTool(records), StandardCharsets.UTF_8);
        if (rules != null && !rules.isEmpty()) {
            Files.writeString(directory.resolve(BY_PATTERN), byPattern(records, rules), StandardCharsets.UTF_8);
        }
    }

    /**
     * {@return line 1 of the TSV files: the selectors, then the identity pairs, then the info pairs, each
     * {@code key=value}, separated by {@code "; "}} A reader of the selector line before the identity existed still
     * finds every selector as it was.
     */
    static String selectorLine(Map<String, String> selectors, ReportIdentity identity) {
        return SELECTOR_PREFIX
                + Stream.of(selectors, identity.pairs(), identity.info())
                        .flatMap(pairs -> pairs.entrySet().stream())
                        .map(e -> e.getKey() + '=' + cell(e.getValue()))
                        .collect(Collectors.joining("; "));
    }

    static String tsv(Map<String, String> selectors, ReportIdentity identity, List<DiagnosticRecord> records) {
        StringWriter out = new StringWriter();
        try {
            writeTsv(out, selectorLine(selectors, identity), records, identity.crashIsolation());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toString();
    }

    /** Streams the TSV report, one record per line, without the {@code isolated} column. */
    static void writeTsv(Writer out, String selectorLine, List<DiagnosticRecord> records) throws IOException {
        writeTsv(out, selectorLine, records, false);
    }

    /** Streams the TSV report, one record per line; with {@code isolation} the last column is {@code isolated}. */
    static void writeTsv(Writer out, String selectorLine, List<DiagnosticRecord> records, boolean isolation)
            throws IOException {
        out.append(selectorLine)
                .append('\n')
                .append(isolation ? HEADER_ISOLATED : HEADER)
                .append('\n');
        for (DiagnosticRecord r : records) {
            out.append(String.join(
                    "\t",
                    cell(r.module()),
                    cell(r.packageName()),
                    cell(r.phase()),
                    cell(r.tool()),
                    cell(r.file()),
                    number(r.line()),
                    number(r.column()),
                    cell(r.severity()),
                    cell(r.code()),
                    cell(r.message()),
                    Boolean.toString(r.cascade()),
                    patterns(r)));
            if (isolation) {
                out.append('\t').append(Boolean.toString(r.isolated()));
            }
            out.append('\n');
        }
    }

    /**
     * {@return the counts per module: the report's modules in reactor order (then any other module a record names),
     * each with its status, error roots and cascades of all tools, warnings, and error roots and cascades of javac}
     */
    static String counts(String selectorLine, List<ModuleStatus> modules, List<DiagnosticRecord> records) {
        Map<String, long[]> counts = new LinkedHashMap<>();
        Map<String, String> status = new HashMap<>();
        for (ModuleStatus m : modules) {
            counts.put(m.module(), new long[5]);
            status.put(m.module(), m.status());
        }
        for (DiagnosticRecord r : records) {
            long[] count = counts.computeIfAbsent(r.module(), k -> new long[5]);
            if (r.isError()) {
                int index = r.cascade() ? 1 : 0;
                count[index]++;
                count[index + 3] += "javac".equals(r.tool()) ? 1 : 0;
            } else if (DiagnosticRecord.WARNING.equals(r.severity())) {
                count[2]++;
            }
        }
        StringBuilder out = new StringBuilder(selectorLine)
                .append('\n')
                .append(COUNTS_HEADER)
                .append('\n');
        counts.forEach((module, count) -> {
            out.append(cell(module)).append('\t').append(status.getOrDefault(module, DiagnosticRecord.NONE));
            for (long value : count) {
                out.append('\t').append(value);
            }
            out.append('\n');
        });
        return out.toString();
    }

    /** Counts per package, module, key and severity. */
    static String byPackage(List<DiagnosticRecord> records) {
        Map<List<String>, long[]> counts = new TreeMap<>(Comparator.comparing((List<String> k) -> k.get(0))
                .thenComparing(k -> k.get(1))
                .thenComparing(k -> k.get(2))
                .thenComparing(k -> k.get(3)));
        for (DiagnosticRecord r : records) {
            long[] count = counts.computeIfAbsent(
                    List.of(r.packageName(), r.module(), r.code(), r.severity()), k -> new long[2]);
            count[0]++;
            count[1] += r.cascade() ? 1 : 0;
        }
        StringBuilder out = new StringBuilder("package\tmodule\tkey\tseverity\tcount\tcascade\n");
        counts.forEach((k, c) -> out.append(cell(k.get(0)))
                .append('\t')
                .append(cell(k.get(1)))
                .append('\t')
                .append(cell(k.get(2)))
                .append('\t')
                .append(k.get(3))
                .append('\t')
                .append(c[0])
                .append('\t')
                .append(c[1])
                .append('\n'));
        return out.toString();
    }

    /** Counts per key and severity, most frequent first. */
    static String byKey(List<DiagnosticRecord> records) {
        Map<List<String>, List<DiagnosticRecord>> groups =
                records.stream().collect(Collectors.groupingBy(r -> List.of(r.code(), r.severity())));
        List<Map.Entry<List<String>, List<DiagnosticRecord>>> rows = new ArrayList<>(groups.entrySet());
        rows.sort(Comparator.comparingInt((Map.Entry<List<String>, List<DiagnosticRecord>> e) ->
                        -e.getValue().size())
                .thenComparing(e -> e.getKey().get(0))
                .thenComparing(e -> e.getKey().get(1)));
        StringBuilder out = new StringBuilder("key\tseverity\tcount\tcascade\tpackages\tmodules\n");
        for (Map.Entry<List<String>, List<DiagnosticRecord>> row : rows) {
            List<DiagnosticRecord> group = row.getValue();
            out.append(cell(row.getKey().get(0)))
                    .append('\t')
                    .append(row.getKey().get(1))
                    .append('\t')
                    .append(group.size())
                    .append('\t')
                    .append(group.stream().filter(DiagnosticRecord::cascade).count())
                    .append('\t')
                    .append(distinct(group, DiagnosticRecord::packageName))
                    .append('\t')
                    .append(distinct(group, DiagnosticRecord::module))
                    .append('\n');
        }
        return out.toString();
    }

    /** Counts per tool and severity, in tool order. */
    static String byTool(List<DiagnosticRecord> records) {
        Map<List<String>, List<DiagnosticRecord>> groups =
                new TreeMap<>(Comparator.comparing((List<String> k) -> k.get(0)).thenComparing(k -> k.get(1)));
        records.forEach(r -> groups.computeIfAbsent(List.of(r.tool(), r.severity()), k -> new ArrayList<>())
                .add(r));
        StringBuilder out = new StringBuilder("tool\tseverity\tcount\tcascade\tmodules\tfiles\tkeys\n");
        groups.forEach((k, group) -> out.append(cell(k.get(0)))
                .append('\t')
                .append(k.get(1))
                .append('\t')
                .append(group.size())
                .append('\t')
                .append(group.stream().filter(DiagnosticRecord::cascade).count())
                .append('\t')
                .append(distinct(group, DiagnosticRecord::module))
                .append('\t')
                .append(distinct(group, DiagnosticRecord::file))
                .append('\t')
                .append(distinct(group, DiagnosticRecord::code))
                .append('\n'));
        return out.toString();
    }

    /** Counts per pattern rule, in table order, including rules without matches. */
    static String byPattern(List<DiagnosticRecord> records, PatternRules rules) {
        StringBuilder out = new StringBuilder(
                "pattern\tcategory\tname\tcount\terrors\twarnings\tpackages\tcanonical_candidate\tcaveat\n");
        for (PatternRules.Rule rule : rules.rules()) {
            List<DiagnosticRecord> tagged = records.stream()
                    .filter(r -> r.patterns().contains(rule.id()))
                    .toList();
            out.append(cell(rule.id()))
                    .append('\t')
                    .append(cell(rule.category()))
                    .append('\t')
                    .append(cell(rule.name()))
                    .append('\t')
                    .append(tagged.size())
                    .append('\t')
                    .append(tagged.stream().filter(DiagnosticRecord::isError).count())
                    .append('\t')
                    .append(tagged.stream()
                            .filter(r -> DiagnosticRecord.WARNING.equals(r.severity()))
                            .count())
                    .append('\t')
                    .append(distinct(tagged, DiagnosticRecord::packageName))
                    .append('\t')
                    .append(cell(rule.candidate()))
                    .append('\t')
                    .append(cell(rule.caveat()))
                    .append('\n');
        }
        return out.toString();
    }

    private static int distinct(List<DiagnosticRecord> records, Function<DiagnosticRecord, String> value) {
        return records.stream()
                .map(value)
                .collect(Collectors.toCollection(TreeSet::new))
                .size();
    }

    static String json(
            Summary summary,
            Map<String, String> selectors,
            ReportIdentity identity,
            List<ModuleStatus> modules,
            List<DiagnosticRecord> records,
            PatternRules rules) {
        StringWriter out = new StringWriter();
        try {
            writeJson(out, summary, selectors, identity, modules, records, rules);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toString();
    }

    /** Streams the JSON report: millions of records exceed what one String (or its UTF-8 bytes) can hold. */
    static void writeJson(
            Writer writer,
            Summary summary,
            Map<String, String> selectors,
            ReportIdentity identity,
            List<ModuleStatus> modules,
            List<DiagnosticRecord> records,
            PatternRules rules)
            throws IOException {
        StringBuilder out = new StringBuilder(4096);
        out.append("{\n  \"schema\": ").append(string(SCHEMA)).append(",\n  \"selectors\": ");
        object(out, selectors, "");
        out.append(",\n  \"identity\": ");
        object(out, identity.pairs(), ReportIdentity.PREFIX);
        out.append(",\n  \"info\": ");
        object(out, identity.info(), ReportIdentity.INFO_PREFIX);
        out.append(",\n  \"rulesRejected\": [");
        List<String> rejected = rules != null ? rules.rejected() : List.of();
        for (int i = 0; i < rejected.size(); i++) {
            out.append(i == 0 ? "" : ", ").append(string(rejected.get(i)));
        }
        out.append("],\n  \"summary\": {")
                .append("\"modulesReached\": ")
                .append(summary.reached())
                .append(", \"modulesBuilt\": ")
                .append(summary.built())
                .append(", \"modulesFailed\": ")
                .append(summary.failed())
                .append(", \"modulesCascaded\": ")
                .append(summary.cascaded())
                .append(", \"modulesSkipped\": ")
                .append(summary.skipped())
                .append(", \"errors\": ")
                .append(summary.errors())
                .append(", \"cascadeErrors\": ")
                .append(summary.cascadeErrors())
                .append(", \"warnings\": ")
                .append(summary.warnings())
                .append(", \"errorsOutOfScope\": ")
                .append(summary.errorsOutOfScope())
                .append(", \"warningsOutOfScope\": ")
                .append(summary.warningsOutOfScope())
                .append("},\n  \"modules\": [");
        for (int i = 0; i < modules.size(); i++) {
            ModuleStatus m = modules.get(i);
            out.append(i == 0 ? "\n    " : ",\n    ")
                    .append("{\"module\": ")
                    .append(string(m.module()))
                    .append(", \"id\": ")
                    .append(string(m.id()))
                    .append(", \"path\": ")
                    .append(string(m.path()))
                    .append(", \"status\": ")
                    .append(string(m.status()))
                    .append(", \"cascaded\": ")
                    .append(m.cascaded())
                    .append(", \"failedUpstream\": [")
                    .append(m.failedUpstream().stream()
                            .map(DiagnosticsReport::string)
                            .collect(Collectors.joining(", ")))
                    .append("], \"errors\": ")
                    .append(m.errors())
                    .append(", \"warnings\": ")
                    .append(m.warnings())
                    .append('}');
        }
        out.append(modules.isEmpty() ? "],\n" : "\n  ],\n").append("  \"diagnostics\": [");
        writer.append(out);
        for (int i = 0; i < records.size(); i++) {
            DiagnosticRecord r = records.get(i);
            out.setLength(0);
            out.append(i == 0 ? "\n    " : ",\n    ")
                    .append("{\"module\": ")
                    .append(string(r.module()))
                    .append(", \"package\": ")
                    .append(string(r.packageName()))
                    .append(", \"phase\": ")
                    .append(string(r.phase()))
                    .append(", \"tool\": ")
                    .append(string(r.tool()))
                    .append(", \"file\": ")
                    .append(string(r.file()))
                    .append(", \"line\": ")
                    .append(r.line())
                    .append(", \"column\": ")
                    .append(r.column())
                    .append(", \"severity\": ")
                    .append(string(r.severity()))
                    .append(", \"code\": ")
                    .append(string(r.code()))
                    .append(", \"message\": ")
                    .append(string(r.message()))
                    .append(", \"cascade\": ")
                    .append(r.cascade())
                    .append(", \"patterns\": [")
                    .append(r.patterns().stream().map(DiagnosticsReport::string).collect(Collectors.joining(", ")))
                    .append(']');
            if (identity.crashIsolation()) {
                out.append(", \"isolated\": ").append(r.isolated());
            }
            out.append('}');
            writer.append(out);
        }
        writer.write(records.isEmpty() ? "]\n}\n" : "\n  ]\n}\n");
    }

    /** Appends a JSON object of string values, with the prefix removed from its keys. */
    private static void object(StringBuilder out, Map<String, String> values, String prefix) {
        out.append('{');
        int i = 0;
        for (Map.Entry<String, String> value : values.entrySet()) {
            out.append(i++ == 0 ? "" : ", ")
                    .append(string(value.getKey().substring(prefix.length())))
                    .append(": ")
                    .append(string(value.getValue()));
        }
        out.append('}');
    }

    private static String patterns(DiagnosticRecord r) {
        return r.patterns().isEmpty() ? DiagnosticRecord.NONE : cell(String.join(",", r.patterns()));
    }

    private static String number(int value) {
        return value > 0 ? Integer.toString(value) : DiagnosticRecord.NONE;
    }

    /** {@return the value with backslash, tab, CR and LF escaped} */
    static String cell(String value) {
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '\t' -> out.append("\\t");
                case '\r' -> out.append("\\r");
                case '\n' -> out.append("\\n");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    /** {@return the value of a cell {@link #cell} escaped: the escapes undone, an unknown one kept as it is} */
    static String uncell(String cell) {
        StringBuilder out = new StringBuilder(cell.length());
        for (int i = 0; i < cell.length(); i++) {
            char c = cell.charAt(i);
            if (c != '\\' || i + 1 == cell.length()) {
                out.append(c);
                continue;
            }
            char next = cell.charAt(++i);
            switch (next) {
                case '\\' -> out.append('\\');
                case 't' -> out.append('\t');
                case 'r' -> out.append('\r');
                case 'n' -> out.append('\n');
                default -> out.append(c).append(next);
            }
        }
        return out.toString();
    }

    /** {@return a JSON string literal} */
    static String string(String value) {
        StringBuilder out = new StringBuilder(value.length() + 2).append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }
}
