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
import java.util.Properties;

import org.apache.maven.api.MonotonicClock;
import org.apache.maven.execution.DefaultMavenExecutionRequest;
import org.apache.maven.execution.DefaultMavenExecutionResult;
import org.apache.maven.execution.MavenExecutionRequest;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.execution.ProjectDependencyGraph;
import org.apache.maven.lifecycle.internal.ExecutionEventCatapult;
import org.apache.maven.lifecycle.internal.LifecycleDebugLogger;
import org.apache.maven.lifecycle.internal.ReactorBuildStatus;
import org.apache.maven.lifecycle.internal.ReactorContext;
import org.apache.maven.lifecycle.internal.builder.BuilderCommon;
import org.apache.maven.lifecycle.internal.stub.LifecycleExecutionPlanCalculatorStub;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.project.MavenProject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Reactor failure handling: all-errors mode records a failure but keeps downstream modules buildable. */
class AllErrorsReactorTest {

    private static MavenProject project(String artifactId) {
        MavenProject project = new MavenProject();
        project.setGroupId("g");
        project.setArtifactId(artifactId);
        project.setVersion("1");
        return project;
    }

    private static ReactorBuildStatus fail(
            boolean allErrors, String behaviour, MavenProject upstream, MavenProject downstream) {
        MavenExecutionRequest request = new DefaultMavenExecutionRequest();
        request.setReactorFailureBehavior(behaviour);
        Properties user = new Properties();
        if (allErrors) {
            user.setProperty(AllErrorsMode.ENABLED, "true");
        }
        request.setUserProperties(user);
        DefaultMavenExecutionResult result = new DefaultMavenExecutionResult();
        MavenSession session = new MavenSession(null, null, request, result);
        ProjectDependencyGraph graph = mock(ProjectDependencyGraph.class);
        when(graph.getDownstreamProjects(upstream, true)).thenReturn(List.of(downstream));
        ReactorBuildStatus status = new ReactorBuildStatus(graph);
        ReactorContext context = new ReactorContext(result, AllErrorsReactorTest.class.getClassLoader(), status);
        BuilderCommon common = new BuilderCommon(
                new LifecycleDebugLogger(),
                new LifecycleExecutionPlanCalculatorStub(),
                mock(ExecutionEventCatapult.class));
        common.handleBuildError(
                context, session, session, upstream, new MojoExecutionException("broken"), MonotonicClock.now());
        assertEquals(1, result.getExceptions().size(), "the failure is always recorded");
        return status;
    }

    @Test
    void failAtEndSkipsDownstreamButAllErrorsDoesNot() {
        MavenProject core = project("core");
        MavenProject service = project("service");

        ReactorBuildStatus stock = fail(false, MavenExecutionRequest.REACTOR_FAIL_AT_END, core, service);
        assertTrue(stock.isBlackListed(service));

        ReactorBuildStatus allErrors = fail(true, MavenExecutionRequest.REACTOR_FAIL_AT_END, core, service);
        assertFalse(allErrors.isBlackListed(service));
        assertFalse(allErrors.isHalted());
    }

    @Test
    void propertyAloneOverridesFailFastForSoftFailures() {
        MavenProject core = project("core");
        MavenProject service = project("service");
        assertTrue(fail(false, MavenExecutionRequest.REACTOR_FAIL_FAST, core, service)
                .isHalted());
        assertFalse(fail(true, MavenExecutionRequest.REACTOR_FAIL_FAST, core, service)
                .isHalted());
    }

    @Test
    void moduleFailureMessageCarriesTheCauseChain() {
        Exception failure = new Exception(
                "Could not resolve dependencies for project g:flldcim:jar:1",
                new Exception("The following artifacts could not be resolved: g:common:jar:1" + System.lineSeparator()
                        + "more detail"));
        assertEquals(
                "Could not resolve dependencies for project g:flldcim:jar:1 | caused by: "
                        + "The following artifacts could not be resolved: g:common:jar:1",
                AllErrorsCollector.causeChain(failure));
        assertEquals(null, AllErrorsCollector.causeChain(new Exception()));
    }
}
