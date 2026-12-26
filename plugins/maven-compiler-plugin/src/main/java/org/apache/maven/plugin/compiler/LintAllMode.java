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
package org.apache.maven.plugin.compiler;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticListener;
import javax.tools.JavaFileObject;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Stream;

import org.apache.maven.execution.MavenExecutionRequest;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.logging.Log;
import org.apache.maven.project.MavenProject;
import org.codehaus.plexus.compiler.CompilerConfiguration;
import org.codehaus.plexus.compiler.CompilerMessage;

/**
 * Lint-all mode of the compiler mojos ({@code mvn --lint-all}, or {@code -Dmaven.lintAll=true}, or the
 * {@code lintAll} parameter). The module is compiled as usual but javac is asked to continue past errors
 * ({@code --should-stop=ifError=FLOW}) with raised error and warning caps, compile errors do not fail the mojo,
 * and every diagnostic is recorded in {@code target/lint-all/javac-diagnostics.tsv} with one row per diagnostic:
 * <pre>
 * module  scope  kind  code  file  line  column  message  detail
 * </pre>
 * {@code module} is {@code groupId:artifactId}, {@code scope} is {@code main} or {@code test}, {@code kind} the
 * {@link Diagnostic.Kind} name, {@code code} the stable {@link Diagnostic#getCode()} key (empty when javac runs
 * out of process), {@code file} the path relative to the reactor root, {@code message} the first message line
 * and {@code detail} the remaining lines, whitespace collapsed, joined by {@code " | "}. Every compiler execution also appends one row
 * to {@code target/lint-all/javac-summary.tsv}:
 * {@code module, scope, sources, matched_sources, diagnostics, recorded, capture}.
 * The first lint-all execution of a project in a session truncates both files.
 */
final class LintAllMode implements DiagnosticListener<JavaFileObject> {

    static final String ENABLED = "maven.lintAll";
    static final String PACKAGES = "maven.lintAll.packages";
    static final String INCLUDES = "maven.lintAll.includes";
    static final String EXCLUDES = "maven.lintAll.excludes";
    static final String CODES = "maven.lintAll.codes";
    static final String JAVAC_LINT = "maven.lintAll.javacLint";
    static final String MAX_DIAGNOSTICS = "maven.lintAll.maxDiagnostics";
    /** Cap property of the Synexia {@code m3-quality} profile, honoured for compatibility. */
    static final String M3_QUALITY_MAX_DIAGNOSTICS = "m3.quality.maxdiags";

    static final int DEFAULT_MAX_DIAGNOSTICS = 100000;

    static final String DIRECTORY = "lint-all";
    static final String DIAGNOSTICS_FILE = "javac-diagnostics.tsv";
    static final String SUMMARY_FILE = "javac-summary.tsv";
    static final String DIAGNOSTICS_HEADER = "module\tscope\tkind\tcode\tfile\tline\tcolumn\tmessage\tdetail";
    static final String SUMMARY_HEADER = "module\tscope\tsources\tmatched_sources\tdiagnostics\trecorded\tcapture";

    /** In-process option form; JDK 9+ (Maven itself needs a newer JDK, so the in-process javac accepts it). */
    static final String SHOULD_STOP_IN_PROCESS = "--should-stop=ifError=FLOW";
    /** Out-of-process form: sets the same javac option key and is ignored, not rejected, by older javac. */
    static final String SHOULD_STOP_FORKED = "-XDshould-stop.ifError=FLOW";

    private static final String STARTED = LintAllMode.class.getName() + ".started";
    // The Maven CLI supplies this request-local bridge using only JDK types.
    private static final String INVOCATION_RECEIPTS = "org.apache.maven.lint-all.invocation-receipts";

    final LintAllFilter filter;
    final int maxDiagnostics;
    final String javacLint;
    private final String module;
    private final String scope;
    private final Path directory;
    private final Path moduleBase;
    private final Path reactorRoot;
    private final List<Path> sourceRoots = new ArrayList<>();
    private final List<String> rows = new ArrayList<>();
    private int sources;
    private int matchedSources;
    private int seen;
    private int errors;
    private String capture = "not-compiled";
    private BiConsumer<String, String> invocationReceipt;
    private LintAllSourceEvidence sourceEvidence;

    LintAllMode(
            Function<String, String> properties,
            String module,
            String scope,
            Path directory,
            Path moduleBase,
            Path reactorRoot) {
        this.filter = new LintAllFilter(
                properties.apply(PACKAGES),
                properties.apply(INCLUDES),
                properties.apply(EXCLUDES),
                properties.apply(CODES));
        this.maxDiagnostics = maxDiagnostics(properties);
        String lint = properties.apply(JAVAC_LINT);
        this.javacLint = lint == null || lint.trim().isEmpty() ? null : lint.trim();
        this.module = module;
        this.scope = scope;
        this.directory = directory;
        this.moduleBase = moduleBase.toAbsolutePath().normalize();
        this.reactorRoot = reactorRoot.toAbsolutePath().normalize();
    }

    private static int maxDiagnostics(Function<String, String> properties) {
        String configured = properties.apply(MAX_DIAGNOSTICS);
        if (configured == null) {
            configured = properties.apply(M3_QUALITY_MAX_DIAGNOSTICS);
        }
        if (configured != null) {
            try {
                return Math.max(1, Integer.parseInt(configured.trim()));
            } catch (NumberFormatException e) {
                return DEFAULT_MAX_DIAGNOSTICS;
            }
        }
        return DEFAULT_MAX_DIAGNOSTICS;
    }

    /**
     * Returns the lint-all mode for this mojo execution, or {@code null} when lint-all is off (the default),
     * in which case the mojo behaves exactly as before.
     */
    static LintAllMode resolve(
            boolean parameter, MavenSession session, MavenProject project, File buildDirectory, boolean test) {
        if (!parameter && !Boolean.parseBoolean(property(session, ENABLED))) {
            return null;
        }
        File base = project != null ? project.getBasedir() : null;
        File build = buildDirectory != null
                ? buildDirectory
                : project != null && project.getBuild().getDirectory() != null
                        ? new File(project.getBuild().getDirectory())
                        : new File("target");
        Path moduleBase =
                base != null ? base.toPath() : build.getAbsoluteFile().toPath().getParent();
        Path root = moduleBase;
        if (session != null) {
            MavenProject top = session.getTopLevelProject();
            if (top != null && top.getBasedir() != null) {
                root = top.getBasedir().toPath();
            } else if (session.getExecutionRootDirectory() != null) {
                root = Paths.get(session.getExecutionRootDirectory());
            }
        }
        String id = project != null ? project.getGroupId() + ":" + project.getArtifactId() : "-";
        return new LintAllMode(
                key -> property(session, key),
                id,
                test ? "test" : "main",
                build.toPath().resolve(DIRECTORY),
                moduleBase,
                root);
    }

    static String property(MavenSession session, String key) {
        if (session == null) {
            return null;
        }
        String value = get(session.getUserProperties(), key);
        return value != null ? value : get(session.getSystemProperties(), key);
    }

    private static String get(Properties properties, String key) {
        return properties != null ? properties.getProperty(key) : null;
    }

    @SuppressWarnings("unchecked")
    void bind(MavenSession session, MojoExecution execution) {
        MavenExecutionRequest request = session == null ? null : session.getRequest();
        if (request == null || execution == null) {
            return;
        }
        Object executions = request.getData().get(INVOCATION_RECEIPTS);
        if (executions instanceof Map<?, ?>) {
            Object receiver = ((Map<?, ?>) executions).get(execution);
            if (receiver instanceof BiConsumer<?, ?>) {
                invocationReceipt = (BiConsumer<String, String>) receiver;
            }
        }
    }

    void captureExplicitSources(CompilerConfiguration configuration, boolean supported) {
        if (invocationReceipt != null) {
            sourceEvidence = new LintAllSourceEvidence(reactorRoot, configuration::getSourceFiles, supported);
        }
    }

    /** Truncates the output files at the first lint-all compiler execution of the project in this session. */
    void begin(MavenProject project, Log log) {
        if (project != null && project.getContextValue(STARTED) != null) {
            return;
        }
        try {
            Files.createDirectories(directory);
            write(DIAGNOSTICS_FILE, DIAGNOSTICS_HEADER + "\n", false);
            write(SUMMARY_FILE, SUMMARY_HEADER + "\n", false);
            if (project != null) {
                project.setContextValue(STARTED, Boolean.TRUE);
            }
        } catch (IOException e) {
            log.warn("lint-all: could not initialise " + directory + ": " + e.getMessage());
        }
    }

    /** Counts the sources of the module and those passing the source filters, for the summary row. */
    void sources(List<String> compileSourceRoots, File generatedSourcesDirectory) {
        sourceRoots.clear();
        for (String root : compileSourceRoots) {
            sourceRoots.add(Paths.get(root).toAbsolutePath().normalize());
        }
        if (generatedSourcesDirectory != null) {
            sourceRoots.add(generatedSourcesDirectory.toPath().toAbsolutePath().normalize());
        }
        sources = 0;
        matchedSources = 0;
        for (String root : compileSourceRoots) {
            Path dir = Paths.get(root);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(dir)) {
                walk.filter(p -> p.toString().endsWith(".java") && Files.isRegularFile(p))
                        .forEach(p -> {
                            sources++;
                            Path absolute = p.toAbsolutePath().normalize();
                            if (filter.matchesSource(modulePath(absolute), packageOf(absolute))) {
                                matchedSources++;
                            }
                        });
            } catch (IOException | RuntimeException e) {
                // counted as far as readable; the compiler reports unreadable sources itself
            }
        }
    }

    /**
     * Adds the lint-all javac options unless the user already configured them, and returns what was added.
     *
     * @param inProcess whether javac runs in the Maven JVM
     */
    List<String> addCompilerArguments(CompilerConfiguration configuration, boolean inProcess) {
        Collection<Map.Entry<String, String>> existing = configuration.getCustomCompilerArgumentsEntries();
        List<String> added = new ArrayList<>();
        if (!hasArgument(existing, "--should-stop", "-XDshould-stop", "-XDshouldStopPolicy")) {
            String option = inProcess ? SHOULD_STOP_IN_PROCESS : SHOULD_STOP_FORKED;
            configuration.addCompilerCustomArgument(option, null);
            added.add(option);
        }
        String max = String.valueOf(maxDiagnostics);
        if (!hasArgument(existing, "-Xmaxerrs")) {
            configuration.addCompilerCustomArgument("-Xmaxerrs", max);
            added.add("-Xmaxerrs " + max);
        }
        if (!hasArgument(existing, "-Xmaxwarns")) {
            configuration.addCompilerCustomArgument("-Xmaxwarns", max);
            added.add("-Xmaxwarns " + max);
        }
        if (javacLint != null) {
            String option = "-Xlint:" + javacLint;
            configuration.addCompilerCustomArgument(option, null);
            added.add(option);
        }
        return added;
    }

    private static boolean hasArgument(Collection<Map.Entry<String, String>> arguments, String... prefixes) {
        if (arguments == null) {
            return false;
        }
        for (Map.Entry<String, String> entry : arguments) {
            String key = entry.getKey();
            if (key == null) {
                continue;
            }
            for (String prefix : prefixes) {
                if (key.startsWith(prefix)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Receives every javac diagnostic of an in-process compilation, with its code. */
    @Override
    public synchronized void report(Diagnostic<? extends JavaFileObject> diagnostic) {
        String message;
        try {
            message = diagnostic.getMessage(Locale.ROOT);
        } catch (Throwable e) {
            // the JDK sometimes fails to format a message (JDK-8210649); keep the diagnostic
            message = diagnostic.toString();
        }
        JavaFileObject source = diagnostic.getSource();
        Path file = null;
        if (source != null) {
            URI uri = source.toUri();
            try {
                file = "file".equalsIgnoreCase(uri.getScheme())
                        ? Paths.get(uri).toAbsolutePath().normalize()
                        : Paths.get(source.getName()).toAbsolutePath().normalize();
            } catch (RuntimeException e) {
                file = null;
            }
        }
        record(
                diagnostic.getKind().name(),
                diagnostic.getCode(),
                file,
                diagnostic.getLineNumber(),
                diagnostic.getColumnNumber(),
                message);
    }

    /** Records the compiler messages of a compilation that did not run through the in-process tee. */
    void recordMessages(List<CompilerMessage> messages) {
        for (CompilerMessage message : messages) {
            Path file = null;
            if (message.getFile() != null && !message.getFile().isEmpty()) {
                try {
                    file = Paths.get(message.getFile()).toAbsolutePath().normalize();
                } catch (RuntimeException e) {
                    file = null;
                }
            }
            record(
                    message.getKind() != null ? message.getKind().name() : "OTHER",
                    null,
                    file,
                    message.getStartLine(),
                    message.getStartColumn(),
                    message.getMessage());
        }
    }

    private void record(String kind, String code, Path file, long line, long column, String message) {
        seen++;
        if (!filter.matchesCode(code)) {
            return;
        }
        if (file != null && filter.restrictsSources() && !filter.matchesSource(modulePath(file), packageOf(file))) {
            return;
        }
        if ("ERROR".equals(kind)) {
            errors++;
        }
        String text = message == null ? "" : message;
        String[] lines = text.split("\r?\n");
        StringBuilder detail = new StringBuilder();
        for (int i = 1; i < lines.length; i++) {
            String part = lines[i].trim().replaceAll("\\s+", " ");
            if (!part.isEmpty()) {
                if (detail.length() > 0) {
                    detail.append(" | ");
                }
                detail.append(part);
            }
        }
        rows.add(clean(module)
                + '\t'
                + scope
                + '\t'
                + kind
                + '\t'
                + clean(code)
                + '\t'
                + (file == null ? "" : clean(relative(file)))
                + '\t'
                + Math.max(0, line)
                + '\t'
                + Math.max(0, column)
                + '\t'
                + clean(lines.length > 0 ? lines[0].trim() : "")
                + '\t'
                + clean(detail.toString()));
    }

    /** Marks how the diagnostics of this execution were captured, e.g. {@code javax.tools}. */
    void captured(String how) {
        capture = how;
    }

    String scope() {
        return scope;
    }

    int recordedErrors() {
        return errors;
    }

    int recorded() {
        return rows.size();
    }

    Path diagnosticsFile() {
        return directory.resolve(DIAGNOSTICS_FILE);
    }

    /** Appends the recorded rows and the summary row; never fails the build. */
    void finish(Log log) {
        StringBuilder sb = new StringBuilder();
        for (String row : rows) {
            sb.append(row).append('\n');
        }
        String summary = clean(module)
                + '\t'
                + scope
                + '\t'
                + sources
                + '\t'
                + matchedSources
                + '\t'
                + seen
                + '\t'
                + rows.size()
                + '\t'
                + capture
                + '\n';
        if (invocationReceipt != null) {
            try {
                String inputs = sourceEvidence == null ? "" : sourceEvidence.finish();
                invocationReceipt.accept(
                        capture, inputs + SUMMARY_HEADER + "\n" + summary + DIAGNOSTICS_HEADER + "\n" + sb);
            } catch (RuntimeException e) {
                log.warn("lint-all: could not report current compiler execution");
            }
        }
        try {
            Files.createDirectories(directory);
            if (!Files.exists(directory.resolve(DIAGNOSTICS_FILE))) {
                write(DIAGNOSTICS_FILE, DIAGNOSTICS_HEADER + "\n", false);
            }
            if (!Files.exists(directory.resolve(SUMMARY_FILE))) {
                write(SUMMARY_FILE, SUMMARY_HEADER + "\n", false);
            }
            write(DIAGNOSTICS_FILE, sb.toString(), true);
            write(SUMMARY_FILE, summary, true);
        } catch (IOException e) {
            log.warn("lint-all: could not write " + directory + ": " + e.getMessage());
        }
    }

    private void write(String name, String text, boolean append) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (append) {
            Files.write(directory.resolve(name), bytes, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } else {
            Files.write(directory.resolve(name), bytes);
        }
    }

    /** Path relative to the module base directory with {@code /} separators, as matched by includes/excludes. */
    String modulePath(Path file) {
        return (file.startsWith(moduleBase) ? moduleBase.relativize(file) : file)
                .toString()
                .replace(File.separatorChar, '/');
    }

    /** Package of a source file from its directory under the longest matching source root, or {@code null}. */
    String packageOf(Path file) {
        Path best = null;
        for (Path root : sourceRoots) {
            if (file.startsWith(root) && (best == null || root.getNameCount() > best.getNameCount())) {
                best = root;
            }
        }
        if (best == null || file.getParent() == null) {
            return null;
        }
        return best.relativize(file.getParent()).toString().replace(File.separatorChar, '.');
    }

    private String relative(Path file) {
        return (file.startsWith(reactorRoot) ? reactorRoot.relativize(file) : file)
                .toString()
                .replace(File.separatorChar, '/');
    }

    private static String clean(String value) {
        return value == null ? "" : value.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ');
    }
}
