/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

// SPDX-License-Identifier: Apache-2.0
package io.synexia.maven.smart;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.util.JavacTask;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.HexFormat;
import java.security.MessageDigest;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;

/**
 * Read-only, independently parsed Java source inventory. This is intentionally syntax-only:
 * dependency failures in one module cannot conceal parse errors in another source file.
 */
public final class AllSourceLint {
    private static final int MAX_FILES = 100_000;
    private static final int MAX_DIRECTORIES = 100_000;
    private static final int MAX_DIAGNOSTICS = 100_000;
    private static final long MAX_FILE_BYTES = 4L * 1024 * 1024;

    private AllSourceLint() { }

    public static Result scan(Path projectBase, Path sourceRoot) throws IOException {
        return scan(projectBase, sourceRoot, AllSourceSelection.of(null, null, null));
    }

    public static Result scan(Path projectBase, Path sourceRoot, AllSourceSelection selection) throws IOException {
        if (selection == null) throw new IllegalArgumentException("lint selection required");
        Path base = projectBase.toAbsolutePath().normalize();
        Path root = sourceRoot.toAbsolutePath().normalize();
        if (!root.startsWith(base)) {
            throw new IOException("source root must be at or beneath project base");
        }
        Path cursor = base;
        if (Files.isSymbolicLink(cursor)) throw new IOException("symbolic-link project root");
        for (Path segment : base.relativize(root)) {
            cursor = cursor.resolve(segment);
            if (Files.isSymbolicLink(cursor)) throw new IOException("symbolic link in source root");
        }
        Path realBase = base.toRealPath();
        Path realRoot = root.toRealPath();
        if (!realRoot.startsWith(realBase)
                || !Files.isDirectory(realRoot, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("source root is not an ordinary project directory");
        }
        List<Path> sources = new ArrayList<>();
        int[] directories = {0};
        Files.walkFileTree(realRoot, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes)
                    throws IOException {
                if (Files.isSymbolicLink(directory)) throw new IOException("symbolic-link directory");
                if (++directories[0] > MAX_DIRECTORIES) throw new IOException("directory limit exceeded");
                if (!directory.equals(realRoot)) {
                    String name = directory.getFileName().toString();
                    if (name.equals(".git") || name.equals("target") || name.equals("build")) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                }
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                if (Files.isSymbolicLink(file)) throw new IOException("symbolic-link source");
                if (file.getFileName().toString().endsWith(".java")) {
                    if (!attributes.isRegularFile() || attributes.size() > MAX_FILE_BYTES) {
                        throw new IOException("source exceeds per-file bound or is not regular");
                    }
                    if (sources.size() == MAX_FILES) throw new IOException("source-file limit exceeded");
                    sources.add(file);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        sources.sort(Comparator.comparing(file -> realRoot.relativize(file).toString()));
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) throw new IOException("JDK compiler is required for lint-all");
        List<Problem> problems = new ArrayList<>();
        List<FileFact> sourceFacts = new ArrayList<>();
        MessageDigest sourceDigest = Hashes.digest();
        int matchedPaths = 0, scanned = 0, unknownPackages = 0;
        try (var manager = compiler.getStandardFileManager(null, Locale.ROOT, StandardCharsets.UTF_8)) {
            for (Path file : sources) {
                String path = realRoot.relativize(file).toString().replace('\\', '/');
                if (!selection.includesPath(path)) continue;
                matchedPaths++;
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                        || Files.size(file) > MAX_FILE_BYTES) throw new IOException("source changed during scan");
                // Each source file has its own parse task: a broken file cannot stop later files.
                String sourceHashBefore = Hashes.sha256(file);
                long sourceBytes = Files.size(file);
                DiagnosticCollector<JavaFileObject> collector = new DiagnosticCollector<>();
                var units = manager.getJavaFileObjectsFromPaths(List.of(file));
                JavacTask task = (JavacTask) compiler.getTask(null, manager, collector,
                        List.of("-proc:none", "-Xlint:all", "-Xmaxerrs",
                                Integer.toString(MAX_DIAGNOSTICS), "-Xmaxwarns",
                                Integer.toString(MAX_DIAGNOSTICS)), null, units);
                String packageName = "";
                try {
                    for (CompilationUnitTree unit : task.parse()) {
                        if (unit.getPackageName() != null) packageName = unit.getPackageName().toString();
                    }
                } catch (RuntimeException failure) {
                    throw new IOException("javac parser failed on " + path, failure);
                }
                boolean packageIdentityKnown = validPackageName(packageName);
                String sourceHashAfter = Hashes.sha256(file);
                if (!sourceHashBefore.equals(sourceHashAfter) || Files.size(file) != sourceBytes) {
                    throw new IOException("source bytes changed during source-wide lint: " + path);
                }
                if (!selection.includesPackage(packageName)) {
                    if (!packageIdentityKnown && selection.restrictsPackages()) {
                        unknownPackages++;
                    }
                    continue;
                }
                scanned++;
                sourceFacts.add(new FileFact(path, packageName, packageIdentityKnown, sourceBytes, sourceHashAfter));
                sourceDigest.update(path.getBytes(StandardCharsets.UTF_8));
                sourceDigest.update((byte) 0);
                sourceDigest.update(sourceHashAfter.getBytes(StandardCharsets.US_ASCII));
                sourceDigest.update((byte) '\n');
                for (Diagnostic<? extends JavaFileObject> diagnostic : collector.getDiagnostics()) {
                    if (diagnostic.getKind() != Diagnostic.Kind.ERROR
                            && diagnostic.getKind() != Diagnostic.Kind.WARNING
                            && diagnostic.getKind() != Diagnostic.Kind.MANDATORY_WARNING) continue;
                    if (problems.size() >= MAX_DIAGNOSTICS) throw new IOException("diagnostic limit exceeded");
                    String code = diagnostic.getCode() == null ? "unknown" : diagnostic.getCode();
                    problems.add(new Problem(path, packageName, packageIdentityKnown, diagnostic.getLineNumber(),
                            diagnostic.getColumnNumber(), diagnostic.getKind().name(),
                            code, diagnostic.getMessage(Locale.ROOT)));
                }
            }
        }
        problems.sort(Comparator.comparing(Problem::path).thenComparingLong(Problem::line)
                .thenComparingLong(Problem::column).thenComparing(Problem::code));
        return new Result(sources.size(), matchedPaths, scanned, unknownPackages,
                selection, HexFormat.of().formatHex(sourceDigest.digest()),
                List.copyOf(sourceFacts), List.copyOf(problems));
    }

    /** True for an absent (default) package or a syntactically valid Java qualified name. */
    private static boolean validPackageName(String name) {
        if (name.isEmpty()) return true;
        for (String segment : name.split("\\.", -1)) {
            if (segment.isEmpty() || !Character.isJavaIdentifierStart(segment.codePointAt(0))) return false;
            for (int i = Character.charCount(segment.codePointAt(0)); i < segment.length();) {
                int cp = segment.codePointAt(i);
                if (!Character.isJavaIdentifierPart(cp)) return false;
                i += Character.charCount(cp);
            }
        }
        return true;
    }

    public record FileFact(String path, String packageName, boolean packageIdentityKnown,
                           long bytes, String sha256) {
        String json() {
            return "{\"path\":" + TinyJson.quote(path) + ",\"package\":" + TinyJson.quote(packageName)
                    + ",\"packageIdentityKnown\":" + packageIdentityKnown
                    + ",\"bytes\":" + bytes + ",\"sha256\":" + TinyJson.quote(sha256) + "}";
        }
    }

    public record Problem(String path, String packageName, boolean packageIdentityKnown,
                          long line, long column, String severity, String code, String message) {
        String json() {
            return "{\"path\":" + TinyJson.quote(path) + ",\"package\":" + TinyJson.quote(packageName)
                    + ",\"packageIdentityKnown\":" + packageIdentityKnown
                    + ",\"line\":" + line + ",\"column\":" + column
                    + ",\"severity\":" + TinyJson.quote(severity)
                    + ",\"code\":" + TinyJson.quote(code)
                    + ",\"message\":" + TinyJson.quote(message) + "}";
        }
    }

    public record Result(int discoveredFiles, int matchedPaths, int scannedFiles,
                         int unresolvedPackageFiles, AllSourceSelection selection,
                         String sourceDigest, List<FileFact> sourceFiles, List<Problem> diagnostics) {
        public Result {
            sourceFiles = List.copyOf(sourceFiles);
            diagnostics = List.copyOf(diagnostics);
            if (sourceFiles.size() != scannedFiles) throw new IllegalArgumentException("invalid source coverage");
        }
        public long errors() {
            return diagnostics.stream().filter(d -> "ERROR".equals(d.severity())).count();
        }

        /** Group by compiler diagnostic code, not a speculative shared root cause. */
        private String groupedCodesJson() {
            Map<String, List<Problem>> groups = new TreeMap<>();
            for (Problem problem : diagnostics) {
                groups.computeIfAbsent(problem.code(), key -> new ArrayList<>()).add(problem);
            }
            StringBuilder out = new StringBuilder("[");
            for (var entry : groups.entrySet()) {
                if (out.length() > 1) out.append(',');
                TreeSet<String> files = new TreeSet<>();
                for (Problem p : entry.getValue()) files.add(p.path());
                out.append("{\"code\":").append(TinyJson.quote(entry.getKey()))
                        .append(",\"count\":").append(entry.getValue().size())
                        .append(",\"files\":").append(files.size()).append('}');
            }
            return out.append(']').toString();
        }

        public String json() {
            StringBuilder out = new StringBuilder("{\"schema\":\"m3.smart.lint-all.v2\",")
                    .append("\"scope\":\"independent-java-syntax\",")
                    .append("\"completeSemanticAnalysis\":false,")
                    .append("\"selection\":").append(selection.json())
                    .append(",\"discoveredFiles\":").append(discoveredFiles)
                    .append(",\"matchedPaths\":").append(matchedPaths)
                    .append(",\"scannedFiles\":").append(scannedFiles)
                    .append(",\"sourceDigestSha256\":").append(TinyJson.quote(sourceDigest))
                    .append(",\"unresolvedPackageFiles\":").append(unresolvedPackageFiles)
                    .append(",\"errors\":").append(errors())
                    .append(",\"diagnosticCodeGroups\":").append(groupedCodesJson())
                    .append(",\"sourceFiles\":[");
            for (int i = 0; i < sourceFiles.size(); i++) {
                if (i > 0) out.append(',');
                out.append(sourceFiles.get(i).json());
            }
            out.append("],\"diagnostics\":[");
            for (int i = 0; i < diagnostics.size(); i++) {
                if (i > 0) out.append(',');
                out.append(diagnostics.get(i).json());
            }
            return out.append("]}\n").toString();
        }
    }
}
