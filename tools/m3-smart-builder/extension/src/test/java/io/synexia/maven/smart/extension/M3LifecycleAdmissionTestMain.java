/*
 * SPDX-FileCopyrightText: 2026 Hitesh Soliwal and Contributors to the Synexia Project
 * SPDX-License-Identifier: Apache-2.0
 */
package io.synexia.maven.smart.extension;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.Properties;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import javax.tools.ToolProvider;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.artifact.DefaultArtifact;
import org.apache.maven.artifact.handler.DefaultArtifactHandler;
import org.apache.maven.execution.DefaultMavenExecutionRequest;
import org.apache.maven.execution.DefaultMavenExecutionResult;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.lifecycle.LifecycleExecutionException;
import org.apache.maven.model.Build;
import org.apache.maven.model.Extension;
import org.apache.maven.model.Model;
import org.apache.maven.model.Plugin;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.descriptor.MojoDescriptor;
import org.apache.maven.plugin.descriptor.PluginDescriptor;
import org.apache.maven.project.MavenProject;
import org.codehaus.plexus.util.xml.Xpp3Dom;
import org.eclipse.aether.DefaultRepositorySystemSession;
import org.eclipse.aether.internal.impl.DefaultLocalPathComposer;
import org.eclipse.aether.internal.impl.SimpleLocalRepositoryManagerFactory;
import org.eclipse.aether.repository.LocalRepository;
import io.synexia.maven.polyglot.ModuleStateDb;

/**
 * Admission and project-state contracts using actual Maven API/model objects.
 * These boundary checks do not substitute for the separate real-Maven execution harness.
 */
public final class M3LifecycleAdmissionTestMain {
    private static int checks;

    private M3LifecycleAdmissionTestMain() {}

    public static void main(String[] ignored) throws Exception {
        // System temporary directories can have an ancestor alias, such as macOS /var.
        Path temporary = Files.createTempDirectory("m3-lifecycle-admission-").toRealPath();
        try {
            acceptsOnlyQualifiedGoalMetadata();
            selectiveTestCompilerSourceAdmission(temporary);
            refusesIncompleteSelectiveClassOutput(temporary);
            cleansFailedSelectiveCompilerScratch(temporary);
            keepsOriginalPredecessorExecution(temporary);
            keepsFullCompilerPolicyOnPortableBackends(temporary);
            resolvesSelectiveCompilerDependencyCycles();
            checksOptionalEmptyGeneratedSourceInput(temporary);
            countsGeneratedSourcesInWholeInputObservation(temporary);
            isolatesMutableResolutionState(temporary);
            rejectsUntrackedResourceOverrides(temporary);
            rejectsUntrackedCompilerConfiguration(temporary);
            recognizesActualProcessorDiscoveryInputs(temporary);
            recognizesProcessorsInTheProjectsOwnOutputs(temporary);
            tracksConfiguredArchiveFiles(temporary);
            preservesJarAndCompilerProjectState(temporary);
            rejectsUnqualifiedProjectLayouts(temporary);
            preservesCompilerCreatedFileInventory(temporary);
            excludesOnlyInternalSystemCoordination(temporary);
            internalM3StateDoesNotPerturbModuleFingerprint(temporary);
            analysisStoreDoesNotPerturbModuleFingerprint(temporary);
            excludesOtherReactorOutputsButNotSources(temporary);
            shaScanEvidenceMatchesOriginalKeys(temporary);
            coldAndDirtyGoalsDoNotHashOldOutputs(temporary);
            reusedScratchPreservesShaAcrossFileAndChunkBoundaries(temporary);
            System.out.println("PASS: " + checks + " Maven lifecycle admission and state assertions");
        } finally {
            try (var entries = Files.walk(temporary)) {
                for (Path entry : entries.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(entry);
            }
        }
    }

    @SuppressWarnings("deprecation") // Assert isolation of the Maven 3 compatibility fields.
    private static void isolatesMutableResolutionState(Path temporary) {
        MavenProject live = new MavenProject();
        var type = new DefaultArtifactHandler("jar");
        Artifact first = new DefaultArtifact("fixture", "first", "1.0", "compile", "jar", null, type);
        Artifact second = new DefaultArtifact("fixture", "second", "1.0", "test", "jar", null, type);
        Artifact main = new DefaultArtifact("fixture", "module", "1.0", "compile", "jar", null, type);
        first.setFile(temporary.resolve("first.jar").toFile());
        second.setFile(temporary.resolve("second.jar").toFile());
        main.setFile(temporary.resolve("module.jar").toFile());
        Set<Artifact> direct = new LinkedHashSet<>(List.of(first, second));
        live.setDependencyArtifacts(direct);
        live.setResolvedArtifacts(direct);
        live.setArtifactFilter(artifact -> true);
        live.setArtifact(main);
        MavenProject evidence = M3LifecycleExecutionStrategy.isolatedDependencyProject(live);
        var detached = List.copyOf(evidence.getDependencyArtifacts());
        check(detached.size() == 2 && "first".equals(detached.get(0).getArtifactId())
                        && "second".equals(detached.get(1).getArtifactId()),
                "detached Maven resolution preserves input order");
        check(detached.get(0) != first && detached.get(1) != second && evidence.getArtifact() != main,
                "detached Maven resolution shares no mutable roots or direct artifacts");
        detached.get(0).setFile(temporary.resolve("different.jar").toFile());
        detached.get(1).setResolvedVersion("2.0");
        evidence.setResolvedArtifacts(Set.of());
        evidence.setArtifactFilter(artifact -> false);
        evidence.getArtifact().setFile(null);
        check(live.getDependencyArtifacts() == direct && List.copyOf(live.getArtifacts()).equals(List.of(first, second)),
                "isolated filter and resolution leave the live Maven classpath intact");
        check(first.getFile().getName().equals("first.jar") && second.getVersion().equals("1.0")
                        && main.getFile().getName().equals("module.jar"),
                "isolated dependency and project artifact writes do not escape");
    }

    private static void selectiveTestCompilerSourceAdmission(Path temporary) throws Exception {
        Path source = Files.createDirectories(temporary.resolve("test-delta-sources/p")).getParent();
        Path plain = source.resolve("p/Plain.java");
        Path opaque = source.resolve("p/Opaque.java");
        Files.writeString(plain, "package p; class Plain { int value() { return 1; } }");
        Files.writeString(opaque, "package p; class Opaque { int value() { return 7; } } // " + '\\' + "u0041");
        var original = compilerSourceDigests(plain, opaque);
        String context = "1".repeat(64);
        var cold = M3TestCompilerCatalogue.observe(source, context, original, null);
        check(cold.computed() == 2 && !cold.bodyOnly() && cold.sources().get("p/Opaque.java").stamp() == null,
                "cold observation retains an exact identity for an opaque Java source");
        var prior = M3TestCompilerCatalogue.create(context, cold.sources(), Map.of(), List.of());
        var warm = M3TestCompilerCatalogue.observe(source, context, original, prior);
        check(warm.bodyOnly() && warm.computed() == 0 && warm.reused() == 2 && warm.edited().isEmpty(),
                "an unchanged opaque source can reuse its exact compiler facts");

        Files.writeString(plain, "package p; class Plain { int value() { return 2; } }");
        var body = M3TestCompilerCatalogue.observe(source, context, compilerSourceDigests(plain, opaque), prior);
        check(body.bodyOnly() && body.computed() == 1 && body.reused() == 1 && body.edited().equals(Set.of("p/Plain.java")),
                "an eligible method edit can coexist with an unchanged opaque source");

        Files.writeString(opaque, Files.readString(opaque) + "\n");
        var opaqueEdit = M3TestCompilerCatalogue.observe(source, context, compilerSourceDigests(plain, opaque), prior);
        check(!opaqueEdit.bodyOnly() && opaqueEdit.edited().contains("p/Opaque.java"),
                "an edited opaque source requires a complete original compiler execution");

        Path added = Files.writeString(source.resolve("p/Added.java"), "package p; class Added {}");
        var membership = new java.util.TreeMap<>(compilerSourceDigests(plain, opaque));
        membership.put("p/Added.java", compilerSha(added));
        var inserted = M3TestCompilerCatalogue.observe(source, context, membership, prior);
        check(!inserted.bodyOnly() && inserted.edited().contains("p/Added.java"), "new test source requires full compilation");
        membership = new java.util.TreeMap<>(original);
        membership.remove("p/Opaque.java");
        Files.writeString(plain, "package p; class Plain { int value() { return 1; } }");
        var removed = M3TestCompilerCatalogue.observe(source, context, membership, prior);
        check(!removed.bodyOnly() && removed.edited().equals(Set.of("p/Opaque.java")),
                "removed test source requires full compilation");
        var newContext = M3TestCompilerCatalogue.observe(source, "2".repeat(64), membership, prior);
        check(!newContext.bodyOnly() && newContext.reused() == 0, "compiler context changes force fresh observation");

        refused(() -> M3TestCompilerCatalogue.create(context, cold.sources(), Map.of("p/Plain.class",
                        new M3TestClassInventory.OwnedClass("p/Plain.java", original.get("p/Opaque.java"), "a".repeat(64))),
                        List.of()),
                "catalogue rejects an output owner bound to a different source digest");
    }

    private static Map<String, String> compilerSourceDigests(Path plain, Path opaque) throws Exception {
        return Map.of("p/Plain.java", compilerSha(plain), "p/Opaque.java", compilerSha(opaque));
    }

    private static String compilerSha(Path path) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
    }

    private static void refusesIncompleteSelectiveClassOutput(Path temporary) throws Exception {
        Path fixture = Files.createDirectories(temporary.resolve("test-delta-output"));
        Path source = Files.createDirectories(fixture.resolve("src/p")).getParent();
        Path plain = Files.writeString(source.resolve("p/Plain.java"), "package p; class Plain { int n() { return 1; } }");
        Path sibling = Files.writeString(source.resolve("p/Other.java"), "package p; class Other {}");
        Path baseline = Files.createDirectories(fixture.resolve("baseline"));
        var compiler = ToolProvider.getSystemJavaCompiler();
        check(compiler != null && compiler.run(null, null, null, "--release", "17", "-proc:none", "-d", baseline.toString(),
                        plain.toString(), sibling.toString()) == 0, "compiled Java 17 test output fixture");
        var inventory = M3TestClassInventory.inspect(source, baseline);
        Map<String, String> digests = Map.of("p/Plain.class", compilerSha(baseline.resolve("p/Plain.class")),
                "p/Other.class", compilerSha(baseline.resolve("p/Other.class")));
        var installer = new M3StagedTestOutputs(source, baseline, digests, List.of("p/Plain.java"));

        Path missing = Files.createDirectories(fixture.resolve("stage-missing"));
        Path missingRollback = Files.createDirectories(fixture.resolve("rollback-missing"));
        refused(() -> installer.verifyAndInstall(missing, missingRollback), "missing selected class refuses installation");
        check(inventory.equals(M3TestClassInventory.inspect(source, baseline)), "missing output leaves original classes unchanged");

        Path extra = Files.createDirectories(fixture.resolve("stage-extra/p")).getParent();
        Files.copy(baseline.resolve("p/Plain.class"), extra.resolve("p/Plain.class"));
        Files.copy(baseline.resolve("p/Other.class"), extra.resolve("p/Other.class"));
        Path extraRollback = Files.createDirectories(fixture.resolve("rollback-extra"));
        refused(() -> installer.verifyAndInstall(extra, extraRollback), "additional unselected class refuses installation");
        check(inventory.equals(M3TestClassInventory.inspect(source, baseline)), "extra output leaves original classes unchanged");
    }

    private static void cleansFailedSelectiveCompilerScratch(Path temporary) throws Exception {
        Fixture fixture = fixture(temporary, "test-delta-failed-compile");
        Path source = Files.createDirectories(fixture.root().resolve("src/test/java"));
        Path broken = Files.writeString(source.resolve("Broken.java"), "class Broken { int n() { return 1; } }\n");
        Path build = Files.createDirectories(fixture.root().resolve("target"));
        Path classes = Files.createDirectories(build.resolve("test-classes"));
        var javac = ToolProvider.getSystemJavaCompiler();
        check(javac != null && javac.run(null, null, null, "--release", "17", "-d", classes.toString(),
                        broken.toString()) == 0, "compiled the previous Java 17 test class");
        Path installed = classes.resolve("Broken.class");
        String installedSha = compilerSha(installed);
        Files.writeString(broken, "class Broken { int n() { return missing(); } }\n");
        var goal = goal("maven-compiler-plugin", "3.14.1", "testCompile");
        var original = goal.getConfiguration();
        var evidence = new M3LifecycleFingerprint.TestCompileEvidence(
                new M3LifecycleFingerprint.Evidence("a".repeat(64), 1, Files.size(broken)), "b".repeat(64),
                List.of(new M3LifecycleFingerprint.TestJavaSource("src/test/java/Broken.java", Files.size(broken),
                        compilerSha(broken))));
        try (var state = ModuleStateDb.open(fixture.root(), "file")) {
            var compiler = new M3SelectiveTestCompiler(fixture.session(), goal, fixture.root(), List.of(), List.of(),
                    List.of(), state);
            var plan = new M3SelectiveTestCompiler.Plan(null, Set.of("Broken.java"),
                    new M3StagedTestOutputs(source, classes, Map.of("Broken.class", installedSha),
                            List.of("Broken.java")));
            for (boolean outputAlreadyRemoved : List.of(false, true)) {
                var failure = new LifecycleExecutionException("staged javac failed");
                try {
                    compiler.execute(plan, evidence, execution -> {
                        var configuration = execution.getConfiguration();
                        Path spool = Path.of(configuration.getChild("compileSourceRoots").getChild(0).getValue());
                        Path output = Path.of(configuration.getChild("outputDirectory").getValue());
                        try (var diagnostics = java.io.OutputStream.nullOutputStream()) {
                            check(javac.run(null, diagnostics, diagnostics, "--release", "17", "-d", output.toString(),
                                            spool.resolve("Broken.java").toString()) != 0,
                                    "real javac refuses the staged test source");
                            if (outputAlreadyRemoved) Files.delete(output);
                        } catch (IOException error) {
                            throw new AssertionError(error);
                        }
                        throw failure;
                    });
                    throw new AssertionError("selective compiler swallowed the original failure");
                } catch (LifecycleExecutionException actual) {
                    check(actual == failure, "selective compiler preserves the original failure");
                    check(actual.getSuppressed().length == (outputAlreadyRemoved ? 1 : 0),
                            "scratch cleanup failure is suppressed on the original failure");
                }
                check(goal.getConfiguration() == original, "failed staged javac restores Maven's configuration");
                check(compilerSha(installed).equals(installedSha), "failed javac preserves installed classes");
                try (var paths = Files.list(build)) {
                    check(paths.noneMatch(path -> path.getFileName().toString().startsWith("m3-test-")),
                            "failed staged javac retires both compiler scratch directories");
                }
            }
        }
    }

    private static void keepsOriginalPredecessorExecution(Path temporary) throws Exception {
        var compilerEntries = new ArrayList<String>();
        var strategy = new M3LifecycleExecutionStrategy(null, null, () -> {
            compilerEntries.add("compiler dependency evidence");
            throw new IllegalStateException("intentional fixture stop before dependency resolution");
        }, null, null);
        for (String descriptorId : List.of("default-descriptor", "descriptor", "custom-descriptor")) {
            Fixture fixture = fixture(temporary, "predecessor-" + descriptorId);
            fixture.project().getModel().setPackaging("maven-plugin");
            fixture.session().getUserProperties().setProperty("m3.lifecycle.incremental", "true");
            fixture.session().getUserProperties().setProperty("m3.lifecycle.backend", "m3db");
            fixture.session().getUserProperties().setProperty("m3.lifecycle.testCompilerDelta", "true");
            MojoExecution template = goal("maven-plugin-plugin", "3.15.2", "descriptor");
            MojoExecution predecessor = new MojoExecution(template.getMojoDescriptor(), descriptorId, MojoExecution.Source.LIFECYCLE);
            predecessor.setLifecyclePhase("process-classes");
            MojoExecution testCompile = goal("maven-compiler-plugin", "3.14.1", "testCompile");
            var ran = new ArrayList<MojoExecution>();
            int priorEntries = compilerEntries.size();
            strategy.execute(List.of(predecessor, testCompile), fixture.session(), ran::add);
            check(ran.equals(List.of(predecessor, testCompile)), "predecessor and original compiler runner both execute");
            int expectedEntries = descriptorId.equals("custom-descriptor") ? 0 : 1;
            check(compilerEntries.size() - priorEntries == expectedEntries,
                    "only supported Maven descriptor identities permit selective compiler consideration");
        }
    }

    private static void keepsFullCompilerPolicyOnPortableBackends(Path temporary) throws Exception {
        for (String backend : List.of("file", "embedded", "legacy")) {
            verifyFullCompilerPolicy(temporary, backend, "default-descriptor", "3.14.1", true, true);
            verifyFullCompilerPolicy(temporary, backend, "unknown-predecessor", "3.14.1", true, false);
        }
        verifyFullCompilerPolicy(temporary, "file", "default-descriptor", "3.14.1", false, false);
        verifyFullCompilerPolicy(temporary, "file", "default-descriptor", "3.16.0", true, false);
    }

    private static void verifyFullCompilerPolicy(Path temporary, String backend, String preceding,
            String compilerVersion, boolean enabled, boolean mustInvalidate) throws Exception {
        Fixture fixture = fixture(temporary,
                "test-compiler-" + compilerVersion + "-" + backend + "-" + preceding + "-" + enabled);
        if ("3.16.0".equals(compilerVersion)) {
            fixture.session().getSystemProperties().setProperty("maven.version", "4.2.0-SNAPSHOT");
        }
        fixture.project().getModel().setPackaging("maven-plugin");
        fixture.session().getUserProperties().setProperty("m3.lifecycle.incremental", "true");
        fixture.session().getUserProperties().setProperty("m3.lifecycle.backend", backend);
        fixture.session().getUserProperties().setProperty("m3.lifecycle.testCompilerDelta", Boolean.toString(enabled));
        var repository = (DefaultRepositorySystemSession) fixture.session().getRepositorySession();
        repository.setLocalRepositoryManager(new SimpleLocalRepositoryManagerFactory(new DefaultLocalPathComposer())
                .newInstance(repository, new LocalRepository(Files.createDirectory(fixture.root().resolve("repo")).toFile())));
        Path inventory = Files.createDirectories(fixture.root().resolve(
                "target/maven-status/maven-compiler-plugin/testCompile/default-testCompile"));
        Path inputList = Files.writeString(inventory.resolve("inputFiles.lst"), "prior source list");
        Path createdList = Files.writeString(inventory.resolve("createdFiles.lst"), "prior owned outputs");
        MojoExecution descriptor = goal("maven-plugin-plugin", "3.15.2", "descriptor");
        MojoExecution predecessor = preceding.equals("default-descriptor") ? descriptor
                : new MojoExecution(descriptor.getMojoDescriptor(), preceding, MojoExecution.Source.LIFECYCLE);
        MojoExecution compiler = goal("maven-compiler-plugin", compilerVersion, "testCompile");
        scalar(compiler, "proc", "none");
        var plugin = compiler.getMojoDescriptor().getPluginDescriptor();
        var binary = new DefaultArtifact("org.apache.maven.plugins", "maven-compiler-plugin", compilerVersion,
                "compile", "jar", null, new DefaultArtifactHandler("jar"));
        binary.setFile(Files.writeString(fixture.root().resolve("compiler.jar"), "sealed fixture artifact").toFile());
        plugin.setPluginArtifact(binary);
        plugin.setArtifacts(List.of());

        var manager = (org.apache.maven.plugin.BuildPluginManager) java.lang.reflect.Proxy.newProxyInstance(
                org.apache.maven.plugin.BuildPluginManager.class.getClassLoader(),
                new Class<?>[] {org.apache.maven.plugin.BuildPluginManager.class}, (ignored, method, arguments) -> {
                    if (method.getName().equals("getPluginRealm")) return null;
                    throw new AssertionError("unexpected build-plugin invocation " + method.getName());
                });
        var strategy = new M3LifecycleExecutionStrategy(manager, null,
                org.apache.maven.lifecycle.internal.MojoExecutor::new, null, null);
        var ran = new ArrayList<MojoExecution>();
        strategy.execute(List.of(predecessor, compiler), fixture.session(), execution -> {
            ran.add(execution);
            if (execution == compiler) {
                check(Files.exists(inputList) != mustInvalidate,
                        "unexpected inventory change for compiler " + compilerVersion
                                + " with " + backend + "/" + preceding + "/" + enabled);
            }
        });
        check(ran.equals(List.of(predecessor, compiler)), "portable backend retains both original Maven goals");
        check(Files.readString(createdList).equals("prior owned outputs"),
                "portable backend content check retains Maven compiler output ownership");
    }

    private static void resolvesSelectiveCompilerDependencyCycles() {
        var rows = List.of(testReference("B.java", "test/A.java"), testReference("C.java", "test/B.java"),
                testReference("A.java", "test/C.java"), testReference("Unrelated.java", "main/A.java"));
        check(M3TestSourceDependencies.affectedTestSources(rows, Set.of("A.java")).equals(Set.of("A.java", "B.java", "C.java")),
                "reverse dependency closure terminates on a cycle and visits each test source once");
        check(M3TestSourceDependencies.affectedTestSources(rows, Set.of("Unrelated.java")).equals(Set.of("Unrelated.java")),
                "main-provider names do not create test-source edges");
    }

    private static M3TestSourceDependencies.Occurrence testReference(String consumer, String provider) {
        String binary = provider.substring(provider.indexOf('/') + 1, provider.length() - ".java".length());
        return new M3TestSourceDependencies.Occurrence(consumer, provider, binary, "CLASS", binary, "IDENTIFIER", 1, 1);
    }

    private static void checksOptionalEmptyGeneratedSourceInput(Path temporary) throws IOException {
        Path input = temporary.resolve("optional-generated-producer-input");
        var missing = M3LifecycleFingerprint.observeOptionalGeneratedSources(input);
        var missingOutput = M3LifecycleFingerprint.observeOutputs(List.of(input));
        Files.createDirectory(input);
        var empty = M3LifecycleFingerprint.observeOptionalGeneratedSources(input);
        check(missing.digest().equals(empty.digest()) && empty.filesHashed() == 0,
                "missing and physically empty processor-free generated roots have the same input");
        check(!missingOutput.digest().equals(M3LifecycleFingerprint.observeOutputs(List.of(input)).digest()),
                "ordinary output verification still distinguishes missing and empty directories");
        Path path = input.resolve("Generated.java");
        Files.writeString(path, "class Generated { static int n = 1; }");
        var one = M3LifecycleFingerprint.observeOptionalGeneratedSources(input);
        var time = Files.getLastModifiedTime(path);
        Files.writeString(path, "class Generated { static int n = 2; }");
        Files.setLastModifiedTime(path, time);
        var two = M3LifecycleFingerprint.observeOptionalGeneratedSources(input);
        check(one.filesHashed() == 1 && !one.digest().equals(two.digest())
                && !missing.digest().equals(one.digest()),
                "nonempty generated input retains content proof, including same-time changes");
    }

    private static void countsGeneratedSourcesInWholeInputObservation(Path temporary) throws Exception {
        Fixture fixture = fixture(temporary, "outer-generated-source-observation");
        MojoExecution compiler = goal("maven-compiler-plugin", "3.16.0", "compile");
        scalar(compiler, "proc", "none");
        var descriptor = compiler.getMojoDescriptor().getPluginDescriptor();
        var plugin = new DefaultArtifact("org.apache.maven.plugins", "maven-compiler-plugin", "3.16.0",
                "runtime", "maven-plugin", null, new DefaultArtifactHandler("maven-plugin"));
        // Snapshot observation needs a stable content input, not an executing plugin.
        plugin.setFile(fixture.project().getFile());
        descriptor.setPluginArtifact(plugin);
        descriptor.setArtifacts(List.of());
        var repository = (DefaultRepositorySystemSession) fixture.session().getRepositorySession();
        repository.setLocalRepositoryManager(new SimpleLocalRepositoryManagerFactory(new DefaultLocalPathComposer())
                .newInstance(repository, new LocalRepository(fixture.root().resolve("target/repository").toString())));
        Path generated = fixture.root().resolve("target/generated-sources/annotations");
        List<Path> inputs = List.of(generated);
        var missing = M3LifecycleFingerprint.observeInputs(fixture.session(), compiler, List.of(), inputs);
        Files.createDirectories(generated);
        var empty = M3LifecycleFingerprint.observeInputs(fixture.session(), compiler, List.of(), inputs);
        check(missing.equals(empty),
                "outer evidence keeps missing and empty processor-free generated roots identical");
        Path source = Files.writeString(generated.resolve("Generated.java"), "class Generated {}");
        var one = M3LifecycleFingerprint.observeInputs(fixture.session(), compiler, List.of(), inputs);
        check(one.filesHashed() == empty.filesHashed() + 1
                        && one.payloadBytesRead() == empty.payloadBytesRead() + Files.size(source),
                "outer evidence charges the generated file and payload once");
        check(!one.digest().equals(empty.digest()), "outer evidence still invalidates on generated content");
    }

    private static void acceptsOnlyQualifiedGoalMetadata() throws Exception {
        for (String name : List.of("resources", "testResources")) {
            check(M3LifecycleExecutionStrategy.known(goal("maven-resources-plugin", "3.3.1", name)),
                    "qualified resources goal is admitted");
            check(M3LifecycleExecutionStrategy.known(goal("maven-resources-plugin", "3.5.0", name)),
                    "qualified resources goal is admitted");
        }
        for (String version : List.of("3.13.0", "3.14.1", "3.16.0")) {
            for (String name : List.of("compile", "testCompile")) {
                check(M3LifecycleExecutionStrategy.known(goal("maven-compiler-plugin", version, name)),
                        "qualified compiler version and goal are admitted");
            }
        }
        for (String version : List.of("3.4.1", "3.4.2", "3.5.1")) {
            check(M3LifecycleExecutionStrategy.known(goal("maven-jar-plugin", version, "jar")),
                    "qualified JAR version is admitted");
        }
        MojoExecution normal = goal("maven-compiler-plugin", "3.14.1", "compile");
        MojoExecution direct = new MojoExecution(normal.getMojoDescriptor(), "direct", MojoExecution.Source.CLI);
        direct.setLifecyclePhase("compile");
        check(!M3LifecycleExecutionStrategy.known(direct), "direct CLI goal execution is not silently skipped");
        normal.setLifecyclePhase(null);
        check(!M3LifecycleExecutionStrategy.known(normal), "unbound execution has no lifecycle admission");
        MojoExecution aggregator = goal("maven-compiler-plugin", "3.14.1", "compile");
        aggregator.getMojoDescriptor().setAggregator(true);
        check(!M3LifecycleExecutionStrategy.known(aggregator), "aggregator semantics remain with Maven");
        MojoExecution fork = goal("maven-compiler-plugin", "3.14.1", "compile");
        fork.getMojoDescriptor().setExecutePhase("test");
        check(!M3LifecycleExecutionStrategy.known(fork), "descriptor-declared fork is not cached");
        MojoExecution forked = goal("maven-compiler-plugin", "3.14.1", "compile");
        forked.setForkedExecutions("fixture", List.of(goal("maven-jar-plugin", "3.4.1", "jar")));
        check(!M3LifecycleExecutionStrategy.known(forked), "materialized fork executions remain with Maven");
        MojoExecution foreign = goal("maven-compiler-plugin", "3.14.1", "compile");
        foreign.getPlugin().setGroupId("example.foreign");
        foreign.getMojoDescriptor().getPluginDescriptor().setGroupId("example.foreign");
        check(!M3LifecycleExecutionStrategy.known(foreign), "a matching artifact name does not admit another provider");
        check(!M3LifecycleExecutionStrategy.known(goal("maven-compiler-plugin", "99.0", "compile")),
                "unqualified future plugin versions execute normally");
        check(!M3LifecycleExecutionStrategy.known(goal("maven-jar-plugin", "3.4.1", "test-jar")),
                "attached test JAR goal remains uncached");
        check(!M3LifecycleExecutionStrategy.known(new MojoExecution(new Plugin(), "compile", "missing")),
                "missing descriptor is not evidence");
        for (String[] entry : List.of(new String[] {"maven-surefire-plugin", "test"},
                new String[] {"maven-failsafe-plugin", "integration-test"},
                new String[] {"maven-failsafe-plugin", "verify"},
                new String[] {"maven-install-plugin", "install"},
                new String[] {"maven-deploy-plugin", "deploy"})) {
            MojoExecution execution = goal(entry[0], "3.0.0", entry[1]);
            check(!M3LifecycleExecutionStrategy.known(execution)
                            && Boolean.TRUE.equals(invoke("alwaysRun", new Class<?>[] {MojoExecution.class}, execution)),
                    "tests and publication retain their original execution path");
        }
    }

    private static void rejectsUntrackedResourceOverrides(Path temporary) throws Exception {
        Fixture fixture = fixture(temporary, "resources");
        for (String name : List.of("resources", "testResources")) {
            MojoExecution normal = goal("maven-resources-plugin", "3.3.1", name);
            Object paths = paths(fixture, normal);
            Path expected = fixture.root().resolve(name.equals("resources") ? "target/classes" : "target/test-classes");
            check(list(paths, "outputs").equals(List.of(expected)), "standard resources retain their exact output root");
            for (String property : List.of("resources", "filters")) {
                MojoExecution custom = goal("maven-resources-plugin", "3.3.1", name);
                Xpp3Dom values = new Xpp3Dom(property);
                Xpp3Dom value = new Xpp3Dom(property.equals("resources") ? "resource" : "filter");
                if (property.equals("resources")) {
                    Xpp3Dom directory = new Xpp3Dom("directory");
                    directory.setValue(temporary.resolve("external-resources").toString());
                    value.addChild(directory);
                } else value.setValue(temporary.resolve("external-filter.properties").toString());
                values.addChild(value);
                custom.getConfiguration().addChild(values);
                refused(() -> paths(fixture, custom), "complex resources/filters cannot hide external file contents");
            }
            MojoExecution customOutput = goal("maven-resources-plugin", "3.3.1", name);
            scalar(customOutput, "outputDirectory", temporary.resolve("external-output").toString());
            refused(() -> paths(fixture, customOutput), "custom resources output is outside the admitted contract");
        }
    }

    private static void rejectsUntrackedCompilerConfiguration(Path temporary) throws Exception {
        Fixture fixture = fixture(temporary, "compiler");
        for (String name : List.of("compile", "testCompile")) {
            check(paths(fixture, goal("maven-compiler-plugin", "3.14.1", name)) != null,
                    "default in-process javac layout is admitted");
            for (String argument : List.of("compilerArgument", "compilerArgs", "compilerArguments",
                    "testCompilerArgument", "testCompilerArgs", "testCompilerArguments")) {
                MojoExecution custom = goal("maven-compiler-plugin", "3.14.1", name);
                scalar(custom, argument, "@" + temporary.resolve("external-arguments.txt"));
                refused(() -> paths(fixture, custom), "every supported spelling of opaque compiler arguments is refused");
            }
            for (String property : List.of("jdkToolchain", "annotationProcessorPaths", "annotationProcessors", "compileSourceRoots")) {
                MojoExecution custom = goal("maven-compiler-plugin", "3.14.1", name);
                Xpp3Dom list = new Xpp3Dom(property);
                Xpp3Dom child = new Xpp3Dom("entry");
                child.setValue("external-input");
                list.addChild(child);
                custom.getConfiguration().addChild(list);
                refused(() -> paths(fixture, custom), "opaque compiler providers and roots require their own evidence");
            }
            for (String[] setting : List.of(new String[] {"fork", "true"},
                    new String[] {"executable", temporary.resolve("custom-javac").toString()},
                    new String[] {"compilerId", "eclipse"},
                    new String[] {"useIncrementalCompilation", "false"},
                    new String[] {name.equals("compile") ? "skipMain" : "skip", "true"},
                    new String[] {"outputDirectory", fixture.root().resolve("target/elsewhere").toString()},
                    new String[] {name.equals("compile") ? "generatedSourcesDirectory" : "generatedTestSourcesDirectory",
                            temporary.resolve("external-generated").toString()})) {
                MojoExecution custom = goal("maven-compiler-plugin", "3.14.1", name);
                scalar(custom, setting[0], setting[1]);
                refused(() -> paths(fixture, custom), "custom compiler behavior cannot inherit default output evidence");
            }
        }
    }

    private static void recognizesActualProcessorDiscoveryInputs(Path temporary) throws Exception {
        Fixture fixture = fixture(temporary, "processor");
        Path directory = Files.createDirectories(temporary.resolve("processor-directory/META-INF/services"));
        Files.writeString(directory.resolve("javax.annotation.processing.Processor"), "fixture.FixtureProcessor\n");
        Path jar = processorJar(temporary.resolve("processor-jar"), true);
        Path zip = Files.copy(jar, temporary.resolve("processor.zip"));
        Path plain = processorJar(temporary.resolve("plain-jar"), false);
        MojoExecution compiler = goal("maven-compiler-plugin", "3.14.1", "compile");
        for (Path dependency : List.of(directory.getParent().getParent(), jar)) {
            refused(() -> processors(fixture, compiler, List.of(dependency)),
                    "real directory and automatic-module service declarations require processor evidence");
        }
        processors(fixture, compiler, List.of(plain));
        check(true, "a valid JAR without processor discovery metadata remains eligible");
        refused(() -> processors(fixture, compiler, List.of(zip)),
                "a real processor archive renamed ZIP cannot bypass compiler classpath discovery admission");
        Path corrupt = Files.writeString(temporary.resolve("corrupt.jar"), "not a jar");
        refused(() -> processors(fixture, compiler, List.of(corrupt)), "uninspectable compiler dependencies fail closed");
        MojoExecution disabled = goal("maven-compiler-plugin", "3.14.1", "compile");
        scalar(disabled, "proc", "none");
        processors(fixture, disabled, List.of(jar));
        check(true, "explicitly disabled annotation processing does not execute a discovered processor");
        processors(fixture, disabled, List.of(zip));
        check(true, "proc none also disables discovery from an otherwise uninspectable ZIP classpath entry");
    }

    private static void recognizesProcessorsInTheProjectsOwnOutputs(Path temporary) throws Exception {
        for (String[] location : List.of(new String[] {"compile", "classes"},
                new String[] {"testCompile", "classes"}, new String[] {"testCompile", "test-classes"})) {
            Fixture fixture = fixture(temporary, "output-processor-" + location[0] + "-" + location[1]);
            MojoExecution compiler = goal("maven-compiler-plugin", "3.14.1", location[0]);
            processors(fixture, compiler, List.of());
            check(true, "ordinary project output roots without processor metadata remain eligible");
            Path services = Files.createDirectories(fixture.root().resolve("target/" + location[1] + "/META-INF/services"));
            Files.writeString(services.resolve("javax.annotation.processing.Processor"), "fixture.FixtureProcessor\n");
            refused(() -> processors(fixture, compiler, List.of()),
                    "Maven's own compiler classpath can discover processors in project output, even without dependency artifacts");
            MojoExecution disabled = goal("maven-compiler-plugin", "3.14.1", location[0]);
            scalar(disabled, "proc", "none");
            processors(fixture, disabled, List.of());
            check(true, "proc none keeps project-provided processor discovery disabled for the exact compile goal");
        }
    }

    private static void tracksConfiguredArchiveFiles(Path temporary) throws Exception {
        Fixture standard = fixture(temporary, "archive-standard");
        check(list(paths(standard, goal("maven-jar-plugin", "3.4.1", "jar")), "inputs")
                        .equals(List.of(standard.root().resolve("target/classes"))),
                "the standard archive retains its classes input without speculative external files");
        for (boolean external : List.of(false, true)) {
            Fixture fixture = fixture(temporary, external ? "archive-external" : "archive-build");
            Path build = Files.createDirectories(fixture.root().resolve("target"));
            Path manifest = Files.writeString(build.resolve("custom-manifest.mf"), "Manifest-Version: 1.0\n");
            Path properties = external ? temporary.resolve("external-pom.properties") : build.resolve("custom-pom.properties");
            Files.writeString(properties, "version=A\n");
            MojoExecution jar = goal("maven-jar-plugin", "3.4.1", "jar");
            Xpp3Dom archive = new Xpp3Dom("archive");
            Xpp3Dom manifestFile = new Xpp3Dom("manifestFile");
            manifestFile.setValue("${project.build.directory}/custom-manifest.mf");
            archive.addChild(manifestFile);
            Xpp3Dom propertiesFile = new Xpp3Dom("pomPropertiesFile");
            propertiesFile.setValue(external ? properties.toString() : "${project.build.directory}/custom-pom.properties");
            archive.addChild(propertiesFile);
            jar.getConfiguration().addChild(archive);
            Object archivePaths = paths(fixture, jar);
            List<Path> inputs = list(archivePaths, "inputs").stream().map(Path.class::cast).toList();
            check(inputs.equals(List.of(build.resolve("classes"), manifest, properties)),
                    "both archive files are resolved as exact inputs, including files outside the module or beneath target");
            check(list(archivePaths, "outputs").equals(List.of(build.resolve("fixture-1.jar"))),
                    "configured archive source files are inputs, not owned archive outputs");
            String original = M3LifecycleFingerprint.outputs(inputs);
            var propertiesTime = Files.getLastModifiedTime(properties);
            Files.writeString(properties, "version=B\n");
            Files.setLastModifiedTime(properties, propertiesTime);
            String changedProperties = M3LifecycleFingerprint.outputs(inputs);
            check(!original.equals(changedProperties),
                    "the common content fingerprint detects a same-size, same-time POM properties change");
            var manifestTime = Files.getLastModifiedTime(manifest);
            Files.writeString(manifest, "Manifest-Version: 2.0\n");
            Files.setLastModifiedTime(manifest, manifestTime);
            check(!changedProperties.equals(M3LifecycleFingerprint.outputs(inputs)),
                    "the common content fingerprint detects a same-size, same-time manifest change");
            check(list(paths(fixture, jar), "inputs").equals(inputs),
                    "file-content changes preserve resolved input identity while changing content evidence");
        }
    }

    private static void preservesJarAndCompilerProjectState(Path temporary) throws Exception {
        Fixture fixture = fixture(temporary, "restore");
        MojoExecution jar = goal("maven-jar-plugin", "3.4.1", "jar");
        Object jarPaths = paths(fixture, jar);
        Path artifact = fixture.root().resolve("target/fixture-1.jar");
        check(artifact.equals(accessor(jarPaths, "artifact")), "main JAR identity is the exact configured artifact path");
        Files.createDirectories(artifact.getParent());
        Files.writeString(artifact, "recorded fixture bytes");
        restore(fixture, jar, jarPaths);
        check(fixture.project().getArtifact().getFile().equals(artifact.toFile()), "a JAR hit restores Maven's main artifact file");
        check(fixture.project().hasLifecyclePhase("package"), "a JAR hit restores completed lifecycle bookkeeping");
        for (String[] setting : List.of(new String[] {"classifier", "sources"},
                new String[] {"outputDirectory", temporary.resolve("other-jars").toString()},
                new String[] {"finalName", "../escaped"})) {
            MojoExecution custom = goal("maven-jar-plugin", "3.4.1", "jar");
            scalar(custom, setting[0], setting[1]);
            refused(() -> paths(fixture, custom), "attached or externally located archive cannot use main-JAR restoration");
        }
        for (String name : List.of("compile", "testCompile")) {
            MojoExecution compiler = goal("maven-compiler-plugin", "3.14.1", name);
            Object compilerPaths = paths(fixture, compiler);
            Path generated = fixture.root().resolve(name.equals("compile")
                    ? "target/generated-sources/annotations" : "target/generated-test-sources/test-annotations");
            Files.createDirectories(generated);
            restore(fixture, compiler, compilerPaths);
            List<String> roots = name.equals("compile") ? fixture.project().getCompileSourceRoots()
                    : fixture.project().getTestCompileSourceRoots();
            check(roots.contains(generated.toString()), "compiler hit restores the matching generated-source root");
            check(fixture.project().hasLifecyclePhase(name.equals("compile") ? "compile" : "test-compile"),
                    "compiler hit retains Maven lifecycle state");
        }
    }

    private static void rejectsUnqualifiedProjectLayouts(Path temporary) throws Exception {
        Fixture fixture = fixture(temporary, "layouts");
        MojoExecution compile = goal("maven-compiler-plugin", "3.14.1", "compile");
        fixture.project().setPackaging("war");
        refused(() -> paths(fixture, compile), "non-JAR packaging does not inherit Java JAR assumptions");
        fixture.project().setPackaging("jar");
        fixture.project().getBuild().addExtension(new Extension());
        refused(() -> paths(fixture, compile), "unqualified build extensions retain original behavior");
        fixture.project().getBuild().getExtensions().clear();
        fixture.project().getAttachedArtifacts().add(new DefaultArtifact("fixture", "extra", "1", "compile", "jar", "extra",
                new DefaultArtifactHandler("jar")));
        refused(() -> paths(fixture, compile), "existing artifact attachments are not reconstructed speculatively");
        fixture.project().getAttachedArtifacts().clear();
        fixture.project().getAttachedArtifacts().add(new DefaultArtifact("fixture", "fixture", "1", "compile", "pom", "consumer",
                new DefaultArtifactHandler("pom")));
        refused(() -> paths(fixture, compile), "a custom consumer POM cannot impersonate Maven's original lazy transformed artifact");
        fixture.project().getAttachedArtifacts().clear();
        check(Boolean.TRUE.equals(invoke("unchangedAttachments", new Class<?>[] {MavenProject.class, List.class},
                fixture.project(), List.of())), "empty Maven3 attachments preserve identity without materialization");
        fixture.project().getBuild().setDirectory(fixture.root().toString());
        refused(() -> paths(fixture, compile), "module-root output ownership is refused");
    }

    private static void preservesCompilerCreatedFileInventory(Path temporary) throws Exception {
        Fixture fixture = fixture(temporary, "compiler-inventory");
        MojoExecution compiler = goal("maven-compiler-plugin", "3.14.1", "compile");
        Object paths = paths(fixture, compiler);
        Path status = Files.createDirectories(fixture.root().resolve("target/maven-status/maven-compiler-plugin/compile/default-compile"));
        Path inputs = Files.writeString(status.resolve("inputFiles.lst"), "old input\n");
        Path created = Files.writeString(status.resolve("createdFiles.lst"), "Old.class\n");
        invoke("forceCompilerContentCheck", new Class<?>[] {MojoExecution.class, paths.getClass()}, compiler, paths);
        check(!Files.exists(inputs), "a verified content miss invalidates the compiler's timestamp-based input inventory");
        check(Files.readString(created).equals("Old.class\n"), "created-file inventory survives so javac can remove deleted-source outputs");
    }

    private static void excludesOnlyInternalSystemCoordination(Path temporary) throws Exception {
        Properties normal = new Properties();
        normal.setProperty("fixture.property", "original");
        String baseline = propertyFingerprint(normal, true);
        String leaseName = "io.synexia.maven.polyglot.ModuleStateDb.lease.v3." + "a".repeat(64);
        List<String> before = System.getProperties().stringPropertyNames().stream()
                .filter(ModuleStateDb::isJvmLeaseProperty).sorted().toList();
        Path module = Files.createDirectories(temporary.resolve("property-coordination"));
        try (ModuleStateDb state = ModuleStateDb.open(module, "embedded")) {
            state.record("property-probe", "a".repeat(64), "b".repeat(64));
            List<String> leases = System.getProperties().stringPropertyNames().stream()
                    .filter(ModuleStateDb::isJvmLeaseProperty).sorted().toList();
            check(leases.equals(before), "a live registry lease does not mutate system properties");
            check(ModuleStateDb.isJvmLeaseProperty(leaseName), "a legacy lease property remains recognizable");
            Properties withLease = new Properties();
            withLease.putAll(normal);
            withLease.setProperty(leaseName, "legacy-owner");
            check(baseline.equals(propertyFingerprint(withLease, true)),
                    "an embedded Maven system-property snapshot does not inherit temporary lease ownership");
            check(!propertyFingerprint(normal, false).equals(propertyFingerprint(withLease, false)),
                    "an explicitly supplied user property is still a build input even in the reserved namespace");
            withLease.setProperty(leaseName, "another-owner");
            check(baseline.equals(propertyFingerprint(withLease, true)),
                    "a concurrent owner's token does not perturb lifecycle fingerprints");
            withLease.setProperty("fixture.property", "changed");
            check(!baseline.equals(propertyFingerprint(withLease, true)),
                    "ordinary system properties still invalidate the fingerprint");
            withLease.setProperty("fixture.property", "original");
            withLease.setProperty(leaseName + "-user", "tracked");
            check(!ModuleStateDb.isJvmLeaseProperty(leaseName + "-user")
                            && !baseline.equals(propertyFingerprint(withLease, true)),
                    "lookalike property names cannot escape input tracking");
        }
        check(System.getProperties().stringPropertyNames().stream().filter(ModuleStateDb::isJvmLeaseProperty)
                .sorted().toList().equals(before), "closing a registry lease leaves legacy properties untouched");
    }

    /** Internal module receipts and watcher snapshots must not invalidate the original goal. */
    private static void internalM3StateDoesNotPerturbModuleFingerprint(Path temporary) throws Exception {
        Path root = Files.createDirectories(temporary.resolve("internal-state-fingerprint"));
        Path source = Files.createDirectories(root.resolve("src")).resolve("A.java");
        Files.writeString(source, "class A {}\\n");
        Files.createDirectories(root.resolve("child"));
        String baseline = moduleRootFingerprint(root);
        Files.createDirectories(root.resolve("child/.m3"));
        Files.createDirectories(root.resolve("child/.m3-watch"));
        Files.createDirectories(root.resolve(".m3"));
        Files.createDirectories(root.resolve(".m3-watch"));
        Files.writeString(root.resolve(".m3/module.m3db"), "first");
        Files.writeString(root.resolve("child/.m3/module.m3db"), "first");
        Files.writeString(root.resolve(".m3-watch/state.bin"), "first");
        Files.writeString(root.resolve("child/.m3-watch/state.bin"), "first");
        check(baseline.equals(moduleRootFingerprint(root)),
                "internal M3DB and M3File state never enter module-root fingerprints");
        Files.writeString(root.resolve("child/.m3/module.m3db"), "second");
        Files.writeString(root.resolve(".m3-watch/state.bin"), "second");
        check(baseline.equals(moduleRootFingerprint(root)),
                "updated receipts and watcher checkpoints cannot trigger a new module generation");
        Files.writeString(source, "class A { int a; }\\n");
        check(!baseline.equals(moduleRootFingerprint(root)),
                "ordinary source bytes still change the module generation");
        String beforeUser = moduleRootFingerprint(root);
        Path user = Files.writeString(root.resolve(".m3/user-config.json"), "version=A\\n");
        String withUser = moduleRootFingerprint(root);
        check(!beforeUser.equals(withUser), "ordinary .m3 user configuration is included in module identity");
        var timestamp = Files.getLastModifiedTime(user);
        Files.writeString(user, "version=B\\n");
        Files.setLastModifiedTime(user, timestamp);
        check(!withUser.equals(moduleRootFingerprint(root)),
                "same-size same-mtime .m3 user configuration changes still invalidate content identity");
        Path nestedUser = Files.writeString(root.resolve("child/.m3/user-config.json"), "nested");
        String withNested = moduleRootFingerprint(root);
        Files.writeString(nestedUser, "changed");
        check(!withNested.equals(moduleRootFingerprint(root)),
                "nested module ordinary configuration is also source-visible");
        Files.createDirectories(root.resolve("child/.M3"));
        String beforeCaseVariant = moduleRootFingerprint(root);
        Files.writeString(root.resolve("child/.M3/USER-NOTES.TXT"), "case-variant-user-input");
        check(!beforeCaseVariant.equals(moduleRootFingerprint(root)),
                "a case-varied M3 directory retains original user file content identity");
        Method guard = M3LifecycleFingerprint.class.getDeclaredMethod("refuseInternalState", Path.class, Path.class);
        guard.setAccessible(true);
        guard.invoke(null, root, user); // ordinary file remains an explicit input
        boolean rejected = false;
        try {
            guard.invoke(null, root, root.resolve(".m3/module.m3db"));
        } catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof IOException) {
                rejected = true;
            } else {
                throw failure;
            }
        }
        check(rejected, "an explicitly declared M3DB-owned path remains forbidden");
        for (String owned : List.of(".m3/module.m3db", "child/.m3/module.m3db",
                "child/.m3-watch/state.bin", ".M3/MODULE.M3DB")) {
            boolean denied = false;
            try {
                guard.invoke(null, root, root.resolve(owned));
            } catch (InvocationTargetException failure) {
                if (failure.getCause() instanceof IOException) {
                    denied = true;
                } else {
                    throw failure;
                }
            }
            check(denied, "Maven filters and other direct inputs must reject owned M3 state: " + owned);
        }

    }

    /**
     * The m3:machine-fingerprints MIndexDB analysis store under .m3/maven is
     * M3-owned cache state: its writes must not invalidate lifecycle receipts,
     * while ordinary user files under .m3 remain content-hashed inputs.
     */
    private static void analysisStoreDoesNotPerturbModuleFingerprint(Path temporary) throws Exception {
        Path root = Files.createDirectories(temporary.resolve("analysis-store-fingerprint"));
        Path source = Files.createDirectories(root.resolve("src")).resolve("A.java");
        Files.writeString(source, "class A {}\n");
        Path user = Files.createDirectories(root.resolve(".m3")).resolve("user-config.json");
        Files.writeString(user, "version=A\n");
        Files.createDirectories(root.resolve("child/src"));
        String baseline = moduleRootFingerprint(root);
        for (String module : List.of("", "child/")) {
            // First publication creates the .m3/maven parent, the store and its sibling lock.
            Path store = Files.createDirectories(root.resolve(module + ".m3/maven/mindexdb"));
            Files.writeString(store.resolve("maven-syntax-fingerprints-v1.miart"), "first");
            Files.writeString(root.resolve(module + ".m3/maven/mindexdb.lock"), "");
        }
        check(baseline.equals(moduleRootFingerprint(root)),
                "creating MIndexDB analysis stores at any reactor depth does not change module identity");
        Files.writeString(root.resolve(".m3/maven/mindexdb/maven-syntax-fingerprints-v1.miart"), "second-generation");
        Path added = Files.writeString(root.resolve("child/.m3/maven/mindexdb/other-root.miart"), "added");
        Files.writeString(root.resolve(".m3/maven/mindexdb.lock"), "held");
        check(baseline.equals(moduleRootFingerprint(root)),
                "MIndexDB artifact and lock writes do not invalidate lifecycle receipts of the module or parents");
        Files.delete(added);
        check(baseline.equals(moduleRootFingerprint(root)),
                "pruning an MIndexDB artifact does not invalidate lifecycle receipts");
        Files.writeString(user, "version=B\n");
        String withUser = moduleRootFingerprint(root);
        check(!baseline.equals(withUser),
                "ordinary .m3 user configuration beside the analysis store is still content-hashed");
        Path neighbour = Files.writeString(root.resolve(".m3/maven/notes.txt"), "user");
        String withNeighbour = moduleRootFingerprint(root);
        check(!withUser.equals(withNeighbour),
                "an ordinary user file beside the store under .m3/maven remains a module input");
        Files.writeString(neighbour, "edited");
        String editedNeighbour = moduleRootFingerprint(root);
        check(!withNeighbour.equals(editedNeighbour), "edits to that ordinary .m3/maven file still invalidate");
        Files.writeString(root.resolve("child/.m3/maven/mindexdb-notes.txt"), "lookalike");
        String withLookalike = moduleRootFingerprint(root);
        check(!editedNeighbour.equals(withLookalike), "store-like sibling names are not reserved");
        Files.writeString(source, "class A { int a; }\n");
        check(!withLookalike.equals(moduleRootFingerprint(root)),
                "ordinary source bytes still change the module generation beside the analysis store");
        Method guard = M3LifecycleFingerprint.class.getDeclaredMethod("refuseInternalState", Path.class, Path.class);
        guard.setAccessible(true);
        guard.invoke(null, root, neighbour); // ordinary .m3/maven file remains an explicit input
        for (String owned : List.of(".m3/maven", ".m3/maven/mindexdb",
                ".m3/maven/mindexdb/maven-syntax-fingerprints-v1.miart", ".m3/maven/mindexdb.lock",
                "child/.m3/maven/mindexdb/other-root.miart", ".M3/MAVEN/MINDEXDB.LOCK")) {
            boolean denied = false;
            try {
                guard.invoke(null, root, root.resolve(owned));
            } catch (InvocationTargetException failure) {
                if (failure.getCause() instanceof IOException) {
                    denied = true;
                } else {
                    throw failure;
                }
            }
            check(denied, "explicit inputs must reject the owned MIndexDB analysis store: " + owned);
        }
    }

    private static void excludesOtherReactorOutputsButNotSources(Path temporary) throws Exception {
        Fixture fixture = fixture(temporary, "reactor-output-closure");
        Path root = fixture.root();
        Path nested = Files.createDirectories(root.resolve("nested"));
        Path input = Files.writeString(nested.resolve("Input.java"), "class Input {}\\n");
        Path nestedPom = Files.writeString(nested.resolve("pom.xml"), "<project/>\\n");
        Model nestedModel = new Model();
        nestedModel.setModelVersion("4.0.0");
        nestedModel.setGroupId("fixture");
        nestedModel.setArtifactId("nested");
        nestedModel.setVersion("1");
        Build nestedBuild = new Build();
        Path nestedOutput = nested.resolve("target");
        nestedBuild.setDirectory(nestedOutput.toString());
        nestedModel.setBuild(nestedBuild);
        MavenProject child = new MavenProject(nestedModel);
        child.setFile(nestedPom.toFile());
        fixture.session().setProjects(List.of(fixture.project(), child));
        List<Path> exclusions = M3LifecycleFingerprint.reactorOutputExclusions(
                fixture.session(), fixture.project(), root, root.resolve("target"));
        check(exclusions.contains(nestedOutput),
                "original reactor metadata identifies the exact nested module output directory");
        M3LifecycleFingerprint.refuseNestedReactorOutputRoot(root, root.resolve("target"),
                exclusions, "nested/src");
        refused(() -> M3LifecycleFingerprint.refuseNestedReactorOutputRoot(
                        root, root.resolve("target"), exclusions, "nested"),
                "parent resource/source root including child generated outputs must run uncached");
        refused(() -> M3LifecycleFingerprint.refuseNestedReactorOutputRoot(
                        root, root.resolve("target"), exclusions, "nested/target/classes"),
                "parent source root inside child output directory must run uncached");
        refused(() -> M3LifecycleFingerprint.refuseNestedReactorOutputRoot(
                        root, root.resolve("target"), exclusions, "."),
                "parent project-root resources cannot hide a nested module's generated outputs");
        String before = moduleRootFingerprint(root, exclusions);
        Files.createDirectories(nestedOutput.resolve("classes"));
        Files.writeString(nestedOutput.resolve("classes/Generated.class"), "generated-v1");
        check(before.equals(moduleRootFingerprint(root, exclusions)),
                "nested module output publication does not invalidate the parent's unrelated goal");
        Path generated = nestedOutput.resolve("classes/Generated.class");
        String explicitBefore = M3LifecycleFingerprint.outputs(List.of(generated));
        Files.writeString(generated, "generated-v2");
        check(before.equals(moduleRootFingerprint(root, exclusions)),
                "nested output changes remain outside the parent's broad input tree");
        check(!explicitBefore.equals(M3LifecycleFingerprint.outputs(List.of(generated))),
                "explicitly declared reactor product bytes still invalidate dependency fingerprints");
        Files.delete(generated);
        check(before.equals(moduleRootFingerprint(root, exclusions)),
                "deleted generated outputs also do not invalidate a parent input tree");
        Files.writeString(input, "class Input { int value; }\\n");
        check(!before.equals(moduleRootFingerprint(root, exclusions)),
                "nested source changes remain visible to conservative parent fingerprints");
        String beforePom = moduleRootFingerprint(root, exclusions);
        Files.writeString(nestedPom, "<project><name>changed</name></project>\\n");
        check(!beforePom.equals(moduleRootFingerprint(root, exclusions)),
                "nested reactor POM changes remain visible to conservative parent fingerprints");
        nestedBuild.setDirectory(root.toString());
        refused(() -> M3LifecycleFingerprint.reactorOutputExclusions(
                        fixture.session(), fixture.project(), root, root.resolve("target")),
                "another module cannot claim the parent root as its output directory");
    }

    private static String moduleRootFingerprint(Path root) throws Exception {
        return moduleRootFingerprint(root, List.of());
    }

    private static String moduleRootFingerprint(Path root, List<Path> excluded) throws Exception {
        var constructor = M3LifecycleFingerprint.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object fingerprint = constructor.newInstance();
        Method tree = M3LifecycleFingerprint.class.getDeclaredMethod("moduleTree", Path.class, List.class);
        tree.setAccessible(true);
        tree.invoke(fingerprint, root, excluded);
        Method finish = M3LifecycleFingerprint.class.getDeclaredMethod("finish");
        finish.setAccessible(true);
        return (String) finish.invoke(fingerprint);
    }

    private static void shaScanEvidenceMatchesOriginalKeys(Path temporary) throws Exception {
        Path root = Files.createDirectories(temporary.resolve("sha-observation-counts"));
        Path input = Files.writeString(root.resolve("Input.java"), "class Input {}\\n");
        Path other = Files.writeString(root.resolve("metadata.properties"), "name=first\\n");
        List<Path> observedPaths = List.of(input, other);
        M3LifecycleFingerprint.Evidence observed = M3LifecycleFingerprint.observeOutputs(observedPaths);
        check(observed.filesHashed() == 2, "every admitted file content SHA is counted exactly once");
        check(observed.payloadBytesRead() == Files.size(input) + Files.size(other),
                "observed bytes count actual payload bytes, not metadata, directory names or SHA output");
        check(observed.digest().equals(M3LifecycleFingerprint.outputs(observedPaths)),
                "instrumentation preserves the exact original output fingerprint contract");
        var previousTime = Files.getLastModifiedTime(other);
        Files.writeString(other, "name=other\\n");
        Files.setLastModifiedTime(other, previousTime);
        M3LifecycleFingerprint.Evidence changed = M3LifecycleFingerprint.observeOutputs(observedPaths);
        check(!observed.digest().equals(changed.digest()),
                "same-size same-time input content edits invalidate the old SHA result");
        check(changed.filesHashed() == 2 && changed.payloadBytesRead() == observed.payloadBytesRead(),
                "instrumentation still reads the complete declared byte content after a same-size edit");
    }

    private static void coldAndDirtyGoalsDoNotHashOldOutputs(Path temporary) throws Exception {
        Path root = Files.createDirectories(temporary.resolve("m3-cold-output-preflight"));
        Path output = Files.writeString(root.resolve("Output.class"), "compiled-output-v1\\n");
        List<Path> outputs = List.of(output);
        String original = M3LifecycleFingerprint.outputs(outputs);
        String inputDigest = "verified-input-generation";
        check(M3LifecycleExecutionStrategy.existingOutputForReuse(null, inputDigest, outputs, null) == null,
                "a cold lifecycle goal has no receipt and never scans old output content");
        check(M3LifecycleExecutionStrategy.existingOutputForReuse(
                        new String[] {"stale-input-generation", original}, inputDigest, outputs, null) == null,
                "a changed input makes old output content irrelevant to cache admission");
        check(M3LifecycleExecutionStrategy.existingOutputForReuse(
                        new String[] {inputDigest, original}, inputDigest, outputs, root.resolve("missing.jar")) == null,
                "a missing required attached artifact prevents old output scans");
        check(M3LifecycleExecutionStrategy.existingOutputForReuse(
                        new String[] {inputDigest}, inputDigest, outputs, null) == null,
                "malformed old receipts never grant a content-hash reuse path");
        check(M3LifecycleExecutionStrategy.existingOutputForReuse(
                        new String[] {inputDigest, null}, inputDigest, outputs, null) == null,
                "a malformed missing output digest must fail closed rather than be dereferenced");
        M3LifecycleFingerprint.Evidence valid = M3LifecycleExecutionStrategy.existingOutputForReuse(
                new String[] {inputDigest, original}, inputDigest, outputs, output);
        check(valid != null && valid.digest().equals(original)
                        && valid.filesHashed() == 1 && valid.payloadBytesRead() == Files.size(output),
                "a matching receipt verifies exactly the original output bytes and key");
        var timestamp = Files.getLastModifiedTime(output);
        Files.writeString(output, "compiled-output-v2\\n");
        Files.setLastModifiedTime(output, timestamp);
        M3LifecycleFingerprint.Evidence mutated = M3LifecycleExecutionStrategy.existingOutputForReuse(
                new String[] {inputDigest, original}, inputDigest, outputs, output);
        check(mutated != null && !mutated.digest().equals(original)
                        && mutated.filesHashed() == 1 && mutated.payloadBytesRead() == Files.size(output),
                "same-size, restored-timestamp output tampering remains detectable on warm admission");
    }

    private static void reusedScratchPreservesShaAcrossFileAndChunkBoundaries(Path temporary) throws Exception {
        Path root = Files.createDirectories(temporary.resolve("m3-file-scratch"));
        int[] sizes = {0, 1, 65_535, 65_536, 65_537, 131_073, 3};
        long totalBytes = 0;
        List<Path> files = new ArrayList<>();
        for (int i = 0; i < sizes.length; i++) {
            byte[] payload = new byte[sizes[i]];
            for (int j = 0; j < payload.length; j++) {
                payload[j] = (byte) ((i * 97 + j * 17) & 0xff);
            }
            Path file = Files.write(root.resolve(String.format("f-%02d.bin", i)), payload);
            files.add(file);
            totalBytes += payload.length;
        }
        M3LifecycleFingerprint.Evidence baseline = M3LifecycleFingerprint.observeOutputs(List.of(root));
        check(baseline.filesHashed() == sizes.length && baseline.payloadBytesRead() == totalBytes,
                "reused SHA scratch accounts for empty, short, 64-KiB and multi-chunk files without extra reads");
        check(baseline.digest().equals(M3LifecycleFingerprint.outputs(List.of(root))),
                "per-fingerprint SHA scratch preserves the identical tree output identity");
        Path changed = files.get(5);
        byte[] before = Files.readAllBytes(changed);
        var previousTime = Files.getLastModifiedTime(changed);
        byte[] altered = before.clone();
        altered[65_536] ^= 0x5a;
        Files.write(changed, altered);
        Files.setLastModifiedTime(changed, previousTime);
        M3LifecycleFingerprint.Evidence mutation = M3LifecycleFingerprint.observeOutputs(List.of(root));
        check(!baseline.digest().equals(mutation.digest())
                        && mutation.filesHashed() == sizes.length && mutation.payloadBytesRead() == totalBytes,
                "same-size same-timestamp content mutation after a 64-KiB boundary still invalidates SHA");
        Files.write(changed, before);
        Files.setLastModifiedTime(changed, previousTime);
        check(baseline.digest().equals(M3LifecycleFingerprint.outputs(List.of(root))),
                "restoring exact bytes restores the canonical digest across reused read buffers");
    }

    private static String propertyFingerprint(Properties properties, boolean system) throws Exception {
        var constructor = M3LifecycleFingerprint.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object fingerprint = constructor.newInstance();
        Method collect = M3LifecycleFingerprint.class.getDeclaredMethod("properties", Properties.class, boolean.class);
        collect.setAccessible(true);
        collect.invoke(fingerprint, properties, system);
        Method finish = M3LifecycleFingerprint.class.getDeclaredMethod("finish");
        finish.setAccessible(true);
        return (String) finish.invoke(fingerprint);
    }

    private static Path processorJar(Path directory, boolean service) throws Exception {
        Files.createDirectories(directory);
        Path source = directory.resolve("FixtureProcessor.java");
        Files.writeString(source, """
                package fixture;
                public final class FixtureProcessor extends javax.annotation.processing.AbstractProcessor {
                    public java.util.Set<String> getSupportedAnnotationTypes() { return java.util.Set.of("*"); }
                    public javax.lang.model.SourceVersion getSupportedSourceVersion() {
                        return javax.lang.model.SourceVersion.RELEASE_17;
                    }
                    public boolean process(java.util.Set<? extends javax.lang.model.element.TypeElement> annotations,
                            javax.annotation.processing.RoundEnvironment round) { return false; }
                }
                """, StandardCharsets.UTF_8);
        Path classes = Files.createDirectories(directory.resolve("classes"));
        var javac = ToolProvider.getSystemJavaCompiler();
        if (javac == null) throw new AssertionError("processor fixture requires a full JDK");
        int compiled = javac.run(null, null, null, "--release", "17", "-d", classes.toString(), source.toString());
        if (compiled != 0) throw new AssertionError("real processor fixture did not compile");
        Path jar = directory.resolve("fixture.jar");
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(jar))) {
            output.putNextEntry(new JarEntry("fixture/FixtureProcessor.class"));
            output.write(Files.readAllBytes(classes.resolve("fixture/FixtureProcessor.class")));
            output.closeEntry();
            if (service) {
                output.putNextEntry(new JarEntry("META-INF/services/javax.annotation.processing.Processor"));
                output.write("fixture.FixtureProcessor\n".getBytes(StandardCharsets.UTF_8));
                output.closeEntry();
            }
        }
        return jar;
    }

    // Maven 3.9.9 deprecates its public session constructors; this fixture deliberately
    // constructs that real model without booting a second container or replacing its API.
    @SuppressWarnings("deprecation")
    private static Fixture fixture(Path temporary, String name) throws IOException {
        Path root = Files.createDirectories(temporary.resolve(name));
        Path pom = Files.writeString(root.resolve("pom.xml"), "<project/>\n");
        Model model = new Model();
        model.setModelVersion("4.0.0");
        model.setGroupId("fixture"); model.setArtifactId("fixture"); model.setVersion("1"); model.setPackaging("jar");
        Build build = new Build();
        build.setDirectory(root.resolve("target").toString());
        build.setOutputDirectory(root.resolve("target/classes").toString());
        build.setTestOutputDirectory(root.resolve("target/test-classes").toString());
        build.setFinalName("fixture-1");
        model.setBuild(build);
        MavenProject project = new MavenProject(model);
        project.setFile(pom.toFile());
        project.setArtifact(new DefaultArtifact("fixture", "fixture", "1", "compile", "jar", null,
                new DefaultArtifactHandler("jar")));
        DefaultMavenExecutionRequest request = new DefaultMavenExecutionRequest();
        request.setBaseDirectory(root.toFile());
        request.setSystemProperties(new Properties());
        request.setUserProperties(new Properties());
        MavenSession session = new MavenSession(null, new DefaultRepositorySystemSession(), request,
                new DefaultMavenExecutionResult());
        session.setProjects(List.of(project));
        session.setCurrentProject(project);
        return new Fixture(root, session);
    }

    private static MojoExecution goal(String artifact, String version, String name) {
        Plugin plugin = new Plugin();
        plugin.setGroupId("org.apache.maven.plugins"); plugin.setArtifactId(artifact); plugin.setVersion(version);
        PluginDescriptor descriptor = new PluginDescriptor();
        descriptor.setGroupId(plugin.getGroupId()); descriptor.setArtifactId(artifact); descriptor.setVersion(version);
        descriptor.setPlugin(plugin);
        MojoDescriptor mojo = new MojoDescriptor();
        mojo.setPluginDescriptor(descriptor); mojo.setGoal(name);
        MojoExecution execution = new MojoExecution(mojo, "default-" + name, MojoExecution.Source.LIFECYCLE);
        execution.setLifecyclePhase(switch (name) {
            case "resources" -> "process-resources";
            case "testResources" -> "process-test-resources";
            case "testCompile" -> "test-compile";
            case "jar" -> "package";
            default -> name;
        });
        execution.setConfiguration(new Xpp3Dom("configuration"));
        return execution;
    }

    private static void scalar(MojoExecution execution, String name, String value) {
        Xpp3Dom child = new Xpp3Dom(name);
        child.setValue(value);
        execution.getConfiguration().addChild(child);
    }

    private static Object paths(Fixture fixture, MojoExecution execution) throws Exception {
        return invoke("paths", new Class<?>[] {MavenSession.class, MojoExecution.class, Path.class},
                fixture.session(), execution, fixture.root());
    }

    private static void processors(Fixture fixture, MojoExecution execution, List<Path> dependencies) throws Exception {
        invoke("rejectProcessors", new Class<?>[] {MavenSession.class, MojoExecution.class, List.class},
                fixture.session(), execution, dependencies);
    }

    private static void restore(Fixture fixture, MojoExecution execution, Object paths) throws Exception {
        invoke("restore", new Class<?>[] {MavenProject.class, MojoExecution.class, paths.getClass()},
                fixture.project(), execution, paths);
    }

    private static List<?> list(Object value, String name) throws Exception {
        return (List<?>) accessor(value, name);
    }

    private static Object accessor(Object value, String name) throws Exception {
        Method method = value.getClass().getDeclaredMethod(name);
        method.setAccessible(true);
        return method.invoke(value);
    }

    private static Object invoke(String name, Class<?>[] parameters, Object... arguments) throws Exception {
        Method method = M3LifecycleExecutionStrategy.class.getDeclaredMethod(name, parameters);
        method.setAccessible(true);
        try {
            return method.invoke(null, arguments);
        } catch (InvocationTargetException wrapped) {
            if (wrapped.getCause() instanceof Exception exception) throw exception;
            if (wrapped.getCause() instanceof Error error) throw error;
            throw wrapped;
        }
    }

    private static void refused(Checked action, String message) throws Exception {
        boolean refused = false;
        try { action.run(); }
        catch (IOException expected) { refused = true; }
        check(refused, message);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    @FunctionalInterface private interface Checked { void run() throws Exception; }

    private record Fixture(Path root, MavenSession session) {
        MavenProject project() { return session.getCurrentProject(); }
    }
}
