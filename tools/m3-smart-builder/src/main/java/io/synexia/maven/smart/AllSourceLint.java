/*
 * SPDX-License-Identifier: Apache-2.0
 */
package io.synexia.maven.smart;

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
        Path base = projectBase.toAbsolutePath().normalize();
        Path root = sourceRoot.toAbsolutePath().normalize();
        if (!root.startsWith(base) || root.equals(base)) {
            throw new IOException("source root must be beneath project base");
        }
        Path cursor = base;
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
        int scanned = 0;
        try (var manager = compiler.getStandardFileManager(null, Locale.ROOT, StandardCharsets.UTF_8)) {
            for (Path file : sources) {
                // Each source file has its own parse task: a broken file cannot stop later files.
                DiagnosticCollector<JavaFileObject> collector = new DiagnosticCollector<>();
                var units = manager.getJavaFileObjectsFromPaths(List.of(file));
                JavacTask task = (JavacTask) compiler.getTask(null, manager, collector,
                        List.of("-proc:none", "-Xlint:all"), null, units);
                try {
                    task.parse();
                } catch (RuntimeException failure) {
                    throw new IOException("javac parser failed on " + realRoot.relativize(file), failure);
                }
                scanned++;
                for (Diagnostic<? extends JavaFileObject> diagnostic : collector.getDiagnostics()) {
                    if (diagnostic.getKind() != Diagnostic.Kind.ERROR
                            && diagnostic.getKind() != Diagnostic.Kind.WARNING
                            && diagnostic.getKind() != Diagnostic.Kind.MANDATORY_WARNING) continue;
                    if (problems.size() >= MAX_DIAGNOSTICS) throw new IOException("diagnostic limit exceeded");
                    String path = realRoot.relativize(file).toString().replace('\\', '/');
                    problems.add(new Problem(path, diagnostic.getLineNumber(),
                            diagnostic.getColumnNumber(), diagnostic.getKind().name(),
                            diagnostic.getCode(), diagnostic.getMessage(Locale.ROOT)));
                }
            }
        }
        problems.sort(Comparator.comparing(Problem::path).thenComparingLong(Problem::line)
                .thenComparingLong(Problem::column).thenComparing(Problem::code));
        return new Result(scanned, List.copyOf(problems));
    }

    public record Problem(String path, long line, long column, String severity, String code, String message) {
        String json() {
            return "{\"path\":" + TinyJson.quote(path) + ",\"line\":" + line
                    + ",\"column\":" + column + ",\"severity\":" + TinyJson.quote(severity)
                    + ",\"code\":" + TinyJson.quote(code)
                    + ",\"message\":" + TinyJson.quote(message) + "}";
        }
    }

    public record Result(int scannedFiles, List<Problem> diagnostics) {
        public long errors() {
            return diagnostics.stream().filter(d -> "ERROR".equals(d.severity())).count();
        }
        public String json() {
            StringBuilder out = new StringBuilder("{\"schema\":\"m3.smart.lint-all.v1\",")
                    .append("\"scope\":\"independent-java-syntax\",")
                    .append("\"completeSemanticAnalysis\":false,")
                    .append("\"scannedFiles\":").append(scannedFiles)
                    .append(",\"errors\":").append(errors())
                    .append(",\"diagnostics\":[");
            for (int i = 0; i < diagnostics.size(); i++) {
                if (i > 0) out.append(',');
                out.append(diagnostics.get(i).json());
            }
            return out.append("]}\n").toString();
        }
    }
}
