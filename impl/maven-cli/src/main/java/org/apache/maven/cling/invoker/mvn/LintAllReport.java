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

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.maven.execution.BuildFailure;
import org.apache.maven.execution.BuildSuccess;
import org.apache.maven.execution.BuildSummary;
import org.apache.maven.execution.ExecutionEvent;
import org.apache.maven.execution.ExecutionListener;
import org.apache.maven.execution.MavenExecutionRequest;
import org.apache.maven.execution.MavenExecutionResult;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.execution.ProjectDependencyGraph;
import org.apache.maven.project.MavenProject;

/**
 * Aggregates the per-module lint-all outputs of one {@code --lint-all} build into
 * {@code target/lint-all/REPORT.tsv} and {@code REPORT.md} of the top-level project, and prints a short
 * console summary at the end of the build.
 * <p>
 * Inputs are the files the compiler plugin writes in lint-all mode under each module's
 * {@code target/lint-all}: {@value #DIAGNOSTICS_FILE} (one row per javac diagnostic; columns
 * {@code module, scope, kind, code, file, line, column, message, detail}) and {@value #SUMMARY_FILE} (one row
 * per compilation; columns {@code module, scope, sources, matched_sources, diagnostics, recorded,
 * capture}). Columns are located by header name, so producers may append columns. Machine-readable outputs of
 * other plugins (Surefire/Failsafe XML, Checkstyle, PMD, CPD, SpotBugs, RAT) are listed with cheap counts;
 * parsing them in full is left to their own consumers.
 * <p>
 * The dependency graph comes from the session, captured through {@link #listener(ExecutionListener)}; it gives
 * each module's reactor upstream modules, so modules whose upstream also failed are flagged as possible cascades.
 */
public final class LintAllReport {

    public static final String DIRECTORY = "lint-all";
    public static final String DIAGNOSTICS_FILE = "javac-diagnostics.tsv";
    public static final String SUMMARY_FILE = "javac-summary.tsv";
    public static final String REPORT_TSV = "REPORT.tsv";
    public static final String REPORT_MD = "REPORT.md";

    static final int MARKDOWN_LINE_CAP = 400;
    static final int CONSOLE_MODULE_CAP = 40;
    static final int EXAMPLES_PER_CODE = 5;
    static final int MARKDOWN_CODE_CAP = 60;
    private static final long MAX_SCANNED_BYTES = 64L << 20;
    private static final int MAX_REPORT_FILES = 10_000;
    private static final int MAX_TSV_ROWS = 200_001;
    private static final int MAX_TSV_LINE = 1 << 20;
    private static final Set<String> SUMMARY_COLUMNS =
            Set.of("module", "scope", "sources", "matched_sources", "diagnostics", "recorded", "capture");
    private static final Set<String> DIAGNOSTIC_COLUMNS =
            Set.of("module", "scope", "kind", "code", "file", "line", "column", "message", "detail");
    private static final Set<String> KINDS = Set.of("ERROR", "WARNING", "MANDATORY_WARNING", "NOTE", "OTHER");

    private final LintAllInvocationReceipts invocationReceipts = new LintAllInvocationReceipts();
    private volatile MavenSession session;

    /**
     * Wraps the given listener so that the session (and its project dependency graph) of the build is kept for the
     * report. Every event is forwarded unchanged.
     */
    public ExecutionListener listener(ExecutionListener delegate) {
        return new SessionCapture(delegate);
    }

    /**
     * Writes the reports and prints the console summary.
     *
     * @return {@code true} when error diagnostics were recorded or a module failed
     */
    public boolean report(
            MavenExecutionRequest request, MavenExecutionResult result, Consumer<String> info, Consumer<String> warn) {
        MavenSession current = session;
        List<ModuleInput> inputs = modules(current, result);
        MavenProject top = current != null ? current.getTopLevelProject() : null;
        if (top == null
                && result.getTopologicallySortedProjects() != null
                && !result.getTopologicallySortedProjects().isEmpty()) {
            top = result.getTopologicallySortedProjects().get(0);
        }
        Path root = top != null && top.getBaseDirectory() != null
                ? top.getBaseDirectory()
                : request.getTopDirectory() != null ? request.getTopDirectory() : Paths.get("");
        List<String> filters = LintAll.activeFilters(request.getUserProperties(), request.getSystemProperties());
        Report report = analyse(inputs, root, filters);
        Path buildDirectory = buildDirectory(top);
        Path directory = buildDirectory != null ? buildDirectory.resolve(DIRECTORY) : null;
        if (directory != null) {
            try {
                // A rejected input directory must not become a report publication alias.
                if (!Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) {
                    requireReportDirectory(directory);
                }
                Files.createDirectories(directory);
                requireReportDirectory(directory);
                Path tsv = directory.resolve(REPORT_TSV);
                Path markdown = directory.resolve(REPORT_MD);
                // Admit both destinations before writing either report.
                requireReportDestination(tsv);
                requireReportDestination(markdown);
                writeReport(tsv, report.tsv());
                writeReport(markdown, report.markdown());
            } catch (IOException e) {
                warn.accept("lint-all: could not write the report to " + directory + ": " + e);
                directory = null;
            }
        }
        report.console(directory).forEach(info);
        if (current != null && buildDirectory != null) {
            invocationReceipts.publish(buildDirectory.resolve(DIRECTORY), filters, info, warn);
        }
        return directory == null || report.hasProblems();
    }

    private static void requireReportDirectory(Path directory) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("lint-all report directory must be a real directory");
        }
    }

    private static void requireReportDestination(Path target) throws IOException {
        if (!Files.notExists(target, LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("lint-all report destination must be a regular non-symlink file: " + target);
        }
    }

    private static void writeReport(Path target, String text) throws IOException {
        Files.writeString(
                target,
                text,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS);
    }

    // ------------------------------------------------------------------------------------------------------------
    // Inputs
    // ------------------------------------------------------------------------------------------------------------

    /** One reactor module, in reactor (topological) order. */
    record ModuleInput(String id, Path buildDirectory, List<String> upstream, String build) {}

    static List<ModuleInput> modules(MavenSession session, MavenExecutionResult result) {
        ProjectDependencyGraph graph = session != null ? session.getProjectDependencyGraph() : null;
        List<MavenProject> projects =
                graph != null ? graph.getSortedProjects() : result.getTopologicallySortedProjects();
        List<ModuleInput> inputs = new ArrayList<>();
        if (projects == null) {
            return inputs;
        }
        for (MavenProject project : projects) {
            List<String> upstream = new ArrayList<>();
            if (graph != null) {
                for (MavenProject p : graph.getUpstreamProjects(project, true)) {
                    upstream.add(id(p));
                }
            }
            inputs.add(new ModuleInput(
                    id(project), buildDirectory(project), upstream, build(result.getBuildSummary(project))));
        }
        return inputs;
    }

    /** Resolve relative build directories against the owning Maven project, never the process directory. */
    static Path buildDirectory(MavenProject project) {
        if (project == null || project.getBuild() == null || project.getBuild().getDirectory() == null) {
            return null;
        }
        Path directory = Paths.get(project.getBuild().getDirectory());
        if (directory.isAbsolute()) {
            return directory;
        }
        Path base = project.getBaseDirectory();
        return base != null ? base.resolve(directory) : null;
    }

    private static String id(MavenProject project) {
        return project.getGroupId() + ":" + project.getArtifactId();
    }

    private static String build(BuildSummary summary) {
        if (summary == null) {
            return "NOT_BUILT";
        } else if (summary instanceof BuildSuccess) {
            return "SUCCESS";
        } else if (summary instanceof BuildFailure) {
            return "FAILURE";
        }
        return summary.getClass().getSimpleName().toUpperCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------------------------------------------------
    // Analysis
    // ------------------------------------------------------------------------------------------------------------

    /** One recorded diagnostic. */
    record Row(
            String module,
            String scope,
            String kind,
            String code,
            String file,
            String line,
            String column,
            String message,
            String detail) {
        boolean error() {
            return "ERROR".equals(kind);
        }

        boolean warning() {
            return "WARNING".equals(kind) || "MANDATORY_WARNING".equals(kind);
        }

        String location() {
            StringBuilder sb = new StringBuilder(file.isEmpty() ? "(no file)" : file);
            if (!line.isEmpty() && !"0".equals(line)) {
                sb.append(':').append(line);
                if (!column.isEmpty() && !"0".equals(column)) {
                    sb.append(':').append(column);
                }
            }
            return sb.toString();
        }
    }

    /** The analysed state of one module. */
    static final class ModuleResult {
        final ModuleInput input;
        final List<Row> rows = new ArrayList<>();
        boolean linted;
        boolean invalidReceipt;
        boolean ambiguousIdentity;
        boolean otherToolProblem;
        // Legacy v1 records carry no invocation ID or source/context seal.
        String custody = "MISSING";
        int compilations;
        int sources;
        int matched;
        int seen;
        int recorded;
        int errors;
        int warnings;
        int other;
        int mainErrors;
        int testErrors;
        String status;
        String outputs = "";
        Path diagnostics;
        final List<String> upstreamWithProblems = new ArrayList<>();

        ModuleResult(ModuleInput input) {
            this.input = input;
        }

        boolean failed() {
            return "FAILURE".equals(input.build());
        }

        boolean problem() {
            return errors > 0
                    || failed()
                    || invalidReceipt
                    || seen > recorded
                    || "NOT_BUILT".equals(input.build())
                    || otherToolProblem;
        }
    }

    static Report analyse(List<ModuleInput> inputs, Path root, List<String> filters) {
        List<ModuleResult> modules = new ArrayList<>();
        Map<String, ModuleResult> firstById = new HashMap<>();
        for (ModuleInput input : inputs) {
            ModuleResult module = new ModuleResult(input);
            if (input.buildDirectory() != null) {
                Path directory = input.buildDirectory().resolve(DIRECTORY);
                readReceipts(directory, module);
                module.outputs = otherOutputs(input.buildDirectory(), module);
            }
            for (Row row : module.rows) {
                if (row.error()) {
                    module.errors++;
                    if ("test".equals(row.scope())) {
                        module.testErrors++;
                    } else {
                        module.mainErrors++;
                    }
                } else if (row.warning()) {
                    module.warnings++;
                } else {
                    module.other++;
                }
            }
            // Legacy compiler receipts identify GA, while Maven's reactor identifies GAV.
            // Do not silently replace a previous module or certify ambiguous attribution.
            ModuleResult first = firstById.putIfAbsent(input.id(), module);
            if (first != null) {
                markAmbiguous(first);
                markAmbiguous(module);
            }
            modules.add(module);
        }
        Set<String> problemIds = new LinkedHashSet<>();
        for (ModuleResult module : modules) {
            module.status = status(module);
            if (module.problem()) {
                problemIds.add(module.input.id());
            }
        }
        for (ModuleResult module : modules) {
            // The V1 upstream coordinate is also GA; conservatively retain any problem.
            for (String upstream : module.input.upstream()) {
                if (problemIds.contains(upstream)) {
                    module.upstreamWithProblems.add(upstream);
                }
            }
        }
        return new Report(modules, root, filters);
    }

    private static void markAmbiguous(ModuleResult module) {
        module.ambiguousIdentity = true;
        module.invalidReceipt = true;
        module.custody = "INVALID";
    }

    private static String status(ModuleResult module) {
        if ("NOT_BUILT".equals(module.input.build())) {
            return "NOT_BUILT";
        } else if (module.invalidReceipt) {
            return "INVALID_RECEIPT";
        } else if (module.seen > module.recorded) {
            return "PARTIAL_FILTERED";
        } else if (module.otherToolProblem && module.errors == 0) {
            return "OTHER_TOOL_PROBLEM";
        } else if (!module.linted) {
            return "NO_LINT_DATA";
        } else if (module.compilations == 0 && module.rows.isEmpty()) {
            // the compiler ran in lint-all mode but compiled nothing: up to date, or no sources
            return "NOT_COMPILED";
        } else if (module.errors > 0) {
            return "ERRORS";
        } else if (module.warnings > 0) {
            return "WARNINGS";
        } else if (module.sources > 0 && module.matched == 0) {
            return "SKIPPED_NO_MATCH";
        } else if (module.sources == 0 && module.rows.isEmpty()) {
            return "NO_SOURCES";
        }
        return "OBSERVED_CLEAN_UNBOUND";
    }

    /** Validate both original receipts before committing their counts and findings to the report. */
    private static void readReceipts(Path directory, ModuleResult module) {
        if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            module.linted = true;
            module.invalidReceipt = true;
            module.custody = "INVALID";
            return;
        }
        Path summary = directory.resolve(SUMMARY_FILE);
        Path diagnostics = directory.resolve(DIAGNOSTICS_FILE);
        boolean hasSummary = Files.exists(summary, LinkOption.NOFOLLOW_LINKS);
        boolean hasDiagnostics = Files.exists(diagnostics, LinkOption.NOFOLLOW_LINKS);
        if (Files.notExists(summary, LinkOption.NOFOLLOW_LINKS)
                && Files.notExists(diagnostics, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        module.linted = true;
        if (hasDiagnostics) {
            module.diagnostics = diagnostics;
        }
        try {
            if (!hasSummary || !hasDiagnostics || Files.isSymbolicLink(directory)) {
                throw new IllegalArgumentException("missing receipt pair or linked directory");
            }
            List<String[]> summaries = readTsv(summary);
            List<String[]> findings = readTsv(diagnostics);
            Map<String, Integer> sh = checkedHeader(summaries, SUMMARY_COLUMNS);
            Map<String, Integer> dh = checkedHeader(findings, DIAGNOSTIC_COLUMNS);
            int sources = 0, matched = 0, seen = 0, recorded = 0;
            // One summary per execution: preserve the producer's separate main/test lanes.
            int[] remainingByScope = new int[2];
            for (String[] row : summaries.subList(1, summaries.size())) {
                checkedRow(row, sh, module.input.id());
                int s = number(cell(row, sh, "sources"));
                int m = number(cell(row, sh, "matched_sources"));
                int d = number(cell(row, sh, "diagnostics"));
                int r = number(cell(row, sh, "recorded"));
                String capture = cell(row, sh, "capture");
                if (m > s
                        || r > d
                        || !Set.of("javax.tools", "compiler-messages", "not-compiled")
                                .contains(capture)) {
                    throw new IllegalArgumentException("invalid summary counters or capture");
                }
                sources = Math.addExact(sources, s);
                matched = Math.addExact(matched, m);
                seen = Math.addExact(seen, d);
                recorded = Math.addExact(recorded, r);
                int scope = "test".equals(cell(row, sh, "scope")) ? 1 : 0;
                remainingByScope[scope] = Math.addExact(remainingByScope[scope], r);
            }
            if (recorded != findings.size() - 1) {
                throw new IllegalArgumentException("record count mismatch");
            }
            List<Row> accepted = new ArrayList<>();
            for (String[] row : findings.subList(1, findings.size())) {
                checkedRow(row, dh, module.input.id());
                int scope = "test".equals(cell(row, dh, "scope")) ? 1 : 0;
                if (remainingByScope[scope] == 0) {
                    throw new IllegalArgumentException("scope record count mismatch");
                }
                remainingByScope[scope]--;
                String kind = cell(row, dh, "kind");
                if (!KINDS.contains(kind)) {
                    throw new IllegalArgumentException("unknown severity");
                }
                number(cell(row, dh, "line"));
                number(cell(row, dh, "column"));
                accepted.add(new Row(
                        cell(row, dh, "module"),
                        cell(row, dh, "scope"),
                        kind,
                        cell(row, dh, "code"),
                        cell(row, dh, "file"),
                        cell(row, dh, "line"),
                        cell(row, dh, "column"),
                        cell(row, dh, "message"),
                        cell(row, dh, "detail")));
            }
            module.compilations = summaries.size() - 1;
            module.sources = sources;
            module.matched = matched;
            module.seen = seen;
            module.recorded = recorded;
            module.rows.addAll(accepted);
            module.custody = "NOT_BUILT".equals(module.input.build()) ? "STALE_OR_UNBOUND" : "UNBOUND_V1";
        } catch (IllegalArgumentException | ArithmeticException e) {
            module.invalidReceipt = true;
            module.custody = "INVALID";
        }
    }

    private static Map<String, Integer> checkedHeader(List<String[]> rows, Set<String> required) {
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("missing or unreadable receipt");
        }
        Map<String, Integer> fields = header(rows.get(0));
        if (fields.size() != rows.get(0).length
                || fields.containsKey("")
                || !fields.keySet().containsAll(required)) {
            throw new IllegalArgumentException("invalid receipt header");
        }
        return fields;
    }

    private static void checkedRow(String[] row, Map<String, Integer> fields, String module) {
        if (row.length != fields.size()
                || !module.equals(cell(row, fields, "module"))
                || !Set.of("main", "test").contains(cell(row, fields, "scope"))) {
            throw new IllegalArgumentException("invalid row identity or width");
        }
    }

    /** Reads a TSV file: comment lines start with {@code #}; the first other line is the header. */
    static List<String[]> readTsv(Path file) {
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > MAX_SCANNED_BYTES) {
                return new ArrayList<>();
            }
            return readBoundedTsv(
                    Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS),
                    MAX_SCANNED_BYTES,
                    MAX_TSV_LINE,
                    MAX_TSV_ROWS);
        } catch (IOException | RuntimeException e) {
            // Invalid or unreadable evidence cannot publish a partial set of rows.
            return new ArrayList<>();
        }
    }

    /** Bound bytes before decoding, and characters before adding them to a line. Owns the input stream. */
    static List<String[]> readBoundedTsv(InputStream input, long maxBytes, int maxLine, int maxRows)
            throws IOException {
        List<String[]> rows = new ArrayList<>();
        try (InputStreamReader reader =
                new InputStreamReader(new BoundedReceiptInput(input, maxBytes), StandardCharsets.UTF_8.newDecoder())) {
            char[] chunk = new char[8192];
            StringBuilder line = new StringBuilder();
            boolean previousCr = false;
            int length;
            while ((length = reader.read(chunk)) != -1) {
                for (int i = 0; i < length; i++) {
                    char ch = chunk[i];
                    if (previousCr && ch == '\n') {
                        previousCr = false;
                        continue;
                    }
                    previousCr = ch == '\r';
                    if (previousCr || ch == '\n') {
                        addTsvLine(rows, line, maxRows);
                        line.setLength(0);
                    } else {
                        if (line.length() >= maxLine) {
                            throw new IOException("receipt line budget exceeded");
                        }
                        line.append(ch);
                    }
                }
            }
            if (!line.isEmpty()) {
                addTsvLine(rows, line, maxRows);
            }
        }
        return rows;
    }

    private static void addTsvLine(List<String[]> rows, StringBuilder line, int maxRows) throws IOException {
        if (rows.size() >= maxRows) {
            throw new IOException("receipt row budget exceeded");
        }
        if (!line.isEmpty() && line.charAt(0) != '#') {
            rows.add(line.toString().split("\t", -1));
        }
    }

    /** Read at most one extra byte to distinguish exact-limit EOF from excess input. */
    private static final class BoundedReceiptInput extends FilterInputStream {
        private long remaining;

        BoundedReceiptInput(InputStream input, long limit) {
            super(input);
            remaining = limit;
        }

        @Override
        public int read() throws IOException {
            int value = in.read();
            if (value != -1) {
                admit(1);
            }
            return value;
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
            java.util.Objects.checkFromIndexSize(offset, length, bytes.length);
            if (length == 0) {
                return 0;
            }
            int count = in.read(bytes, offset, remaining >= length ? length : (int) remaining + 1);
            if (count > 0) {
                admit(count);
            }
            return count;
        }

        private void admit(int count) throws IOException {
            if (count > remaining) {
                throw new IOException("receipt byte budget exceeded");
            }
            remaining -= count;
        }
    }

    private static Map<String, Integer> header(String[] header) {
        Map<String, Integer> index = new HashMap<>();
        for (int i = 0; i < header.length; i++) {
            index.put(header[i].trim(), i);
        }
        return index;
    }

    private static String cell(String[] row, Map<String, Integer> header, String name) {
        Integer i = header.get(name);
        return i != null && i < row.length ? row[i] : "";
    }

    private static int number(String value) {
        int parsed = Integer.parseInt(value);
        if (parsed < 0) {
            throw new IllegalArgumentException("negative receipt counter");
        }
        return parsed;
    }

    // ------------------------------------------------------------------------------------------------------------
    // Outputs of other plugins: listed with cheap counts only
    // ------------------------------------------------------------------------------------------------------------

    private static final List<String> TEST_COUNTERS = List.of("tests", "failures", "errors", "skipped");
    private static final Pattern RAT_UNKNOWN = Pattern.compile("(?m)^\\s*(\\d+) Unknown Licenses");
    private static final Pattern RAT_UNAPPROVED = Pattern.compile("(?m)^\\s*Unapproved:\\s*(\\d+)");

    static String otherOutputs(Path buildDirectory) {
        return otherOutputs(buildDirectory, null);
    }

    private static String otherOutputs(Path buildDirectory, ModuleResult module) {
        List<String> outputs = new ArrayList<>();
        boolean testProblem = testReports(buildDirectory.resolve("surefire-reports"), outputs);
        testProblem |= testReports(buildDirectory.resolve("failsafe-reports"), outputs);
        if (module != null) {
            module.otherToolProblem = testProblem;
        }
        count(buildDirectory.resolve("checkstyle-result.xml"), "<error ", "errors", outputs);
        count(buildDirectory.resolve("pmd.xml"), "<violation", "violations", outputs);
        count(buildDirectory.resolve("cpd.xml"), "<duplication ", "duplications", outputs);
        count(buildDirectory.resolve("spotbugsXml.xml"), "<BugInstance", "bugs", outputs);
        Path rat = buildDirectory.resolve("rat.txt");
        if (Files.isRegularFile(rat)) {
            String text = head(rat, MAX_SCANNED_BYTES);
            Matcher m = RAT_UNAPPROVED.matcher(text);
            Matcher u = RAT_UNKNOWN.matcher(text);
            outputs.add("rat.txt="
                    + (m.find() ? "unapproved:" + m.group(1) : u.find() ? "unknown:" + u.group(1) : "present"));
        }
        return String.join(";", outputs);
    }

    private static boolean testReports(Path directory, List<String> outputs) {
        if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            outputs.add(directory.getFileName() + "=unreadable");
            return true;
        }
        long[] totals = new long[4];
        int files = 0;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, "TEST-*.xml")) {
            XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
            factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
            factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
            for (Path file : stream) {
                if (++files > MAX_REPORT_FILES) {
                    break;
                }
                addTestSuiteCounts(factory, file, totals);
            }
        } catch (IOException | RuntimeException e) {
            outputs.add(directory.getFileName() + "=unreadable");
            return true;
        }
        outputs.add(directory.getFileName() + "=" + Math.min(files, MAX_REPORT_FILES) + " files,tests:" + totals[0]
                + ",failures:" + totals[1] + ",errors:" + totals[2] + ",skipped:" + totals[3]);
        return totals[1] > 0 || totals[2] > 0 || files > MAX_REPORT_FILES;
    }

    /** Read only the original bounded suite header; this is not a full report validation. */
    private static void addTestSuiteCounts(XMLInputFactory factory, Path file, long[] totals) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("test report is not a regular file");
        }
        try (InputStream input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            XMLStreamReader reader = factory.createXMLStreamReader(new ByteArrayInputStream(input.readNBytes(8192)));
            try {
                while (reader.hasNext()) {
                    int event = reader.next();
                    if (event == XMLStreamConstants.DTD) {
                        throw new IOException("test report DTD refused");
                    }
                    if (event == XMLStreamConstants.START_ELEMENT) {
                        if (!"testsuite".equals(reader.getLocalName())) {
                            throw new IOException("unexpected test report root");
                        }
                        long[] counts = new long[TEST_COUNTERS.size()];
                        for (int i = 0; i < counts.length; i++) {
                            String counter = TEST_COUNTERS.get(i);
                            String value = reader.getAttributeValue(null, counter);
                            counts[i] = testCounter(value, "skipped".equals(counter));
                        }
                        // Subtraction avoids overflow even at the largest admitted counter.
                        if (counts[1] > counts[0]
                                || counts[2] > counts[0] - counts[1]
                                || counts[3] > counts[0] - counts[1] - counts[2]) {
                            throw new IOException("inconsistent test report counters");
                        }
                        for (int i = 0; i < counts.length; i++) {
                            totals[i] = Math.addExact(totals[i], counts[i]);
                        }
                        return;
                    }
                }
                throw new IOException("missing test report root");
            } finally {
                reader.close();
            }
        } catch (XMLStreamException invalid) {
            throw new IOException("invalid test report header", invalid);
        }
    }

    private static long testCounter(String value, boolean optional) throws IOException {
        if (value == null && optional) {
            return 0;
        }
        if (value == null || value.isEmpty() || !value.chars().allMatch(c -> c >= '0' && c <= '9')) {
            throw new IOException("invalid test report counter");
        }
        return Long.parseLong(value);
    }

    private static void count(Path file, String token, String label, List<String> outputs) {
        if (!Files.isRegularFile(file)) {
            return;
        }
        String text = head(file, MAX_SCANNED_BYTES);
        int count = 0;
        for (int i = text.indexOf(token); i >= 0; i = text.indexOf(token, i + token.length())) {
            count++;
        }
        outputs.add(file.getFileName() + "=" + label + ":" + count);
    }

    private static String head(Path file, long limit) {
        try (InputStream in = Files.newInputStream(file)) {
            return new String(in.readNBytes((int) Math.min(limit, Integer.MAX_VALUE - 8)), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // Rendering
    // ------------------------------------------------------------------------------------------------------------

    static final class Report {
        final List<ModuleResult> modules;
        final Path root;
        final List<String> filters;
        final long errors;
        final long warnings;
        final long other;
        final long notRecorded;
        final int failures;
        final int withErrors;

        Report(List<ModuleResult> modules, Path root, List<String> filters) {
            this.modules = modules;
            this.root = root;
            this.filters = filters;
            this.errors = modules.stream().mapToLong(m -> m.errors).sum();
            this.warnings = modules.stream().mapToLong(m -> m.warnings).sum();
            this.other = modules.stream().mapToLong(m -> m.other).sum();
            this.notRecorded = modules.stream()
                    .mapToLong(m -> Math.max(0, m.seen - m.recorded))
                    .sum();
            this.failures = (int) modules.stream().filter(ModuleResult::failed).count();
            this.withErrors = (int) modules.stream().filter(m -> m.errors > 0).count();
        }

        boolean hasProblems() {
            return modules.stream().anyMatch(ModuleResult::problem);
        }

        String filterText() {
            return filters.isEmpty() ? "none (full report)" : String.join("; ", filters);
        }

        /** Problem modules ordered roots first, then possible cascades, each in reactor order. */
        List<ModuleResult> fixOrder() {
            List<ModuleResult> order = new ArrayList<>();
            modules.stream()
                    .filter(m -> m.problem() && m.upstreamWithProblems.isEmpty())
                    .forEach(order::add);
            modules.stream()
                    .filter(m -> m.problem() && !m.upstreamWithProblems.isEmpty())
                    .forEach(order::add);
            return order;
        }

        String relative(Path path) {
            if (path == null) {
                return "";
            }
            try {
                Path absolute = path.toAbsolutePath().normalize();
                Path base = root.toAbsolutePath().normalize();
                return absolute.startsWith(base)
                        ? base.relativize(absolute).toString().replace('\\', '/')
                        : absolute.toString().replace('\\', '/');
            } catch (RuntimeException e) {
                return path.toString();
            }
        }

        String totalsText() {
            return errors + " errors, " + warnings + " warnings, " + other + " other diagnostics in " + modules.size()
                    + " modules (" + withErrors + " with errors, " + failures + " build failures)";
        }

        String tsv() {
            StringBuilder sb = new StringBuilder();
            sb.append("# lint-all report v1\n");
            sb.append("# filters\t").append(filterText()).append('\n');
            sb.append("# totals\tmodules=")
                    .append(modules.size())
                    .append("\twith_errors=")
                    .append(withErrors)
                    .append("\terrors=")
                    .append(errors)
                    .append("\twarnings=")
                    .append(warnings)
                    .append("\tother=")
                    .append(other)
                    .append("\tnot_recorded=")
                    .append(notRecorded)
                    .append("\tbuild_failures=")
                    .append(failures)
                    .append('\n');
            sb.append("module\tstatus\tbuild\terrors\twarnings\tother\tmain_errors\ttest_errors\tupstream_with_errors"
                    + "\tdiagnostics\toutputs\tcustody\tproblem\n");
            for (ModuleResult m : modules) {
                sb.append(m.input.id())
                        .append('\t')
                        .append(m.status)
                        .append('\t')
                        .append(m.input.build())
                        .append('\t')
                        .append(m.errors)
                        .append('\t')
                        .append(m.warnings)
                        .append('\t')
                        .append(m.other)
                        .append('\t')
                        .append(m.mainErrors)
                        .append('\t')
                        .append(m.testErrors)
                        .append('\t')
                        .append(String.join(",", m.upstreamWithProblems))
                        .append('\t')
                        .append(relative(m.diagnostics))
                        .append('\t')
                        .append(m.outputs)
                        .append('\t')
                        .append(m.custody)
                        .append('\t')
                        .append(m.problem())
                        .append('\n');
            }
            return sb.toString();
        }

        String markdown() {
            List<String> head = new ArrayList<>();
            head.add("# lint-all report");
            head.add("");
            head.add(
                    filters.isEmpty()
                            ? "- Filters: none (full report)"
                            : "- Filters: " + filterText()
                                    + " (partial report: only matching diagnostics were recorded)");
            head.add("- Totals: " + totalsText() + ".");
            head.add(
                    "- Coverage: legacy v1 receipts are unbound to the current invocation; observed counts are not release proof.");
            if (notRecorded > 0) {
                head.add("- Not recorded because of the filters: " + notRecorded + " diagnostics.");
            }
            head.add("- Machine-readable: `REPORT.tsv` next to this file; per module `target/" + DIRECTORY + "/"
                    + DIAGNOSTICS_FILE + "`.");

            List<String> body = new ArrayList<>();
            List<ModuleResult> order = fixOrder();
            body.add("");
            body.add("## Fix order (roots first)");
            body.add("");
            if (order.isEmpty()) {
                body.add(
                        "No recorded problem; legacy receipt freshness and complete analyzer coverage are not established.");
            }
            int n = 0;
            for (ModuleResult m : order) {
                StringBuilder sb = new StringBuilder();
                sb.append(++n).append(". `").append(m.input.id()).append("` (").append(m.status);
                if (m.failed()) {
                    sb.append(", build FAILURE");
                }
                sb.append("): ")
                        .append(m.errors)
                        .append(" errors, ")
                        .append(m.warnings)
                        .append(" warnings");
                if (m.errors == 0 && m.failed()) {
                    sb.append("; the build failed without compiler diagnostics, see the Maven error summary");
                }
                if (m.ambiguousIdentity) {
                    sb.append("; ambiguous groupId:artifactId in legacy v1 receipts");
                }
                if (!m.upstreamWithProblems.isEmpty()) {
                    sb.append("; possible cascade: upstream ");
                    sb.append(String.join(
                            ", ",
                            m.upstreamWithProblems.stream()
                                    .map(u -> "`" + u + "`")
                                    .toList()));
                    sb.append(" also failed, fix it first");
                }
                body.add(sb.toString());
            }
            codes(body, "Errors by diagnostic code", order, Row::error);
            codes(body, "Warnings by diagnostic code", modules, Row::warning);

            List<String> rest = new ArrayList<>();
            for (ModuleResult m : modules) {
                if (!m.problem()) {
                    rest.add("- `" + m.input.id() + "`: " + m.status + " (" + m.warnings + " warnings, build "
                            + m.input.build() + ")");
                }
            }
            if (!rest.isEmpty()) {
                body.add("");
                body.add("## Other modules");
                body.add("");
                body.addAll(rest);
            }
            List<String> outputs = new ArrayList<>();
            for (ModuleResult m : modules) {
                if (!m.outputs.isEmpty()) {
                    outputs.add("- `" + m.input.id() + "`: " + m.outputs.replace(";", "; "));
                }
            }
            if (!outputs.isEmpty()) {
                body.add("");
                body.add("## Other tool outputs (counts only)");
                body.add("");
                body.addAll(outputs);
            }

            List<String> lines = new ArrayList<>(head);
            int room = MARKDOWN_LINE_CAP - head.size();
            if (body.size() > room) {
                int omitted = body.size() - (room - 2);
                lines.addAll(body.subList(0, room - 2));
                lines.add("");
                lines.add("_" + omitted + " more lines omitted to keep this file short; the totals above are complete,"
                        + " see REPORT.tsv and the per-module diagnostics files._");
            } else {
                lines.addAll(body);
            }
            return String.join("\n", lines) + "\n";
        }

        private void codes(List<String> body, String title, List<ModuleResult> scope, Predicate<Row> kind) {
            Map<String, List<Row>> byCode = new LinkedHashMap<>();
            for (ModuleResult m : scope) {
                for (Row row : m.rows) {
                    if (kind.test(row)) {
                        byCode.computeIfAbsent(row.code().isEmpty() ? "(no code)" : row.code(), k -> new ArrayList<>())
                                .add(row);
                    }
                }
            }
            if (byCode.isEmpty()) {
                return;
            }
            body.add("");
            body.add("## " + title);
            List<Map.Entry<String, List<Row>>> entries = new ArrayList<>(byCode.entrySet());
            entries.sort(Comparator.<Map.Entry<String, List<Row>>>comparingInt(
                            e -> -e.getValue().size())
                    .thenComparing(Map.Entry::getKey));
            int shown = 0;
            for (Map.Entry<String, List<Row>> e : entries) {
                if (++shown > MARKDOWN_CODE_CAP) {
                    body.add("");
                    body.add("_" + (entries.size() - MARKDOWN_CODE_CAP) + " more codes, see REPORT.tsv._");
                    break;
                }
                List<Row> rows = e.getValue();
                body.add("");
                body.add("### `" + e.getKey() + "` x" + rows.size());
                for (Row row : rows.subList(0, Math.min(EXAMPLES_PER_CODE, rows.size()))) {
                    String detail = row.detail().isEmpty() ? "" : " (" + row.detail() + ")";
                    body.add("- `" + row.location() + "` " + row.message() + detail);
                }
                if (rows.size() > EXAMPLES_PER_CODE) {
                    body.add("- ... and " + (rows.size() - EXAMPLES_PER_CODE) + " more");
                }
            }
        }

        List<String> console(Path directory) {
            List<String> lines = new ArrayList<>();
            lines.add("------------------------------------------------------------------------");
            lines.add("lint-all: " + totalsText() + "; filters: " + filterText());
            int shown = 0;
            List<ModuleResult> order = fixOrder();
            for (ModuleResult m : order) {
                if (++shown > CONSOLE_MODULE_CAP) {
                    lines.add("lint-all:   ... and " + (order.size() - CONSOLE_MODULE_CAP) + " more modules");
                    break;
                }
                StringBuilder sb = new StringBuilder("lint-all:   ");
                sb.append(m.input.id())
                        .append(" ")
                        .append(m.status)
                        .append(" errors=")
                        .append(m.errors)
                        .append(" warnings=")
                        .append(m.warnings);
                if (m.failed()) {
                    sb.append(" build=FAILURE");
                }
                if (m.ambiguousIdentity) {
                    sb.append(" (ambiguous legacy v1 module identity)");
                }
                if (!m.upstreamWithProblems.isEmpty()) {
                    sb.append(" (possible cascade; fix upstream first: ")
                            .append(String.join(", ", m.upstreamWithProblems))
                            .append(")");
                }
                lines.add(sb.toString());
            }
            Set<String> statuses = new LinkedHashSet<>();
            modules.stream().filter(m -> !m.problem()).forEach(m -> statuses.add(m.status));
            for (String status : statuses) {
                long count = modules.stream()
                        .filter(m -> !m.problem() && status.equals(m.status))
                        .count();
                lines.add("lint-all:   " + count + " module(s) " + status);
            }
            if (directory != null) {
                lines.add("lint-all: report: " + directory.resolve(REPORT_MD) + " (machine-readable: " + REPORT_TSV
                        + ")");
            }
            lines.add("------------------------------------------------------------------------");
            return lines;
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // Session capture
    // ------------------------------------------------------------------------------------------------------------

    private final class SessionCapture implements ExecutionListener {
        private final ExecutionListener delegate;

        SessionCapture(ExecutionListener delegate) {
            this.delegate = delegate;
        }

        private void keep(ExecutionEvent event) {
            if (event != null && event.getSession() != null) {
                session = event.getSession();
            }
        }

        @Override
        public void projectDiscoveryStarted(ExecutionEvent event) {
            delegate.projectDiscoveryStarted(event);
        }

        @Override
        public void sessionStarted(ExecutionEvent event) {
            keep(event);
            invocationReceipts.attach(event.getSession());
            delegate.sessionStarted(event);
        }

        @Override
        public void sessionEnded(ExecutionEvent event) {
            keep(event);
            invocationReceipts.detach(event.getSession());
            delegate.sessionEnded(event);
        }

        @Override
        public void projectSkipped(ExecutionEvent event) {
            delegate.projectSkipped(event);
        }

        @Override
        public void projectStarted(ExecutionEvent event) {
            delegate.projectStarted(event);
        }

        @Override
        public void projectSucceeded(ExecutionEvent event) {
            delegate.projectSucceeded(event);
        }

        @Override
        public void projectFailed(ExecutionEvent event) {
            delegate.projectFailed(event);
        }

        @Override
        public void mojoSkipped(ExecutionEvent event) {
            delegate.mojoSkipped(event);
        }

        @Override
        public void mojoStarted(ExecutionEvent event) {
            invocationReceipts.started(event);
            delegate.mojoStarted(event);
        }

        @Override
        public void mojoSucceeded(ExecutionEvent event) {
            invocationReceipts.ended(event);
            delegate.mojoSucceeded(event);
        }

        @Override
        public void mojoFailed(ExecutionEvent event) {
            invocationReceipts.ended(event);
            delegate.mojoFailed(event);
        }

        @Override
        public void forkStarted(ExecutionEvent event) {
            delegate.forkStarted(event);
        }

        @Override
        public void forkSucceeded(ExecutionEvent event) {
            delegate.forkSucceeded(event);
        }

        @Override
        public void forkFailed(ExecutionEvent event) {
            delegate.forkFailed(event);
        }

        @Override
        public void forkedProjectStarted(ExecutionEvent event) {
            delegate.forkedProjectStarted(event);
        }

        @Override
        public void forkedProjectSucceeded(ExecutionEvent event) {
            delegate.forkedProjectSucceeded(event);
        }

        @Override
        public void forkedProjectFailed(ExecutionEvent event) {
            delegate.forkedProjectFailed(event);
        }
    }
}
