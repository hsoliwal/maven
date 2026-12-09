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

import javax.tools.Diagnostic;
import javax.tools.DiagnosticListener;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

import java.io.File;
import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import org.apache.maven.api.PathScope;
import org.apache.maven.api.services.DependencyResolver;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.internal.impl.InternalMavenSession;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.PluginParameterExpressionEvaluator;
import org.apache.maven.project.MavenProject;
import org.codehaus.plexus.util.xml.Xpp3Dom;

/**
 * Runs DocLint over the sources a compiler execution compiled, as a separate in-process javac pass, so that lint-all
 * reports every DocLint finding without changing the compilation: inside the compilation a DocLint error makes javac
 * write no class file at all (measured), and every downstream module would then fail as a cascade.
 *
 * <p>The pass uses the execution's source roots (generated roots only on {@code -sourcepath}), the module's resolved
 * classpath, {@code release}/{@code source}/{@code target}, {@code encoding} and {@code enablePreview}; it stops after
 * flow analysis and writes no class. Only DocLint's own diagnostics ({@code proc.messager}; no annotation processor
 * runs) are kept; their key is recovered from the JDK's DocLint templates ({@code dc.*}).
 */
final class DoclintPass {
    static final String TOOL = "doclint";
    private static final String UNLIMITED = Integer.toString(Integer.MAX_VALUE);

    private DoclintPass() {}

    /**
     * Runs the pass for one compiler execution.
     *
     * @param session the session
     * @param project the module
     * @param execution the compiler execution ({@code compile} or {@code testCompile})
     * @return the DocLint findings; empty when there is nothing to check or javac is not available
     * @throws IOException if the sources cannot be listed
     * @throws IllegalStateException if javac crashed in the pass
     */
    static List<GateReports.Finding> run(MavenSession session, MavenProject project, MojoExecution execution)
            throws IOException {
        boolean test = "testCompile".equals(execution.getGoal());
        if ("true".equalsIgnoreCase(parameter(session, execution, test ? "skip" : "skipMain"))) {
            return List.of(); // the compiler execution was skipped: nothing was compiled, nothing is linted
        }
        Path build = Paths.get(project.getBuild().getDirectory()).toAbsolutePath();
        List<Path> roots = (test ? project.getTestCompileSourceRoots() : project.getCompileSourceRoots())
                .stream()
                        .map(root -> Paths.get(root).toAbsolutePath())
                        .filter(Files::isDirectory)
                        .toList();
        List<Path> generated =
                roots.stream().filter(root -> root.startsWith(build)).toList();
        List<File> sources =
                sources(roots.stream().filter(root -> !root.startsWith(build)).toList());
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        if (sources.isEmpty() || javac == null) {
            return List.of();
        }
        Path output = build.resolve("all-errors-doclint").resolve(test ? "test" : "main");
        Files.createDirectories(output);
        List<String> options = options(session, execution, test, classpath(session, project, test), generated);
        options.addAll(List.of("-d", output.toString()));
        List<GateReports.Finding> findings = new ArrayList<>();
        Charset charset = charset(parameter(session, execution, "encoding"));
        DiagnosticListener<JavaFileObject> listener = diagnostic -> keep(diagnostic, findings);
        // javac's own output (a crash report) goes here, not to System.err, where it would count as the compile's
        StringWriter out = new StringWriter();
        try (StandardJavaFileManager files = javac.getStandardFileManager(listener, Locale.ROOT, charset)) {
            javac.getTask(out, files, listener, options, null, files.getJavaFileObjectsFromFiles(sources))
                    .call();
        }
        if (CompilerCrash.isJavacCrash(out.toString())) {
            throw new IllegalStateException("javac crashed: " + CompilerCrash.message(List.of(), out.toString(), null));
        }
        return findings;
    }

    /** {@return the javac options of the pass, without {@code -d}} */
    static List<String> options(
            MavenSession session, MojoExecution execution, boolean test, List<String> classpath, List<Path> generated) {
        List<String> options = new ArrayList<>(List.of(
                "-Xdoclint:all",
                "-proc:none",
                "-implicit:none",
                "-XDshould-stop.ifError=FLOW",
                "-XDshould-stop.ifNoError=FLOW",
                "-Xmaxerrs",
                UNLIMITED,
                "-Xmaxwarns",
                UNLIMITED));
        String release = firstOf(session, execution, test ? "testRelease" : null, "release");
        if (release != null) {
            options.addAll(List.of("--release", release));
        } else {
            addIfPresent(options, "-source", firstOf(session, execution, test ? "testSource" : null, "source"));
            addIfPresent(options, "-target", firstOf(session, execution, test ? "testTarget" : null, "target"));
        }
        addIfPresent(options, "-encoding", parameter(session, execution, "encoding"));
        if ("true".equalsIgnoreCase(parameter(session, execution, "enablePreview"))) {
            options.add("--enable-preview");
        }
        options.addAll(List.of("-classpath", String.join(File.pathSeparator, classpath)));
        if (!generated.isEmpty()) {
            options.addAll(List.of(
                    "-sourcepath",
                    String.join(
                            File.pathSeparator,
                            generated.stream().map(Path::toString).toList())));
        }
        return options;
    }

    private static void keep(Diagnostic<? extends JavaFileObject> diagnostic, List<GateReports.Finding> findings) {
        String code = diagnostic.getCode();
        if (code == null || !code.endsWith(".proc.messager") || diagnostic.getSource() == null) {
            return;
        }
        String severity =
                switch (diagnostic.getKind()) {
                    case ERROR -> DiagnosticRecord.ERROR;
                    case WARNING, MANDATORY_WARNING -> DiagnosticRecord.WARNING;
                    default -> DiagnosticRecord.NOTE;
                };
        String message = diagnostic.getMessage(Locale.ROOT);
        String key = JavacKeyResolver.doclint().resolve(severity, message).orElse(null);
        synchronized (findings) {
            findings.add(new GateReports.Finding(
                    TOOL,
                    key,
                    Paths.get(diagnostic.getSource().toUri()).toString(),
                    (int) Math.max(0, diagnostic.getLineNumber()),
                    (int) Math.max(0, diagnostic.getColumnNumber()),
                    severity,
                    message));
        }
    }

    /** {@return the module's resolved classpath for the scope; the v4 resolver when the project has none} */
    private static List<String> classpath(MavenSession session, MavenProject project, boolean test) {
        List<String> elements = new ArrayList<>();
        try {
            elements.addAll(test ? project.getTestClasspathElements() : project.getCompileClasspathElements());
        } catch (Exception e) {
            elements.add(project.getBuild().getOutputDirectory());
        }
        boolean unresolved =
                project.getArtifacts().isEmpty() && !project.getDependencies().isEmpty();
        if (unresolved && session.getSession() != null) {
            try {
                InternalMavenSession api = InternalMavenSession.from(session.getSession());
                api.getService(DependencyResolver.class)
                        .resolve(api, api.getProject(project), test ? PathScope.TEST_COMPILE : PathScope.MAIN_COMPILE)
                        .getPaths()
                        .forEach(path -> elements.add(path.toString()));
            } catch (RuntimeException e) {
                // no further classpath: DocLint reference checks may then report unresolved references
            }
        }
        return elements;
    }

    private static List<File> sources(List<Path> roots) throws IOException {
        List<File> sources = new ArrayList<>();
        for (Path root : roots) {
            try (Stream<Path> files = Files.walk(root)) {
                files.filter(file -> file.getFileName().toString().endsWith(".java"))
                        .filter(file -> !file.getFileName().toString().equals("module-info.java"))
                        .filter(Files::isRegularFile)
                        .sorted()
                        .forEach(file -> sources.add(file.toFile()));
            } catch (UncheckedIOException e) {
                throw e.getCause();
            }
        }
        return sources;
    }

    private static String firstOf(MavenSession session, MojoExecution execution, String first, String second) {
        String value = first != null ? parameter(session, execution, first) : null;
        return value != null ? value : parameter(session, execution, second);
    }

    private static void addIfPresent(List<String> options, String option, String value) {
        if (value != null) {
            options.addAll(List.of(option, value));
        }
    }

    private static Charset charset(String encoding) {
        try {
            return encoding != null ? Charset.forName(encoding) : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** {@return a parameter of the execution, evaluated: its value, else its default value; blank as absent} */
    static String parameter(MavenSession session, MojoExecution execution, String name) {
        Xpp3Dom configuration = execution.getConfiguration();
        Xpp3Dom parameter = configuration != null ? configuration.getChild(name) : null;
        if (parameter == null) {
            return null;
        }
        String value = evaluate(session, execution, parameter.getValue());
        return value != null ? value : evaluate(session, execution, parameter.getAttribute("default-value"));
    }

    private static String evaluate(MavenSession session, MojoExecution execution, String expression) {
        if (expression == null || expression.isBlank()) {
            return null;
        }
        try {
            Object value = new PluginParameterExpressionEvaluator(session, execution).evaluate(expression);
            String text = value != null ? value.toString().trim() : null;
            return text == null || text.isEmpty() || text.contains("${") ? null : text;
        } catch (Exception e) {
            return null;
        }
    }
}
