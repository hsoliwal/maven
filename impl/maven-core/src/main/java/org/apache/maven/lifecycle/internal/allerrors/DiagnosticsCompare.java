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
 * <pre>java -cp maven-core.jar org.apache.maven.lifecycle.internal.allerrors.DiagnosticsCompare
 *     [--per-module [--normalize [--repo=DIR]...] [--line-tolerant]] [--allow-legacy] A B</pre>
 *
 * <p>A and B each name a report file or the directory of a {@code DIAGNOSTICS.tsv}. It refuses when a report has no
 * {@link ReportIdentity} (written before it existed), when a commit is not known ({@code unknown} or
 * {@code NON_CANONICAL}), when a distribution is not known by its content ({@code identity.distId} {@code unknown} or
 * {@code MODIFIED}, {@link DistId}), when any identity value of the two reports differs, or when their checkout-root
 * normalisation ({@code identity.checkoutRoot}) differs. The informational {@code info.*} pairs never refuse: two
 * copies of one distribution under different directory names compare. {@value #ALLOW_LEGACY} accepts a report written
 * before the identity, or one of its pairs, existed and a commit or distribution {@code unknown}, and prints a
 * {@code # --allow-legacy: waived: ...} line for each; it still refuses {@code NON_CANONICAL}, {@code MODIFIED} and
 * a value present in both reports that differs. Crash isolation ({@code identity.crashIsolation}, written only when
 * on) is compared as on or off, also with {@value #ALLOW_LEGACY}: a report with it is never compared with one without
 * it, the rows of an isolated module differ from those of the crashed compilation by design. Supertype cascades
 * ({@code identity.supertypeCascade}, written only when on, {@link SupertypeCascade}) likewise: they move rows from
 * roots to cascades.
 *
 * <p>Otherwise it prints the shared identity ({@code # maven-all-errors/2 compare: ...}), a {@code # note:} line per
 * selector that differs, one when the checkout directories differ ({@code info.checkoutPath}), one per module with a
 * {@code compiler.crash} record (its counts are partial) and one per module with a {@code source.order} record (its
 * plugin passed the sources to javac in an order that follows the checkout directory, {@link SourceOrder}); both read
 * from {@code DIAGNOSTICS.tsv} only. Then the column header {@value #COLUMNS}, one row per module (those of A in
 * report order, then those only in B) and a {@value #TOTAL} row. Deltas are B minus A; a root is an error record not
 * marked cascade. With {@value #PER_MODULE} it reads two {@code DIAGNOSTICS.tsv}, A the base and B the head, and
 * prints after the notes the verdict of each module instead ({@link ModuleVerdicts}). {@value #NORMALIZE} (with
 * {@value #PER_MODULE} only) keys the rows by a normalised message ({@link RowNormalizer}): each
 * {@value #REPOSITORY}{@code DIR} local repository directory, the checkout root, and the exception details of a crash
 * row; it prints a {@code # --normalize:} line after the identity and the rows that differ after the table.
 * {@value #LINE_TOLERANT} (with {@value #PER_MODULE} only) adds the column {@code relabel_rows} and does not count a
 * new row that a gone row matches at another line as new in the verdicts; it prints a {@code # --line-tolerant:} line
 * after the identity. Without these options the output is that of round 8. Error messages and refusals go to standard
 * error.
 *
 * <p>Exit status: {@value #SAME} same counts (with {@value #PER_MODULE}: every verdict {@code SAME}),
 * {@value #DIFFERENT} counts differ, {@value #REFUSED} refused, {@value #FAILED} usage, read or format error.
 */
public final class DiagnosticsCompare {
    static final int SAME = 0;
    static final int DIFFERENT = 1;
    static final int REFUSED = 2;
    static final int FAILED = 3;
    static final String PER_MODULE = "--per-module";
    static final String ALLOW_LEGACY = "--allow-legacy";
    static final String NORMALIZE = "--normalize";
    static final String REPOSITORY = "--repo=";
    static final String LINE_TOLERANT = "--line-tolerant";
    static final String COLUMNS = "module\troots_a\troots_b\troots_delta\tcascades_a\tcascades_b\tcascades_delta"
            + "\twarnings_a\twarnings_b\twarnings_delta";
    static final String TOTAL = "(total)";
    private static final String USAGE = "usage: DiagnosticsCompare [" + PER_MODULE + "] [" + ALLOW_LEGACY + "]"
            + " <A/DIAGNOSTICS.tsv|COUNTS.tsv|A> <B/DIAGNOSTICS.tsv|COUNTS.tsv|B>; with " + PER_MODULE + " also ["
            + NORMALIZE + " [" + REPOSITORY + "DIR]...] [" + LINE_TOLERANT + "]";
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
                int recordColumns = DiagnosticsReport.columns(header);
                boolean records = recordColumns > 0;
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
                    if (cells.length != (records ? recordColumns : COUNT_COLUMNS)) {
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
     * @param args the options, then the two reports, A and B
     */
    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    /** {@return the exit status} after printing the comparison to {@code out} or the reason to {@code err} */
    static int run(String[] args, PrintStream out, PrintStream err) {
        Set<String> options = new LinkedHashSet<>();
        List<String> files = new ArrayList<>();
        List<String> repositories = new ArrayList<>();
        for (String arg : args) {
            if (arg.startsWith(REPOSITORY) && arg.length() > REPOSITORY.length()) {
                repositories.add(arg.substring(REPOSITORY.length()));
            } else {
                (arg.startsWith("--") ? options : files).add(arg);
            }
        }
        boolean normalize = options.contains(NORMALIZE);
        boolean lineTolerant = options.contains(LINE_TOLERANT);
        if (files.size() != 2
                || !Set.of(PER_MODULE, ALLOW_LEGACY, NORMALIZE, LINE_TOLERANT).containsAll(options)
                || ((normalize || lineTolerant) && !options.contains(PER_MODULE))
                || (!normalize && !repositories.isEmpty())) {
            err.println(USAGE);
            return FAILED;
        }
        List<String> waived = options.contains(ALLOW_LEGACY) ? new ArrayList<>() : null;
        StringBuilder table = new StringBuilder();
        boolean same;
        try {
            Path a = report(files.get(0));
            Path b = report(files.get(1));
            if (options.contains(PER_MODULE)) {
                ModuleVerdicts.Side sideA = ModuleVerdicts.Side.read(a, normalize ? repositories : null, lineTolerant);
                ModuleVerdicts.Side sideB = ModuleVerdicts.Side.read(b, normalize ? repositories : null, lineTolerant);
                if (refused(sideA.pairs(), sideB.pairs(), waived, err)) {
                    return REFUSED;
                }
                head("per-module", sideA.pairs(), sideB.pairs(), waived, table);
                if (normalize) {
                    table.append("# ")
                            .append(NORMALIZE)
                            .append(": on, ")
                            .append(RowNormalizer.REPOSITORY)
                            .append(" = ")
                            .append(repositories.isEmpty() ? "none given" : String.join("; ", repositories))
                            .append('\n');
                }
                if (lineTolerant) {
                    table.append("# ")
                            .append(LINE_TOLERANT)
                            .append(": on, ")
                            .append(ModuleVerdicts.RELABEL_COLUMN)
                            .append(" = new rows that a gone row of the module matches at another line or column by"
                                    + " file, code, message and cascade flag; the verdicts count only the other new"
                                    + " rows")
                            .append('\n');
                }
                same = ModuleVerdicts.compare(sideA, sideB, lineTolerant, table);
            } else {
                Report reportA = Report.read(a);
                Report reportB = Report.read(b);
                if (refused(reportA.pairs(), reportB.pairs(), waived, err)) {
                    return REFUSED;
                }
                head("compare", reportA.pairs(), reportB.pairs(), waived, table);
                same = compare(reportA, reportB, table);
            }
        } catch (IOException | InvalidPathException e) {
            err.println("error: " + e.getMessage());
            return FAILED;
        }
        out.print(table);
        out.flush();
        return same ? SAME : DIFFERENT;
    }

    /** {@return the report an argument names: the file, or the {@code DIAGNOSTICS.tsv} of a directory} */
    private static Path report(String argument) {
        Path path = Paths.get(argument);
        return Files.isDirectory(path) ? path.resolve(DiagnosticsReport.TSV) : path;
    }

    private static boolean refused(Map<String, String> a, Map<String, String> b, List<String> waived, PrintStream err) {
        List<String> refusals = refusals(a, b, waived);
        refusals.forEach(r -> err.println("refused: " + r));
        return !refusals.isEmpty();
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
        return refusals(a, b, null);
    }

    /**
     * {@return why two reports must not be compared, empty when they may}
     *
     * @param waived with {@value #ALLOW_LEGACY}, receives instead the refusals of a report written before the identity
     *     or one of its pairs existed, or that names a commit or distribution {@code unknown}; else {@code null}
     */
    static List<String> refusals(Map<String, String> a, Map<String, String> b, List<String> waived) {
        List<String> refusals = new ArrayList<>();
        List<String> legacy = waived != null ? waived : refusals;
        Map<String, String> identityA = identity(a);
        Map<String, String> identityB = identity(b);
        boolean isolationA = Boolean.parseBoolean(identityA.remove(ReportIdentity.CRASH_ISOLATION));
        boolean isolationB = Boolean.parseBoolean(identityB.remove(ReportIdentity.CRASH_ISOLATION));
        if (isolationA != isolationB) {
            refusals.add("crash isolation differs: " + ReportIdentity.CRASH_ISOLATION + " A=" + isolationA + " B="
                    + isolationB + " (an isolated module reports rows its crashed compilation did not)");
        }
        boolean supertypeA = Boolean.parseBoolean(identityA.remove(ReportIdentity.SUPERTYPE_CASCADE));
        boolean supertypeB = Boolean.parseBoolean(identityB.remove(ReportIdentity.SUPERTYPE_CASCADE));
        if (supertypeA != supertypeB) {
            refusals.add("supertype cascades differ: " + ReportIdentity.SUPERTYPE_CASCADE + " A=" + supertypeA + " B="
                    + supertypeB + " (it marks rows CASCADE that are roots without it)");
        }
        if (identityA.isEmpty() || identityB.isEmpty()) {
            legacy.add((identityA.isEmpty() ? identityB.isEmpty() ? "A and B have" : "A has" : "B has")
                    + " no identity.* pairs in line 1 (written before the report identity existed)");
            if (waived == null || identityA.isEmpty() && identityB.isEmpty()) {
                return refusals;
            }
        }
        known("A", identityA, refusals, legacy);
        known("B", identityB, refusals, legacy);
        if (identityA.isEmpty() || identityB.isEmpty()) {
            return refusals;
        }
        Set<String> keys = new LinkedHashSet<>(identityA.keySet());
        keys.addAll(identityB.keySet());
        for (String key : keys) {
            String valueA = identityA.get(key);
            String valueB = identityB.get(key);
            if (valueA == null || valueB == null) {
                if (!ReportIdentity.COMMIT.equals(key) && !ReportIdentity.DIST_ID.equals(key)) {
                    legacy.add(key + " only in " + (valueA == null ? "B=" + valueB : "A=" + valueA) + " ("
                            + (valueA == null ? "A" : "B") + " has no such pair)");
                }
            } else if (!valueA.equals(valueB)) {
                refusals.add((ReportIdentity.CHECKOUT_ROOT.equals(key)
                                ? "checkout-root normalisation differs: "
                                : "dist identity differs: ")
                        + key + " A=" + valueA + " B=" + valueB);
            }
        }
        return refusals;
    }

    /** Refuses a report with identity pairs that names no commit or no distribution by content ({@link DistId}). */
    private static void known(String side, Map<String, String> identity, List<String> refusals, List<String> legacy) {
        if (identity.isEmpty()) {
            return;
        }
        String commit = identity.get(ReportIdentity.COMMIT);
        if (commit == null) {
            legacy.add(side + " has no " + ReportIdentity.COMMIT + " pair (written before it existed)");
        } else if (ReportIdentity.UNKNOWN.equals(commit) || ReportIdentity.NON_CANONICAL.equals(commit)) {
            (ReportIdentity.UNKNOWN.equals(commit) ? legacy : refusals)
                    .add(side + " names no commit (" + ReportIdentity.COMMIT + '=' + commit + ')');
        }
        String dist = identity.get(ReportIdentity.DIST_ID);
        if (dist == null) {
            legacy.add(side + " has no " + ReportIdentity.DIST_ID + " pair (written before the distribution had a "
                    + DistId.FILE + ")");
        } else if (ReportIdentity.UNKNOWN.equals(dist) || DistId.MODIFIED.equals(dist)) {
            (ReportIdentity.UNKNOWN.equals(dist) ? legacy : refusals)
                    .add(side + " names no distribution content (" + ReportIdentity.DIST_ID + '=' + dist
                            + (DistId.MODIFIED.equals(dist) ? ": its jars differ from its " + DistId.FILE : "")
                            + ')');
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

    /**
     * Appends the identity of two reports that may be compared (each pair of either), a line per refusal
     * {@value #ALLOW_LEGACY} waived, a note per selector that differs and one when the checkout directories differ.
     */
    private static void head(
            String verb, Map<String, String> a, Map<String, String> b, List<String> waived, StringBuilder out) {
        Map<String, String> identity = identity(a);
        identity(b).forEach(identity::putIfAbsent);
        out.append("# ")
                .append(DiagnosticsReport.SCHEMA)
                .append(' ')
                .append(verb)
                .append(": ")
                .append(
                        identity.isEmpty()
                                ? "no identity"
                                : identity.entrySet().stream()
                                        .map(e -> e.getKey() + '=' + e.getValue())
                                        .collect(Collectors.joining("; ")))
                .append('\n');
        if (waived != null) {
            out.append("# ")
                    .append(ALLOW_LEGACY)
                    .append(": on, ")
                    .append(waived.size())
                    .append(" waived\n");
            waived.forEach(w -> out.append("# ")
                    .append(ALLOW_LEGACY)
                    .append(": waived: ")
                    .append(w)
                    .append('\n'));
        }
        Set<String> selectors = new LinkedHashSet<>(a.keySet());
        selectors.addAll(b.keySet());
        selectors.stream()
                .filter(key -> !key.startsWith(ReportIdentity.PREFIX) && !key.startsWith(ReportIdentity.INFO_PREFIX))
                .filter(key -> !Objects.equals(a.get(key), b.get(key)))
                .forEach(key -> out.append("# note: selector differs: ")
                        .append(key)
                        .append(" A=")
                        .append(a.get(key))
                        .append(" B=")
                        .append(b.get(key))
                        .append('\n'));
        String pathA = checkoutPath(a);
        String pathB = checkoutPath(b);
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
    }

    /**
     * {@return the checkout directory of a report with {@code /} separators, {@code null} without one}; reports before
     * round 8 wrote {@code \} separators, escaped in line 1 as {@code \\}
     */
    static String checkoutPath(Map<String, String> pairs) {
        String path = pairs.get(ReportIdentity.CHECKOUT_PATH);
        return path != null ? path.replace("\\\\", "/") : null;
    }

    /**
     * Appends the comparison of two reports that may be compared, after the identity and selector lines: a note per
     * module with a {@code compiler.crash} or {@code source.order} record, the column header and the rows;
     * {@return whether every count is the same}
     */
    static boolean compare(Report a, Report b, StringBuilder out) {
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
     * Appends a note per module with a {@code compiler.crash} record (javac stopped: its counts are partial) and one
     * per module with a {@code source.order} record (its sources reached javac in an order that follows the checkout
     * directory: with a crash, its counts can differ between directories).
     */
    private static void notes(Report a, Report b, Set<String> modules, StringBuilder out) {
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
