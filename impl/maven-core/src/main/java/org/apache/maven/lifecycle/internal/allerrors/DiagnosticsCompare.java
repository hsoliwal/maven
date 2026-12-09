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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Compares two all-errors reports ({@code DIAGNOSTICS.tsv}, or the smaller {@code COUNTS.tsv}) module by module, and
 * refuses a mixed comparison:
 *
 * <pre>java -cp maven-core.jar org.apache.maven.lifecycle.internal.allerrors.DiagnosticsCompare A B</pre>
 *
 * <p>It refuses when a report has no {@link ReportIdentity} (written before it existed), when a commit is not known
 * ({@code unknown} or {@code NON_CANONICAL}), when a distribution is not known by its content ({@code identity.distId}
 * {@code unknown} or {@code MODIFIED}, {@link DistId}), when any identity value of the two reports differs, or when
 * their checkout-root normalisation ({@code identity.checkoutRoot}) differs. The informational {@code info.*} pairs
 * never refuse: two copies of one distribution under different directory names compare. Otherwise it prints the
 * shared identity ({@code # maven-all-errors/2 compare: ...}), a {@code # note:} line per selector that differs, one
 * when the checkout directories differ ({@code info.checkoutPath}), one per module with a {@code compiler.crash}
 * record (its counts are partial) and one per module with a {@code source.order} record (its plugin passed the sources
 * to javac in an order that follows the checkout directory, {@link SourceOrder}); both read from
 * {@code DIAGNOSTICS.tsv} only. Then the column header {@value #COLUMNS}, one
 * row per module (those of A in report order, then those only in B) and a {@value #TOTAL} row. Deltas are B minus A;
 * a root is an error record not marked cascade. Error messages and refusals go to standard error.
 *
 * <p>Exit status: {@value #SAME} same counts, {@value #DIFFERENT} counts differ, {@value #REFUSED} refused,
 * {@value #FAILED} usage, read or format error.
 */
public final class DiagnosticsCompare {
    static final int SAME = 0;
    static final int DIFFERENT = 1;
    static final int REFUSED = 2;
    static final int FAILED = 3;
    static final String COLUMNS = "module\troots_a\troots_b\troots_delta\tcascades_a\tcascades_b\tcascades_delta"
            + "\twarnings_a\twarnings_b\twarnings_delta";
    static final String TOTAL = "(total)";
    private static final int RECORD_COLUMNS = DiagnosticsReport.HEADER.split("\t").length;
    private static final int COUNT_COLUMNS = DiagnosticsReport.COUNTS_HEADER.split("\t").length;

    /**
     * One report.
     *
     * @param pairs the {@code key=value} pairs of line 1: selectors, identity and info
     * @param counts per module: error roots, error cascades, warnings
     * @param crashed the modules with a {@code compiler.crash} record (none read from {@code COUNTS.tsv})
     * @param unsorted the modules with a {@code source.order} record (none read from {@code COUNTS.tsv})
     */
    record Report(Map<String, String> pairs, Map<String, long[]> counts, Set<String> crashed, Set<String> unsorted) {
        static Report read(Path file) throws IOException {
            try (BufferedReader in = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                String first = in.readLine();
                if (first == null || !first.startsWith(DiagnosticsReport.SELECTOR_PREFIX)) {
                    throw new IOException(file + ": line 1 is not a " + DiagnosticsReport.SCHEMA + " selector line");
                }
                String header = in.readLine();
                boolean records = DiagnosticsReport.HEADER.equals(header);
                if (!records && !DiagnosticsReport.COUNTS_HEADER.equals(header)) {
                    throw new IOException(file + ": line 2 is neither the DIAGNOSTICS.tsv nor the COUNTS.tsv header");
                }
                Map<String, long[]> counts = new LinkedHashMap<>();
                Set<String> crashed = new LinkedHashSet<>();
                Set<String> unsorted = new LinkedHashSet<>();
                int number = 2;
                for (String line = in.readLine(); line != null; line = in.readLine()) {
                    number++;
                    String[] cells = line.split("\t", -1);
                    if (cells.length != (records ? RECORD_COLUMNS : COUNT_COLUMNS)) {
                        throw new IOException(file + ":" + number + ": " + cells.length + " columns");
                    }
                    long[] count = counts.computeIfAbsent(cells[0], k -> new long[3]);
                    if (records) {
                        add(count, cells[7], cells[10], file, number);
                        if (CompilerCrash.CODE.equals(cells[8])) {
                            crashed.add(cells[0]);
                        } else if (SourceOrder.CODE.equals(cells[8])) {
                            unsorted.add(cells[0]);
                        }
                    } else {
                        addCounts(count, cells, file, number);
                    }
                }
                return new Report(DiagnosticsCompare.pairs(first), counts, crashed, unsorted);
            }
        }

        private static void add(long[] count, String severity, String cascade, Path file, int number)
                throws IOException {
            if (!"true".equals(cascade) && !"false".equals(cascade)) {
                throw new IOException(file + ":" + number + ": cascade is '" + cascade + "'");
            }
            if (DiagnosticRecord.ERROR.equals(severity)) {
                count[Boolean.parseBoolean(cascade) ? 1 : 0]++;
            } else if (DiagnosticRecord.WARNING.equals(severity)) {
                count[2]++;
            }
        }

        private static void addCounts(long[] count, String[] cells, Path file, int number) throws IOException {
            try {
                for (int i = 0; i < 3; i++) {
                    count[i] += Long.parseLong(cells[i + 2]);
                }
            } catch (NumberFormatException e) {
                throw new IOException(file + ":" + number + ": not a count: " + e.getMessage(), e);
            }
        }
    }

    private DiagnosticsCompare() {}

    /**
     * Compares two reports.
     *
     * @param args the two report files, A and B
     */
    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    /** {@return the exit status} after printing the comparison to {@code out} or the reason to {@code err} */
    static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length != 2) {
            err.println("usage: DiagnosticsCompare <A/DIAGNOSTICS.tsv|COUNTS.tsv> <B/DIAGNOSTICS.tsv|COUNTS.tsv>");
            return FAILED;
        }
        Report a;
        Report b;
        try {
            a = Report.read(Paths.get(args[0]));
            b = Report.read(Paths.get(args[1]));
        } catch (IOException | InvalidPathException e) {
            err.println("error: " + e.getMessage());
            return FAILED;
        }
        List<String> refusals = refusals(a.pairs(), b.pairs());
        if (!refusals.isEmpty()) {
            refusals.forEach(r -> err.println("refused: " + r));
            return REFUSED;
        }
        StringBuilder table = new StringBuilder();
        boolean same = compare(a, b, table);
        out.print(table);
        out.flush();
        return same ? SAME : DIFFERENT;
    }

    /** {@return the {@code key=value} pairs of a selector line; a part without {@code =} gets an empty value} */
    static Map<String, String> pairs(String selectorLine) {
        Map<String, String> pairs = new LinkedHashMap<>();
        String body = selectorLine.substring(DiagnosticsReport.SELECTOR_PREFIX.length());
        for (String part : body.split("; ", -1)) {
            int equals = part.indexOf('=');
            if (equals >= 0) {
                pairs.put(part.substring(0, equals), part.substring(equals + 1));
            } else if (!part.isEmpty()) {
                pairs.put(part, "");
            }
        }
        return pairs;
    }

    /** {@return why two reports must not be compared, empty when they may} */
    static List<String> refusals(Map<String, String> a, Map<String, String> b) {
        List<String> refusals = new ArrayList<>();
        Map<String, String> identityA = identity(a);
        Map<String, String> identityB = identity(b);
        if (identityA.isEmpty() || identityB.isEmpty()) {
            refusals.add((identityA.isEmpty() ? identityB.isEmpty() ? "A and B have" : "A has" : "B has")
                    + " no identity.* pairs in line 1 (written before the report identity existed)");
            return refusals;
        }
        commit("A", identityA, refusals);
        commit("B", identityB, refusals);
        dist("A", identityA, refusals);
        dist("B", identityB, refusals);
        Set<String> keys = new LinkedHashSet<>(identityA.keySet());
        keys.addAll(identityB.keySet());
        for (String key : keys) {
            String valueA = identityA.get(key);
            String valueB = identityB.get(key);
            if (!Objects.equals(valueA, valueB)) {
                refusals.add((ReportIdentity.CHECKOUT_ROOT.equals(key)
                                ? "checkout-root normalisation differs: "
                                : "dist identity differs: ")
                        + key + " A=" + valueA + " B=" + valueB);
            }
        }
        return refusals;
    }

    private static void commit(String side, Map<String, String> identity, List<String> refusals) {
        String commit = identity.get(ReportIdentity.COMMIT);
        if (commit == null || ReportIdentity.UNKNOWN.equals(commit) || ReportIdentity.NON_CANONICAL.equals(commit)) {
            refusals.add(side + " names no commit (" + ReportIdentity.COMMIT + '=' + commit + ')');
        }
    }

    /** Refuses a report whose distribution is not known by its content ({@link DistId}). */
    private static void dist(String side, Map<String, String> identity, List<String> refusals) {
        String dist = identity.get(ReportIdentity.DIST_ID);
        if (dist == null || ReportIdentity.UNKNOWN.equals(dist) || DistId.MODIFIED.equals(dist)) {
            refusals.add(side + " names no distribution content (" + ReportIdentity.DIST_ID + '=' + dist
                    + (DistId.MODIFIED.equals(dist) ? ": its jars differ from its " + DistId.FILE : "") + ')');
        }
    }

    private static Map<String, String> identity(Map<String, String> pairs) {
        Map<String, String> identity = new LinkedHashMap<>();
        pairs.forEach((key, value) -> {
            if (key.startsWith(ReportIdentity.PREFIX)) {
                identity.put(key, value);
            }
        });
        return identity;
    }

    /** Appends the comparison of two reports that may be compared; {@return whether every count is the same} */
    static boolean compare(Report a, Report b, StringBuilder out) {
        out.append("# ")
                .append(DiagnosticsReport.SCHEMA)
                .append(" compare: ")
                .append(identity(a.pairs()).entrySet().stream()
                        .map(e -> e.getKey() + '=' + e.getValue())
                        .collect(Collectors.joining("; ")))
                .append('\n');
        Set<String> selectors = new LinkedHashSet<>(a.pairs().keySet());
        selectors.addAll(b.pairs().keySet());
        selectors.stream()
                .filter(key -> !key.startsWith(ReportIdentity.PREFIX) && !key.startsWith(ReportIdentity.INFO_PREFIX))
                .filter(key -> !Objects.equals(a.pairs().get(key), b.pairs().get(key)))
                .forEach(key -> out.append("# note: selector differs: ")
                        .append(key)
                        .append(" A=")
                        .append(a.pairs().get(key))
                        .append(" B=")
                        .append(b.pairs().get(key))
                        .append('\n'));
        Set<String> modules = new LinkedHashSet<>(a.counts().keySet());
        modules.addAll(b.counts().keySet());
        notes(a, b, modules, out);
        out.append(COLUMNS).append('\n');
        long[] totalA = new long[3];
        long[] totalB = new long[3];
        boolean same = true;
        for (String module : modules) {
            long[] countA = a.counts().getOrDefault(module, new long[3]);
            long[] countB = b.counts().getOrDefault(module, new long[3]);
            same &= row(out, module, countA, countB);
            for (int i = 0; i < 3; i++) {
                totalA[i] += countA[i];
                totalB[i] += countB[i];
            }
        }
        row(out, TOTAL, totalA, totalB);
        return same;
    }

    /**
     * Appends a note when the checkout directories differ, one per module with a {@code compiler.crash} record (javac
     * stopped: its counts are partial) and one per module with a {@code source.order} record (its sources reached
     * javac in an order that follows the checkout directory: with a crash, its counts can differ between directories).
     */
    private static void notes(Report a, Report b, Set<String> modules, StringBuilder out) {
        String pathA = a.pairs().get(ReportIdentity.CHECKOUT_PATH);
        String pathB = b.pairs().get(ReportIdentity.CHECKOUT_PATH);
        if (pathA != null && pathB != null && !pathA.equals(pathB)) {
            out.append("# note: checkout directories differ: ")
                    .append(ReportIdentity.CHECKOUT_PATH)
                    .append(" A=")
                    .append(pathA)
                    .append(" B=")
                    .append(pathB)
                    .append(" (counts can differ only in a module with a ")
                    .append(SourceOrder.CODE)
                    .append(" record)\n");
        }
        modules.stream()
                .filter(module -> a.crashed().contains(module) || b.crashed().contains(module))
                .forEach(module -> out.append("# note: partial counts: ")
                        .append(module)
                        .append(" has a ")
                        .append(CompilerCrash.CODE)
                        .append(" record in ")
                        .append(where(module, a.crashed(), b.crashed()))
                        .append(": javac stopped before it checked every source\n"));
        modules.stream()
                .filter(module -> a.unsorted().contains(module) || b.unsorted().contains(module))
                .forEach(module -> out.append("# note: source order follows the checkout directory: ")
                        .append(module)
                        .append(" has a ")
                        .append(SourceOrder.CODE)
                        .append(" record in ")
                        .append(where(module, a.unsorted(), b.unsorted()))
                        .append('\n'));
    }

    private static String where(String module, Set<String> a, Set<String> b) {
        return a.contains(module) ? b.contains(module) ? "A and B" : "A" : "B";
    }

    /** Appends one row; {@return whether its counts are the same} */
    private static boolean row(StringBuilder out, String module, long[] a, long[] b) {
        out.append(module);
        boolean same = true;
        for (int i = 0; i < 3; i++) {
            long delta = b[i] - a[i];
            out.append('\t').append(a[i]).append('\t').append(b[i]).append('\t').append(delta > 0 ? "+" : "");
            out.append(delta);
            same &= delta == 0;
        }
        out.append('\n');
        return same;
    }
}
