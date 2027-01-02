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
package org.apache.maven.it;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Checks phase selection and ordering using real plugin executions in a fresh Maven JVM. */
class MavenITM3LifecycleTest extends AbstractMavenIntegrationTestCase {
    private static final String ENABLE = "-Dmaven.m3.lifecycle.enabled=true";
    private static final String DESIGN = "-Dmaven.m3.design.enabled=true";
    private static final List<String> THROUGH_REFINE = List.of(
            "m3-requirements",
            "m3-use-cases",
            "m3-nouns",
            "m3-verbs",
            "m3-constraints",
            "m3-hld",
            "m3-domains",
            "m3-services",
            "m3-interfaces",
            "m3-lld",
            "m3-stack",
            "m3-algorithms",
            "m3-donors",
            "m3-compose",
            "before:m3-faq",
            "m3-faq",
            "after:m3-faq",
            "m3-contracts",
            "m3-edge-cases",
            "m3-qualify",
            "m3-refine");
    private static final String TRACE = "target/phases.log";
    private static final List<String> THROUGH_CHECKPOINT = List.of(
            "m3-admission",
            "m3-inventory",
            "m3-extract",
            "before:m3-atomize",
            "m3-atomize",
            "after:m3-atomize",
            "m3-patternize",
            "m3-resolve",
            "m3-nominate",
            "m3-materialize",
            "m3-diff",
            "m3-lint",
            "m3-compile",
            "m3-test",
            "m3-runtime",
            "m3-ratify",
            "m3-checkpoint");

    @TempDir
    Path project;

    @Test
    void rejectsM3PhaseByDefault() throws Exception {
        Verifier verifier = prepare();
        verifier.addCliArgument("m3-checkpoint");
        assertThrows(VerificationException.class, verifier::execute);
        verifier.verifyTextInLog("Unknown lifecycle phase \"m3-checkpoint\"");
        assertFalse(Files.exists(project.resolve(TRACE)));
    }

    @Test
    void verifyRemainsIndependentWhenEnabled() throws Exception {
        assertEquals(List.of("verify"), runEnabled("verify"));
    }

    @Test
    void stopsAtRequestedPhaseIncludingAfterHook() throws Exception {
        int next = THROUGH_CHECKPOINT.indexOf("m3-patternize");
        assertEquals(THROUGH_CHECKPOINT.subList(0, next), runEnabled("m3-atomize"));
    }

    @Test
    void checkpointDoesNotPublish() throws Exception {
        assertEquals(THROUGH_CHECKPOINT, runEnabled("m3-checkpoint"));
    }

    @Test
    void concurrentBuilderHonoursTheSameOrderAndBoundary() throws Exception {
        assertEquals(THROUGH_CHECKPOINT, runEnabled("-b", "concurrent", "-T2", "m3-checkpoint"));
    }

    @Test
    void executionOptInDoesNotEnableDesign() throws Exception {
        Verifier verifier = prepare();
        verifier.setEnvironmentVariable("MAVEN_OPTS", ENABLE);
        verifier.addCliArgument("m3-refine");
        assertThrows(VerificationException.class, verifier::execute);
        verifier.verifyTextInLog("Unknown lifecycle phase \"m3-refine\"");
        assertFalse(Files.exists(project.resolve(TRACE)));
    }

    @Test
    void bothOptInsLeaveVerifyAlone() throws Exception {
        assertEquals(List.of("verify"), runWith(DESIGN + " " + ENABLE, "verify"));
    }

    @Test
    void faqStopsBeforeContractsIncludingAfterHook() throws Exception {
        int next = THROUGH_REFINE.indexOf("m3-contracts");
        assertEquals(THROUGH_REFINE.subList(0, next), runWith(DESIGN, "m3-faq"));
    }

    @Test
    void refineRunsOnlyDesignEvenWhenBothAreEnabled() throws Exception {
        assertEquals(THROUGH_REFINE, runWith(DESIGN + " " + ENABLE, "m3-refine"));
    }

    @Test
    void concurrentBuilderHonoursDesignOrder() throws Exception {
        assertEquals(THROUGH_REFINE, runWith(DESIGN, "-b", "concurrent", "-T2", "m3-refine"));
    }

    private List<String> runEnabled(String... arguments) throws Exception {
        return runWith(ENABLE, arguments);
    }

    private List<String> runWith(String switches, String... arguments) throws Exception {
        Verifier verifier = prepare();
        verifier.setEnvironmentVariable("MAVEN_OPTS", switches);
        verifier.execute(arguments);
        verifier.verifyErrorFreeLog();
        return Files.readAllLines(project.resolve(TRACE));
    }

    private Verifier prepare() throws Exception {
        Files.copy(extractResources("m3-lifecycle").resolve("pom.xml"), project.resolve("pom.xml"));
        Verifier verifier = newVerifier(project);
        verifier.setForkJvm(true);
        return verifier;
    }
}
