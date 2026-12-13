// SPDX-License-Identifier: Apache-2.0
package io.synexia.maven.smart.extension;

import io.synexia.maven.polyglot.ModuleStateDb;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.ZipFile;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.lifecycle.LifecycleExecutionException;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.MojoExecutionRunner;
import org.apache.maven.plugin.PluginParameterExpressionEvaluator;
import org.apache.maven.toolchain.ToolchainManager;
import org.codehaus.plexus.util.xml.Xpp3Dom;

/** Selective execution of the original test compiler in its verified standard context. */
final class M3SelectiveTestCompiler {
    private static final String PROCESSOR = "META-INF/services/javax.annotation.processing.Processor";
    private static final int MAX_SOURCE_BYTES = 4 << 20;

    private final MavenSession session;
    private final MojoExecution goal;
    private final Path root;
    private final Path testSource;
    private final Path testOutput;
    private final Path mainSource;
    private final Path mainOutput;
    private final List<Path> dependencies;
    private final List<Path> classpath;
    private final List<Path> goalInputs;
    private final ModuleStateDb state;

    M3SelectiveTestCompiler(MavenSession session, MojoExecution goal, Path root, List<Path> dependencies,
                            List<Path> classpath, List<Path> goalInputs, ModuleStateDb state) throws IOException {
        this.session = session;
        this.goal = goal;
        this.root = root.toRealPath();
        testSource = this.root.resolve("src/test/java");
        testOutput = this.root.resolve("target/test-classes");
        mainSource = this.root.resolve("src/main/java");
        mainOutput = this.root.resolve("target/classes");
        this.dependencies = dependencies;
        this.classpath = classpath;
        this.goalInputs = goalInputs;
        this.state = state;
    }

    static boolean supportsCompiler(MavenSession session, String version) {
        return "3.14.1".equals(version)
                || ("3.16.0".equals(version)
                        && supportsRuntime()
                        && "4.2.0-SNAPSHOT".equals(session.getSystemProperties().getProperty("maven.version"))
                        && M3LifecycleExecutionStrategy.isNativeBackend(
                                M3LifecycleExecutionStrategy.property(session, "m3.lifecycle.backend", "embedded")));
    }

    private static boolean supportsRuntime() {
        return Runtime.version().feature() == 21;
    }

    static boolean qualifies(MavenSession session, MojoExecution goal, List<Path> classpath, ToolchainManager toolchains)
            throws Exception {
        String mavenVersion = session.getSystemProperties().getProperty("maven.version");
        if ((!"3.9.11".equals(mavenVersion) && !"4.2.0-SNAPSHOT".equals(mavenVersion))
                || !supportsRuntime() || !"maven-compiler-plugin".equals(goal.getArtifactId())
                || !supportsCompiler(session, goal.getVersion()) || !"testCompile".equals(goal.getGoal())
                || !"default-testCompile".equals(goal.getExecutionId())
                || toolchains.getToolchainFromBuildContext("jdk", session) != null) {
            return false;
        }
        var evaluator = new PluginParameterExpressionEvaluator(session, goal);
        String release = M3LifecycleExecutionStrategy.value(evaluator, goal, "testRelease", "");
        if (release.isEmpty()) release = M3LifecycleExecutionStrategy.value(evaluator, goal, "release", "");
        String encoding = M3LifecycleExecutionStrategy.value(evaluator, goal, "encoding", "");
        if (encoding.isEmpty()) {
            encoding = java.util.Objects.toString(evaluator.evaluate("${project.build.sourceEncoding}"), "");
        }
        if (!"17".equals(release)
                || !"UTF-8".equalsIgnoreCase(encoding)
                || !M3LifecycleExecutionStrategy.value(evaluator, goal, "proc", "").matches("|none")
                || !"true".equals(M3LifecycleExecutionStrategy.value(evaluator, goal, "failOnError", "true"))
                || !M3LifecycleExecutionStrategy.value(evaluator, goal, "implicit", "").matches("|none")) {
            return false;
        }
        for (String name : List.of("enablePreview", "forceLegacyJavacApi", "forceJavacCompilerUse")) {
            if (!"false".equals(M3LifecycleExecutionStrategy.value(evaluator, goal, name, "false"))) return false;
        }
        for (String name : List.of("testIncludes", "testExcludes", "includes", "excludes", "jdkToolchain", "testPath")) {
            Xpp3Dom node = goal.getConfiguration() == null ? null : goal.getConfiguration().getChild(name);
            if (node != null && (node.getChildCount() != 0 || node.getValue() != null)) return false;
        }
        Path root = session.getCurrentProject().getBasedir().toPath().toRealPath();
        Path generated = root.resolve("target/generated-test-sources/test-annotations");
        if (Files.isDirectory(generated, LinkOption.NOFOLLOW_LINKS)) {
            try (var entries = Files.list(generated)) {
                if (entries.findAny().isPresent()) return false;
            }
        }
        if (Files.exists(root.resolve("src/test/java/module-info.java"), LinkOption.NOFOLLOW_LINKS)
                || Files.exists(root.resolve("src/main/java/module-info.java"), LinkOption.NOFOLLOW_LINKS)
                || classpath.size() < 2 || !root.resolve("target/test-classes").equals(classpath.get(0))
                || !root.resolve("target/classes").equals(classpath.get(1))) {
            return false;
        }
        for (Path path : classpath) {
            if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.exists(path.resolve(PROCESSOR), LinkOption.NOFOLLOW_LINKS)) return false;
            } else if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                try (ZipFile jar = new ZipFile(path.toFile())) {
                    if (jar.getEntry(PROCESSOR) != null) return false;
                }
            } else if (!path.equals(root.resolve("target/test-classes"))) {
                return false;
            }
        }
        return true;
    }

    M3LifecycleFingerprint.TestCompileEvidence inputs() throws IOException {
        return M3LifecycleFingerprint.observeTestCompileInputs(session, goal, dependencies, goalInputs);
    }

    Map<String, String> digests(M3LifecycleFingerprint.TestCompileEvidence inputs) throws IOException {
        var sources = new TreeMap<String, String>();
        for (var entry : inputs.testJavaSources()) {
            String name = entry.path();
            if (!name.startsWith("src/test/java/")) throw new IOException("Unowned test compiler source");
            sources.put(name.substring("src/test/java/".length()), entry.sha256());
        }
        return sources;
    }

    M3TestCompilerCatalogue previous() throws IOException {
        var nativeFacts = state.readTestCompilerCatalogue();
        return nativeFacts == null ? null : M3TestCompilerCatalogue.decode(nativeFacts.payload());
    }

    record Plan(M3TestCompilerCatalogue previous, Set<String> selected, M3StagedTestOutputs publication) { }

    Plan plan(M3TestCompilerCatalogue previous, M3TestCompilerCatalogue.Observation observation) throws IOException {
        if (previous == null || !observation.bodyOnly() || observation.edited().isEmpty()) return null;
        var selected = M3TestSourceDependencies.affectedTestSources(previous.dependencies(), observation.edited());
        if (selected.size() == observation.sources().size() || !observation.sources().keySet().containsAll(selected)) {
            return null;
        }
        var known = new TreeMap<String, String>();
        previous.classes().forEach((path, owner) -> known.put(path, owner.classSha256()));
        return new Plan(previous, selected, new M3StagedTestOutputs(testSource, testOutput, known,
                List.copyOf(selected)));
    }

    int execute(Plan plan, M3LifecycleFingerprint.TestCompileEvidence expected, MojoExecutionRunner runner)
            throws IOException, LifecycleExecutionException {
        Path build = testOutput.getParent();
        try (var spool = new ScratchDirectory(build, "m3-test-source-");
             var output = new ScratchDirectory(build, "m3-test-classes-")) {
            return executeStaged(plan, expected, runner, spool.path(), output.path());
        }
    }

    private int executeStaged(Plan plan, M3LifecycleFingerprint.TestCompileEvidence expected,
                              MojoExecutionRunner runner, Path spool, Path output)
            throws IOException, LifecycleExecutionException {
        Map<String, String> sources = digests(expected);
        for (String name : new TreeSet<>(plan.selected())) {
            Path original = testSource.resolve(name);
            if (!original.toRealPath().equals(original)) throw new IOException("Test source resolves through an alias");
            byte[] bytes;
            try (var stream = Files.newInputStream(original, LinkOption.NOFOLLOW_LINKS)) {
                bytes = stream.readNBytes(MAX_SOURCE_BYTES + 1);
            }
            if (bytes.length > MAX_SOURCE_BYTES || !sources.get(name).equals(sha(bytes))) {
                throw new IOException("Selected test source changed before javac");
            }
            Path staged = spool.resolve(name);
            Files.createDirectories(staged.getParent());
            Files.write(staged, bytes);
        }
        Xpp3Dom orig = goal.getConfiguration();
        Xpp3Dom adjusted = orig == null ? new Xpp3Dom("configuration") : new Xpp3Dom(orig);
        Xpp3Dom roots = replace(adjusted, "compileSourceRoots");
        Xpp3Dom sourceRoot = new Xpp3Dom("compileSourceRoot");
        sourceRoot.setValue(spool.toString());
        roots.addChild(sourceRoot);
        replace(adjusted, "outputDirectory").setValue(output.toString());
        replace(adjusted, "useIncrementalCompilation").setValue("false");
        replace(adjusted, "proc").setValue("none");
        goal.setConfiguration(adjusted);
        try {
            runner.run(goal);
        } finally {
            goal.setConfiguration(orig);
        }
        if (!expected.fullEvidence().digest().equals(inputs().fullEvidence().digest())) {
            throw new IOException("Test compiler inputs changed before class installation");
        }
        // Revoke the prior publication before the first installed class can change.
        state.invalidateTestCompilerCatalogue();
        Path build = output.getParent();
        Path rollback = Files.createTempDirectory(build, "m3-test-rollback-");
        int installed = plan.publication().verifyAndInstall(output, rollback);
        removeScratch(build, rollback);
        return installed;
    }

    boolean publish(M3LifecycleFingerprint.TestCompileEvidence live, M3TestCompilerCatalogue.Observation observed,
                    Plan selected) throws IOException {
        var inventory = M3TestClassInventory.inspect(testSource, testOutput);
        if (!inventory.sources().equals(digests(live))) {
            throw new IOException("Maven test compiler did not retain the observed source bytes");
        }
        Set<String> attributed = selected == null ? inventory.sources().keySet() : selected.selected();
        var occurrence = M3TestSourceDependencies.attribute(testSource, inventory.sources(), attributed,
                classpath, compiledOwners(inventory));
        if (selected != null) {
            occurrence = M3TestSourceDependencies.refresh(selected.previous().dependencies(), attributed, occurrence);
        }
        if (!live.fullEvidence().digest().equals(inputs().fullEvidence().digest())
                || !inventory.equals(M3TestClassInventory.inspect(testSource, testOutput))) {
            throw new IOException("Test compiler inputs or outputs changed before catalogue publication");
        }
        var catalogue = M3TestCompilerCatalogue.create(live.effectiveContextSha256(), observed.sources(),
                inventory.classes(), occurrence);
        return state.publishTestCompilerCatalogue(live.fullEvidence().digest(), catalogue.encode());
    }

    private static Xpp3Dom replace(Xpp3Dom parent, String name) {
        for (int i = parent.getChildCount() - 1; i >= 0; i--) {
            if (parent.getChild(i).getName().equals(name)) parent.removeChild(i);
        }
        Xpp3Dom child = new Xpp3Dom(name);
        parent.addChild(child);
        return child;
    }

    private static String sha(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private record ScratchDirectory(Path build, Path path) implements AutoCloseable {
        ScratchDirectory(Path build, String prefix) throws IOException {
            this(build, Files.createTempDirectory(build, prefix));
        }

        @Override
        public void close() throws IOException {
            removeScratch(build, path);
        }
    }

    private static void removeScratch(Path build, Path path) throws IOException {
        if (!path.getParent().equals(build) || !path.toRealPath().equals(path)) {
            throw new IOException("Compiler scratch directory no longer resolves inside the build");
        }
        List<Path> entries;
        try (var walk = Files.walk(path)) {
            entries = new ArrayList<>(walk.toList());
        }
        for (int n = entries.size() - 1; n >= 0; n--) {
            Path entry = entries.get(n);
            if (!entry.startsWith(path) || Files.isSymbolicLink(entry) || !entry.toRealPath().equals(entry)) {
                throw new IOException("Compiler scratch is no longer confined to the build");
            }
            Files.delete(entry);
        }
    }

    private Map<String, String> compiledOwners(M3TestClassInventory.Inventory testClasses) throws IOException {
        var result = new HashMap<String, String>();
        appendOwners(result, testClasses, "test/");
        appendOwners(result, M3TestClassInventory.inspect(mainSource, mainOutput), "main/");
        return result;
    }

    private static void appendOwners(Map<String, String> owners, M3TestClassInventory.Inventory inventory,
                                     String scope) {
        inventory.classes().forEach((path, owner) -> {
            String binary = path.substring(0, path.length() - ".class".length()).replace('/', '.');
            owners.putIfAbsent(binary, scope + owner.sourcePath());
        });
    }
}
