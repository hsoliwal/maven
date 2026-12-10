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

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Properties;

import org.apache.maven.api.cli.ParserRequest;
import org.apache.maven.api.cli.mvn.MavenOptions;
import org.apache.maven.api.services.MessageBuilderFactory;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class LintAllOptionsTest {

    @Test
    void lintAllIsAFlagThatDoesNotConsumeTheNextGoal() throws Exception {
        MavenOptions options = CommonsCliMavenOptions.parse("cli", new String[] {"--lint-all", "verify"});
        assertEquals(Optional.of(Boolean.TRUE), options.lintAll());
        assertEquals(Optional.of(List.of("verify")), options.goals());
    }

    @Test
    void absentLintAllIsEmpty() throws Exception {
        MavenOptions options = CommonsCliMavenOptions.parse("cli", new String[] {"-fn", "verify"});
        assertEquals(Optional.empty(), options.lintAll());
        assertEquals(Optional.of(Boolean.TRUE), options.failNever());
    }

    @Test
    void lintAllMergesAcrossLayersAndSurvivesInterpolation() throws Exception {
        MavenOptions cli = CommonsCliMavenOptions.parse("cli", new String[] {"verify"});
        MavenOptions config = CommonsCliMavenOptions.parse(".mvn/maven.config", new String[] {"--lint-all"});
        MavenOptions layered = LayeredMavenOptions.layerMavenOptions(List.of(cli, config));
        assertEquals(Optional.of(Boolean.TRUE), layered.lintAll());
        assertEquals(Optional.of(Boolean.TRUE), ((MavenOptions) layered.interpolate(s -> null)).lintAll());
        assertEquals(
                Optional.empty(),
                LayeredMavenOptions.layerMavenOptions(List.of(cli, cli)).lintAll());
    }

    @Test
    void defaultInterfaceMethodKeepsOtherImplementationsCompatible() throws Exception {
        MavenOptions cli = CommonsCliMavenOptions.parse("cli", new String[] {"--lint-all"});
        MavenOptions legacy = (MavenOptions) Proxy.newProxyInstance(
                MavenOptions.class.getClassLoader(), new Class<?>[] {MavenOptions.class}, (proxy, method, args) -> {
                    if (method.isDefault()) {
                        return InvocationHandler.invokeDefault(proxy, method, args);
                    }
                    return method.invoke(cli, args);
                });
        assertEquals(Optional.empty(), legacy.lintAll(), "an implementation without lintAll() reports it unset");
    }

    @Test
    void helpDocumentsTheOptionAndEveryLenientDefault() throws Exception {
        // the description is generated from LintAll, so the documented defaults cannot drift from the table
        String description = new CommonsCliMavenOptions.CLIManager()
                .getOptions()
                .getOption(CommonsCliMavenOptions.CLIManager.LINT_ALL)
                .getDescription();
        LintAll.LENIENT_DEFAULTS.forEach(
                (key, value) -> assertTrue(description.contains(key + "=" + value), key + " in " + description));
        assertTrue(description.contains(LintAll.PACKAGES), description);

        // and the rendered help lists the option (its width depends on the terminal, so only the name is checked)
        MavenOptions options = CommonsCliMavenOptions.parse("cli", new String[] {});
        List<String> lines = new ArrayList<>();
        options.displayHelp(
                ParserRequest.mvn(List.of(), mock(MessageBuilderFactory.class)).build(), lines::add);
        String help = String.join(" ", lines);
        assertTrue(help.contains("--lint-all"), help);
    }

    @Test
    void lenientDefaultsNeverOverrideTheUser() {
        Properties user = new Properties();
        user.setProperty("maven.test.failure.ignore", "false");
        Properties system = new Properties();
        system.setProperty("checkstyle.failOnViolation", "true");

        List<String> applied = LintAll.apply(user, system);

        assertEquals("true", user.getProperty(LintAll.ENABLED));
        assertEquals("false", user.getProperty("maven.test.failure.ignore"), "user value wins");
        assertEquals(null, user.getProperty("checkstyle.failOnViolation"), "system value wins");
        assertEquals("false", user.getProperty("pmd.failOnViolation"));
        assertEquals("true", user.getProperty("rat.ignoreErrors"));
        assertEquals(LintAll.LENIENT_DEFAULTS.size() - 2, applied.size());
        assertTrue(!applied.contains("maven.test.failure.ignore") && !applied.contains("checkstyle.failOnViolation"));
    }

    @Test
    void diagnosticModeRejectsDirectAndPluginQualifiedPublicationGoals() {
        for (String goal : List.of(
                "install",
                "deploy",
                "site-deploy",
                "install:install",
                "install:install-file",
                "deploy:deploy",
                "deploy:deploy-file",
                "site:deploy",
                "org.apache.maven.plugins:maven-deploy-plugin:3.2.0:deploy@default-deploy",
                "org.apache.maven.plugins:maven-install-plugin:3.2.0:install-file",
                "release:prepare",
                "release:perform",
                "org.apache.maven.plugins:maven-release-plugin:3.3.0:perform",
                "nexus-staging:deploy")) {
            IllegalArgumentException error = assertThrows(
                    IllegalArgumentException.class, () -> LintAll.rejectPublicationGoals(List.of(goal)), goal);
            assertTrue(error.getMessage().contains(goal), goal);
        }
    }

    @Test
    void diagnosticModeStillAllowsLocalAnalysisAndBuildGoals() {
        assertDoesNotThrow(() -> LintAll.rejectPublicationGoals(List.of(
                "clean",
                "compile",
                "test",
                "verify",
                "dependency:tree",
                "org.apache.maven.plugins:maven-compiler-plugin:3.16.0:compile",
                "release:help",
                "versions:set",
                "m3:lint-all")));
    }

    @Test
    void activeFiltersAreEchoedInOrder() {
        Properties user = new Properties();
        user.setProperty(LintAll.CODES, "compiler.err.*");
        Properties system = new Properties();
        system.setProperty(LintAll.PACKAGES, " com.acme.** ");
        user.setProperty(LintAll.INCLUDES, " ");
        assertEquals(
                List.of("maven.lintAll.packages=com.acme.**", "maven.lintAll.codes=compiler.err.*"),
                LintAll.activeFilters(user, system));
        assertEquals(List.of(), LintAll.activeFilters(new Properties(), new Properties()));
    }
}
