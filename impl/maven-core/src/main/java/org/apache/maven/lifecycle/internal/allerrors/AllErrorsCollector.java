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

import javax.inject.Named;
import javax.inject.Singleton;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.apache.maven.api.Session;
import org.apache.maven.api.SessionData;
import org.apache.maven.eventspy.AbstractEventSpy;
import org.apache.maven.execution.ExecutionEvent;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.execution.MojoExecutionEvent;
import org.apache.maven.execution.MojoExecutionListener;
import org.apache.maven.execution.ProjectDependencyGraph;
import org.apache.maven.lifecycle.LifecycleExecutionException;
import org.apache.maven.plugin.Mojo;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.PluginParameterExpressionEvaluator;
import org.apache.maven.plugin.logging.Log;
import org.apache.maven.project.MavenProject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Collects every diagnostic of an all-errors build and writes the aggregated report when the session ends.
 *
 * <ul>
 *   <li>compiler: the Maven-3-API compiler mojo's {@link Log} is wrapped before it runs; each error/warning it logs
 *       is parsed by {@link CompilerMessageParser};</li>
 *   <li>tests: surefire {@code test} and failsafe {@code integration-test} reports written by the execution;</li>
 *   <li>other failures: one {@code maven} record per failed mojo or module.</li>
 * </ul>
 *
 * Compiler errors of a module are deferred ({@code failOnError=false}, see {@link AllErrorsMojoConfigurer}) and
 * realised as an {@link AllErrorsDeferredException} before the module's first mojo after {@code test-compile}, or at
 * the module's end ({@link #realize(MavenSession, MavenProject)}). Without {@link AllErrorsMode} nothing is done.
 */
@Named
@Singleton
public final class AllErrorsCollector extends AbstractEventSpy implements MojoExecutionListener {
    private static final Logger LOGGER = LoggerFactory.getLogger(AllErrorsCollector.class);
    private static final SessionData.Key<State> KEY = SessionData.key(State.class, AllErrorsCollector.class.getName());
    static final String REPORT_DIRECTORY = "all-errors";
    private static final long REPORT_CLOCK_SLACK_MILLIS = 2_000;

    /** Phases after {@code test-compile}: a deferred failure is realised before a mojo bound to one of them. */
    static final Set<String> REALISING_PHASES = Set.of(
            "process-test-classes",
            "test",
            "prepare-package",
            "package",
            "pre-integration-test",
            "integration-test",
            "post-integration-test",
            "verify",
            "install",
            "deploy");

    private static final Map<String, String> TEST_TOOLS = Map.of(
            "org.apache.maven.plugins:maven-surefire-plugin:test", "surefire",
            "org.apache.maven.plugins:maven-failsafe-plugin:integration-test", "failsafe");

    /** Per-session state, shared by the per-project session clones through {@link SessionData}. */
    static final class State {
        final Path root;
        final Path reportDirectory;
        final Set<String> duplicateArtifactIds;
        final Queue<DiagnosticRecord> records = new ConcurrentLinkedQueue<>();
        final Map<String, AtomicInteger> pending = new ConcurrentHashMap<>();
        final Set<String> realized = ConcurrentHashMap.newKeySet();
        final Set<String> mainCompileFailed = ConcurrentHashMap.newKeySet();
        final Set<String> toolRecorded = ConcurrentHashMap.newKeySet();
        final Set<String> started = ConcurrentHashMap.newKeySet();
        final Set<String> succeeded = ConcurrentHashMap.newKeySet();
        final Set<String> failed = ConcurrentHashMap.newKeySet();
        final Set<String> skipped = ConcurrentHashMap.newKeySet();
        final Map<String, Long> testStarts = new ConcurrentHashMap<>();

        State(MavenSession session) {
            MavenProject top = session.getTopLevelProject();
            Path base = top != null && top.getBasedir() != null
                    ? top.getBasedir().toPath()
                    : Paths.get(
                            session.getRequest().getBaseDirectory() != null
                                    ? session.getRequest().getBaseDirectory()
                                    : System.getProperty("user.dir"));
            this.root = base.toAbsolutePath().normalize();
            Path build = top != null && top.getBuild() != null && top.getBuild().getDirectory() != null
                    ? Paths.get(top.getBuild().getDirectory())
                    : root.resolve("target");
            this.reportDirectory = build.toAbsolutePath().resolve(REPORT_DIRECTORY);
            List<MavenProject> projects = session.getProjects() != null ? session.getProjects() : List.of();
            this.duplicateArtifactIds = projects.stream()
                    .collect(Collectors.groupingBy(MavenProject::getArtifactId, Collectors.counting()))
                    .entrySet()
                    .stream()
                    .filter(e -> e.getValue() > 1)
                    .map(Map.Entry::getKey)
                    .collect(Collectors.toUnmodifiableSet());
        }

        void add(DiagnosticRecord record, boolean compile) {
            records.add(record);
            if (record.isError()) {
                pending.computeIfAbsent(record.projectKey(), k -> new AtomicInteger())
                        .incrementAndGet();
                if (compile) {
                    mainCompileFailed.add(record.projectKey());
                }
            }
        }

        int pending(String projectKey) {
            AtomicInteger count = pending.get(projectKey);
            return count != null ? count.get() : 0;
        }

        String module(MavenProject project) {
            return duplicateArtifactIds.contains(project.getArtifactId())
                    ? project.getGroupId() + ':' + project.getArtifactId()
                    : project.getArtifactId();
        }

        String relative(String file) {
            if (file == null) {
                return null;
            }
            try {
                Path path = Paths.get(file).toAbsolutePath().normalize();
                return (path.startsWith(root) ? root.relativize(path) : path)
                        .toString()
                        .replace(File.separatorChar, '/');
            } catch (InvalidPathException e) {
                return file;
            }
        }
    }

    @Override
    public void beforeMojoExecution(MojoExecutionEvent event) throws AllErrorsDeferredException {
        MavenSession session = event.getSession();
        State state = state(session);
        if (state == null || event.getProject() == null || event.getExecution() == null) {
            return;
        }
        MavenProject project = event.getProject();
        MojoExecution execution = event.getExecution();
        String phase = phase(execution);
        if (phase != null && REALISING_PHASES.contains(phase)) {
            realize(state, project, describe(execution));
        }
        Mojo mojo = event.getMojo();
        if (AllErrorsMojoConfigurer.isCompiler(execution) && mojo != null) {
            Log log = mojo.getLog();
            if (log != null && !(log instanceof CapturingLog)) {
                mojo.setLog(new CapturingLog(
                        log, (severity, text) -> onCompilerMessage(state, project, phase, severity, text)));
            }
        }
        if (testTool(execution) != null) {
            state.testStarts.put(executionKey(project, execution), System.currentTimeMillis());
        }
    }

    @Override
    public void afterMojoExecutionSuccess(MojoExecutionEvent event) {
        // reports are read on the MojoSucceeded/MojoFailed execution events, which also cover mojo failures
    }

    @Override
    public void afterExecutionFailure(MojoExecutionEvent event) {
        // see afterMojoExecutionSuccess
    }

    /**
     * Realises the deferred failure of a module at its end, if any of its errors has not been realised yet.
     *
     * @param session the session
     * @param project the module
     * @throws AllErrorsDeferredException if the module has deferred errors
     */
    public void realize(MavenSession session, MavenProject project) throws AllErrorsDeferredException {
        State state = state(session);
        if (state != null && project != null) {
            realize(state, project, "the end of the module");
        }
    }

    private static void realize(State state, MavenProject project, String where) throws AllErrorsDeferredException {
        String key = key(project);
        int errors = state.pending(key);
        if (errors > 0 && state.realized.add(key)) {
            throw new AllErrorsDeferredException("all-errors: " + errors + " error(s) in " + state.module(project)
                    + " were deferred and are reported before " + where + "; see "
                    + state.reportDirectory.resolve(DiagnosticsReport.TSV));
        }
    }

    @Override
    public void onEvent(Object event) {
        if (!(event instanceof ExecutionEvent executionEvent)) {
            return;
        }
        MavenSession session = executionEvent.getSession();
        State state = state(session);
        if (state == null) {
            return;
        }
        try {
            MavenProject project = executionEvent.getProject();
            String key = project != null ? key(project) : "";
            switch (executionEvent.getType()) {
                case ProjectStarted -> state.started.add(key);
                case ProjectSkipped -> state.skipped.add(key);
                case ProjectSucceeded -> state.succeeded.add(key);
                case ProjectFailed -> onProjectFailed(state, project, executionEvent.getException());
                case MojoSucceeded -> onMojoFinished(state, session, project, executionEvent.getMojoExecution(), null);
                case MojoFailed ->
                    onMojoFinished(
                            state, session, project, executionEvent.getMojoExecution(), executionEvent.getException());
                case SessionEnded -> finish(state, session);
                default -> {
                    // not used
                }
            }
        } catch (RuntimeException | IOException e) {
            LOGGER.warn("all-errors: cannot process {} event: {}", executionEvent.getType(), e.toString());
            LOGGER.debug("all-errors: event failure", e);
        }
    }

    private static void onCompilerMessage(
            State state, MavenProject project, String phase, String severity, String text) {
        CompilerMessageParser.parse(text, severity)
                .ifPresent(parsed -> state.add(
                        new DiagnosticRecord(
                                key(project),
                                state.module(project),
                                phase,
                                "javac",
                                state.relative(parsed.file()),
                                parsed.line(),
                                parsed.column(),
                                parsed.severity(),
                                parsed.code(),
                                parsed.message(),
                                false,
                                null,
                                null),
                        "compile".equals(phase)));
    }

    private static void onMojoFinished(
            State state, MavenSession session, MavenProject project, MojoExecution execution, Exception failure)
            throws IOException {
        if (project == null || execution == null) {
            return;
        }
        String key = key(project);
        String tool = testTool(execution);
        int testRecords = tool != null ? readTestReports(state, session, project, execution, tool) : 0;
        if (failure == null || deferred(failure) || (tool != null && testRecords > 0)) {
            if (failure != null && testRecords > 0) {
                state.toolRecorded.add(key);
            }
            return;
        }
        Throwable cause = cause(failure);
        String name = AllErrorsMojoConfigurer.isCompiler(execution)
                ? "javac"
                : execution.getArtifactId() + ':' + execution.getGoal();
        state.add(
                new DiagnosticRecord(
                        key,
                        state.module(project),
                        phase(execution),
                        name,
                        null,
                        0,
                        0,
                        DiagnosticRecord.ERROR,
                        cause.getClass().getName(),
                        causeChain(cause),
                        false,
                        null,
                        null),
                false);
        state.toolRecorded.add(key);
    }

    private static void onProjectFailed(State state, MavenProject project, Exception failure) {
        if (project == null) {
            return;
        }
        String key = key(project);
        state.failed.add(key);
        if (failure == null || deferred(failure) || state.toolRecorded.contains(key)) {
            return;
        }
        Throwable cause = cause(failure);
        state.add(
                new DiagnosticRecord(
                        key,
                        state.module(project),
                        null,
                        "maven",
                        null,
                        0,
                        0,
                        DiagnosticRecord.ERROR,
                        cause.getClass().getName(),
                        causeChain(cause),
                        false,
                        null,
                        null),
                false);
    }

    private static int readTestReports(
            State state, MavenSession session, MavenProject project, MojoExecution execution, String tool)
            throws IOException {
        Path directory = reportsDirectory(session, project, execution, tool);
        long since = state.testStarts.getOrDefault(executionKey(project, execution), 0L) - REPORT_CLOCK_SLACK_MILLIS;
        List<TestReportReader.Failure> failures = TestReportReader.read(directory, since);
        for (TestReportReader.Failure failure : failures) {
            String message = failure.className()
                    + '#'
                    + failure.testName()
                    + (failure.message() != null ? ": " + firstLine(failure.message()) : "");
            state.add(
                    new DiagnosticRecord(
                            key(project),
                            state.module(project),
                            phase(execution),
                            tool,
                            state.relative(testSource(project, failure.className())),
                            failure.line(),
                            0,
                            DiagnosticRecord.ERROR,
                            failure.type() != null ? failure.type() : tool + '.' + failure.kind(),
                            message,
                            false,
                            null,
                            null),
                    false);
        }
        return failures.size();
    }

    private static Path reportsDirectory(
            MavenSession session, MavenProject project, MojoExecution execution, String tool) {
        Object configured = null;
        if (execution.getConfiguration() != null && execution.getConfiguration().getChild("reportsDirectory") != null) {
            String expression =
                    execution.getConfiguration().getChild("reportsDirectory").getValue();
            try {
                configured = expression != null
                        ? new PluginParameterExpressionEvaluator(session, execution).evaluate(expression)
                        : null;
            } catch (Exception e) {
                configured = null;
            }
        }
        if (configured instanceof File file) {
            return file.toPath();
        }
        if (configured instanceof String text && !text.isBlank() && !text.contains("${")) {
            Path path = Paths.get(text);
            return path.isAbsolute() ? path : project.getBasedir().toPath().resolve(path);
        }
        return Paths.get(project.getBuild().getDirectory(), tool + "-reports");
    }

    private static String testSource(MavenProject project, String className) {
        if (className == null || className.isEmpty()) {
            return null;
        }
        int nested = className.indexOf('$');
        String outer = nested > 0 ? className.substring(0, nested) : className;
        String relative = outer.replace('.', '/') + ".java";
        for (String root : project.getTestCompileSourceRoots()) {
            Path candidate = Paths.get(root).resolve(relative);
            if (Files.isRegularFile(candidate)) {
                return candidate.toString();
            }
        }
        return null;
    }

    private static void finish(State state, MavenSession session) throws IOException {
        List<MavenProject> projects = session.getProjects() != null ? session.getProjects() : List.of();
        Map<String, MavenProject> byKey = new HashMap<>();
        Map<String, Integer> reactorOrder = new HashMap<>();
        for (MavenProject project : projects) {
            byKey.put(key(project), project);
            reactorOrder.put(key(project), reactorOrder.size());
        }
        List<DiagnosticRecord> records = new ArrayList<>(state.records);
        Set<String> failed = new HashSet<>(state.failed);
        records.stream().filter(DiagnosticRecord::isError).forEach(r -> failed.add(r.projectKey()));
        ProjectDependencyGraph graph = session.getProjectDependencyGraph();
        Function<String, Set<String>> failedUpstreams = key -> {
            MavenProject project = byKey.get(key);
            if (project == null || graph == null) {
                return Set.of();
            }
            return graph.getUpstreamProjects(project, true).stream()
                    .map(AllErrorsCollector::key)
                    .filter(failed::contains)
                    .collect(Collectors.toCollection(java.util.LinkedHashSet::new));
        };
        CascadeClassifier classifier = new CascadeClassifier(
                key -> sourceRoots(byKey.get(key)),
                key -> byKey.containsKey(key) ? byKey.get(key).getArtifactId() : null);
        List<DiagnosticRecord> classified =
                classifier.classify(records, failedUpstreams, Set.copyOf(state.mainCompileFailed));

        ReportScope scope = ReportScope.of(session);
        PatternRules rules = rules(scope, state);
        int context = AllErrorsMode.number(session, AllErrorsMode.PATTERN_CONTEXT, 0);
        SourceFacts sources = new SourceFacts();
        JavacKeyResolver keys = JavacKeyResolver.jdk();
        Map<String, String> moduleDirectories = new HashMap<>();
        for (MavenProject project : projects) {
            if (project.getBasedir() != null) {
                moduleDirectories.put(
                        key(project), state.relative(project.getBasedir().toString()));
            }
        }
        List<DiagnosticRecord> reported = new ArrayList<>();
        long errorsOutOfScope = 0;
        long warningsOutOfScope = 0;
        for (DiagnosticRecord record : classified) {
            String file = DiagnosticRecord.NONE.equals(record.file()) ? null : record.file();
            Path source = file != null ? state.root.resolve(file) : null;
            String code = DiagnosticRecord.NONE.equals(record.code()) ? null : record.code();
            if (code == null && "javac".equals(record.tool())) {
                code = keys.resolve(record.severity(), record.message()).orElse(null);
            }
            String packageName = source != null ? sources.packageOf(source) : null;
            List<String> patterns = source != null && !rules.isEmpty()
                    ? rules.idsFor(sources.region(source, record.line(), context))
                    : List.of();
            DiagnosticRecord enriched = record.withFacts(code, packageName, patterns);
            if (scope.accepts(packageName, file, moduleFile(file, moduleDirectories.get(record.projectKey())), code)) {
                reported.add(enriched);
            } else if (record.isError()) {
                errorsOutOfScope++;
            } else if (DiagnosticRecord.WARNING.equals(record.severity())) {
                warningsOutOfScope++;
            }
        }
        reported.sort(DiagnosticsReport.order(reactorOrder));

        List<DiagnosticsReport.ModuleStatus> modules = new ArrayList<>();
        int cascaded = 0;
        for (MavenProject project : projects) {
            String key = key(project);
            List<DiagnosticRecord> own =
                    reported.stream().filter(r -> r.projectKey().equals(key)).toList();
            long errors = own.stream().filter(DiagnosticRecord::isError).count();
            long warnings = own.stream()
                    .filter(r -> DiagnosticRecord.WARNING.equals(r.severity()))
                    .count();
            Set<String> upstream = failedUpstreams.apply(key);
            boolean isFailed = failed.contains(key);
            boolean isCascaded = isFailed
                    && !upstream.isEmpty()
                    && errors > 0
                    && own.stream().filter(DiagnosticRecord::isError).allMatch(DiagnosticRecord::cascade);
            cascaded += isCascaded ? 1 : 0;
            String status = isFailed
                    ? "FAILED"
                    : state.skipped.contains(key)
                            ? "SKIPPED"
                            : state.succeeded.contains(key) ? "SUCCESS" : "NOT_REACHED";
            modules.add(new DiagnosticsReport.ModuleStatus(
                    state.module(project),
                    key,
                    moduleDirectories.get(key),
                    status,
                    isCascaded,
                    upstream.stream().map(k -> state.module(byKey.get(k))).toList(),
                    errors,
                    warnings));
        }
        long errors = reported.stream().filter(DiagnosticRecord::isError).count();
        DiagnosticsReport.Summary summary = new DiagnosticsReport.Summary(
                state.started.size(),
                (int) projects.stream()
                        .map(AllErrorsCollector::key)
                        .filter(k -> state.succeeded.contains(k) && !failed.contains(k))
                        .count(),
                (int) projects.stream()
                        .map(AllErrorsCollector::key)
                        .filter(failed::contains)
                        .count(),
                cascaded,
                state.skipped.size(),
                errors,
                reported.stream().filter(r -> r.isError() && r.cascade()).count(),
                reported.stream()
                        .filter(r -> DiagnosticRecord.WARNING.equals(r.severity()))
                        .count(),
                errorsOutOfScope,
                warningsOutOfScope);
        DiagnosticsReport.write(state.reportDirectory, summary, scope.describe(), modules, reported, rules);
        String line = summary.line(state.reportDirectory.resolve(DiagnosticsReport.TSV));
        if (errors + errorsOutOfScope > 0) {
            LOGGER.error(line);
            if (session.getResult() != null && !session.getResult().hasExceptions()) {
                session.getResult().addException(new AllErrorsDeferredException(line));
            }
        } else {
            LOGGER.info(line);
        }
    }

    /** {@return the file relative to its module directory, or {@code null} if it is not under it} */
    private static String moduleFile(String file, String moduleDirectory) {
        if (file == null || moduleDirectory == null) {
            return null;
        }
        if (moduleDirectory.isEmpty() || moduleDirectory.equals(".")) {
            return file;
        }
        return file.startsWith(moduleDirectory + '/') ? file.substring(moduleDirectory.length() + 1) : null;
    }

    private static PatternRules rules(ReportScope scope, State state) {
        if (scope.patterns() == null) {
            return PatternRules.NONE;
        }
        Path table = state.root.resolve(scope.patterns());
        try {
            return PatternRules.read(table);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("all-errors: cannot read pattern rules {}: {}", table, e.toString());
            return new PatternRules(List.of(), List.of("cannot read " + table + ": " + e));
        }
    }

    private static Collection<Path> sourceRoots(MavenProject project) {
        if (project == null) {
            return List.of();
        }
        List<Path> roots = new ArrayList<>();
        for (String root : project.getCompileSourceRoots()) {
            roots.add(Paths.get(root));
        }
        if (roots.isEmpty() && project.getBasedir() != null) {
            roots.add(project.getBasedir().toPath().resolve("src/main/java"));
        }
        return roots;
    }

    private static State state(MavenSession session) {
        if (!AllErrorsMode.isEnabled(session)) {
            return null;
        }
        Session api = session.getSession();
        return api != null ? api.getData().computeIfAbsent(KEY, () -> new State(session)) : null;
    }

    static String key(MavenProject project) {
        return project.getGroupId() + ':' + project.getArtifactId() + ':' + project.getVersion();
    }

    private static String executionKey(MavenProject project, MojoExecution execution) {
        return key(project)
                + '|'
                + execution.getGroupId()
                + ':'
                + execution.getArtifactId()
                + ':'
                + execution.getGoal()
                + '@'
                + execution.getExecutionId();
    }

    private static String describe(MojoExecution execution) {
        return execution.getArtifactId() + ':' + execution.getGoal() + " (" + execution.getExecutionId() + ')';
    }

    private static String testTool(MojoExecution execution) {
        return TEST_TOOLS.get(execution.getGroupId() + ':' + execution.getArtifactId() + ':' + execution.getGoal());
    }

    /** {@return the lifecycle phase without a Maven 4 {@code before:}/{@code after:} prefix, or one from the goal} */
    static String phase(MojoExecution execution) {
        String phase = execution.getLifecyclePhase();
        if (phase != null && !phase.isBlank()) {
            int colon = phase.indexOf(':');
            return colon >= 0 ? phase.substring(colon + 1) : phase;
        }
        return switch (execution.getGoal()) {
            case "compile" -> "compile";
            case "testCompile" -> "test-compile";
            case "test" -> "test";
            case "integration-test" -> "integration-test";
            default -> null;
        };
    }

    private static boolean deferred(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof AllErrorsDeferredException) {
                return true;
            }
        }
        return false;
    }

    private static Throwable cause(Throwable failure) {
        Throwable t = failure;
        while (t instanceof LifecycleExecutionException && t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t;
    }

    /**
     * {@return the first lines of up to four distinct messages of the cause chain, joined by
     * {@code " | caused by: "}, so that a failure names what it depends on (e.g. the unresolved upstream artifact)}
     */
    static String causeChain(Throwable failure) {
        List<String> lines = new ArrayList<>();
        for (Throwable t = failure; t != null && lines.size() < 4; t = t.getCause() == t ? null : t.getCause()) {
            String line = firstLine(t.getMessage());
            if (line != null && !line.isEmpty() && lines.stream().noneMatch(seen -> seen.contains(line))) {
                lines.add(line);
            }
        }
        return lines.isEmpty() ? null : String.join(" | caused by: ", lines);
    }

    static String firstLine(String message) {
        if (message == null) {
            return null;
        }
        String text = message.strip();
        int end = text.indexOf('\n');
        return (end >= 0 ? text.substring(0, end) : text).strip();
    }
}
