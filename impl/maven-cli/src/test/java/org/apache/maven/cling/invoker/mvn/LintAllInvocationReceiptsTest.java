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
package org.apache.maven.cling.invoker.mvn;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

import org.apache.maven.execution.DefaultMavenExecutionRequest;
import org.apache.maven.execution.DefaultMavenExecutionResult;
import org.apache.maven.execution.ExecutionEvent;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.model.Build;
import org.apache.maven.model.Model;
import org.apache.maven.model.Plugin;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.project.MavenProject;
import org.eclipse.aether.DefaultRepositorySystemSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class LintAllInvocationReceiptsTest {
    private static final String BRIDGE = "org.apache.maven.lint-all.invocation-receipts";
    private static final String PAYLOAD = "summary\nfixture\ndiagnostics\n";

    @TempDir
    Path workspace;

    @BeforeEach
    void canonicalizeWorkspace() throws java.io.IOException {
        // The platform temporary directory may itself have a symlink ancestor (macOS /var).
        workspace = workspace.toRealPath();
    }

    @Test
    void isolatesConcurrentInvocationsAndRejectsChangedOrEndedReceipts() throws Exception {
        MavenProject project = project(workspace);
        MavenSession a = session(project);
        MavenSession b = session(project);
        var first = new LintAllInvocationReceipts();
        var second = new LintAllInvocationReceipts();
        first.attach(a);
        second.attach(b);

        var original = compilerGoal();
        var duplicate = compilerGoal();
        var ended = compilerGoal();
        var failed = compilerGoal();
        first.started(event(a, project, original));
        first.started(event(a, project, duplicate));
        first.started(event(a, project, ended));
        second.started(event(b, project, original));
        second.started(event(b, project, failed));

        receiver(a, original).accept("javax.tools", PAYLOAD + "duplicate-owner\\n");
        receiver(a, duplicate).accept("javax.tools", PAYLOAD);
        var late = receiver(a, ended);
        first.ended(event(a, project, ended));
        late.accept("javax.tools", PAYLOAD);
        receiver(b, original).accept("compiler-messages", PAYLOAD);
        receiver(b, failed).accept("failed", PAYLOAD);
        first.detach(a);
        second.detach(b);
        assertFalse(a.getRequest().getData().containsKey(BRIDGE));
        assertFalse(b.getRequest().getData().containsKey(BRIDGE));

        Path parent = workspace.resolve("target/lint-all");
        var runs = Files.list(parent);
        List<Path> observed;
        try (runs) {
            observed = runs.sorted().toList();
        }
        assertEquals(2, observed.size());
        Path firstRun = observed.stream()
                .filter(path -> Files.exists(path.resolve("execution-2.tsv")))
                .filter(path -> read(path.resolve("execution-1.tsv")).contains("duplicate-owner"))
                .findFirst()
                .orElseThrow();
        Path secondRun = observed.stream()
                .filter(path -> !path.equals(firstRun))
                .findFirst()
                .orElseThrow();
        Files.writeString(firstRun.resolve("execution-1.tsv"), "changed physical receipt\n");
        first.publish(parent, List.of("maven.lintAll.codes=compiler.err.*"), unused -> {}, message -> fail(message));
        second.publish(parent, List.of(), unused -> {}, message -> fail(message));

        String firstIndex = Files.readString(firstRun.resolve("INDEX.tsv"));
        assertTrue(firstIndex.contains("# filters\tmaven.lintAll.codes=compiler.err.*\n"));
        assertTrue(firstIndex.contains("1\taudit:leaf:jar:1\tcompile\trepeat\tRECEIPT_CHANGED\tjavax.tools\t\t\n"));
        assertTrue(
                firstIndex.contains("2\taudit:leaf:jar:1\tcompile\trepeat\tOBSERVED\tjavax.tools\texecution-2.tsv\t"));
        assertTrue(firstIndex.contains("3\taudit:leaf:jar:1\tcompile\trepeat\tNO_CURRENT_RECEIPT\t\t\t\n"));
        assertFalse(Files.exists(firstRun.resolve("execution-3.tsv")));
        String secondIndex = Files.readString(secondRun.resolve("INDEX.tsv"));
        assertTrue(secondIndex.contains(
                "1\taudit:leaf:jar:1\tcompile\trepeat\tOBSERVED\tcompiler-messages\texecution-1.tsv\t"));
        assertTrue(secondIndex.contains(
                "2\taudit:leaf:jar:1\tcompile\trepeat\tCOMPILER_FAILED\tfailed\texecution-2.tsv\t"));
    }

    @Test
    void publishesNoObservedRowsWithoutCurrentCompilerEvents() throws Exception {
        MavenProject project = project(workspace);
        MavenSession session = session(project);
        var invocation = new LintAllInvocationReceipts();
        invocation.attach(session);
        invocation.detach(session);

        Path parent = workspace.resolve("target/lint-all");
        Files.createDirectories(parent);
        Files.writeString(parent.resolve("javac-summary.tsv"), "retained legacy output\n");
        invocation.publish(parent, List.of(), unused -> {}, message -> fail(message));
        try (var files = Files.list(parent)) {
            Path run = files.filter(Files::isDirectory).findFirst().orElseThrow();
            assertEquals(4, Files.readAllLines(run.resolve("INDEX.tsv")).size());
        }
    }

    private static MavenProject project(Path workspace) {
        Model model = new Model();
        model.setGroupId("audit");
        model.setArtifactId("leaf");
        model.setVersion("1");
        Build build = new Build();
        build.setDirectory(workspace.resolve("target").toString());
        model.setBuild(build);
        MavenProject project = new MavenProject(model);
        project.setFile(workspace.resolve("pom.xml").toFile());
        return project;
    }

    private static MavenSession session(MavenProject project) {
        var session = new MavenSession(
                new DefaultRepositorySystemSession(handle -> false),
                new DefaultMavenExecutionRequest(),
                new DefaultMavenExecutionResult());
        session.setProjects(List.of(project));
        return session;
    }

    private static MojoExecution compilerGoal() {
        var plugin = new Plugin();
        plugin.setGroupId("org.apache.maven.plugins");
        plugin.setArtifactId("maven-compiler-plugin");
        return new MojoExecution(plugin, "compile", "repeat");
    }

    @SuppressWarnings("unchecked")
    private static BiConsumer<String, String> receiver(MavenSession session, MojoExecution execution) {
        Map<?, ?> active = (Map<?, ?>) session.getRequest().getData().get(BRIDGE);
        return (BiConsumer<String, String>) active.get(execution);
    }

    private static String read(Path path) {
        try {
            return Files.readString(path);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static ExecutionEvent event(MavenSession session, MavenProject project, MojoExecution execution) {
        return new ExecutionEvent() {
            @Override
            public Type getType() {
                return Type.MojoStarted;
            }

            @Override
            public MavenSession getSession() {
                return session;
            }

            @Override
            public MavenProject getProject() {
                return project;
            }

            @Override
            public MojoExecution getMojoExecution() {
                return execution;
            }

            @Override
            public Exception getException() {
                return null;
            }
        };
    }
}
