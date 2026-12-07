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
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Writes the fix-pack of an all-errors build: the reported diagnostics grouped by file, with source context, ROOT
 * records before CASCADE ones and roots ordered by the number of cascades they explain, split into size-bounded
 * chunks so that one chunk can be handed to an LLM per turn.
 *
 * <ul>
 *   <li>{@code FIXPACK.jsonl}: a {@code fixpack} line, then per chunk a {@code chunk} line (bytes, sha256, files) and
 *       its {@code file} lines;</li>
 *   <li>{@code chunks/FIXPACK-nnnn.jsonl}: exactly the chunk's {@code file} lines ({@code sha256} is over these
 *       bytes); {@code chunks/FIXPACK-nnnn.md}: the same chunk as a prompt;</li>
 *   <li>{@code FIXPACK.md}: totals, the chunk table and the top roots.</li>
 * </ul>
 *
 * A ROOT explains a CASCADE record when the record's suspect module is the root's module and the matched symbol is
 * the root file's type or package or occurs in the root's message; cascades that match no single root of their
 * suspect module are counted for the module and order its roots next.
 */
final class FixPack {
    static final String JSONL = "FIXPACK.jsonl";
    static final String MARKDOWN = "FIXPACK.md";
    static final String CHUNKS = "chunks";
    static final String SCHEMA = "maven-all-errors-fixpack/1";
    static final int DEFAULT_CHUNK_BYTES = 60_000;
    static final int DEFAULT_CONTEXT = 3;
    private static final int MAX_LINE = 240;
    private static final int TOP_ROOTS = 25;

    /**
     * One reported record with the cause of its CASCADE mark.
     *
     * @param record the record
     * @param suspect the project key of the failed module the record names, or {@code null}
     * @param token the matched symbol, or {@code null}
     */
    record Entry(DiagnosticRecord record, String suspect, String token) {}

    /**
     * Totals of a written fix-pack.
     *
     * @param chunks number of chunks
     * @param files number of file groups
     * @param roots ROOT records
     * @param cascades CASCADE records
     * @param directory where it was written
     */
    record Summary(int chunks, int files, int roots, int cascades, Path directory) {}

    /**
     * What goes into the fix-pack and how it is cut.
     *
     * @param severities severities to include
     * @param chunkBytes upper bound of a chunk in bytes of JSONL
     * @param context source lines before and after a record's line
     */
    record Settings(Set<String> severities, int chunkBytes, int context) {}

    /** One ranked record inside a file group. */
    private record Item(DiagnosticRecord record, boolean root, int explains, int moduleExplains, int order) {}

    /** One file group or part of one, serialized. */
    private record Group(String file, String module, List<Item> items, List<Region> regions, String line) {}

    private FixPack() {}

    /**
     * Writes the fix-pack.
     *
     * @param directory the output directory, created
     * @param root the top-level project directory (record files are relative to it)
     * @param entries the reported records in report order
     * @param moduleDirectories module directory per project key, relative to {@code root}
     * @param settings severities, chunk bound and context
     * @return the totals
     * @throws IOException if a file cannot be written
     */
    static Summary write(
            Path directory, Path root, List<Entry> entries, Map<String, String> moduleDirectories, Settings settings)
            throws IOException {
        int chunkBytes = settings.chunkBytes();
        int context = settings.context();
        List<Entry> selected = entries.stream()
                .filter(e -> settings.severities().contains(e.record().severity()))
                .toList();
        List<Item> items = rank(selected);
        Map<String, List<Item>> byFile = new LinkedHashMap<>();
        for (Item item : items) {
            byFile.computeIfAbsent(fileOf(item.record(), moduleDirectories), k -> new ArrayList<>())
                    .add(item);
        }
        Sources sources = new Sources(root);
        List<Group> groups = new ArrayList<>();
        for (Map.Entry<String, List<Item>> file : byFile.entrySet()) {
            groups.addAll(groups(file.getKey(), file.getValue(), sources, context, chunkBytes));
        }
        List<List<Group>> chunks = pack(groups, chunkBytes);
        return write(directory, chunks, selected, settings, byFile.size(), items);
    }

    /** {@return the records as ranked items: roots by explained cascades, then the rest; report order breaks ties} */
    private static List<Item> rank(List<Entry> entries) {
        // only roots that can break a module's output explain cascades: errors of javac or of a non-lint tool
        List<Entry> roots = entries.stream().filter(FixPack::breaking).toList();
        Map<Entry, Integer> explains = new HashMap<>();
        Map<String, Integer> moduleExplains = new HashMap<>();
        Map<String, List<Entry>> rootsByModule =
                roots.stream().collect(Collectors.groupingBy(e -> e.record().projectKey()));
        for (Entry cascade : entries) {
            if (!cascade.record().cascade() || cascade.suspect() == null) {
                continue;
            }
            List<Entry> candidates = rootsByModule.getOrDefault(cascade.suspect(), List.of());
            List<Entry> matched = candidates.stream()
                    .filter(r -> explains(r, cascade.token()))
                    .toList();
            if (matched.isEmpty()) {
                moduleExplains.merge(cascade.suspect(), 1, Integer::sum);
            }
            matched.forEach(r -> explains.merge(r, 1, Integer::sum));
        }
        List<Item> items = new ArrayList<>(entries.size());
        for (int i = 0; i < entries.size(); i++) {
            Entry e = entries.get(i);
            boolean root = !e.record().cascade();
            boolean breaking = breaking(e);
            items.add(new Item(
                    e.record(),
                    root,
                    breaking ? explains.getOrDefault(e, 0) : 0,
                    breaking ? moduleExplains.getOrDefault(e.record().projectKey(), 0) : 0,
                    i));
        }
        items.sort(ORDER);
        return items;
    }

    /** {@return whether a record is a ROOT error that can break its module's output (not a lint finding)} */
    private static boolean breaking(Entry entry) {
        DiagnosticRecord r = entry.record();
        return !r.cascade() && r.isError() && !GateReports.LINT_TOOLS.contains(r.tool());
    }

    /** Roots first; more explained cascades first; errors before warnings; then report order. */
    private static final Comparator<Item> ORDER = Comparator.comparing((Item i) -> !i.root())
            .thenComparing(Comparator.comparingInt(Item::explains).reversed())
            .thenComparing(Comparator.comparingInt(Item::moduleExplains).reversed())
            .thenComparing(i -> !i.record().isError())
            .thenComparingInt(Item::order);

    private static boolean explains(Entry root, String token) {
        if (token == null || token.isEmpty()) {
            return false;
        }
        String simple = token.substring(token.lastIndexOf('.') + 1);
        String file = root.record().file();
        String type = file.endsWith(".java")
                ? file.substring(file.lastIndexOf('/') + 1, file.length() - ".java".length())
                : null;
        return simple.equals(type)
                || token.equals(root.record().packageName())
                || root.record().message().contains(token);
    }

    private static String fileOf(DiagnosticRecord record, Map<String, String> moduleDirectories) {
        if (!DiagnosticRecord.NONE.equals(record.file())) {
            return record.file();
        }
        String directory = moduleDirectories.get(record.projectKey());
        return directory == null || directory.isEmpty() || directory.equals(".") ? "pom.xml" : directory + "/pom.xml";
    }

    /** {@return the serialized group of one file, split by records when it exceeds the chunk bound} */
    private static List<Group> groups(String file, List<Item> items, Sources sources, int context, int chunkBytes) {
        String module = items.get(0).record().module();
        List<Group> parts = new ArrayList<>();
        List<Item> part = new ArrayList<>();
        List<Region> regions = new ArrayList<>();
        List<String> serialized = new ArrayList<>();
        int bytes = 0;
        for (Item item : items) {
            Region region = sources.region(file, item.record().line(), context);
            String record = record(item, region);
            int size = record.getBytes(StandardCharsets.UTF_8).length + 2;
            if (!part.isEmpty() && bytes + size + 256 > chunkBytes) {
                parts.add(group(file, module, part, regions, serialized));
                part = new ArrayList<>();
                regions = new ArrayList<>();
                serialized = new ArrayList<>();
                bytes = 0;
            }
            part.add(item);
            regions.add(region);
            serialized.add(record);
            bytes += size;
        }
        parts.add(group(file, module, part, regions, serialized));
        return parts;
    }

    private static Group group(
            String file, String module, List<Item> items, List<Region> regions, List<String> records) {
        long roots = items.stream().filter(Item::root).count();
        String line = "{\"type\": \"file\", \"file\": " + DiagnosticsReport.string(file) + ", \"module\": "
                + DiagnosticsReport.string(module) + ", \"roots\": " + roots + ", \"cascades\": "
                + (items.size() - roots) + ", \"records\": [" + String.join(", ", records) + "]}";
        return new Group(file, module, List.copyOf(items), new ArrayList<>(regions), line);
    }

    private static String record(Item item, Region region) {
        DiagnosticRecord r = item.record();
        StringBuilder out = new StringBuilder(256)
                .append("{\"kind\": ")
                .append(item.root() ? "\"ROOT\"" : "\"CASCADE\"")
                .append(", \"explains\": ")
                .append(item.explains())
                .append(", \"tool\": ")
                .append(DiagnosticsReport.string(r.tool()))
                .append(", \"rule\": ")
                .append(DiagnosticsReport.string(r.code()))
                .append(", \"severity\": ")
                .append(DiagnosticsReport.string(r.severity()))
                .append(", \"phase\": ")
                .append(DiagnosticsReport.string(r.phase()))
                .append(", \"line\": ")
                .append(r.line())
                .append(", \"column\": ")
                .append(r.column())
                .append(", \"message\": ")
                .append(DiagnosticsReport.string(r.message()));
        if (region != null) {
            out.append(", \"context\": {\"start\": ")
                    .append(region.start())
                    .append(", \"lines\": [")
                    .append(region.lines().stream()
                            .map(DiagnosticsReport::string)
                            .collect(Collectors.joining(", ")))
                    .append("]}");
        }
        return out.append('}').toString();
    }

    /** {@return the groups packed into chunks of at most {@code chunkBytes} (a larger single group stays alone)} */
    private static List<List<Group>> pack(List<Group> groups, int chunkBytes) {
        List<List<Group>> chunks = new ArrayList<>();
        List<Group> chunk = new ArrayList<>();
        int bytes = 0;
        for (Group group : groups) {
            int size = group.line().getBytes(StandardCharsets.UTF_8).length + 1;
            if (!chunk.isEmpty() && bytes + size > chunkBytes) {
                chunks.add(chunk);
                chunk = new ArrayList<>();
                bytes = 0;
            }
            chunk.add(group);
            bytes += size;
        }
        if (!chunk.isEmpty()) {
            chunks.add(chunk);
        }
        return chunks;
    }

    private static Summary write(
            Path directory,
            List<List<Group>> chunks,
            List<Entry> selected,
            Settings settings,
            int files,
            List<Item> items)
            throws IOException {
        int chunkBytes = settings.chunkBytes();
        Path chunkDirectory = directory.resolve(CHUNKS);
        Files.createDirectories(chunkDirectory);
        try (var old = Files.list(chunkDirectory)) {
            for (Path stale : old.toList()) {
                Files.deleteIfExists(stale);
            }
        }
        long roots = selected.stream().filter(e -> !e.record().cascade()).count();
        StringBuilder index = new StringBuilder();
        // streamed: a census-size fix-pack exceeds what one String (or its UTF-8 bytes) can hold
        try (Writer jsonl = Files.newBufferedWriter(directory.resolve(JSONL), StandardCharsets.UTF_8)) {
            jsonl.append(header(chunks.size(), files, roots, selected.size() - roots, settings));
            for (int c = 0; c < chunks.size(); c++) {
                writeChunk(chunkDirectory, jsonl, index, c, chunks);
            }
        }
        Files.writeString(
                directory.resolve(MARKDOWN),
                indexMarkdown(chunks.size(), files, roots, selected.size() - roots, chunkBytes, index, items),
                StandardCharsets.UTF_8);
        return new Summary(chunks.size(), files, (int) roots, (int) (selected.size() - roots), directory);
    }

    private static String header(int chunks, int files, long roots, long cascades, Settings settings) {
        return new StringBuilder()
                .append("{\"type\": \"fixpack\", \"schema\": ")
                .append(DiagnosticsReport.string(SCHEMA))
                .append(", \"chunks\": ")
                .append(chunks)
                .append(", \"files\": ")
                .append(files)
                .append(", \"roots\": ")
                .append(roots)
                .append(", \"cascades\": ")
                .append(cascades)
                .append(", \"chunkBytes\": ")
                .append(settings.chunkBytes())
                .append(", \"context\": ")
                .append(settings.context())
                .append(", \"severities\": [")
                .append(settings.severities().stream()
                        .sorted()
                        .map(DiagnosticsReport::string)
                        .collect(Collectors.joining(", ")))
                .append("]}\n")
                .toString();
    }

    /** Writes chunk {@code c}: its JSONL and markdown files, its lines in FIXPACK.jsonl and its index row. */
    private static void writeChunk(
            Path chunkDirectory, Writer jsonl, StringBuilder index, int c, List<List<Group>> chunks)
            throws IOException {
        List<Group> chunk = chunks.get(c);
        String body = chunk.stream().map(g -> g.line() + '\n').collect(Collectors.joining());
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String name = String.format("FIXPACK-%04d", c + 1);
        Files.write(chunkDirectory.resolve(name + ".jsonl"), bytes);
        String sha256 = sha256(bytes);
        Set<String> touched = new LinkedHashSet<>();
        chunk.forEach(g -> touched.add(g.file()));
        long chunkRoots = chunk.stream()
                .flatMap(g -> g.items().stream())
                .filter(Item::root)
                .count();
        long chunkRecords = chunk.stream().mapToLong(g -> g.items().size()).sum();
        StringBuilder line = new StringBuilder(256)
                .append("{\"type\": \"chunk\", \"chunk\": ")
                .append(c + 1)
                .append(", \"name\": ")
                .append(DiagnosticsReport.string(name))
                .append(", \"bytes\": ")
                .append(bytes.length)
                .append(", \"sha256\": ")
                .append(DiagnosticsReport.string(sha256))
                .append(", \"roots\": ")
                .append(chunkRoots)
                .append(", \"cascades\": ")
                .append(chunkRecords - chunkRoots)
                .append(", \"files\": [")
                .append(touched.stream().map(DiagnosticsReport::string).collect(Collectors.joining(", ")))
                .append("]}\n");
        jsonl.append(line).append(body);
        Files.writeString(
                chunkDirectory.resolve(name + ".md"),
                chunkMarkdown(c + 1, chunks.size(), chunk, sha256),
                StandardCharsets.UTF_8);
        index.append("| ")
                .append(c + 1)
                .append(" | ")
                .append(touched.size())
                .append(" | ")
                .append(chunkRoots)
                .append(" | ")
                .append(chunkRecords - chunkRoots)
                .append(" | ")
                .append(bytes.length)
                .append(" | `")
                .append(sha256)
                .append("` | ")
                .append(touched.stream().limit(3).map(f -> '`' + f + '`').collect(Collectors.joining(", ")))
                .append(touched.size() > 3 ? ", ..." : "")
                .append(" |\n");
    }

    private static String indexMarkdown(
            int chunks, int files, long roots, long cascades, int chunkBytes, CharSequence table, List<Item> items) {
        StringBuilder out = new StringBuilder("# Fix-pack\n\n")
                .append("Schema `")
                .append(SCHEMA)
                .append("`. ")
                .append(chunks)
                .append(" chunk(s) of at most ")
                .append(chunkBytes)
                .append(" bytes; ")
                .append(files)
                .append(" file(s); ")
                .append(roots)
                .append(" ROOT and ")
                .append(cascades)
                .append(" CASCADE record(s).\n\n")
                .append("Fix ROOT records first (chunks are in that order); CASCADE records name a symbol of a failed")
                .append(" upstream module and usually disappear once its roots are fixed.\n\n")
                .append("| chunk | files | roots | cascades | bytes | sha256 | files touched |\n")
                .append("|---|---|---|---|---|---|---|\n")
                .append(table)
                .append("\n## Top roots by explained cascades\n\n")
                .append(
                        "| explains | module explains | file:line | tool | rule | message |\n|---|---|---|---|---|---|\n");
        items.stream()
                .filter(Item::root)
                .sorted(ORDER)
                .limit(TOP_ROOTS)
                .forEach(i -> out.append("| ")
                        .append(i.explains())
                        .append(" | ")
                        .append(i.moduleExplains())
                        .append(" | `")
                        .append(i.record().file())
                        .append(':')
                        .append(i.record().line())
                        .append("` | ")
                        .append(i.record().tool())
                        .append(" | ")
                        .append(i.record().code())
                        .append(" | ")
                        .append(cut(i.record().message().replace('|', '/').replace('\n', ' ')))
                        .append(" |\n"));
        return out.toString();
    }

    private static String chunkMarkdown(int number, int total, List<Group> chunk, String sha256) {
        StringBuilder out = new StringBuilder("# Fix-pack chunk ")
                .append(number)
                .append('/')
                .append(total)
                .append("\n\nsha256 of `chunks/FIXPACK-")
                .append(String.format("%04d", number))
                .append(".jsonl`: `")
                .append(sha256)
                .append("`\n\nFix every ROOT record below; the files are independent of each other. CASCADE")
                .append(" records are listed for context only.\n");
        for (Group group : chunk) {
            out.append("\n## `")
                    .append(group.file())
                    .append("` (")
                    .append(group.module())
                    .append(")\n");
            for (int i = 0; i < group.items().size(); i++) {
                Item item = group.items().get(i);
                DiagnosticRecord r = item.record();
                out.append("\n- **")
                        .append(item.root() ? "ROOT" : "CASCADE")
                        .append("** ")
                        .append(r.severity())
                        .append(' ')
                        .append(r.tool())
                        .append(" `")
                        .append(r.code())
                        .append("` line ")
                        .append(r.line())
                        .append(r.column() > 0 ? ":" + r.column() : "")
                        .append(item.explains() > 0 ? " (explains " + item.explains() + " cascade(s))" : "")
                        .append(": ")
                        .append(r.message().replace("\n", " "))
                        .append('\n');
                appendRegion(out, group.regions().get(i), r.line());
            }
        }
        return out.toString();
    }

    /** Appends the source lines as a fenced block, numbered, the record's line marked with {@code >}. */
    private static void appendRegion(StringBuilder out, Region region, int line) {
        if (region == null) {
            return;
        }
        out.append("\n  ```\n");
        for (int n = 0; n < region.lines().size(); n++) {
            int number = region.start() + n;
            out.append("  ")
                    .append(number == line ? '>' : ' ')
                    .append(String.format("%5d| ", number))
                    .append(region.lines().get(n))
                    .append('\n');
        }
        out.append("  ```\n");
    }

    private static String cut(String text) {
        return text.length() > MAX_LINE ? text.substring(0, MAX_LINE) + "..." : text;
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Source lines around a position. */
    private record Region(int start, List<String> lines) {}

    /** Source file lines, read once per file; undecodable bytes are replaced. */
    private static final class Sources {
        private final Path root;
        private final Map<String, List<String>> lines = new HashMap<>();

        Sources(Path root) {
            this.root = root;
        }

        Region region(String file, int line, int context) {
            if (line <= 0) {
                return null;
            }
            List<String> all = lines.computeIfAbsent(file, this::read);
            if (all.isEmpty() || line > all.size()) {
                return null;
            }
            int start = Math.max(1, line - context);
            int end = Math.min(all.size(), line + context);
            return new Region(
                    start,
                    all.subList(start - 1, end).stream().map(FixPack::cut).toList());
        }

        private List<String> read(String file) {
            try {
                Path path = root.resolve(file);
                if (!Files.isRegularFile(path)) {
                    return List.of();
                }
                String text = StandardCharsets.UTF_8
                        .newDecoder()
                        .onMalformedInput(CodingErrorAction.REPLACE)
                        .onUnmappableCharacter(CodingErrorAction.REPLACE)
                        .decode(ByteBuffer.wrap(Files.readAllBytes(path)))
                        .toString();
                return List.of(text.split("\\r?\\n", -1));
            } catch (IOException | RuntimeException e) {
                return List.of();
            }
        }
    }
}
