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

    private List<String> runEnabled(String... arguments) throws Exception {
        Verifier verifier = prepare();
        verifier.setEnvironmentVariable("MAVEN_OPTS", ENABLE);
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
