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

import javax.inject.Inject;
import javax.inject.Named;
import javax.inject.Provider;
import javax.inject.Singleton;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.apache.maven.api.Session;
import org.apache.maven.api.SessionData;
import org.apache.maven.eventspy.AbstractEventSpy;
import org.apache.maven.execution.BuildFailure;
import org.apache.maven.execution.BuildSuccess;
import org.apache.maven.execution.ExecutionEvent;
import org.apache.maven.execution.MavenExecutionResult;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.execution.MojoExecutionEvent;
import org.apache.maven.execution.MojoExecutionListener;
import org.apache.maven.execution.ProjectDependencyGraph;
import org.apache.maven.lifecycle.LifecycleExecutionException;
import org.apache.maven.plugin.BuildPluginManager;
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
 *   <li>compiler crashes: an execution without an error diagnostic that failed or logged a non-diagnostic error, and
 *       one that left a javac crash report (also after error diagnostics: javac stopped early) is one
 *       {@link CompilerCrash#CODE} error; with crash isolation one per file javac crashes on, and the diagnostics of
 *       the other sources ({@link CrashIsolation});</li>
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

    /** Phases that publish the module: every deferred failure is realised before a mojo bound to one of them. */
    static final Set<String> PUBLISH_PHASES = Set.of("install", "deploy");

    private static final Map<String, String> TEST_TOOLS = Map.of(
            "org.apache.maven.plugins:maven-surefire-plugin:test", "surefire",
            "org.apache.maven.plugins:maven-failsafe-plugin:integration-test", "failsafe");

    /** Runs the probes of crash isolation; {@code null} without one (crash isolation then gives up). */
    private final Provider<BuildPluginManager> pluginManager;

    /** A collector without a plugin manager: crash isolation gives up. */
    public AllErrorsCollector() {
        this(null);
    }

    /**
     * A collector whose crash isolation runs its probes through the plugin manager.
     *
     * @param pluginManager the plugin manager (a provider: the plugin manager calls this collector back)
     */
    @Inject
    public AllErrorsCollector(Provider<BuildPluginManager> pluginManager) {
        this.pluginManager = pluginManager;
    }

    private BuildPluginManager pluginManager() {
        return pluginManager != null ? pluginManager.get() : null;
    }

    /** Per-session state, shared by the per-project session clones through {@link SessionData}. */
    static final class State {
        final Path root;
        final CheckoutRoot checkoutRoot;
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
        final Map<String, Set<String>> pendingGates = new ConcurrentHashMap<>();
        final Set<String> broken = ConcurrentHashMap.newKeySet();
        final Set<String> reportsRead = ConcurrentHashMap.newKeySet();
        final Set<String> gateRows = ConcurrentHashMap.newKeySet();
        final Map<String, CompilerCrash.Run> compilerRuns = new ConcurrentHashMap<>();
        final boolean concurrent;
        final List<Pattern> gates;

        State(MavenSession session) {
            this.concurrent = session.getRequest() != null
                    && "concurrent".equals(session.getRequest().getBuilderId());
            this.gates = gates(AllErrorsMode.property(session, AllErrorsMode.GATES));
            MavenProject top = session.getTopLevelProject();
            Path base = top != null && top.getBasedir() != null
                    ? top.getBasedir().toPath()
                    : Paths.get(
                            session.getRequest().getBaseDirectory() != null
                                    ? session.getRequest().getBaseDirectory()
                                    : System.getProperty("user.dir"));
            this.root = base.toAbsolutePath().normalize();
            this.checkoutRoot = new CheckoutRoot(root);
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

        /** Adds a record that does not by itself fail its module (lint rows, test reports, recorded failures). */
        void add(DiagnosticRecord record) {
            records.add(portable(record));
        }

        /** {@return the record with the checkout root in its message replaced ({@link CheckoutRoot})} */
        DiagnosticRecord portable(DiagnosticRecord record) {
            return record.withMessage(checkoutRoot.strip(record.message()));
        }

        /**
         * Adds a compiler record: an error is a pending COMPILE failure of the module, and in {@code compile} it
         * also means the module's main output is broken (a cascade suspect for its dependants).
         */
        void addCompiler(DiagnosticRecord record) {
            records.add(portable(record));
            if (record.isError()) {
                pending.computeIfAbsent(record.projectKey(), k -> new AtomicInteger())
                        .incrementAndGet();
                if ("compile".equals(record.phase())) {
                    mainCompileFailed.add(record.projectKey());
                    broken.add(record.projectKey());
                }
            }
        }

        boolean gate(String artifactId, String goal) {
            String id = artifactId + ':' + goal;
            return gates == null || gates.stream().anyMatch(p -> p.matcher(id).matches());
        }

        /** {@code null} = every mojo; an empty list = none. */
        private static List<Pattern> gates(String value) {
            if (value == null || value.isBlank() || value.trim().equals("*")) {
                return null;
            }
            if (value.trim().equalsIgnoreCase("none")) {
                return List.of();
            }
            return Arrays.stream(value.split(","))
                    .map(String::trim)
                    .filter(v -> !v.isEmpty())
                    .map(v -> Pattern.compile(Arrays.stream(v.split("\\*", -1))
                            .map(Pattern::quote)
                            .collect(Collectors.joining(".*"))))
                    .toList();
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
        CrashIsolation.Capture probe = CrashIsolation.current();
        if (probe != null) {
            Mojo mojo = event.getMojo();
            if (mojo != null && mojo.getLog() != null) {
                mojo.setLog(probe.log(mojo.getLog()));
            }
            return;
        }
        MavenSession session = event.getSession();
        State state = state(session);
        if (state == null || event.getProject() == null || event.getExecution() == null) {
            return;
        }
        MavenProject project = event.getProject();
        MojoExecution execution = event.getExecution();
        String phase = phase(execution);
        if (phase != null) {
            realize(state, project, describe(execution), phase);
        }
        Mojo mojo = event.getMojo();
        if (AllErrorsMojoConfigurer.isCompiler(execution)) {
            state.compilerRuns.put(executionKey(project, execution), new CompilerCrash.Run());
            StderrCapture.begin();
            Log log = mojo != null ? mojo.getLog() : null;
            if (log != null && !(log instanceof CapturingLog)) {
                mojo.setLog(new CapturingLog(
                        log, (severity, text) -> onCompilerMessage(state, project, execution, severity, text)));
            }
        }
        if (testTool(execution) != null) {
            state.testStarts.put(executionKey(project, execution), System.currentTimeMillis());
        }
    }

    @Override
    public void afterMojoExecutionSuccess(MojoExecutionEvent event) {
        // reports are read on the MojoSucceeded/MojoFailed execution events, which also cover mojo failures;
        // with lint-all, DocLint runs here as its own javac pass over what the compiler execution compiled
        MavenSession session = event.getSession();
        State state = state(session);
        MojoExecution execution = event.getExecution();
        MavenProject project = event.getProject();
        if (state == null
                || project == null
                || execution == null
                || CrashIsolation.current() != null
                || !AllErrorsMojoConfigurer.isCompiler(execution)
                || !"pass".equals(AllErrorsMode.doclint(session))) {
            return;
        }
        try {
            addFindings(state, project, phase(execution), DoclintPass.run(session, project, execution));
        } catch (IOException | RuntimeException | LinkageError e) {
            LOGGER.warn("all-errors: DocLint pass of {} failed: {}", state.module(project), e.toString());
            LOGGER.debug("all-errors: DocLint pass failure", e);
        }
    }

    @Override
    public void afterExecutionFailure(MojoExecutionEvent event) {
        // see afterMojoExecutionSuccess
    }

    /**
     * Realises the deferred failures of a module at its end, if any has not been realised yet.
     *
     * @param session the session
     * @param project the module
     * @throws AllErrorsDeferredException if the module has deferred errors or deferred mojo failures
     */
    public void realize(MavenSession session, MavenProject project) throws AllErrorsDeferredException {
        realizeAtEnd(session, project);
    }

    /**
     * Realises the deferred failures of a module at its end (static form for builders without the collector).
     *
     * @param session the session
     * @param project the module
     * @throws AllErrorsDeferredException if the module has deferred errors or deferred mojo failures
     */
    public static void realizeAtEnd(MavenSession session, MavenProject project) throws AllErrorsDeferredException {
        State state = state(session);
        if (state != null && project != null) {
            realize(state, project, "the end of the module", null);
        }
    }

    /**
     * Realises deferred failures before a mojo of {@code phase} ({@code null} = the module's end): COMPILE failures
     * before the first mojo after {@code test-compile} (with {@code -b concurrent}: like the others), every other
     * deferred mojo failure before {@code install}/{@code deploy}.
     */
    private static void realize(State state, MavenProject project, String where, String phase)
            throws AllErrorsDeferredException {
        String key = key(project);
        boolean end = phase == null;
        boolean publish = end || PUBLISH_PHASES.contains(phase);
        boolean beforeTests = publish || (!state.concurrent && REALISING_PHASES.contains(phase));
        int errors = state.pending(key);
        Set<String> gates = state.pendingGates.getOrDefault(key, Set.of());
        boolean compile = errors > 0 && beforeTests;
        if ((compile || (!gates.isEmpty() && publish)) && state.realized.add(key)) {
            StringBuilder what = new StringBuilder();
            if (errors > 0) {
                what.append(errors).append(" compiler error(s)");
            }
            if (!gates.isEmpty()) {
                what.append(what.isEmpty() ? "" : " and ")
                        .append("deferred failure(s) of ")
                        .append(String.join(", ", new java.util.TreeSet<>(gates)));
            }
            throw new AllErrorsDeferredException("all-errors: " + what + " in " + state.module(project)
                    + " are reported before " + where + "; see "
                    + state.reportDirectory.resolve(DiagnosticsReport.TSV));
        }
    }

    /**
     * Decides whether a failed mojo execution is deferred instead of failing its module now: in all-errors mode for
     * every execution {@link AllErrorsMode#GATES} selects, outside {@code install}/{@code deploy}. The failure was
     * recorded on {@code MojoFailed}; a deferred one fails the module when it is realised.
     *
     * @param session the session
     * @param execution the failed execution
     * @param failure the failure
     * @return whether the caller continues with the module's next mojo
     */
    public static boolean deferFailure(MavenSession session, MojoExecution execution, Throwable failure) {
        State state = state(session);
        MavenProject project = session != null ? session.getCurrentProject() : null;
        if (state == null || project == null || execution == null || failure == null || deferred(failure)) {
            return false;
        }
        String phase = phase(execution);
        if ((phase != null && PUBLISH_PHASES.contains(phase))
                || !state.gate(execution.getArtifactId(), execution.getGoal())
                || cause(failure) instanceof Error) {
            return false;
        }
        String key = key(project);
        if (AllErrorsMojoConfigurer.isCompiler(execution)) {
            state.pending.computeIfAbsent(key, k -> new AtomicInteger()).incrementAndGet();
            state.broken.add(key);
        } else {
            state.pendingGates
                    .computeIfAbsent(key, k -> ConcurrentHashMap.newKeySet())
                    .add(GateReports.tool(execution.getArtifactId(), execution.getGoal()));
        }
        LOGGER.warn(
                "all-errors: failure of {} in {} deferred; the module continues and fails at its end",
                describe(execution),
                state.module(project));
        return true;
    }

    /**
     * Wraps the Maven-4-API mojo log of a compiler execution in all-errors mode, so that its diagnostics are
     * collected like those of a Maven-3-API compiler mojo; otherwise returns the log unchanged.
     *
     * @param session the session
     * @param project the module
     * @param execution the execution
     * @param log the log the mojo would get
     * @return the log to give the mojo
     */
    public static org.apache.maven.api.plugin.Log v4Log(
            MavenSession session, MavenProject project, MojoExecution execution, org.apache.maven.api.plugin.Log log) {
        State state = state(session);
        if (state == null
                || project == null
                || execution == null
                || log == null
                || log instanceof V4CapturingLog
                || !AllErrorsMojoConfigurer.isCompiler(execution)) {
            return log;
        }
        return new V4CapturingLog(
                log, (severity, text) -> onCompilerMessage(state, project, execution, severity, text));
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
                case MojoSucceeded ->
                    onMojoFinished(
                            state, session, project, executionEvent.getMojoExecution(), null, this::pluginManager);
                case MojoFailed ->
                    onMojoFinished(
                            state,
                            session,
                            project,
                            executionEvent.getMojoExecution(),
                            executionEvent.getException(),
                            this::pluginManager);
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

    /**
     * Records one error or warning text of a compiler execution: a diagnostic becomes a record; an error text that
     * is not a diagnostic is kept for {@link #compilerCrashed(State, MavenProject, MojoExecution, Exception)}.
     */
    private static void onCompilerMessage(
            State state, MavenProject project, MojoExecution execution, String severity, String text) {
        CompilerCrash.Run run =
                state.compilerRuns.computeIfAbsent(executionKey(project, execution), k -> new CompilerCrash.Run());
        Optional<DiagnosticRecord> diagnostic = compilerRecord(state, project, execution, severity, text);
        if (diagnostic.isEmpty()) {
            if (DiagnosticRecord.ERROR.equals(severity)) {
                run.text(text);
            }
            return;
        }
        DiagnosticRecord record = diagnostic.get();
        state.addCompiler(record);
        run.record(record);
        if (record.isError()) {
            run.error();
        }
    }

    /** {@return the record of an error or warning text of a compiler execution, empty if it is not a diagnostic} */
    private static Optional<DiagnosticRecord> compilerRecord(
            State state, MavenProject project, MojoExecution execution, String severity, String text) {
        Optional<CompilerMessageParser.Parsed> diagnostic = CompilerMessageParser.parse(text, severity);
        if (diagnostic.isEmpty()) {
            return Optional.empty();
        }
        CompilerMessageParser.Parsed parsed = diagnostic.get();
        return Optional.of(new DiagnosticRecord(
                key(project),
                state.module(project),
                phase(execution),
                "javac",
                state.relative(absolute(project, parsed.file(), true)),
                parsed.line(),
                parsed.column(),
                parsed.severity(),
                parsed.code(),
                parsed.message(),
                false,
                null,
                null));
    }

    /**
     * Ends a compiler execution and records it as one {@link CompilerCrash#CODE} error if it crashed: a javac crash
     * report, also after error diagnostics (javac then stopped early, {@link CompilerCrash#partial(int)}), or no error
     * diagnostic and a failure or an error text that is not a diagnostic.
     * Without a failure the record is a pending COMPILE error, so the module fails; a failure fails it by itself.
     * With crash isolation the crash is isolated first ({@link #isolate}).
     *
     * @return whether a crash was recorded
     */
    private static boolean compilerCrashed(
            State state,
            MavenSession session,
            MavenProject project,
            MojoExecution execution,
            Exception failure,
            Supplier<BuildPluginManager> plugins) {
        CompilerCrash.Run run = state.compilerRuns.remove(executionKey(project, execution));
        String stderr = StderrCapture.end();
        Throwable cause = failure != null && !deferred(failure) ? cause(failure) : null;
        if (run == null || (failure != null && cause == null) || !CompilerCrash.crashed(run, stderr, cause)) {
            return false;
        }
        String key = key(project);
        String message = CompilerCrash.message(run.texts(), stderr, cause);
        DiagnosticRecord record = new DiagnosticRecord(
                key,
                state.module(project),
                phase(execution),
                "javac",
                null,
                0,
                0,
                DiagnosticRecord.ERROR,
                CompilerCrash.CODE,
                run.errors() > 0 ? CompilerCrash.partial(run.errors()) + " | " + message : message,
                false,
                null,
                null);
        LOGGER.error(
                "all-errors: the compiler crashed in {} of {}; recorded as {}: {}",
                describe(execution),
                state.module(project),
                CompilerCrash.CODE,
                record.message());
        List<DiagnosticRecord> crashes = AllErrorsMode.isCrashIsolation(session)
                ? isolate(state, session, project, execution, run, record, plugins.get())
                : List.of(record);
        for (DiagnosticRecord crash : crashes) {
            if (cause == null) {
                state.addCompiler(crash);
            } else {
                state.add(crash);
                state.broken.add(key);
                if ("compile".equals(crash.phase())) {
                    state.mainCompileFailed.add(key);
                }
                state.toolRecorded.add(key);
            }
        }
        return true;
    }

    /**
     * Isolates the crash of a compiler execution ({@link CrashIsolation}): adds what the execution reports without
     * the files javac crashes on beyond what the crashed run reported, {@code isolated}.
     *
     * @return the crash records: one per crash file, {@code isolated}; or the crashed run's record with the reason
     *     isolation gave up
     */
    private static List<DiagnosticRecord> isolate(
            State state,
            MavenSession session,
            MavenProject project,
            MojoExecution execution,
            CompilerCrash.Run run,
            DiagnosticRecord crash,
            BuildPluginManager plugins) {
        CrashIsolation.Outcome outcome = CrashIsolation.isolate(
                plugins,
                session,
                project,
                execution,
                (severity, text) -> compilerRecord(state, project, execution, severity, text));
        if (outcome.failure() != null) {
            LOGGER.warn(
                    "all-errors: crash isolation of {} in {} gave up after {} probe(s): {}",
                    describe(execution),
                    state.module(project),
                    outcome.probes(),
                    outcome.failure());
            return List.of(crash.withMessage(crash.message() + " | crash isolation: " + outcome.failure()));
        }
        List<DiagnosticRecord> fresh =
                CrashIsolation.unreported(run.records(), outcome.rest().records());
        fresh.forEach(r -> state.addCompiler(r.withIsolated(true)));
        List<String> files = outcome.crashFiles().stream().map(state::relative).toList();
        String partial = CompilerCrash.partial(run.errors()) + " | ";
        String message = run.errors() > 0 && crash.message().startsWith(partial)
                ? crash.message().substring(partial.length())
                : crash.message();
        LOGGER.warn(
                "all-errors: crash isolation of {} in {}: javac crashes on {} ({} probes); the other sources report {}"
                        + " more row(s), isolated=true",
                describe(execution),
                state.module(project),
                String.join(", ", files),
                outcome.probes(),
                fresh.size());
        return files.stream()
                .map(file -> new DiagnosticRecord(
                        crash.projectKey(),
                        crash.module(),
                        crash.phase(),
                        crash.tool(),
                        file,
                        0,
                        0,
                        DiagnosticRecord.ERROR,
                        CompilerCrash.CODE,
                        CrashIsolation.crashMessage(message),
                        false,
                        null,
                        null,
                        true))
                .toList();
    }

    /**
     * {@return a reported path made absolute: relative paths are resolved against the root directory (the
     * Maven-4-API compiler prints them so) or the module directory (linters)}
     */
    private static String absolute(MavenProject project, String file, boolean fromRoot) {
        if (file == null) {
            return null;
        }
        try {
            Path path = Paths.get(file);
            if (path.isAbsolute() || project.getBasedir() == null) {
                return file;
            }
            Path base = project.getBasedir().toPath();
            if (fromRoot) {
                try {
                    base = project.getRootDirectory();
                } catch (RuntimeException e) {
                    // no root directory: the module directory
                }
            }
            return base.resolve(path).toString();
        } catch (InvalidPathException e) {
            return file;
        }
    }

    private static void onMojoFinished(
            State state,
            MavenSession session,
            MavenProject project,
            MojoExecution execution,
            Exception failure,
            Supplier<BuildPluginManager> plugins)
            throws IOException {
        if (project == null || execution == null) {
            return;
        }
        boolean compiler = AllErrorsMojoConfigurer.isCompiler(execution);
        if (compiler) {
            sourceOrder(state, project, execution);
        }
        if (compiler && compilerCrashed(state, session, project, execution, failure, plugins)) {
            return;
        }
        String key = key(project);
        String tool = testTool(execution);
        int testRecords = tool != null ? readTestReports(state, session, project, execution, tool) : 0;
        int gateErrors = readGateReports(state, session, project, execution, failure);
        if (failure == null || deferred(failure) || (tool != null && testRecords > 0) || gateErrors > 0) {
            if (failure != null && !deferred(failure) && (testRecords > 0 || gateErrors > 0)) {
                state.toolRecorded.add(key);
            }
            return;
        }
        Throwable cause = cause(failure);
        String name = compiler ? "javac" : GateReports.tool(execution.getArtifactId(), execution.getGoal());
        List<String> rules = "enforcer".equals(name) ? GateReports.enforcerRules(cause.getMessage()) : List.of();
        for (String rule : rules.isEmpty() ? List.of(cause.getClass().getName()) : rules) {
            state.add(new DiagnosticRecord(
                    key,
                    state.module(project),
                    phase(execution),
                    name,
                    null,
                    0,
                    0,
                    DiagnosticRecord.ERROR,
                    rule,
                    causeChain(cause),
                    false,
                    null,
                    null));
        }
        if (compiler || (!GateReports.LINT_TOOLS.contains(name) && upToCompile(phase(execution)))) {
            state.broken.add(key);
        }
        state.toolRecorded.add(key);
    }

    /**
     * Records one {@link SourceOrder#CODE} warning for a compiler execution whose plugin passes the sources to javac
     * in an order that follows the checkout directory ({@link SourceOrder#unsorted(MojoExecution)}).
     */
    private static void sourceOrder(State state, MavenProject project, MojoExecution execution) {
        SourceOrder.unsorted(execution)
                .ifPresent(message -> state.add(new DiagnosticRecord(
                        key(project),
                        state.module(project),
                        phase(execution),
                        "maven",
                        null,
                        0,
                        0,
                        DiagnosticRecord.WARNING,
                        SourceOrder.CODE,
                        message,
                        false,
                        null,
                        null)));
    }

    /** {@return whether a phase is at or before {@code compile}; a goal run outside the lifecycle counts too} */
    private static boolean upToCompile(String phase) {
        int index = DiagnosticsReport.PHASES.indexOf(phase);
        return index < 0 || index <= DiagnosticsReport.PHASES.indexOf("compile");
    }

    /**
     * Reads the structured report of a gate or lint mojo that just finished, once per report file and run, and adds
     * one record per finding.
     *
     * @return the number of error records added
     */
    private static int readGateReports(
            State state, MavenSession session, MavenProject project, MojoExecution execution, Exception failure)
            throws IOException {
        String artifactId = execution.getArtifactId();
        String goal = execution.getGoal();
        Path build = Paths.get(project.getBuild().getDirectory());
        List<GateReports.Finding> findings = new ArrayList<>();
        try {
            readReport(state, session, project, execution, failure, build, findings);
        } catch (IOException e) {
            // e.g. a truncated checkstyle-result.xml: one module-level row instead of losing the mojo's failure
            findings.add(new GateReports.Finding(
                    GateReports.tool(artifactId, goal),
                    "report-unreadable",
                    null,
                    0,
                    0,
                    DiagnosticRecord.ERROR,
                    e.getMessage()));
        }
        return addFindings(state, project, phase(execution), findings);
    }

    private static void readReport(
            State state,
            MavenSession session,
            MavenProject project,
            MojoExecution execution,
            Exception failure,
            Path build,
            List<GateReports.Finding> findings)
            throws IOException {
        String artifactId = execution.getArtifactId();
        String goal = execution.getGoal();
        if ("maven-checkstyle-plugin".equals(artifactId)
                && Set.of("check", "checkstyle").contains(goal)) {
            Path xml = reportFile(session, execution, "outputFile", build.resolve("checkstyle-result.xml"));
            if (firstRead(state, xml)) {
                findings.addAll(GateReports.checkstyle(xml));
            }
        } else if ("maven-pmd-plugin".equals(artifactId)) {
            Path target = reportFile(session, execution, "targetDirectory", build);
            boolean cpd = goal.startsWith("cpd");
            boolean check = goal.endsWith("check");
            if (check || !hasGoal(project, artifactId, cpd ? "cpd-check" : "check")) {
                Path xml = target.resolve(cpd ? "cpd.xml" : "pmd.xml");
                if (firstRead(state, xml)) {
                    findings.addAll(
                            cpd
                                    ? GateReports.cpd(xml, check ? DiagnosticRecord.ERROR : DiagnosticRecord.WARNING)
                                    : GateReports.pmd(xml, check ? failurePriority(session, execution) : 0));
                }
            }
        } else if ("spotless-maven-plugin".equals(artifactId) && failure != null && !deferred(failure)) {
            findings.addAll(GateReports.spotless(cause(failure).getMessage()));
        }
    }

    /** Adds findings as records, once each; {@return the number of error records added} */
    private static int addFindings(
            State state, MavenProject project, String phase, List<GateReports.Finding> findings) {
        int errors = 0;
        String key = key(project);
        for (GateReports.Finding finding : findings) {
            String file = state.relative(absolute(project, finding.file(), false));
            DiagnosticRecord record = new DiagnosticRecord(
                    key,
                    state.module(project),
                    phase,
                    finding.tool(),
                    file,
                    finding.line(),
                    finding.column(),
                    finding.severity(),
                    finding.rule(),
                    finding.message(),
                    false,
                    null,
                    null);
            String identity = String.join(
                    "\u0000",
                    key,
                    record.tool(),
                    record.file(),
                    Integer.toString(record.line()),
                    Integer.toString(record.column()),
                    record.code(),
                    record.message());
            if (state.gateRows.add(identity)) {
                state.add(record);
                errors += record.isError() ? 1 : 0;
            }
        }
        return errors;
    }

    private static boolean firstRead(State state, Path xml) throws IOException {
        if (!Files.isRegularFile(xml)) {
            return false;
        }
        return state.reportsRead.add(xml.toAbsolutePath().normalize() + "@"
                + Files.getLastModifiedTime(xml).toMillis());
    }

    private static Path reportFile(MavenSession session, MojoExecution execution, String parameter, Path fallback) {
        String value = DoclintPass.parameter(session, execution, parameter);
        return value != null ? Paths.get(value) : fallback;
    }

    private static int failurePriority(MavenSession session, MojoExecution execution) {
        String value = DoclintPass.parameter(session, execution, "failurePriority");
        try {
            return value != null ? Integer.parseInt(value.trim()) : 5;
        } catch (NumberFormatException e) {
            return 5;
        }
    }

    /** {@return whether the module's effective build binds the plugin's goal in some execution} */
    private static boolean hasGoal(MavenProject project, String artifactId, String goal) {
        return project.getBuildPlugins().stream()
                .filter(plugin -> artifactId.equals(plugin.getArtifactId()))
                .flatMap(plugin -> plugin.getExecutions().stream())
                .anyMatch(execution -> execution.getGoals().contains(goal));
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
        state.broken.add(key);
        state.add(new DiagnosticRecord(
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
                null));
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
            state.add(new DiagnosticRecord(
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
                    null));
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
        StderrCapture.uninstall();
        List<MavenProject> projects = session.getProjects() != null ? session.getProjects() : List.of();
        Map<String, MavenProject> byKey = new HashMap<>();
        Map<String, Integer> reactorOrder = new HashMap<>();
        for (MavenProject project : projects) {
            byKey.put(key(project), project);
            reactorOrder.put(key(project), reactorOrder.size());
        }
        List<DiagnosticRecord> records = new ArrayList<>(state.records);
        Set<String> failed = new HashSet<>(state.failed);
        failed.addAll(compileFailures(state, session, projects, records));
        records.stream()
                .filter(r -> r.isError() && !GateReports.LINT_TOOLS.contains(r.tool()))
                .forEach(r -> failed.add(r.projectKey()));
        // cascade suspects: modules whose output is unusable (compile errors, failures up to compile), not lint
        Set<String> broken = Set.copyOf(state.broken);
        ProjectDependencyGraph graph = session.getProjectDependencyGraph();
        Function<String, Set<String>> failedUpstreams = key -> {
            MavenProject project = byKey.get(key);
            if (project == null || graph == null) {
                return Set.of();
            }
            return graph.getUpstreamProjects(project, true).stream()
                    .map(AllErrorsCollector::key)
                    .filter(broken::contains)
                    .collect(Collectors.toCollection(java.util.LinkedHashSet::new));
        };
        CascadeClassifier classifier = new CascadeClassifier(
                key -> sourceRoots(byKey.get(key)),
                key -> byKey.containsKey(key) ? byKey.get(key).getArtifactId() : null);
        List<CascadeClassifier.Classified> classified =
                classifier.classifyWithCauses(records, failedUpstreams, Set.copyOf(state.mainCompileFailed));
        JavacKeyResolver keys = JavacKeyResolver.jdk();
        classified = supertypeCascades(session, state.root, classified, keys);

        ReportScope scope = ReportScope.of(session);
        PatternRules rules = rules(scope, state);
        int context = AllErrorsMode.number(session, AllErrorsMode.PATTERN_CONTEXT, 0);
        SourceFacts sources = new SourceFacts();
        Map<String, String> moduleDirectories = new HashMap<>();
        for (MavenProject project : projects) {
            if (project.getBasedir() != null) {
                moduleDirectories.put(
                        key(project), state.relative(project.getBasedir().toString()));
            }
        }
        List<FixPack.Entry> entries = new ArrayList<>();
        long errorsOutOfScope = 0;
        long warningsOutOfScope = 0;
        for (CascadeClassifier.Classified item : classified) {
            DiagnosticRecord record = item.record();
            String file = DiagnosticRecord.NONE.equals(record.file()) ? null : record.file();
            Path source = sourcePath(state.root, file);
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
                entries.add(new FixPack.Entry(enriched, item.suspect(), item.token()));
            } else if (record.isError()) {
                errorsOutOfScope++;
            } else if (DiagnosticRecord.WARNING.equals(record.severity())) {
                warningsOutOfScope++;
            }
        }
        java.util.Comparator<DiagnosticRecord> order = DiagnosticsReport.order(reactorOrder);
        entries.sort((a, b) -> order.compare(a.record(), b.record()));
        List<DiagnosticRecord> reported =
                entries.stream().map(FixPack.Entry::record).toList();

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
        DiagnosticsReport.write(
                state.reportDirectory,
                summary,
                scope.describe(),
                AllErrorsMode.identity(session, state.root, state.checkoutRoot),
                modules,
                reported,
                rules);
        String line = summary.line(state.reportDirectory.resolve(DiagnosticsReport.TSV))
                + fixPack(state, session, entries, moduleDirectories);
        if (errors + errorsOutOfScope > 0) {
            LOGGER.error(line);
            if (session.getResult() != null && !session.getResult().hasExceptions()) {
                session.getResult().addException(new AllErrorsDeferredException(line));
            }
        } else {
            LOGGER.info(line);
        }
    }

    /**
     * A module whose compile failed never ends as a success: a module with a javac error record or a pending compiler
     * error or failure that its builder still recorded as {@link BuildSuccess} (its deferred failure was never
     * realised) gets a {@link BuildFailure} and the session result its exception, so that the reactor summary (logged
     * after this event), the report and the exit code say FAILED.
     *
     * @return the keys of all modules whose compile failed
     */
    static Set<String> compileFailures(
            State state, MavenSession session, List<MavenProject> projects, List<DiagnosticRecord> records) {
        Set<String> keys = new HashSet<>(state.mainCompileFailed);
        state.pending.forEach((key, count) -> {
            if (count.get() > 0) {
                keys.add(key);
            }
        });
        records.stream().filter(r -> r.isError() && "javac".equals(r.tool())).forEach(r -> keys.add(r.projectKey()));
        MavenExecutionResult result = session.getResult();
        for (MavenProject project : projects) {
            if (keys.contains(key(project))
                    && result != null
                    && result.getBuildSummary(project) instanceof BuildSuccess success) {
                AllErrorsDeferredException failure = new AllErrorsDeferredException("all-errors: "
                        + state.module(project) + " has compiler errors but its build ended as a success; it fails"
                        + " now; see " + state.reportDirectory.resolve(DiagnosticsReport.TSV));
                result.addBuildSummary(
                        new BuildFailure(project, success.getExecTime(), success.getWallTime(), failure));
                result.addException(failure);
                LOGGER.error(failure.getMessage());
            }
        }
        return keys;
    }

    /** Writes the fix-pack when requested; {@return the summary line suffix, empty without a fix-pack} */
    private static String fixPack(
            State state, MavenSession session, List<FixPack.Entry> entries, Map<String, String> moduleDirectories)
            throws IOException {
        if (!AllErrorsMode.isFixPack(session)) {
            return "";
        }
        String value = AllErrorsMode.property(session, AllErrorsMode.FIX_PACK);
        Path directory = value == null || value.isBlank() || value.equals("true")
                ? state.reportDirectory.resolve("fixpack")
                : state.root.resolve(value.trim());
        List<String> severities = AllErrorsMode.list(session, AllErrorsMode.FIX_PACK_SEVERITIES);
        if (severities.isEmpty()) {
            severities = AllErrorsMode.isLint(session)
                    ? List.of(DiagnosticRecord.ERROR, DiagnosticRecord.WARNING)
                    : List.of(DiagnosticRecord.ERROR);
        }
        FixPack.Settings settings = new FixPack.Settings(
                Set.copyOf(severities),
                Math.max(
                        1024,
                        AllErrorsMode.number(session, AllErrorsMode.FIX_PACK_CHUNK_BYTES, FixPack.DEFAULT_CHUNK_BYTES)),
                AllErrorsMode.number(session, AllErrorsMode.FIX_PACK_CONTEXT, FixPack.DEFAULT_CONTEXT));
        FixPack.Summary pack = FixPack.write(directory, state.root, entries, moduleDirectories, settings);
        return " | fix-pack: chunks=" + pack.chunks() + " files=" + pack.files() + " roots=" + pack.roots()
                + " cascades=" + pack.cascades() + " dir=" + pack.directory();
    }

    /**
     * {@return a record's file resolved against the root directory, or {@code null} without a file or when the
     * reported text is not a path on this platform: one odd record must not cost the whole report}
     */
    /** {@return the records with supertype cascades marked when they are on ({@link SupertypeCascade})} */
    private static List<CascadeClassifier.Classified> supertypeCascades(
            MavenSession session, Path root, List<CascadeClassifier.Classified> classified, JavacKeyResolver keys) {
        return AllErrorsMode.isSupertypeCascade(session)
                ? new SupertypeCascade().apply(classified, r -> javacCode(r, keys), r -> sourcePath(root, file(r)))
                : classified;
    }

    /** {@return the file of a record, {@code null} for none} */
    private static String file(DiagnosticRecord record) {
        return DiagnosticRecord.NONE.equals(record.file()) ? null : record.file();
    }

    /** {@return the javac key of a javac record, resolved from its message when the record has none, else null} */
    private static String javacCode(DiagnosticRecord record, JavacKeyResolver keys) {
        if (!"javac".equals(record.tool())) {
            return null;
        }
        return record.code() == null || DiagnosticRecord.NONE.equals(record.code())
                ? keys.resolve(record.severity(), record.message()).orElse(null)
                : record.code();
    }

    static Path sourcePath(Path root, String file) {
        if (file == null) {
            return null;
        }
        try {
            return root.resolve(file);
        } catch (InvalidPathException e) {
            return null;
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
