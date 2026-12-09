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

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import org.apache.maven.execution.DefaultMavenExecutionRequest;
import org.apache.maven.execution.DefaultMavenExecutionResult;
import org.apache.maven.execution.MavenSession;
import org.eclipse.aether.RepositorySystemSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/** Round 5: a report names the build and switches that wrote it, so that a mixed comparison is detectable. */
class ReportIdentityTest {
    @TempDir
    Path temp;

    @Test
    void identityComesFromTheSessionAndHoldsNoPath() {
        DefaultMavenExecutionRequest request = new DefaultMavenExecutionRequest();
        Properties system = new Properties();
        system.setProperty("maven.home", temp.resolve("dist").resolve("maven-allerrors2-r5") + File.separator);
        request.setSystemProperties(system);
        Properties user = new Properties();
        user.setProperty(AllErrorsMode.LINT, "true");
        user.setProperty(AllErrorsMode.COMPILE_POLICY, "none");
        request.setUserProperties(user);
        MavenSession session =
                new MavenSession(mock(RepositorySystemSession.class), request, new DefaultMavenExecutionResult());

        Map<String, String> pairs =
                AllErrorsMode.identity(session, new CheckoutRoot(temp, false)).pairs();
        assertEquals(
                List.of(
                        "identity.commit",
                        "identity.dist",
                        "identity.allErrors",
                        "identity.lint",
                        "identity.compilePolicy",
                        "identity.shouldStop",
                        "identity.doclint",
                        "identity.checkoutRoot"),
                List.copyOf(pairs.keySet()));
        assertEquals("maven-allerrors2-r5", pairs.get("identity.dist"));
        assertEquals("true", pairs.get("identity.allErrors"), "lint-all implies all-errors");
        assertEquals("true", pairs.get("identity.lint"));
        assertEquals("none", pairs.get("identity.compilePolicy"), "javac's default");
        assertEquals("FLOW", pairs.get("identity.shouldStop"));
        assertEquals("pass", pairs.get("identity.doclint"));
        assertEquals(CheckoutRoot.TOKEN, pairs.get(ReportIdentity.CHECKOUT_ROOT));
        assertTrue(pairs.get(ReportIdentity.COMMIT).matches("[0-9a-f]{40}|NON_CANONICAL|unknown"), pairs.toString());
        assertFalse(pairs.toString().contains(temp.getFileName().toString()), "no path: " + pairs);
    }

    @Test
    void valuesNeverSplitTheSelectorLine() {
        assertEquals("a_b_c", ReportIdentity.token(" a;b c "));
        assertEquals(ReportIdentity.UNKNOWN, ReportIdentity.token(" "));
        assertEquals(ReportIdentity.UNKNOWN, ReportIdentity.distName(null));
        assertEquals(
                ReportIdentity.UNKNOWN, ReportIdentity.distName(temp.getRoot().toString()));
        Map<String, String> pairs =
                new ReportIdentity(null, "my dist;1", true, false, null, null, "off", "none").pairs();
        assertEquals(ReportIdentity.UNKNOWN, pairs.get(ReportIdentity.COMMIT));
        assertEquals("my_dist_1", pairs.get("identity.dist"));
        assertEquals("none", pairs.get("identity.compilePolicy"));
        assertEquals("none", pairs.get("identity.shouldStop"));
    }

    @Test
    void checkoutRootNormalisationIsDescribed() {
        assertEquals(CheckoutRoot.TOKEN, new CheckoutRoot(temp, false).describe());
        assertEquals(CheckoutRoot.TOKEN + ",ignoreCase", new CheckoutRoot(temp, true).describe());
        assertEquals("none", new CheckoutRoot(temp.getRoot(), true).describe(), "a file system root replaces nothing");
    }
}
