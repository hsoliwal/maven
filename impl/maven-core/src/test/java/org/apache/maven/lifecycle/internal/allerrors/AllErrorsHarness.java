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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.apache.maven.api.Session;
import org.apache.maven.api.SessionData;
import org.apache.maven.execution.BuildSuccess;
import org.apache.maven.execution.DefaultMavenExecutionRequest;
import org.apache.maven.execution.DefaultMavenExecutionResult;
import org.apache.maven.execution.ExecutionEvent;
import org.apache.maven.execution.MavenExecutionRequest;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.execution.MojoExecutionEvent;
import org.apache.maven.model.Build;
import org.apache.maven.model.Plugin;
import org.apache.maven.plugin.Mojo;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.project.MavenProject;
import org.eclipse.aether.RepositorySystemSession;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Drives {@link AllErrorsCollector} like the lifecycle does for one module at a time: listener calls and execution
 * events around a mojo's {@code execute()}, the module's end, the session's end; then reads the written report.
 */
final class AllErrorsHarness {
    final Path root;
    final AllErrorsCollector collector;
    final DefaultMavenExecutionResult result = new DefaultMavenExecutionResult();
    final MavenSession session;
    final List<MavenProject> projects = new ArrayList<>();

    /** Session data of the API session, where the collector keeps its state. */
    private static final class Memory implements SessionData {
        private final Map<Key<?>, Object> values = new HashMap<>();

        @Override
        public <T> void set(Key<T> key, T value) {
            values.put(key, value);
        }

        @Override
        public <T> boolean replace(Key<T> key, T oldValue, T newValue) {
            return values.replace(key, oldValue, newValue);
        }

        @Override
        public <T> T get(Key<T> key) {
            return key.type().cast(values.get(key));
        }

        @Override
        public <T> T computeIfAbsent(Key<T> key, Supplier<T> supplier) {
            return key.type().cast(values.computeIfAbsent(key, k -> supplier.get()));
        }
    }

    /**
     * Creates a reactor of a root project and the given modules under {@code root}.
     *
     * @param root the root directory
     * @param properties user properties, all-errors mode is always on
     * @param modules module artifact ids
     */
    AllErrorsHarness(Path root, Map<String, String> properties, String... modules) {
        this(root, new AllErrorsCollector(), properties, modules);
    }

    /**
     * Creates a reactor of a root project and the given modules under {@code root}, driving the given collector.
     *
     * @param root the root directory
     * @param collector the collector
     * @param properties user properties, all-errors mode is always on
     * @param modules module artifact ids
     */
    AllErrorsHarness(Path root, AllErrorsCollector collector, Map<String, String> properties, String... modules) {
        this.root = root;
        this.collector = collector;
        MavenExecutionRequest request = new DefaultMavenExecutionRequest();
        request.getUserProperties().setProperty(AllErrorsMode.ENABLED, "true");
        properties.forEach(request.getUserProperties()::setProperty);
        session = new MavenSession(mock(RepositorySystemSession.class), request, result);
        Session api = mock(Session.class);
        SessionData data = new Memory();
        when(api.getData()).thenReturn(data);
        session.setSession(api);
        projects.add(project("parent", root));
        for (String module : modules) {
            projects.add(project(module, root.resolve(module)));
        }
        session.setProjects(projects);
    }

    private static MavenProject project(String artifactId, Path directory) {
        MavenProject project = new MavenProject();
        project.setGroupId("g");
        project.setArtifactId(artifactId);
        project.setVersion("1");
        project.setFile(directory.resolve("pom.xml").toFile());
        Build build = new Build();
        build.setDirectory(directory.resolve("target").toString());
        project.getModel().setBuild(build);
        return project;
    }

    /** {@return the module of an artifact id} */
    MavenProject module(String artifactId) {
        return projects.stream()
                .filter(p -> p.getArtifactId().equals(artifactId))
                .findFirst()
                .orElseThrow();
    }

    /** {@return a maven-compiler-plugin execution of a goal ({@code compile} or {@code testCompile})} */
    static MojoExecution compiler(String goal) {
        Plugin plugin = new Plugin();
        plugin.setGroupId("org.apache.maven.plugins");
        plugin.setArtifactId("maven-compiler-plugin");
        plugin.setVersion("3.16.0");
        MojoExecution execution = new MojoExecution(plugin, goal, "default-" + goal);
        execution.setLifecyclePhase("compile".equals(goal) ? "compile" : "test-compile");
        return execution;
    }

    /**
     * Runs a mojo of a module as {@code MojoExecutor} does: listener, {@code execute()}, listener, execution event;
     * a failure is offered to {@link AllErrorsCollector#deferFailure(MavenSession, MojoExecution, Throwable)}.
     *
     * @return the mojo's failure, or {@code null}
     */
    Exception run(MavenProject project, MojoExecution execution, Mojo mojo) throws Exception {
        session.setCurrentProject(project);
        collector.beforeMojoExecution(new MojoExecutionEvent(session, project, execution, mojo));
        try {
            mojo.execute();
        } catch (Exception e) {
            collector.afterExecutionFailure(new MojoExecutionEvent(session, project, execution, mojo, e));
            event(ExecutionEvent.Type.MojoFailed, project, execution, e);
            AllErrorsCollector.deferFailure(session, execution, e);
            return e;
        }
        collector.afterMojoExecutionSuccess(new MojoExecutionEvent(session, project, execution, mojo));
        event(ExecutionEvent.Type.MojoSucceeded, project, execution, null);
        return null;
    }

    /** Starts a module (ProjectStarted). */
    void start(MavenProject project) {
        event(ExecutionEvent.Type.ProjectStarted, project, null, null);
    }

    /** Ends a module as a builder that does not realise deferred failures: ProjectSucceeded and a BuildSuccess. */
    void succeedWithoutRealising(MavenProject project) {
        result.addBuildSummary(new BuildSuccess(project, Duration.ofMillis(5)));
        event(ExecutionEvent.Type.ProjectSucceeded, project, null, null);
    }

    /** Fires an execution event at the collector. */
    void event(ExecutionEvent.Type type, MavenProject project, MojoExecution execution, Exception exception) {
        ExecutionEvent event = mock(ExecutionEvent.class);
        when(event.getType()).thenReturn(type);
        when(event.getSession()).thenReturn(session);
        when(event.getProject()).thenReturn(project);
        when(event.getMojoExecution()).thenReturn(execution);
        when(event.getException()).thenReturn(exception);
        collector.onEvent(event);
    }

    /** Ends the session: the collector writes its report. */
    void endSession() {
        event(ExecutionEvent.Type.SessionEnded, null, null, null);
    }

    /** {@return a report file of the session} */
    Path report(String name) {
        return root.resolve("target")
                .resolve(AllErrorsCollector.REPORT_DIRECTORY)
                .resolve(name);
    }

    /** {@return the rows of DIAGNOSTICS.tsv without its two header lines, as tab-separated cells} */
    List<String[]> rows() throws IOException {
        return Files.readAllLines(report(DiagnosticsReport.TSV), StandardCharsets.UTF_8).stream()
                .skip(2)
                .map(line -> line.split("\t", -1))
                .toList();
    }
}
