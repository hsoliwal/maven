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
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;

import org.apache.maven.api.xml.XmlNode;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.BuildPluginManager;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugin.PluginExecutionException;
import org.apache.maven.plugin.logging.Log;
import org.apache.maven.project.MavenProject;

/**
 * Crash isolation ({@link AllErrorsMode#CRASH_ISOLATION}, off by default). javac can stop at an internal error (e.g.
 * the {@code AssertionError} in {@code Attr.visitYield} of JDK 21 after a switch expression whose type and result do
 * not resolve); the sources it had not checked yet then report nothing ({@link CompilerCrash#partial(int)}). With crash
 * isolation, a compiler execution of maven-compiler-plugin 3.x that crashed runs again on subsets of its sources (a
 * probe), in their sorted order, with {@value #IMPLICIT_NONE} (javac checks only the subset; the other sources stay on
 * the source path, so their types still resolve) and {@value #NO_CLASSES} (a probe writes no class file):
 *
 * <ol>
 *   <li>a crash file ends the shortest prefix of the remaining sources that crashes (binary search); the search goes
 *       on after it until the sources after the last crash file compile without a crash;</li>
 *   <li>the execution then runs on all its sources but the crash files: what it reports beyond what the crashed run
 *       reported is reported with {@code isolated=true}, and each crash file as one {@link CompilerCrash#CODE} row
 *       naming it, also {@code isolated=true}, in place of the crashed run's row.</li>
 * </ol>
 *
 * <p>It gives up, and the crashed run's row gets the reason appended, when no probe compiles without a crash (the
 * crash does not follow the sources: a compiler plugin or an annotation processor that cannot be loaded), when javac
 * crashes on more than {@value #MAX_CRASH_FILES} files, after {@value #MAX_PROBES} probes, when the sources without
 * the crash files still crash, when the plugin skips a probe, for a Maven-4-API compiler plugin, and without the
 * execution's source list (the {@code inputFiles.lst} of the plugin's incremental build). Probes run quietly: their
 * log goes to debug and what they write to standard error is kept ({@link StderrCapture#begin(boolean)}).
 */
final class CrashIsolation {
    /** Probes of one compiler execution at most, the run without the crash files included. */
    static final int MAX_PROBES = 64;
    /** Crash files of one compiler execution at most. */
    static final int MAX_CRASH_FILES = 8;
    /** javac checks only the sources it is given; the others are read from the source path when needed. */
    static final String IMPLICIT_NONE = "-implicit:none";
    /** javac stops after flow analysis also without errors: no class file is written. */
    static final String NO_CLASSES = "-XDshould-stop.ifNoError=FLOW";
    /** The javac options a probe adds after those of the execution. */
    static final List<String> PROBE_ARGUMENTS = List.of(IMPLICIT_NONE, NO_CLASSES);
    /** The reason given when no probe compiled without a crash. */
    static final String NOT_THE_SOURCES = "no probe compiled without a crash: the crash does not follow the sources"
            + " (a compiler plugin or an annotation processor?)";
    /** The plugin's log texts that say it did not run javac. */
    private static final List<String> NOT_COMPILED = List.of("Nothing to compile", "No sources to compile");

    private static final ThreadLocal<Capture> CURRENT = new ThreadLocal<>();

    private CrashIsolation() {}

    /**
     * What one probe reported.
     *
     * @param crashed whether javac crashed ({@link CompilerCrash#crashed})
     * @param records its diagnostics, in log order
     */
    record Probe(boolean crashed, List<DiagnosticRecord> records) {}

    /** Runs the compiler execution on some of its sources. */
    @FunctionalInterface
    interface Runner {
        /**
         * {@return what the execution reported on the given sources}
         *
         * @param sources the sources, in sorted order
         * @throws Exception when the probe could not run
         */
        Probe run(List<String> sources) throws Exception;
    }

    /**
     * The outcome of one isolation.
     *
     * @param crashFiles the files javac crashes on, in sorted order; empty when it gave up
     * @param rest the run on all sources but the crash files, {@code null} when it gave up
     * @param failure why it gave up, {@code null} when it did not
     * @param probes the probes run, the run without the crash files included
     */
    record Outcome(List<String> crashFiles, Probe rest, String failure, int probes) {}

    /** Gives up an isolation. */
    private static final class GiveUp extends Exception {
        private static final long serialVersionUID = 1L;

        GiveUp(String reason) {
            super(reason);
        }
    }

    /** The probes of one isolation: counted, consecutive equal ones run once, whether one did not crash. */
    private static final class Search {
        private final Runner runner;
        private int probes;
        private boolean clean;
        private List<String> last;
        private Probe lastProbe;

        Search(Runner runner) {
            this.runner = runner;
        }

        Probe probe(List<String> sources) throws Exception {
            if (sources.equals(last)) {
                return lastProbe;
            }
            if (probes == MAX_PROBES) {
                throw new GiveUp("more than " + MAX_PROBES + " probes");
            }
            probes++;
            Probe probe = runner.run(List.copyOf(sources));
            clean |= !probe.crashed();
            last = List.copyOf(sources);
            lastProbe = probe;
            return probe;
        }

        /** {@return the length of the shortest prefix of {@code sources} that crashes; all of them crash} */
        int shortestCrashingPrefix(List<String> sources) throws Exception {
            int compiles = 0;
            int crashes = sources.size();
            while (crashes - compiles > 1) {
                int middle = (compiles + crashes) >>> 1;
                if (probe(sources.subList(0, middle)).crashed()) {
                    crashes = middle;
                } else {
                    compiles = middle;
                }
            }
            return crashes;
        }
    }

    /**
     * Finds the files javac crashes on and runs the execution on the others.
     *
     * @param sources the sources of an execution that crashed on all of them, in sorted order
     * @param runner runs the execution on some of them
     * @return the outcome
     */
    static Outcome isolate(List<String> sources, Runner runner) {
        Search search = new Search(runner);
        try {
            if (sources.size() < 2) {
                throw new GiveUp(sources.isEmpty() ? "no sources" : "a single source: nothing to isolate");
            }
            List<String> crashFiles = new ArrayList<>();
            List<String> rest = sources;
            boolean crashes = true;
            while (crashes) {
                int end = search.shortestCrashingPrefix(rest);
                crashFiles.add(rest.get(end - 1));
                if (!search.clean && crashFiles.size() > 1) {
                    throw new GiveUp(NOT_THE_SOURCES);
                }
                if (crashFiles.size() > MAX_CRASH_FILES) {
                    throw new GiveUp("javac crashes on more than " + MAX_CRASH_FILES + " files");
                }
                rest = rest.subList(end, rest.size());
                crashes = !rest.isEmpty() && search.probe(rest).crashed();
            }
            if (!search.clean) {
                throw new GiveUp(NOT_THE_SOURCES);
            }
            Set<String> crashing = new HashSet<>(crashFiles);
            Probe others = search.probe(
                    sources.stream().filter(s -> !crashing.contains(s)).toList());
            if (others.crashed()) {
                throw new GiveUp("the sources without the " + crashFiles.size() + " crash file(s) still crash javac");
            }
            return new Outcome(List.copyOf(crashFiles), others, null, search.probes);
        } catch (GiveUp e) {
            return new Outcome(List.of(), null, e.getMessage(), search.probes);
        } catch (Exception | LinkageError e) {
            return new Outcome(List.of(), null, "a probe failed: " + CompilerCrash.describe(e), search.probes);
        }
    }

    /**
     * {@return the records of the run without the crash files that the crashed run did not report as often: a row is
     * its file, position, severity, code and message}
     *
     * @param crashed the records of the crashed run
     * @param rest the records of the run without the crash files
     */
    static List<DiagnosticRecord> unreported(List<DiagnosticRecord> crashed, List<DiagnosticRecord> rest) {
        Map<List<Object>, Integer> seen = new HashMap<>();
        crashed.forEach(r -> seen.merge(row(r), 1, Integer::sum));
        List<DiagnosticRecord> fresh = new ArrayList<>();
        for (DiagnosticRecord r : rest) {
            List<Object> row = row(r);
            Integer count = seen.get(row);
            if (count == null) {
                fresh.add(r);
            } else if (count == 1) {
                seen.remove(row);
            } else {
                seen.put(row, count - 1);
            }
        }
        return fresh;
    }

    private static List<Object> row(DiagnosticRecord r) {
        return List.of(r.file(), r.line(), r.column(), r.severity(), r.code(), r.message());
    }

    /** {@return the message of the crash row of one crash file} */
    static String crashMessage(String message) {
        return "crash isolation: javac crashes on this file; the other sources were compiled without it | " + message;
    }

    // ---- the compiler execution

    /** {@return the capture of the probe running on this thread, {@code null} outside a probe} */
    static Capture current() {
        return CURRENT.get();
    }

    /** What one probe logs: its diagnostics, its error texts that are not diagnostics, whether it compiled. */
    static final class Capture {
        private final BiFunction<String, String, Optional<DiagnosticRecord>> parser;
        private final CompilerCrash.Run run = new CompilerCrash.Run();
        private final List<DiagnosticRecord> records = new ArrayList<>();
        private boolean skipped;

        /** @param parser the record of a logged error or warning text, empty if it is not a diagnostic */
        Capture(BiFunction<String, String, Optional<DiagnosticRecord>> parser) {
            this.parser = parser;
        }

        /** Takes an error or warning text of the compiler mojo. */
        void message(String severity, String text) {
            Optional<DiagnosticRecord> record = parser.apply(severity, text);
            if (record.isPresent()) {
                records.add(record.get());
                if (record.get().isError()) {
                    run.error();
                }
            } else if (DiagnosticRecord.ERROR.equals(severity)) {
                run.text(text);
            }
        }

        /** {@return the log for the probe's mojo: every text goes to debug, errors and warnings to the capture} */
        Log log(Log delegate) {
            return new CapturingLog(new QuietLog(delegate, this), this::message);
        }

        void info(CharSequence text) {
            if (text != null && NOT_COMPILED.stream().anyMatch(text.toString()::startsWith)) {
                skipped = true;
            }
        }
    }

    /**
     * Isolates the crash of a compiler execution of maven-compiler-plugin 3.x: the probes are runs of a copy of the
     * execution through the plugin manager, with its sources restricted by its {@code includes} or
     * {@code testIncludes} parameter and {@link #PROBE_ARGUMENTS} added to its {@code compilerArgs}.
     *
     * @param plugins the plugin manager, {@code null} gives up
     * @param session the session of the project
     * @param project the project
     * @param execution the execution that crashed
     * @param parser the record of an error or warning text the compiler logged, empty if it is not a diagnostic
     * @return the outcome
     */
    static Outcome isolate(
            BuildPluginManager plugins,
            MavenSession session,
            MavenProject project,
            MojoExecution execution,
            BiFunction<String, String, Optional<DiagnosticRecord>> parser) {
        if (plugins == null) {
            return new Outcome(List.of(), null, "no plugin manager", 0);
        }
        if (execution.getMojoDescriptor() == null
                || execution.getMojoDescriptor().isV4Api()
                || execution.getConfiguration() == null) {
            return new Outcome(List.of(), null, "needs maven-compiler-plugin 3.x", 0);
        }
        String parameter = "testCompile".equals(execution.getGoal()) ? "testIncludes" : "includes";
        Map<String, ?> declared = execution.getMojoDescriptor().getParameterMap();
        if (!declared.containsKey(parameter) || !declared.containsKey("compilerArgs")) {
            return new Outcome(List.of(), null, "the plugin has no " + parameter + " or compilerArgs parameter", 0);
        }
        Map<String, String> includes;
        try {
            includes = includes(project, execution);
        } catch (IOException | InvalidPathException e) {
            return new Outcome(List.of(), null, "no source list: " + e.getMessage(), 0);
        }
        XmlNode configuration = execution.getConfiguration().getDom();
        return isolate(List.copyOf(includes.keySet()), sources -> {
            MojoExecution probe =
                    new MojoExecution(execution.getMojoDescriptor(), execution.getExecutionId(), execution.getSource());
            probe.setLifecyclePhase(execution.getLifecyclePhase());
            probe.setConfiguration(configuration(
                    configuration,
                    parameter,
                    sources.stream().map(includes::get).toList()));
            return probe(plugins, session, probe, new Capture(parser));
        });
    }

    /** Runs one probe on this thread, quietly. */
    private static Probe probe(BuildPluginManager plugins, MavenSession session, MojoExecution probe, Capture capture)
            throws Exception {
        Throwable failure = null;
        String stderr;
        CURRENT.set(capture);
        StderrCapture.begin(true);
        try {
            plugins.executeMojo(session, probe);
        } catch (MojoExecutionException | MojoFailureException | PluginExecutionException e) {
            failure = e;
        } finally {
            CURRENT.remove();
            stderr = StderrCapture.end();
        }
        if (capture.skipped) {
            throw new GiveUp("the compiler plugin did not compile a probe (up to date or no sources)");
        }
        return new Probe(CompilerCrash.crashed(capture.run, stderr, failure), List.copyOf(capture.records));
    }

    /**
     * {@return the sources of a compiler execution, sorted by their path in their source root, each with that path:
     * the {@code inputFiles.lst} its incremental build wrote, whose files must lie in the project's (test) source
     * roots}; the string source roots are those maven-compiler-plugin 3.x compiles, as the collector reads them
     */
    @SuppressWarnings("deprecation")
    static Map<String, String> includes(MavenProject project, MojoExecution execution) throws IOException {
        Path list = Paths.get(
                project.getBuild().getDirectory(),
                "maven-status",
                execution.getArtifactId(),
                execution.getGoal(),
                execution.getExecutionId(),
                "inputFiles.lst");
        if (!Files.isRegularFile(list)) {
            throw new IOException(list + " does not exist");
        }
        List<Path> roots = ("testCompile".equals(execution.getGoal())
                        ? project.getTestCompileSourceRoots()
                        : project.getCompileSourceRoots())
                .stream()
                        .map(root -> Paths.get(root).toAbsolutePath().normalize())
                        .toList();
        Map<String, String> includes = new LinkedHashMap<>();
        for (String line : Files.readAllLines(list, StandardCharsets.UTF_8)) {
            if (line.isBlank()) {
                continue;
            }
            Path file = Paths.get(line.strip()).toAbsolutePath().normalize();
            Path root = roots.stream()
                    .filter(file::startsWith)
                    .max(Comparator.comparingInt(Path::getNameCount))
                    .orElseThrow(() -> new IOException(file + " is in no source root of the execution"));
            includes.put(file.toString(), root.relativize(file).toString().replace('\\', '/'));
        }
        return sorted(includes);
    }

    /** {@return the entries sorted by value (the path in the source root), then by key (the absolute path)} */
    static Map<String, String> sorted(Map<String, String> includes) {
        Map<String, String> sorted = new LinkedHashMap<>();
        includes.entrySet().stream()
                .sorted(Map.Entry.<String, String>comparingByValue().thenComparing(Map.Entry.comparingByKey()))
                .forEach(e -> sorted.put(e.getKey(), e.getValue()));
        return sorted;
    }

    /**
     * Pure rewrite of the configuration of a probe: the includes parameter holds exactly the given paths, and
     * {@link #PROBE_ARGUMENTS} come last in {@code compilerArgs}.
     *
     * @param configuration the execution's configuration
     * @param parameter {@code includes} or {@code testIncludes}
     * @param includes the source paths in their source roots
     * @return the configuration of the probe
     */
    static XmlNode configuration(XmlNode configuration, String parameter, List<String> includes) {
        List<XmlNode> children = new ArrayList<>();
        boolean arguments = false;
        for (XmlNode child : configuration.children()) {
            if (child.name().equals("compilerArgs")) {
                children.add(AllErrorsMojoConfigurer.appendArguments(child, PROBE_ARGUMENTS));
                arguments = true;
            } else if (!child.name().equals(parameter)) {
                children.add(child);
            }
        }
        if (!arguments) {
            children.add(AllErrorsMojoConfigurer.appendArguments(XmlNode.newInstance("compilerArgs"), PROBE_ARGUMENTS));
        }
        children.add(XmlNode.newInstance(
                parameter,
                null,
                null,
                includes.stream()
                        .distinct()
                        .map(include -> XmlNode.newInstance("include", include))
                        .toList(),
                null));
        return XmlNode.newInstance(
                configuration.name(),
                configuration.value(),
                configuration.attributes(),
                children,
                configuration.inputLocation());
    }

    /** The log of a probe's mojo: every text goes to the mojo's own log at debug level, if that is enabled. */
    private static final class QuietLog implements Log {
        private final Log delegate;
        private final Capture capture;

        QuietLog(Log delegate, Capture capture) {
            this.delegate = delegate;
            this.capture = capture;
        }

        private void quiet(CharSequence content, Throwable error) {
            if (!delegate.isDebugEnabled()) {
                return;
            }
            if (content == null) {
                delegate.debug(error);
            } else if (error == null) {
                delegate.debug(content);
            } else {
                delegate.debug(content, error);
            }
        }

        @Override
        public boolean isDebugEnabled() {
            return delegate.isDebugEnabled();
        }

        @Override
        public void debug(CharSequence content) {
            quiet(content, null);
        }

        @Override
        public void debug(CharSequence content, Throwable error) {
            quiet(content, error);
        }

        @Override
        public void debug(Throwable error) {
            quiet(null, error);
        }

        @Override
        public boolean isInfoEnabled() {
            return true;
        }

        @Override
        public void info(CharSequence content) {
            capture.info(content);
            quiet(content, null);
        }

        @Override
        public void info(CharSequence content, Throwable error) {
            capture.info(content);
            quiet(content, error);
        }

        @Override
        public void info(Throwable error) {
            quiet(null, error);
        }

        @Override
        public boolean isWarnEnabled() {
            return true;
        }

        @Override
        public void warn(CharSequence content) {
            quiet(content, null);
        }

        @Override
        public void warn(CharSequence content, Throwable error) {
            quiet(content, error);
        }

        @Override
        public void warn(Throwable error) {
            quiet(null, error);
        }

        @Override
        public boolean isErrorEnabled() {
            return true;
        }

        @Override
        public void error(CharSequence content) {
            quiet(content, null);
        }

        @Override
        public void error(CharSequence content, Throwable error) {
            quiet(content, error);
        }

        @Override
        public void error(Throwable error) {
            quiet(null, error);
        }
    }
}
