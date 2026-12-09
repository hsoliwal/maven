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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * The verdict per module of a base report A against a head report B ({@code DiagnosticsCompare --per-module A B}, both
 * {@code DIAGNOSTICS.tsv}): the column header {@value #COLUMNS}, one row per module of either report or of either
 * status file, sorted by module, and a {@value DiagnosticsCompare#TOTAL} row.
 *
 * <p>Counted rows are the javac error rows: {@code crash} counts those with code {@code compiler.crash}, roots and
 * cascades the others (a root is not marked cascade). {@code new_rows} and {@code gone_rows} compare the roots and
 * cascades of a module as a multiset keyed by file, line, column, code and message, the cascade flag ignored: the rows
 * of B that A has not, and the rows of A that B has not.
 *
 * <p>The status of a module comes from the {@code COUNTS.tsv} beside {@code DIAGNOSTICS.tsv} ({@code SUCCESS},
 * {@code FAILED}, {@code SKIPPED} or {@code NOT_REACHED}); when it has no {@code status} column (a report written
 * before it had one), from a {@value #REACTOR} beside it (columns {@code module}, {@code reactor_status}, as lanes
 * derive it from the reactor summary); else it is {@code -}. Statuses of one module name are joined with {@code +}.
 *
 * <p>With {@code --normalize} ({@link RowNormalizer}) the message of the key is normalised, so {@code new_rows},
 * {@code gone_rows} and the verdicts that depend on new rows count a row as new only when its normalised key is. The
 * table is followed by the rows that differ under that key, {@code compiler.crash} rows included (keyed without
 * exception details): a line {@code -} per row of A that B has not and {@code +} per row of B that A has not, each with
 * the module, file, line, column and code as written and the normalised message. The counts do not change with it.
 *
 * <p>A count is up when B has more than A, the status is up when A is {@code SUCCESS} and B another known status, and
 * down the reverse. The verdict, first match:
 *
 * <ul>
 *   <li>{@value #UNMASKED}: B has counted rows A could not have: A has none and a known status other than
 *       {@code SUCCESS} (the module failed before javac ran, as on a dependency resolution failure, or was skipped);
 *   <li>{@value #SAME}: no count and no status up or down;
 *   <li>{@value #BETTER}: something down, nothing up;
 *   <li>{@value #MIXED}: up only by relabelling: no new row, crash and status not up (a cascade of A is a root of B);
 *   <li>{@value #UNMASKED}: B has new rows where A has more {@code compiler.crash} rows (javac stopped early in A);
 *   <li>{@value #WORSE}: otherwise: new rows, more crashes or a status that left {@code SUCCESS}.
 * </ul>
 */
final class ModuleVerdicts {
    static final String COLUMNS = "module\tbase_roots\tbase_cascades\tbase_crash\thead_roots\thead_cascades"
            + "\thead_crash\tbase_status\thead_status\tverdict\tnew_rows\tgone_rows";
    static final String BETTER = "BETTER";
    static final String WORSE = "WORSE";
    static final String SAME = "SAME";
    static final String MIXED = "MIXED";
    static final String UNMASKED = "UNMASKED";
    static final String REACTOR = "REACTOR.tsv";
    static final String SUCCESS = "SUCCESS";
    private static final List<String> VERDICTS = List.of(BETTER, WORSE, SAME, MIXED, UNMASKED);
    private static final String REACTOR_HEADER = "module\treactor_status";

    /** Key order of the --normalize listing: file, line and column as numbers ({@code -} first), code, message. */
    private static final Comparator<List<String>> LISTING = Comparator.<List<String>, String>comparing(k -> k.get(0))
            .thenComparingLong(k -> position(k.get(1)))
            .thenComparingLong(k -> position(k.get(2)))
            .thenComparing(k -> k.get(3))
            .thenComparing(k -> k.get(4));

    /**
     * One report.
     *
     * @param pairs the {@code key=value} pairs of line 1: selectors, identity and info
     * @param counts per module with a row: its javac error roots, cascades and {@code compiler.crash} rows
     * @param rows per module: the number of javac error roots and cascades per file, line, column, code and message
     * @param crashRows per module: the number of {@code compiler.crash} rows per file, line, column, code and message;
     *     read only when normalising, else empty
     * @param status per module: its status
     * @param statusFrom the file the statuses come from, {@code -} for none
     * @param normalized whether the messages of the keys are normalised ({@link RowNormalizer})
     */
    record Side(
            Map<String, String> pairs,
            Map<String, long[]> counts,
            Map<String, Map<List<String>, Long>> rows,
            Map<String, Map<List<String>, Long>> crashRows,
            Map<String, String> status,
            String statusFrom,
            boolean normalized) {
        static Side read(Path file) throws IOException {
            return read(file, null);
        }

        /**
         * @param repositories with {@code --normalize}, the local repository directories to replace (possibly none);
         *     {@code null} to key the rows by their messages as written
         */
        static Side read(Path file, List<String> repositories) throws IOException {
            Map<String, long[]> counts = new HashMap<>();
            Map<String, Map<List<String>, Long>> rows = new HashMap<>();
            Map<String, Map<List<String>, Long>> crashRows = new HashMap<>();
            RowNormalizer normalizer = null;
            String first;
            try (BufferedReader in = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                first = in.readLine();
                if (first == null || !first.startsWith(DiagnosticsReport.SELECTOR_PREFIX)) {
                    throw new IOException(file + ": line 1 is not a " + DiagnosticsReport.SCHEMA + " selector line");
                }
                int columns = DiagnosticsReport.columns(in.readLine());
                if (columns < 0) {
                    throw new IOException(file + ": line 2 is not the DIAGNOSTICS.tsv header" + " ("
                            + DiagnosticsCompare.PER_MODULE + " reads rows, not counts)");
                }
                if (repositories != null) {
                    normalizer = new RowNormalizer(
                            repositories, DiagnosticsCompare.checkoutPath(DiagnosticsCompare.pairs(first)));
                }
                int number = 2;
                for (String line = in.readLine(); line != null; line = in.readLine()) {
                    number++;
                    add(line.split("\t", -1), columns, counts, rows, crashRows, normalizer, file + ":" + number);
                }
            }
            Map<String, String> status = new LinkedHashMap<>();
            String statusFrom = statuses(file, first, status);
            return new Side(
                    DiagnosticsCompare.pairs(first), counts, rows, crashRows, status, statusFrom, normalizer != null);
        }

        private static void add(
                String[] cells,
                int columns,
                Map<String, long[]> counts,
                Map<String, Map<List<String>, Long>> rows,
                Map<String, Map<List<String>, Long>> crashRows,
                RowNormalizer normalizer,
                String where)
                throws IOException {
            if (cells.length != columns) {
                throw new IOException(where + ": " + cells.length + " columns");
            }
            if (!"true".equals(cells[10]) && !"false".equals(cells[10])) {
                throw new IOException(where + ": cascade is '" + cells[10] + "'");
            }
            long[] count = counts.computeIfAbsent(cells[0], k -> new long[3]);
            if (!"javac".equals(cells[3]) || !DiagnosticRecord.ERROR.equals(cells[7])) {
                return;
            }
            boolean crash = CompilerCrash.CODE.equals(cells[8]);
            String message = normalizer == null ? cells[9] : normalizer.message(cells[9], crash);
            List<String> key = List.of(cells[4], cells[5], cells[6], cells[8], message);
            if (crash) {
                count[2]++;
                if (normalizer != null) {
                    crashRows.computeIfAbsent(cells[0], k -> new HashMap<>()).merge(key, 1L, Long::sum);
                }
            } else {
                count[Boolean.parseBoolean(cells[10]) ? 1 : 0]++;
                rows.computeIfAbsent(cells[0], k -> new HashMap<>()).merge(key, 1L, Long::sum);
            }
        }

        /** Reads the statuses beside a report into {@code status}; {@return the file they come from, or {@code -}} */
        private static String statuses(Path file, String first, Map<String, String> status) throws IOException {
            Path counts = file.resolveSibling(DiagnosticsReport.COUNTS);
            if (Files.isRegularFile(counts)) {
                List<String> lines = Files.readAllLines(counts, StandardCharsets.UTF_8);
                if (lines.size() > 1 && DiagnosticsReport.COUNTS_HEADER.equals(lines.get(1))) {
                    if (!first.equals(lines.get(0))) {
                        throw new IOException(counts + ": line 1 differs from that of " + file + " (another run)");
                    }
                    put(counts, lines, 2, status);
                    return DiagnosticsReport.COUNTS;
                }
            }
            Path reactor = file.resolveSibling(REACTOR);
            if (Files.isRegularFile(reactor)) {
                List<String> lines = Files.readAllLines(reactor, StandardCharsets.UTF_8);
                if (!lines.isEmpty() && lines.get(0).startsWith(REACTOR_HEADER)) {
                    put(reactor, lines, 1, status);
                    return REACTOR;
                }
            }
            return DiagnosticRecord.NONE;
        }

        private static void put(Path file, List<String> lines, int from, Map<String, String> status)
                throws IOException {
            for (int i = from; i < lines.size(); i++) {
                String[] cells = lines.get(i).split("\t", -1);
                if (cells.length < 2 || cells[1].isEmpty()) {
                    throw new IOException(file + ":" + (i + 1) + ": no status");
                }
                status.merge(cells[0], cells[1], (a, b) -> ("+" + a + "+").contains("+" + b + "+") ? a : a + "+" + b);
            }
        }
    }

    private ModuleVerdicts() {}

    /** Appends the table of two reports that may be compared; {@return whether every verdict is {@value #SAME}} */
    static boolean compare(Side a, Side b, StringBuilder out) {
        Set<String> modules = new TreeSet<>(a.counts().keySet());
        modules.addAll(b.counts().keySet());
        modules.addAll(a.status().keySet());
        modules.addAll(b.status().keySet());
        Map<String, Long> verdicts = new LinkedHashMap<>();
        VERDICTS.forEach(v -> verdicts.put(v, 0L));
        StringBuilder rows = new StringBuilder();
        long[] total = new long[8];
        for (String module : modules) {
            long[] countA = a.counts().getOrDefault(module, new long[3]);
            long[] countB = b.counts().getOrDefault(module, new long[3]);
            String statusA = a.status().getOrDefault(module, DiagnosticRecord.NONE);
            String statusB = b.status().getOrDefault(module, DiagnosticRecord.NONE);
            Map<List<String>, Long> rowsA = a.rows().getOrDefault(module, Map.of());
            Map<List<String>, Long> rowsB = b.rows().getOrDefault(module, Map.of());
            long added = minus(rowsB, rowsA);
            long[] row = {countA[0], countA[1], countA[2], countB[0], countB[1], countB[2], added, minus(rowsA, rowsB)};
            String verdict = verdict(countA, countB, statusA, statusB, added);
            verdicts.merge(verdict, 1L, Long::sum);
            rows.append(module);
            for (int i = 0; i < 6; i++) {
                rows.append('\t').append(row[i]);
            }
            rows.append('\t')
                    .append(statusA)
                    .append('\t')
                    .append(statusB)
                    .append('\t')
                    .append(verdict);
            rows.append('\t').append(row[6]).append('\t').append(row[7]).append('\n');
            for (int i = 0; i < row.length; i++) {
                total[i] += row[i];
            }
        }
        out.append("# counted: javac error rows; crash = code ")
                .append(CompilerCrash.CODE)
                .append(", roots and cascades without it; new_rows/gone_rows: roots and cascades of B not in A / of A"
                        + " not in B, keyed by file, line, column, code, message\n");
        out.append("# status: A ")
                .append(statusLine(a))
                .append("; B ")
                .append(statusLine(b))
                .append('\n');
        out.append("# verdicts: ")
                .append(verdicts.entrySet().stream()
                        .map(e -> e.getKey() + '=' + e.getValue())
                        .collect(Collectors.joining("; ")))
                .append('\n');
        out.append(COLUMNS).append('\n').append(rows).append(DiagnosticsCompare.TOTAL);
        for (int i = 0; i < 6; i++) {
            out.append('\t').append(total[i]);
        }
        out.append("\t-\t-\t-\t").append(total[6]).append('\t').append(total[7]).append('\n');
        if (a.normalized() && b.normalized()) {
            differences(a, b, modules, out);
        }
        return verdicts.get(SAME) == modules.size();
    }

    /** Appends the rows that differ under the normalised key, crash rows included: {@code -} of A, {@code +} of B. */
    private static void differences(Side a, Side b, Set<String> modules, StringBuilder out) {
        StringBuilder lines = new StringBuilder();
        long count = 0;
        for (String module : modules) {
            count += missing("-", module, a.rows(), b.rows(), lines);
            count += missing("+", module, b.rows(), a.rows(), lines);
            count += missing("-", module, a.crashRows(), b.crashRows(), lines);
            count += missing("+", module, b.crashRows(), a.crashRows(), lines);
        }
        out.append("# normalized: ")
                .append(count)
                .append(" rows differ with messages keyed by ")
                .append(RowNormalizer.REPOSITORY)
                .append(" for the --repo directories, ")
                .append(CheckoutRoot.TOKEN)
                .append(" for each checkout root and ")
                .append(CompilerCrash.CODE)
                .append(" exception parts without detail (- of A not in B, + of B not in A)\n")
                .append(lines);
    }

    /** {@return a line or column cell as a number, -1 for {@code -}} */
    private static long position(String cell) {
        return cell.matches("\\d{1,18}") ? Long.parseLong(cell) : -1;
    }

    /** Appends a line per row of the module in {@code fromAll} that {@code otherAll} has not; {@return their number} */
    private static long missing(
            String sign,
            String module,
            Map<String, Map<List<String>, Long>> fromAll,
            Map<String, Map<List<String>, Long>> otherAll,
            StringBuilder out) {
        Map<List<String>, Long> from = fromAll.getOrDefault(module, Map.of());
        Map<List<String>, Long> other = otherAll.getOrDefault(module, Map.of());
        long rows = 0;
        List<List<String>> keys = from.keySet().stream().sorted(LISTING).toList();
        for (List<String> key : keys) {
            for (long i = other.getOrDefault(key, 0L); i < from.get(key); i++) {
                rows++;
                out.append(sign).append('\t').append(module);
                key.subList(0, 4).forEach(cell -> out.append('\t').append(cell));
                out.append('\t').append(DiagnosticsReport.cell(key.get(4))).append('\n');
            }
        }
        return rows;
    }

    /** {@return the verdict of a module} from its counts (roots, cascades, crash rows), statuses and new rows */
    static String verdict(long[] a, long[] b, String statusA, String statusB, long added) {
        boolean knownA = !DiagnosticRecord.NONE.equals(statusA);
        boolean knownB = !DiagnosticRecord.NONE.equals(statusB);
        if (a[0] + a[1] + a[2] == 0 && b[0] + b[1] + b[2] > 0 && knownA && !SUCCESS.equals(statusA)) {
            return UNMASKED;
        }
        boolean statusUp = SUCCESS.equals(statusA) && knownB && !SUCCESS.equals(statusB);
        boolean statusDown = SUCCESS.equals(statusB) && knownA && !SUCCESS.equals(statusA);
        boolean up = statusUp;
        boolean down = statusDown;
        for (int i = 0; i < 3; i++) {
            up |= b[i] > a[i];
            down |= b[i] < a[i];
        }
        if (!up) {
            return down ? BETTER : SAME;
        }
        if (added == 0 && b[2] <= a[2] && !statusUp) {
            return MIXED;
        }
        return b[2] < a[2] && !statusUp ? UNMASKED : WORSE;
    }

    /** {@return the number of rows of {@code from} that {@code other} has not} */
    private static long minus(Map<List<String>, Long> from, Map<List<String>, Long> other) {
        long rows = 0;
        for (Map.Entry<List<String>, Long> e : from.entrySet()) {
            rows += Math.max(0, e.getValue() - other.getOrDefault(e.getKey(), 0L));
        }
        return rows;
    }

    private static String statusLine(Side side) {
        long known = side.status().size();
        long success = side.status().values().stream().filter(SUCCESS::equals).count();
        return DiagnosticRecord.NONE.equals(side.statusFrom())
                ? "has no status (no COUNTS.tsv with a status column, no " + REACTOR + ")"
                : "status from " + side.statusFrom() + ": " + known + " modules, " + (known - success) + " not "
                        + SUCCESS;
    }
}
