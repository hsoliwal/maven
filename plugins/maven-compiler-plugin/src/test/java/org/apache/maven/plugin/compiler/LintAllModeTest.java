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
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import org.apache.maven.execution.MavenSession;
import org.apache.maven.project.MavenProject;
import org.codehaus.plexus.compiler.CompilerConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LintAllModeTest {

    @TempDir
    Path temp;

    /**
     * Records which should-stop option forms the in-process javax.tools compiler accepts: both make javac continue
     * past a syntax error in one file to the type errors of another; without either, javac stops after parsing.
     */
    @Test
    void inProcessJavacAcceptsBothShouldStopForms() throws Exception {
        Path a = write("A.java", "class A { void f() { int x = ; } }");
        Path b = write("B.java", "class B { void g() { String s = 1; } }");
        assertEquals(Collections.singletonList("compiler.err.illegal.start.of.expr"), errorCodes(a, b));
        List<String> both = Arrays.asList("compiler.err.illegal.start.of.expr", "compiler.err.prob.found.req");
        assertEquals(both, errorCodes(a, b, LintAllMode.SHOULD_STOP_IN_PROCESS));
        assertEquals(both, errorCodes(a, b, LintAllMode.SHOULD_STOP_FORKED));
    }

    @Test
    void raisedCapReportsMoreThanOneHundredErrors() throws Exception {
        StringBuilder sb = new StringBuilder("class Many { void h() {\n");
        for (int i = 0; i < 150; i++) {
            sb.append("String s").append(i).append(" = ").append(i).append(";\n");
        }
        Path many = write("Many.java", sb.append("} }\n").toString());
        assertEquals(100, errorCodes(many).size(), "javac caps errors at 100 by default");
        assertEquals(150, errorCodes(many, "-Xmaxerrs", "100000").size());
    }

    @Test
    void addsOptionsUnlessConfigured() {
        LintAllMode mode = mode(new Properties());
        CompilerConfiguration inProcess = new CompilerConfiguration();
        assertEquals(
                Arrays.asList("--should-stop=ifError=FLOW", "-Xmaxerrs 100000", "-Xmaxwarns 100000"),
                mode.addCompilerArguments(inProcess, true));
        assertEquals(Arrays.asList("--should-stop=ifError=FLOW", "-Xmaxerrs", "-Xmaxwarns"), keys(inProcess));

        CompilerConfiguration forked = new CompilerConfiguration();
        assertEquals(
                "-XDshould-stop.ifError=FLOW",
                mode.addCompilerArguments(forked, false).get(0));

        CompilerConfiguration configured = new CompilerConfiguration();
        configured.addCompilerCustomArgument("-XDshould-stop.at=ATTR", null);
        configured.addCompilerCustomArgument("-Xmaxerrs", "5");
        assertEquals(Collections.singletonList("-Xmaxwarns 100000"), mode.addCompilerArguments(configured, true));
        assertEquals(Arrays.asList("-XDshould-stop.at=ATTR", "-Xmaxerrs", "-Xmaxwarns"), keys(configured));
    }

    @Test
    void capAndJavacLintAreConfigurable() {
        Properties properties = new Properties();
        properties.setProperty(LintAllMode.M3_QUALITY_MAX_DIAGNOSTICS, "500");
        properties.setProperty(LintAllMode.JAVAC_LINT, "all");
        LintAllMode mode = mode(properties);
        assertEquals(500, mode.maxDiagnostics);
        assertEquals(
                Arrays.asList("--should-stop=ifError=FLOW", "-Xmaxerrs 500", "-Xmaxwarns 500", "-Xlint:all"),
                mode.addCompilerArguments(new CompilerConfiguration(), true));

        properties.setProperty(LintAllMode.MAX_DIAGNOSTICS, "700");
        assertEquals(700, mode(properties).maxDiagnostics, "maven.lintAll.maxDiagnostics wins over m3.quality");
        properties.setProperty(LintAllMode.MAX_DIAGNOSTICS, "not-a-number");
        assertEquals(LintAllMode.DEFAULT_MAX_DIAGNOSTICS, mode(properties).maxDiagnostics);
    }

    @Test
    void offUnlessEnabled() {
        MavenProject project = new MavenProject();
        File build = temp.resolve("target").toFile();
        assertNull(LintAllMode.resolve(false, null, project, build, false));
        assertNull(LintAllMode.resolve(false, session(new Properties()), project, build, false));
        Properties off = new Properties();
        off.setProperty(LintAllMode.ENABLED, "false");
        assertNull(LintAllMode.resolve(false, session(off), project, build, false));
        assertNotNull(LintAllMode.resolve(true, session(new Properties()), project, build, false), "parameter");
        Properties system = new Properties();
        system.setProperty(LintAllMode.ENABLED, "true");
        MavenSession session = mock(MavenSession.class);
        when(session.getSystemProperties()).thenReturn(system);
        assertNotNull(LintAllMode.resolve(false, session, project, build, true), "system property");
    }

    @Test
    void packageComesFromThePathUnderTheLongestSourceRoot() throws Exception {
        LintAllMode mode = mode(new Properties());
        Path root = temp.resolve("src/main/java");
        Path nested = root.resolve("com/acme/gen");
        Files.createDirectories(nested.resolve("x"));
        mode.sources(Arrays.asList(root.toString(), nested.toString()), null);
        assertEquals("com.acme", mode.packageOf(root.resolve("com/acme/A.java").toAbsolutePath()));
        assertEquals("x", mode.packageOf(nested.resolve("x/G.java").toAbsolutePath()));
        assertEquals("", mode.packageOf(root.resolve("Top.java").toAbsolutePath()));
        assertNull(mode.packageOf(temp.resolve("elsewhere/E.java").toAbsolutePath()));
        assertEquals(
                "src/main/java/com/acme/A.java",
                mode.modulePath(root.resolve("com/acme/A.java").toAbsolutePath()));
    }

    private LintAllMode mode(Properties properties) {
        properties.setProperty(LintAllMode.ENABLED, "true");
        MavenProject project = new MavenProject();
        project.setFile(temp.resolve("pom.xml").toFile());
        LintAllMode mode = LintAllMode.resolve(
                false, session(properties), project, temp.resolve("target").toFile(), false);
        assertNotNull(mode);
        return mode;
    }

    private static MavenSession session(Properties user) {
        MavenSession session = mock(MavenSession.class);
        when(session.getUserProperties()).thenReturn(user);
        when(session.getSystemProperties()).thenReturn(new Properties());
        return session;
    }

    private static List<String> keys(CompilerConfiguration configuration) {
        List<String> keys = new ArrayList<>();
        for (Map.Entry<String, String> entry : configuration.getCustomCompilerArgumentsEntries()) {
            keys.add(entry.getKey());
        }
        return keys;
    }

    private Path write(String name, String source) throws Exception {
        Path file = temp.resolve(name);
        Files.write(file, source.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    private List<String> errorCodes(Path a, String... options) throws Exception {
        return errorCodes(Collections.singletonList(a), options);
    }

    private List<String> errorCodes(Path a, Path b, String... options) throws Exception {
        return errorCodes(Arrays.asList(a, b), options);
    }

    private List<String> errorCodes(List<Path> sources, String... options) throws Exception {
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        List<String> arguments =
                new ArrayList<>(Arrays.asList("-d", temp.resolve("classes").toString()));
        Files.createDirectories(temp.resolve("classes"));
        arguments.addAll(Arrays.asList(options));
        List<File> files = new ArrayList<>();
        for (Path source : sources) {
            files.add(source.toFile());
        }
        try (StandardJavaFileManager fileManager = javac.getStandardFileManager(diagnostics, null, null)) {
            Boolean ok = javac.getTask(
                            null,
                            fileManager,
                            diagnostics,
                            arguments,
                            null,
                            fileManager.getJavaFileObjectsFromFiles(files))
                    .call();
            assertFalse(ok);
        }
        List<String> codes = new ArrayList<>();
        for (Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
            if (d.getKind() == Diagnostic.Kind.ERROR) {
                codes.add(d.getCode());
            }
        }
        return codes;
    }
}
