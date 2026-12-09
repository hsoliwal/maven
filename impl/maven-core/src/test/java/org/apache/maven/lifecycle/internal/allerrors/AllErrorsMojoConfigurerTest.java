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

import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import org.apache.maven.api.xml.XmlNode;
import org.apache.maven.execution.DefaultMavenExecutionRequest;
import org.apache.maven.execution.DefaultMavenExecutionResult;
import org.apache.maven.execution.MavenSession;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AllErrorsMojoConfigurerTest {
    private static final Set<String> COMPILER_PARAMETERS =
            Set.of("failOnError", "showWarnings", "compilerArgs", "fork", "compilerId");

    private static XmlNode finalized(XmlNode... extra) {
        List<XmlNode> children = new java.util.ArrayList<>(List.of(
                XmlNode.newInstance(
                        "failOnError", "${maven.compiler.failOnError}", Map.of("default-value", "true"), null, null),
                XmlNode.newInstance("fork", "${maven.compiler.fork}", Map.of("default-value", "false"), null, null)));
        children.addAll(List.of(extra));
        return XmlNode.newInstance("configuration", children);
    }

    private static List<String> args(XmlNode configuration) {
        return configuration.child("compilerArgs").children().stream()
                .map(XmlNode::value)
                .toList();
    }

    @Test
    void defersFailureAndLiftsJavacLimits() {
        XmlNode out = AllErrorsMojoConfigurer.rewrite(
                finalized(),
                new AllErrorsMojoConfigurer.Options(true, false, "FLOW", false, "simple"),
                COMPILER_PARAMETERS::contains);

        assertEquals("false", out.child("failOnError").value());
        assertEquals(
                List.of(
                        "-Xmaxerrs",
                        "2147483647",
                        "-Xmaxwarns",
                        "2147483647",
                        "-XDdev",
                        "-XDshould-stop.ifError=FLOW",
                        "-XDcompilePolicy=simple"),
                args(out));
        assertNull(out.child("showWarnings"), "showWarnings only changes with lint-all");
        assertEquals("${maven.compiler.fork}", out.child("fork").value(), "other parameters are untouched");
    }

    @Test
    void appendsAfterExistingCompilerArgsSoTheModeWins() {
        XmlNode existing = XmlNode.newInstance(
                "compilerArgs", List.of(XmlNode.newInstance("arg", "-Xmaxerrs"), XmlNode.newInstance("arg", "10")));
        XmlNode out = AllErrorsMojoConfigurer.rewrite(
                finalized(existing),
                new AllErrorsMojoConfigurer.Options(true, true, null, true, null),
                COMPILER_PARAMETERS::contains);

        List<String> args = args(out);
        assertEquals(List.of("-Xmaxerrs", "10"), args.subList(0, 2));
        assertEquals("-Xmaxerrs", args.get(2));
        assertTrue(args.contains("-Xlint:all") && args.contains("-Xdoclint:all"));
        assertFalse(args.stream().anyMatch(a -> a.startsWith("-XDshould-stop")), "policy none adds nothing");
        assertFalse(args.stream().anyMatch(a -> a.startsWith("-XDcompilePolicy")), "compile policy none adds nothing");
        assertEquals("true", out.child("showWarnings").value());
        assertEquals(
                1,
                out.children().stream()
                        .filter(c -> c.name().equals("compilerArgs"))
                        .count());
    }

    @Test
    void doclintStaysOutOfTheCompilationUnlessInline() {
        XmlNode pass = AllErrorsMojoConfigurer.rewrite(
                finalized(),
                new AllErrorsMojoConfigurer.Options(true, true, "FLOW", false, "simple"),
                COMPILER_PARAMETERS::contains);
        assertTrue(args(pass).contains("-Xlint:all"));
        assertFalse(args(pass).contains("-Xdoclint:all"), "a DocLint error would suppress every class file");
    }

    @Test
    void rewritingTwiceAddsTheArgumentsOnce() {
        AllErrorsMojoConfigurer.Options options =
                new AllErrorsMojoConfigurer.Options(true, true, "FLOW", false, "simple");
        XmlNode once = AllErrorsMojoConfigurer.rewrite(finalized(), options, COMPILER_PARAMETERS::contains);
        XmlNode twice = AllErrorsMojoConfigurer.rewrite(once, options, COMPILER_PARAMETERS::contains);
        assertEquals(args(once), args(twice));
    }

    @Test
    void lintAllWidensConfiguredLintersOnlyByDeclaredParameters() {
        XmlNode pmd = XmlNode.newInstance(
                "configuration",
                List.of(XmlNode.newInstance("minimumPriority", "2"), XmlNode.newInstance("skip", "false")));
        XmlNode out = AllErrorsMojoConfigurer.set(
                pmd,
                AllErrorsMojoConfigurer.LINTER_PARAMETERS.get("maven-pmd-plugin:pmd"),
                Set.of("minimumPriority", "skip")::contains);
        assertEquals("5", out.child("minimumPriority").value());
        assertNull(out.child("includeTests"), "not declared: not written");
        assertEquals("false", out.child("skip").value(), "skip is respected");
        XmlNode checkstyle = AllErrorsMojoConfigurer.set(
                XmlNode.newInstance("configuration"),
                AllErrorsMojoConfigurer.LINTER_PARAMETERS.get("maven-checkstyle-plugin:check"),
                name -> true);
        assertEquals("true", checkstyle.child("includeTestSourceDirectory").value());
    }

    @Test
    void otherCompilersGetNoJavacOptions() {
        XmlNode eclipse = AllErrorsMojoConfigurer.rewrite(
                finalized(),
                new AllErrorsMojoConfigurer.Options(false, true, "FLOW", false, "simple"),
                COMPILER_PARAMETERS::contains);
        assertNull(eclipse.child("compilerArgs"));
        assertEquals("false", eclipse.child("failOnError").value(), "failure is still deferred");
    }

    @Test
    void onlyDeclaredParametersAreWritten() {
        XmlNode out = AllErrorsMojoConfigurer.rewrite(
                XmlNode.newInstance("configuration"),
                new AllErrorsMojoConfigurer.Options(true, true, "FLOW", false, "simple"),
                name -> false);
        assertTrue(out.children().isEmpty());
    }

    @Test
    void resolvesPropertyExpressionsThenDefaultValue() {
        DefaultMavenExecutionRequest request = new DefaultMavenExecutionRequest();
        Properties user = new Properties();
        user.setProperty("maven.compiler.fork", "true");
        request.setUserProperties(user);
        MavenSession session = new MavenSession(null, null, request, new DefaultMavenExecutionResult());
        XmlNode fork =
                XmlNode.newInstance("fork", "${maven.compiler.fork}", Map.of("default-value", "false"), null, null);
        XmlNode id = XmlNode.newInstance(
                "compilerId", "${maven.compiler.compilerId}", Map.of("default-value", "javac"), null, null);

        assertEquals("true", AllErrorsMojoConfigurer.resolve(fork, session, null, "false"));
        assertEquals("javac", AllErrorsMojoConfigurer.resolve(id, session, null, "x"));
        Properties project = new Properties();
        project.setProperty("maven.compiler.compilerId", "eclipse");
        assertEquals("eclipse", AllErrorsMojoConfigurer.resolve(id, session, project, "x"));
        assertEquals("javac", AllErrorsMojoConfigurer.resolve(null, session, project, "javac"));
    }

    @Test
    void modeSwitchesComeFromProperties() {
        DefaultMavenExecutionRequest request = new DefaultMavenExecutionRequest();
        MavenSession off = new MavenSession(null, null, request, new DefaultMavenExecutionResult());
        assertFalse(AllErrorsMode.isEnabled(off));
        assertEquals("off", AllErrorsMode.doclint(off), "without lint-all DocLint is off");

        Properties user = new Properties();
        user.setProperty(AllErrorsMode.LINT, "true");
        user.setProperty(AllErrorsMode.SHOULD_STOP, "none");
        user.setProperty(AllErrorsMode.PACKAGES, " a.b.** , ,c.*");
        user.setProperty(AllErrorsMode.PATTERN_CONTEXT, "x");
        request.setUserProperties(user);
        MavenSession on = new MavenSession(null, null, request, new DefaultMavenExecutionResult());
        assertTrue(AllErrorsMode.isEnabled(on), "lint-all implies all-errors");
        assertTrue(AllErrorsMode.isLint(on));
        assertNull(AllErrorsMode.shouldStop(on));
        assertEquals(List.of("a.b.**", "c.*"), AllErrorsMode.list(on, AllErrorsMode.PACKAGES));
        assertEquals(2, AllErrorsMode.number(on, AllErrorsMode.PATTERN_CONTEXT, 2), "not a number: fallback");
        assertFalse(AllErrorsMode.isEnabled(null));
        assertEquals("pass", AllErrorsMode.doclint(on));
        assertFalse(AllErrorsMode.isFixPack(on));
        request.getUserProperties().setProperty(AllErrorsMode.FIX_PACK, "");
        request.getUserProperties().setProperty(AllErrorsMode.DOCLINT, "inline");
        assertTrue(AllErrorsMode.isFixPack(on));
        assertEquals("inline", AllErrorsMode.doclint(on));
        assertTrue(AllErrorsMode.isLintTests(on), "lint-all widens linters to test sources by default");
        request.getUserProperties().setProperty(AllErrorsMode.LINT_TESTS, "false");
        assertFalse(AllErrorsMode.isLintTests(on));
        assertEquals("simple", AllErrorsMode.compilePolicy(on), "no class file from a compilation with errors");
        request.getUserProperties().setProperty(AllErrorsMode.COMPILE_POLICY, " None ");
        assertNull(AllErrorsMode.compilePolicy(on));
        request.getUserProperties().setProperty(AllErrorsMode.COMPILE_POLICY, "ByTodo");
        assertEquals("bytodo", AllErrorsMode.compilePolicy(on));
    }
}
