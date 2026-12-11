/*
 * SPDX-FileCopyrightText: 2026 Hitesh Soliwal and Contributors to the Synexia Project
 * SPDX-License-Identifier: Apache-2.0
 */
package io.synexia.maven.smart.extension;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.model.Resource;
import org.apache.maven.model.io.xpp3.MavenXpp3Writer;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.PluginParameterExpressionEvaluator;
import org.apache.maven.project.MavenProject;
import org.codehaus.plexus.util.xml.Xpp3Dom;
import io.synexia.maven.polyglot.ModuleStateDb;

/** Content evidence for a known Maven goal. Metadata alone never authorizes reuse. */
final class M3LifecycleFingerprint {
    private static final String DOMAIN = "m3.maven.lifecycle.v1";
    private static final String TEST_COMPILE_CONTEXT_DOMAIN = "m3.maven.test-compile.context.v1";
    private static final Path TEST_JAVA_ROOT = Path.of("src", "test", "java");
    private static final long MAX_BYTES = 16L << 30;
    private static final int MAX_PATHS = 262_144;
    private final MessageDigest digest = sha256();
    private final MessageDigest contextDigest;
    private final List<TestJavaSource> testJavaSources;
    private long bytes;
    private int paths;
    private int hashedFiles;
    // Thread-confined scratch for this fingerprint only; initialized only when
    // a real file is visited, never retained by the module's persistent DB.
    private byte[] fileReadBuffer;
    private MessageDigest fileSha;

    /** Exact successful content observations; no timestamps or cached bytes substitute for SHA-256. */
    record Evidence(String digest, int filesHashed, long payloadBytesRead) {}

    /** One ordinary Java file in the module's standard test source tree. */
    record TestJavaSource(String path, long size, String sha256) {}

    /** Complete evidence and context captured over the same input observation. */
    record TestCompileEvidence(Evidence fullEvidence, String effectiveContextSha256,
            List<TestJavaSource> testJavaSources) {
        TestCompileEvidence {
            testJavaSources = List.copyOf(testJavaSources);
        }
    }

    private M3LifecycleFingerprint() { this(false); }

    private M3LifecycleFingerprint(boolean testCompile) {
        contextDigest = testCompile ? sha256() : null;
        testJavaSources = testCompile ? new ArrayList<>() : List.of();
        if (contextDigest != null) {
            frame(contextDigest, TEST_COMPILE_CONTEXT_DOMAIN.getBytes(StandardCharsets.UTF_8));
        }
        text(DOMAIN);
    }

    static String key(MojoExecution execution) {
        M3LifecycleFingerprint value = new M3LifecycleFingerprint();
        value.text(execution.getGroupId());
        value.text(execution.getArtifactId());
        value.text(execution.getGoal());
        value.text(execution.getExecutionId());
        value.text(execution.getLifecyclePhase());
        return "lifecycle-" + value.finish();
    }

    static String inputs(MavenSession session, MojoExecution execution, List<Path> dependencies,
            List<Path> goalInputs) throws IOException {
        return observeInputs(session, execution, dependencies, goalInputs).digest();
    }

    static Evidence observeInputs(MavenSession session, MojoExecution execution, List<Path> dependencies,
            List<Path> goalInputs) throws IOException {
        return collectInputs(session, execution, dependencies, goalInputs, false).evidence();
    }

    /**
     * Full lifecycle evidence and test-source-isolated context. This is an
     * observation only; it does not admit source, goal or output reuse.
     */
    static TestCompileEvidence observeTestCompileInputs(MavenSession session, MojoExecution execution,
            List<Path> dependencies, List<Path> goalInputs) throws IOException {
        if (!M3LifecycleExecutionStrategy.known(execution) || !"testCompile".equals(execution.getGoal())
                || !"test-compile".equals(execution.getLifecyclePhase())) {
            throw new IOException("unqualified test-compile fingerprint");
        }
        var value = collectInputs(session, execution, dependencies, goalInputs, true);
        return new TestCompileEvidence(value.evidence(), HexFormat.of().formatHex(value.contextDigest.digest()),
                value.testJavaSources.stream().sorted(Comparator.comparing(TestJavaSource::path)).toList());
    }

    private static M3LifecycleFingerprint collectInputs(MavenSession session, MojoExecution execution,
            List<Path> dependencies, List<Path> goalInputs, boolean testCompile) throws IOException {
        MavenProject project = session.getCurrentProject();
        Path requested = project.getBasedir().toPath();
        if (testCompile) {
            Path absolute = requested.toAbsolutePath();
            if (!absolute.equals(absolute.normalize())) throw new IOException("unqualified module base path");
            rejectLinks(absolute);
        }
        Path root = requested.toRealPath();
        if (testCompile && !root.equals(requested.toAbsolutePath())) {
            throw new IOException("module base path aliases another directory");
        }
        Path build = path(root, project.getBuild().getDirectory());
        if (!build.startsWith(root) || build.equals(root)) throw new IOException("external build directory");
        M3LifecycleFingerprint value = new M3LifecycleFingerprint(testCompile);
        value.text(key(execution));
        value.text(root.toString());
        value.text(session.getRequest().getBuilderId());
        value.text(session.getExecutionRootDirectory());
        value.text(Boolean.toString(session.isOffline()));
        value.text(Boolean.toString(session.getRequest().isUpdateSnapshots()));
        value.text(session.getRepositorySession().getLocalRepository().getBasedir().getAbsolutePath());
        value.properties(session.getSystemProperties(), true);
        value.properties(session.getUserProperties(), false);
        for (Map.Entry<String, String> entry : new TreeMap<>(System.getenv()).entrySet()) {
            value.text(entry.getKey());
            value.text(entry.getValue());
        }
        StringWriter model = new StringWriter();
        new MavenXpp3Writer().write(model, project.getModel());
        value.text(model.toString());
        value.configuration(execution.getConfiguration(), new PluginParameterExpressionEvaluator(session, execution));
        List<Path> reactorExclusions = reactorOutputExclusions(session, project, root, build);
        if (testCompile) validateTestJavaRoot(project, root, reactorExclusions);
        value.moduleTree(root, reactorExclusions);
        for (MavenProject parent = project; parent != null; parent = parent.getParent()) {
            if (parent.getFile() != null) value.tree(parent.getFile().toPath(), List.of());
        }
        for (Path directory = root; directory != null; directory = directory.getParent()) {
            for (String name : List.of("pom.xml", ".mvn/maven.config", ".mvn/jvm.config",
                    ".mvn/extensions.xml", ".mvn/toolchains.xml")) {
                value.tree(directory.resolve(name), List.of());
            }
        }
        for (File file : new File[] {session.getRequest().getUserSettingsFile(),
                session.getRequest().getGlobalSettingsFile(), session.getRequest().getUserToolchainsFile(),
                session.getRequest().getGlobalToolchainsFile()}) {
            if (file != null) value.tree(file.toPath(), List.of());
        }
        for (String source : project.getCompileSourceRoots()) {
            refuseNestedReactorOutputRoot(root, build, reactorExclusions, source);
            value.source(root, build, source);
        }
        for (String source : project.getTestCompileSourceRoots()) {
            refuseNestedReactorOutputRoot(root, build, reactorExclusions, source);
            value.source(root, build, source);
        }
        for (Resource resource : project.getResources()) {
            refuseNestedReactorOutputRoot(root, build, reactorExclusions, resource.getDirectory());
            value.source(root, build, resource.getDirectory());
        }
        for (Resource resource : project.getTestResources()) {
            refuseNestedReactorOutputRoot(root, build, reactorExclusions, resource.getDirectory());
            value.source(root, build, resource.getDirectory());
        }
        for (String filter : project.getFilters()) {
            Path input = path(root, filter);
            refuseInternalState(root, input);
            value.tree(input, List.of());
        }
        for (Path dependency : dependencies) {
            refuseInternalState(root, dependency);
            value.tree(dependency, List.of());
        }
        for (Path input : goalInputs) {
            refuseInternalState(root, input);
            if (isStandardProcessorFreeGeneratedInput(session, execution, build, input)) {
                // Creating an empty generated-source output cannot add a javac
                // input to this processor-free goal. Keep the real directory
                // in output verification; normalize only the empty input view.
                value.optionalGeneratedInput(input);
            } else {
                value.tree(input, List.of());
            }
        }
        String extra = M3LifecycleExecutionStrategy.property(session, "m3.lifecycle.inputs", "");
        if (!extra.isBlank()) {
            for (String declaration : extra.split(",", -1)) {
                if (declaration.isBlank()) throw new IOException("empty extra lifecycle input");
                Path input = path(root, declaration.trim());
                refuseInternalState(root, input);
                value.tree(input, List.of());
            }
        }
        for (Artifact artifact : execution.getMojoDescriptor().getPluginDescriptor().getArtifacts()) {
            if (artifact.getFile() == null) throw new IOException("unresolved plugin dependency");
            value.text(artifact.getId());
            value.tree(artifact.getFile().toPath(), List.of());
        }
        Artifact plugin = execution.getMojoDescriptor().getPluginDescriptor().getPluginArtifact();
        if (plugin == null || plugin.getFile() == null) throw new IOException("unresolved plugin artifact");
        value.tree(plugin.getFile().toPath(), List.of());
        value.code(M3LifecycleExecutionStrategy.class);
        value.code(ModuleStateDb.class);
        value.code(MavenSession.class);
        Path java = Path.of(System.getProperty("java.home")).toRealPath();
        for (String name : List.of("release", "lib/modules", "lib/ct.sym", "conf")) {
            value.tree(java.resolve(name), List.of());
        }
        return value;
    }

    private static void validateTestJavaRoot(MavenProject project, Path root, List<Path> outputs) throws IOException {
        Path testJava = root.resolve(TEST_JAVA_ROOT);
        rejectLinks(testJava);
        boolean declared = false;
        for (String source : project.getTestCompileSourceRoots()) {
            if (testJava.equals(path(root, source))) declared = true;
        }
        if (!declared) throw new IOException("standard test Java root is not declared");
        for (Path output : outputs) refuseTestRootOverlap(testJava, output);
        // A directory shared with a non-test compiler or resource scan may
        // make test Java bytes an input to a different, unqualified producer.
        for (String source : project.getCompileSourceRoots()) {
            refuseTestRootOverlap(testJava, path(root, source));
        }
        for (Resource resource : project.getResources()) {
            refuseTestRootOverlap(testJava, path(root, resource.getDirectory()));
        }
        for (Resource resource : project.getTestResources()) {
            refuseTestRootOverlap(testJava, path(root, resource.getDirectory()));
        }
    }

    private static void refuseTestRootOverlap(Path testJava, Path input) throws IOException {
        if (testJava.startsWith(input) || input.startsWith(testJava)) {
            throw new IOException("standard test Java root overlaps another input or output");
        }
    }

    /**
     * Parent module scans do not acquire another reactor module's generated
     * output directory as an input. Original Maven reactor project metadata
     * identifies the exact output owners; source files and POMs of nested
     * modules remain in the source scan. Explicit dependencies and goal inputs
     * are still content-verified independently.
     */
    static List<Path> reactorOutputExclusions(MavenSession session, MavenProject current,
            Path root, Path build) throws IOException {
        List<Path> result = new ArrayList<>();
        result.add(build);
        List<MavenProject> projects = session.getProjects();
        if (projects == null) {
            return List.copyOf(result);
        }
        for (MavenProject other : projects) {
            if (other == null || other == current || other.getBasedir() == null || other.getBuild() == null) {
                continue;
            }
            Path module = other.getBasedir().toPath().toAbsolutePath().normalize();
            if (module.equals(root) || !module.startsWith(root)) {
                continue;
            }
            String outputDirectory = other.getBuild().getDirectory();
            if (outputDirectory == null || outputDirectory.isBlank()) {
                continue;
            }
            Path output = path(module, outputDirectory);
            if (!output.startsWith(module) || output.equals(module)) {
                throw new IOException("nested reactor module has unqualified build directory: " + output);
            }
            if (!result.contains(output)) {
                result.add(output);
            }
        }
        return List.copyOf(result);
    }

    /**
     * A parent Mojo may explicitly consume generated child-reactor files via
     * a customized source/resource root. Such output must never be omitted
     * from its source closure merely because a different reactor project owns
     * it. Fail closed to original Maven execution on any ancestor/descendant
     * overlap; direct dependency artifacts remain separately content-hashed.
     */
    static void refuseNestedReactorOutputRoot(Path root, Path build, List<Path> exclusions,
            String declaration) throws IOException {
        Path source = path(root, declaration);
        for (Path excluded : exclusions) {
            if (!excluded.equals(build) && (source.startsWith(excluded) || excluded.startsWith(source))) {
                throw new IOException("source or resource root overlaps another reactor module's output: " + source);
            }
        }
    }

    private static boolean isStandardProcessorFreeGeneratedInput(MavenSession session,
            MojoExecution execution, Path build, Path input) throws IOException {
        if (!"maven-compiler-plugin".equals(execution.getArtifactId())
                || !("3.16.0".equals(execution.getVersion())
                        || ("3.14.1".equals(execution.getVersion()) && "testCompile".equals(execution.getGoal())
                            && "true".equals(M3LifecycleExecutionStrategy.property(
                                    session, "m3.lifecycle.testCompilerDelta", "false"))))) return false;
        String standard = switch (execution.getGoal()) {
            case "compile" -> "generated-sources/annotations";
            case "testCompile" -> "generated-test-sources/test-annotations";
            default -> null;
        };
        if (standard == null || !build.resolve(standard).equals(input)) return false;
        try {
            return M3LifecycleExecutionStrategy.explicitlyDisablesProcessing(
                    session, execution, new PluginParameterExpressionEvaluator(session, execution));
        } catch (Exception unresolved) {
            throw new IOException("cannot qualify processor-free generated source input", unresolved);
        }
    }

    private void optionalGeneratedInput(Path requested) throws IOException {
        // Keep this digest isolated, but charge its traversal to the same
        // observation and path/payload limits as every other explicit input.
        var nested = new M3LifecycleFingerprint();
        nested.bytes = bytes;
        nested.paths = paths;
        nested.hashedFiles = hashedFiles;
        nested.generatedSourceTree(requested);
        text(nested.finish());
        bytes = nested.bytes;
        paths = nested.paths;
        hashedFiles = nested.hashedFiles;
    }

    static Evidence observeOptionalGeneratedSources(Path requested) throws IOException {
        var value = new M3LifecycleFingerprint();
        value.generatedSourceTree(requested);
        return value.evidence();
    }

    private void generatedSourceTree(Path requested) throws IOException {
        Path input = requested.toAbsolutePath().normalize();
        rejectLinks(input);
        text("m3.maven.processor-free-generated-input.v1");
        text(input.toString());
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(input, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException absent) {
            text("no-generated-sources");
            return;
        }
        if (!attributes.isDirectory()) {
            tree(input, List.of());
            return;
        }
        boolean empty;
        try (var entries = Files.newDirectoryStream(input)) {
            empty = !entries.iterator().hasNext();
        }
        if (!empty) {
            // Disappearance during traversal is not a verified empty input.
            tree(input, List.of());
            return;
        }
        text("no-generated-sources");
    }

    static String outputs(List<Path> outputs) throws IOException {
        return observeOutputs(outputs).digest();
    }

    static Evidence observeOutputs(List<Path> outputs) throws IOException {
        M3LifecycleFingerprint value = new M3LifecycleFingerprint();
        value.text("outputs");
        for (Path output : outputs) value.tree(output, List.of());
        return value.evidence();
    }

    static Path path(Path root, String value) throws IOException {
        if (value == null || value.isBlank()) throw new IOException("missing Maven path");
        Path result = Path.of(value);
        return (result.isAbsolute() ? result : root.resolve(result)).toAbsolutePath().normalize();
    }

    private void source(Path root, Path build, String declaration) throws IOException {
        Path source = path(root, declaration);
        if (source.startsWith(build)) {
            // Javac itself adds these roots. Other generated inputs need a qualified producer.
            if (source.equals(build.resolve("generated-sources/annotations"))
                    || source.equals(build.resolve("generated-test-sources/test-annotations"))) return;
            throw new IOException("unqualified generated source root");
        }
        refuseInternalState(root, source);
        if (!source.startsWith(root)) tree(source, List.of());
    }

    private void code(Class<?> type) throws IOException {
        var source = type.getProtectionDomain().getCodeSource();
        if (source == null) throw new IOException("unavailable implementation identity");
        try {
            tree(Path.of(source.getLocation().toURI()), List.of());
        } catch (URISyntaxException | IllegalArgumentException failure) {
            throw new IOException("unsupported implementation identity", failure);
        }
    }

    private void properties(Properties properties, boolean systemProperties) {
        // Embedded or concurrent Maven callers can snapshot another active
        // module's temporary lease entries. These coordinate writers; they are
        // not build inputs. Explicit user properties remain fully represented.
        List<String> names = properties.stringPropertyNames().stream()
                .filter(name -> !systemProperties || !ModuleStateDb.isJvmLeaseProperty(name))
                .sorted().toList();
        text("properties");
        text(Integer.toString(names.size()));
        for (String name : names) {
            text(name);
            text(properties.getProperty(name));
        }
    }

    private void configuration(Xpp3Dom element, PluginParameterExpressionEvaluator evaluator) throws IOException {
        if (element == null) { text("null-configuration"); return; }
        text("element");
        text(element.getName());
        text(Integer.toString(element.getAttributeNames().length));
        for (String name : java.util.Arrays.stream(element.getAttributeNames()).sorted().toList()) {
            text(name); text(element.getAttribute(name));
        }
        text(element.getValue());
        if (element.getValue() != null) {
            try {
                Object resolved = evaluator.evaluate(element.getValue());
                if (resolved instanceof CharSequence || resolved instanceof Number || resolved instanceof Boolean
                        || resolved instanceof File || resolved instanceof Path) text(resolved.toString());
                else if (resolved != null) text(resolved.getClass().getName());
            } catch (org.codehaus.plexus.component.configurator.expression.ExpressionEvaluationException failure) {
                throw new IOException("unresolved Maven configuration", failure);
            }
        }
        text(Integer.toString(element.getChildCount()));
        for (Xpp3Dom child : element.getChildren()) configuration(child, evaluator);
    }

    /** Internal coordination is not source input even when a module contains nested reactors. */
    private void moduleTree(Path root, List<Path> excluded) throws IOException {
        tree(root, excluded, true);
    }

    private static void refuseInternalState(Path root, Path input) throws IOException {
        if (input.startsWith(root) && isInternalState(root.relativize(input))) {
            throw new IOException("M3 internal state cannot be a build input: " + input);
        }
    }

    private static boolean isInternalState(Path relative) {
        for (Path part : relative) {
            if (part.toString().equals(".git")) {
                return true;
            }
        }
        return ModuleStateDb.reservedStatePath(relative.toString().replace('\\', '/'));
    }

    private void tree(Path requested, List<Path> excluded) throws IOException {
        tree(requested, excluded, false);
    }

    private void tree(Path requested, List<Path> excluded, boolean moduleRoot) throws IOException {
        Path root = requested.toAbsolutePath().normalize();
        text(root.toString());
        rejectLinks(root);
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) { text("missing"); return; }
        List<Path> entries = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            private void admit(Path path, BasicFileAttributes attributes) throws IOException {
                if (++paths > MAX_PATHS) throw new IOException("lifecycle path budget exceeded");
                // Windows junctions can report both directory and other, with no symlink flag.
                if (contextDigest != null && moduleRoot && attributes.isOther()) {
                    throw new IOException("reparse or special path in test-compile input tree: " + path);
                }
                if (!attributes.isDirectory() && !attributes.isRegularFile()) {
                    throw new IOException("non-ordinary lifecycle file: " + path);
                }
                entries.add(path);
            }
            @Override public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes)
                    throws IOException {
                if (excluded.stream().anyMatch(directory::startsWith)) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                if (moduleRoot && !directory.equals(root)) {
                    Path relative = root.relativize(directory);
                    // Do not hash the M3 state parent directory markers (.m3 and
                    // the .m3/maven MIndexDB store parent), but descend to account
                    // for unrelated user configuration inside them.
                    if (ModuleStateDb.reservedStateParent(relative.toString())) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (isInternalState(relative)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                }
                admit(directory, attributes);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                if (!excluded.contains(file)
                        && !(moduleRoot && isInternalState(root.relativize(file)))) {
                    admit(file, attributes);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        entries.sort(Comparator.comparing(path -> root.relativize(path).toString()));
        for (Path path : entries) {
            Path relative = root.relativize(path);
            text(relative.toString());
            BasicFileAttributes before = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (before.isDirectory()) { text("directory"); continue; }
            if (!before.isRegularFile()) throw new IOException("lifecycle file changed type");
            text("file");
            String testJava = moduleRoot && contextDigest != null ? testJavaPath(relative) : null;
            fileField(Long.toString(before.size()), testJava == null ? null : "test-java-size");
            if (fileSha == null) {
                fileSha = sha256();
                fileReadBuffer = new byte[65536];
            } else {
                fileSha.reset();
            }
            long read = 0;
            try (InputStream stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                for (int count; (count = stream.read(fileReadBuffer)) != -1;) {
                    if ((bytes += count) > MAX_BYTES) throw new IOException("lifecycle byte budget exceeded");
                    read += count;
                    fileSha.update(fileReadBuffer, 0, count);
                }
            }
            BasicFileAttributes after = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (read != before.size() || after.size() != before.size()
                    || !after.lastModifiedTime().equals(before.lastModifiedTime())
                    || !java.util.Objects.equals(before.fileKey(), after.fileKey())) {
                throw new IOException("lifecycle input changed while hashing");
            }
            String sha = HexFormat.of().formatHex(fileSha.digest());
            fileField(sha, testJava == null ? null : "test-java-sha256");
            if (testJava != null) testJavaSources.add(new TestJavaSource(testJava, read, sha));
            hashedFiles++;
        }
    }

    private static void rejectLinks(Path path) throws IOException {
        for (Path at = path; at != null; at = at.getParent()) {
            if (Files.isSymbolicLink(at)) throw new IOException("symlink in lifecycle file tree: " + at);
        }
    }

    private static String testJavaPath(Path relative) throws IOException {
        if (relative.getNameCount() <= TEST_JAVA_ROOT.getNameCount() || !relative.startsWith(TEST_JAVA_ROOT)
                || !relative.getFileName().toString().endsWith(".java")) return null;
        String logical = relative.toString().replace('\\', '/');
        // Windows Path comparisons ignore case. The opt-in covers the exact
        // logical root and does not collapse literal backslashes on other file systems.
        if (!logical.startsWith("src/test/java/")) return null;
        for (Path component : relative) {
            if (component.toString().indexOf('\\') >= 0) throw new IOException("ambiguous test Java path");
        }
        return logical;
    }

    private void fileField(String value, String contextReplacement) {
        if (contextReplacement == null) {
            text(value);
        } else {
            frame(digest, value.getBytes(StandardCharsets.UTF_8));
            frame(contextDigest, contextReplacement.getBytes(StandardCharsets.UTF_8));
        }
    }

    private void text(String value) {
        byte[] encoded = value == null ? null : value.getBytes(StandardCharsets.UTF_8);
        frame(digest, encoded);
        if (contextDigest != null) frame(contextDigest, encoded);
    }

    private static void frame(MessageDigest target, byte[] encoded) {
        if (encoded == null) { target.update((byte) 0); return; }
        target.update((byte) 1);
        target.update((byte) (encoded.length >>> 24)); target.update((byte) (encoded.length >>> 16));
        target.update((byte) (encoded.length >>> 8)); target.update((byte) encoded.length);
        target.update(encoded);
    }

    private Evidence evidence() { return new Evidence(finish(), hashedFiles, bytes); }
    private String finish() { return HexFormat.of().formatHex(digest.digest()); }
    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
