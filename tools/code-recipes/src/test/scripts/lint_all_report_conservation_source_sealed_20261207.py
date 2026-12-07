#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
# Source-bound, research-only transformation. No product mutation/admission.
import hashlib, pathlib, sys
source, output = map(pathlib.Path, sys.argv[1:3])
raw = source.read_bytes()
assert hashlib.sha256(raw).hexdigest() == 'eb801cd776d793d0a66ea4a6f442f88a10693d992369ae5a2145748abbed2941', 'preimage mismatch'
s = raw.decode('utf-8')
def replace(old, new):
    global s
    assert s.count(old) == 1, f'expected unique atom: {old[:80]}'
    s = s.replace(old, new)
replace('import java.nio.file.Files;','import java.nio.file.Files;\nimport java.nio.file.LinkOption;')
replace('    private static final int MAX_REPORT_FILES = 10_000;', '''    private static final int MAX_REPORT_FILES = 10_000;
    private static final int MAX_TSV_ROWS = 200_001;
    private static final int MAX_TSV_LINE = 1 << 20;
    private static final Set<String> SUMMARY_COLUMNS = Set.of(
            "module", "scope", "sources", "matched_sources", "diagnostics", "recorded", "capture");
    private static final Set<String> DIAGNOSTIC_COLUMNS = Set.of(
            "module", "scope", "kind", "code", "file", "line", "column", "message", "detail");
    private static final Set<String> KINDS = Set.of("ERROR", "WARNING", "MANDATORY_WARNING", "NOTE", "OTHER");''')
replace('        return report.hasProblems();','        return directory == null || report.hasProblems();')
replace('        boolean linted;','''        boolean linted;
        boolean invalidReceipt;
        boolean otherToolProblem;
        // Legacy v1 records carry no invocation ID or source/context seal.
        String custody = "MISSING";''')
replace('            return errors > 0 || failed();','''            return errors > 0 || failed() || invalidReceipt || seen > recorded
                    || "NOT_BUILT".equals(input.build()) || otherToolProblem;''')
replace('''                readSummary(directory.resolve(SUMMARY_FILE), module);
                Path diagnostics = directory.resolve(DIAGNOSTICS_FILE);
                if (Files.isRegularFile(diagnostics)) {
                    module.diagnostics = diagnostics;
                    module.linted = true;
                    readDiagnostics(diagnostics, module);
                }
                module.outputs = otherOutputs(input.buildDirectory());''','''                readReceipts(directory, module);
                module.outputs = otherOutputs(input.buildDirectory(), module);''')
replace('''        if (!module.linted) {
            return "NO_LINT_DATA";''','''        if ("NOT_BUILT".equals(module.input.build())) {
            return "NOT_BUILT";
        } else if (module.invalidReceipt) {
            return "INVALID_RECEIPT";
        } else if (module.seen > module.recorded) {
            return "PARTIAL_FILTERED";
        } else if (module.otherToolProblem && module.errors == 0) {
            return "OTHER_TOOL_PROBLEM";
        } else if (!module.linted) {
            return "NO_LINT_DATA";''')
replace('        return "CLEAN";','        return "OBSERVED_CLEAN_UNBOUND";')
start=s.index('    private static void readSummary('); end=s.index('    /** Reads a TSV file:',start)
old=s[start:end]
new='''    /** Validate both original receipts before committing their counts and findings to the report. */
    private static void readReceipts(Path directory, ModuleResult module) {
        Path summary = directory.resolve(SUMMARY_FILE);
        Path diagnostics = directory.resolve(DIAGNOSTICS_FILE);
        boolean hasSummary = Files.exists(summary, LinkOption.NOFOLLOW_LINKS);
        boolean hasDiagnostics = Files.exists(diagnostics, LinkOption.NOFOLLOW_LINKS);
        if (!hasSummary && !hasDiagnostics) {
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
            for (String[] row : summaries.subList(1, summaries.size())) {
                checkedRow(row, sh, module.input.id());
                int s = number(cell(row, sh, "sources"));
                int m = number(cell(row, sh, "matched_sources"));
                int d = number(cell(row, sh, "diagnostics"));
                int r = number(cell(row, sh, "recorded"));
                String capture = cell(row, sh, "capture");
                if (m > s || r > d || !Set.of("javax.tools", "compiler-messages", "not-compiled").contains(capture)) {
                    throw new IllegalArgumentException("invalid summary counters or capture");
                }
                sources = Math.addExact(sources, s);
                matched = Math.addExact(matched, m);
                seen = Math.addExact(seen, d);
                recorded = Math.addExact(recorded, r);
            }
            if (recorded != findings.size() - 1) {
                throw new IllegalArgumentException("record count mismatch");
            }
            List<Row> accepted = new ArrayList<>();
            for (String[] row : findings.subList(1, findings.size())) {
                checkedRow(row, dh, module.input.id());
                String kind = cell(row, dh, "kind");
                if (!KINDS.contains(kind)) {
                    throw new IllegalArgumentException("unknown severity");
                }
                number(cell(row, dh, "line"));
                number(cell(row, dh, "column"));
                accepted.add(new Row(cell(row, dh, "module"), cell(row, dh, "scope"), kind,
                        cell(row, dh, "code"), cell(row, dh, "file"), cell(row, dh, "line"),
                        cell(row, dh, "column"), cell(row, dh, "message"), cell(row, dh, "detail")));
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
        if (fields.size() != rows.get(0).length || fields.containsKey("") || !fields.keySet().containsAll(required)) {
            throw new IllegalArgumentException("invalid receipt header");
        }
        return fields;
    }

    private static void checkedRow(String[] row, Map<String, Integer> fields, String module) {
        if (row.length != fields.size() || !module.equals(cell(row, fields, "module"))
                || !Set.of("main", "test").contains(cell(row, fields, "scope"))) {
            throw new IllegalArgumentException("invalid row identity or width");
        }
    }

'''
s=s[:start]+new+s[end:]
replace('''        if (!Files.isRegularFile(file)) {
            return rows;
        }
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {''','''        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > MAX_SCANNED_BYTES) {
                return rows;
            }
        } catch (IOException e) {
            return rows;
        }
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {''')
replace('''                if (!line.isEmpty() && line.charAt(0) != '#') {
                    rows.add(line.split("\\t", -1));
                }''','''                if (line.length() > MAX_TSV_LINE || rows.size() >= MAX_TSV_ROWS) {
                    throw new IOException("receipt budget exceeded");
                }
                if (!line.isEmpty() && line.charAt(0) != '#') {
                    rows.add(line.split("\\t", -1));
                }''')
replace('''        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }''','''        int parsed = Integer.parseInt(value);
        if (parsed < 0) {
            throw new IllegalArgumentException("negative receipt counter");
        }
        return parsed;''')
replace('''        List<String> outputs = new ArrayList<>();
        testReports(buildDirectory.resolve("surefire-reports"), outputs);
        testReports(buildDirectory.resolve("failsafe-reports"), outputs);''','''        return otherOutputs(buildDirectory, null);
    }

    private static String otherOutputs(Path buildDirectory, ModuleResult module) {
        List<String> outputs = new ArrayList<>();
        boolean testProblem = testReports(buildDirectory.resolve("surefire-reports"), outputs);
        testProblem |= testReports(buildDirectory.resolve("failsafe-reports"), outputs);
        if (module != null) {
            module.otherToolProblem = testProblem;
        }''')
replace('''    private static void testReports(Path directory, List<String> outputs) {
        if (!Files.isDirectory(directory)) {
            return;
        }''','''    private static boolean testReports(Path directory, List<String> outputs) {
        if (!Files.isDirectory(directory)) {
            return false;
        }''')
replace('''            outputs.add(directory.getFileName() + "=unreadable");
            return;''','''            outputs.add(directory.getFileName() + "=unreadable");
            return true;''')
replace('''                + ",failures:" + totals[1] + ",errors:" + totals[2] + ",skipped:" + totals[3]);
    }''','''                + ",failures:" + totals[1] + ",errors:" + totals[2] + ",skipped:" + totals[3]);
        return totals[1] > 0 || totals[2] > 0 || files > MAX_REPORT_FILES;
    }''')
replace('            return errors > 0 || failures > 0;','            return modules.stream().anyMatch(ModuleResult::problem);')
replace('''                    + "\\tdiagnostics\\toutputs\\n");''','''                    + "\\tdiagnostics\\toutputs\\tcustody\\tproblem\\n");''')
replace('''                        .append(m.outputs)
                        .append('\\n');''','''                        .append(m.outputs)
                        .append('\\t')
                        .append(m.custody)
                        .append('\\t')
                        .append(m.problem())
                        .append('\\n');''')
replace('''            head.add("- Totals: " + totalsText() + ".");''','''            head.add("- Totals: " + totalsText() + ".");
            head.add("- Coverage: legacy v1 receipts are unbound to the current invocation; observed counts are not release proof.");''')
replace('No module has error diagnostics or a build failure.','No recorded problem; legacy receipt freshness and complete analyzer coverage are not established.')
output.write_bytes(s.encode('utf-8'))
