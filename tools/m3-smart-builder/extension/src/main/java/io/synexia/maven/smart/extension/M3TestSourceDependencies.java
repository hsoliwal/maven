// SPDX-License-Identifier: Apache-2.0
package io.synexia.maven.smart.extension;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.util.Elements;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;

/** Source-level dependencies for a qualified Maven Java 17 test compiler execution. */
final class M3TestSourceDependencies {
    private static final int MAX_SOURCE_BYTES = 4 << 20;
    private static final int MAX_ANALYSIS_BYTES = 32 << 20;
    private static final int MAX_OCCURRENCES = 250_000;
    private static final Set<ElementKind> SUPPORTED = Set.of(
            ElementKind.ANNOTATION_TYPE, ElementKind.CLASS, ElementKind.ENUM, ElementKind.INTERFACE,
            ElementKind.RECORD, ElementKind.CONSTRUCTOR, ElementKind.ENUM_CONSTANT, ElementKind.FIELD,
            ElementKind.METHOD, ElementKind.RECORD_COMPONENT);

    private M3TestSourceDependencies() { }

    /** Consumers and providers use relative source identities with test/ or main/ scope. */
    record Occurrence(String consumer, String provider, String declaringBinary, String symbolKind,
                      String symbol, String syntaxKind, long line, long column) implements Comparable<Occurrence> {
        private static final Comparator<Occurrence> ORDER = Comparator.comparing(Occurrence::consumer)
                .thenComparing(Occurrence::provider).thenComparing(Occurrence::declaringBinary)
                .thenComparing(Occurrence::symbolKind).thenComparing(Occurrence::symbol)
                .thenComparing(Occurrence::syntaxKind).thenComparingLong(Occurrence::line)
                .thenComparingLong(Occurrence::column);

        String row() {
            return String.join("\t", consumer, provider, declaringBinary, symbolKind, symbol, syntaxKind,
                    Long.toString(line), Long.toString(column));
        }

        @Override
        public int compareTo(Occurrence other) {
            return ORDER.compare(this, other);
        }
    }

    static Set<String> affectedTestSources(List<Occurrence> prior, Set<String> edited) {
        Map<String, Set<String>> reverse = new HashMap<>();
        for (Occurrence reference : prior) {
            if (reference.provider().startsWith("test/")) {
                reverse.computeIfAbsent(reference.provider().substring(5), ignored -> new TreeSet<>())
                        .add(reference.consumer());
            }
        }
        Set<String> affected = new TreeSet<>(edited);
        var queue = new ArrayDeque<>(affected);
        while (!queue.isEmpty()) {
            for (String consumer : reverse.getOrDefault(queue.remove(), Set.of())) {
                if (affected.add(consumer)) queue.add(consumer);
            }
        }
        return Set.copyOf(affected);
    }

    static List<Occurrence> refresh(List<Occurrence> prior, Set<String> attributed,
                                    List<Occurrence> replacement) throws IOException {
        var result = new TreeSet<Occurrence>();
        for (Occurrence row : prior) {
            if (!attributed.contains(row.consumer())) result.add(row);
        }
        for (Occurrence row : replacement) {
            if (!attributed.contains(row.consumer()) || !result.add(row)) {
                throw new IOException("Unexpected replacement dependency occurrence");
            }
        }
        if (result.size() > MAX_OCCURRENCES) throw new IOException("Test dependency catalogue budget exceeded");
        return List.copyOf(result);
    }

    static List<Occurrence> attribute(Path sourceRoot, Map<String, String> observedSources, Set<String> selected,
            List<Path> orderedClasspath, Map<String, String> compiledOwners) throws IOException {
        if (selected.isEmpty() || !observedSources.keySet().containsAll(selected) || orderedClasspath.isEmpty()) {
            throw new IOException("No sealed Maven test sources or classpath");
        }
        var compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) throw new IOException("JDK compiler unavailable");
        List<JavaFileObject> files = new ArrayList<>();
        Map<URI, String> logicalByUri = new HashMap<>();
        long totalBytes = 0;
        for (String name : new TreeSet<>(selected)) {
            Path path = checkedSource(sourceRoot, name);
            byte[] bytes;
            try (var stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                bytes = stream.readNBytes(MAX_SOURCE_BYTES + 1);
            }
            totalBytes += bytes.length;
            if (bytes.length > MAX_SOURCE_BYTES || totalBytes > MAX_ANALYSIS_BYTES
                    || !observedSources.get(name).equals(digest(bytes))) {
                throw new IOException("Test attribution input is outside its verified content scope");
            }
            String code = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            logicalByUri.put(path.toUri(), name);
            files.add(new SimpleJavaFileObject(path.toUri(), JavaFileObject.Kind.SOURCE) {
                @Override
                public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                    return code;
                }
            });
        }

        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var occurrences = new TreeSet<Occurrence>();
        try (var manager = compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            manager.setLocationFromPaths(StandardLocation.CLASS_PATH, orderedClasspath);
            manager.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
            JavacTask task = (JavacTask) compiler.getTask(null, manager, diagnostics,
                    List.of("--release", "17", "-proc:none", "-implicit:none"), null, files);
            List<CompilationUnitTree> units = new ArrayList<>();
            task.parse().forEach(units::add);
            task.analyze();
            if (units.size() != selected.size() || diagnostics.getDiagnostics().stream()
                    .anyMatch(diagnostic -> diagnostic.getKind() == Diagnostic.Kind.ERROR)) {
                throw new IOException("Original test compiler context could not resolve the selected Java sources");
            }
            Trees trees = Trees.instance(task);
            Elements elements = task.getElements();
            for (CompilationUnitTree unit : units) {
                String consumer = logicalByUri.get(unit.getSourceFile().toUri());
                if (consumer == null || unit.getModule() != null) {
                    throw new IOException("Compiler visited a source outside the sealed test scope");
                }
                new Occurrences(unit, consumer, trees, elements, logicalByUri, compiledOwners, occurrences)
                        .scan(unit, null);
                if (occurrences.size() > MAX_OCCURRENCES) {
                    throw new IOException("Test dependency catalogue budget exceeded");
                }
            }
        }
        return List.copyOf(occurrences);
    }

    private static Path checkedSource(Path root, String name) throws IOException {
        Path relative = Path.of(name);
        if (relative.isAbsolute() || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0 || !name.endsWith(".java")) {
            throw new IOException("Nonportable test source path");
        }
        Path path = root;
        for (Path part : relative) {
            if (part.toString().equals(".") || part.toString().equals("..")) {
                throw new IOException("Test source path escapes its owner");
            }
            path = path.resolve(part);
            if (Files.isSymbolicLink(path) || !path.toRealPath().equals(path)) {
                throw new IOException("Test source resolves through an alias");
            }
        }
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Test source is not an ordinary file");
        }
        return path;
    }

    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static final class Occurrences extends TreePathScanner<Void, Void> {
        private final CompilationUnitTree unit;
        private final String consumer;
        private final Trees trees;
        private final Elements elements;
        private final Map<URI, String> logicalByUri;
        private final Map<String, String> compiledOwners;
        private final Set<Occurrence> output;
        private int importDepth;

        Occurrences(CompilationUnitTree unit, String consumer, Trees trees, Elements elements,
                    Map<URI, String> logicalByUri, Map<String, String> compiledOwners, Set<Occurrence> output) {
            this.unit = unit;
            this.consumer = consumer;
            this.trees = trees;
            this.elements = elements;
            this.logicalByUri = logicalByUri;
            this.compiledOwners = compiledOwners;
            this.output = output;
        }

        private void inspect(Tree tree) {
            Element target = trees.getElement(getCurrentPath());
            if (target == null || !SUPPORTED.contains(target.getKind())) return;
            Element declaration = target;
            while (declaration != null && !(declaration instanceof TypeElement)) {
                declaration = declaration.getEnclosingElement();
            }
            if (!(declaration instanceof TypeElement type)) return;
            String binary = elements.getBinaryName(type).toString();
            TreePath declarationPath = trees.getPath(type);
            String provider;
            if (declarationPath == null) {
                provider = compiledOwners.get(binary);
            } else {
                String source = logicalByUri.get(declarationPath.getCompilationUnit().getSourceFile().toUri());
                provider = source == null ? null : "test/" + source;
            }
            if (provider == null || provider.equals("test/" + consumer)) return;
            long offset = trees.getSourcePositions().getStartPosition(unit, tree);
            if (offset < 0) return;
            output.add(new Occurrence(consumer, provider, binary, target.getKind().name(),
                    target.getSimpleName().toString(), importDepth > 0 ? "IMPORT" : tree.getKind().name(),
                    unit.getLineMap().getLineNumber(offset), unit.getLineMap().getColumnNumber(offset)));
        }

        @Override
        public Void visitImport(ImportTree tree, Void unused) {
            importDepth++;
            try {
                return super.visitImport(tree, unused);
            } finally {
                importDepth--;
            }
        }

        @Override
        public Void visitIdentifier(IdentifierTree tree, Void unused) {
            inspect(tree);
            return super.visitIdentifier(tree, unused);
        }

        @Override
        public Void visitMemberSelect(MemberSelectTree tree, Void unused) {
            inspect(tree);
            return super.visitMemberSelect(tree, unused);
        }

        @Override
        public Void visitMemberReference(MemberReferenceTree tree, Void unused) {
            inspect(tree);
            return super.visitMemberReference(tree, unused);
        }

        @Override
        public Void visitNewClass(NewClassTree tree, Void unused) {
            inspect(tree);
            return super.visitNewClass(tree, unused);
        }
    }
}
