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
import java.util.Optional;
import java.util.Properties;

import org.apache.maven.artifact.Artifact;
import org.apache.maven.artifact.DefaultArtifact;
import org.apache.maven.artifact.handler.DefaultArtifactHandler;
import org.apache.maven.execution.DefaultMavenExecutionRequest;
import org.apache.maven.execution.DefaultMavenExecutionResult;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.model.Dependency;
import org.apache.maven.model.Plugin;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.descriptor.MojoDescriptor;
import org.apache.maven.plugin.descriptor.PluginDescriptor;
import org.eclipse.aether.RepositorySystemSession;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * Round 7: the realm of maven-compiler-plugin up to 3.12.1 gets the plexus-compiler that passes sources to javac
 * sorted ({@link SourceOrder}); a compiler execution that still passes them in hash order is named.
 */
class SourceOrderRealmTest {
    private static final String COMPILER = "maven-compiler-plugin";
    private static final String PLUGINS = "org.apache.maven.plugins";

    private static MavenSession session(String... properties) {
        DefaultMavenExecutionRequest request = new DefaultMavenExecutionRequest();
        Properties user = new Properties();
        for (int i = 0; i < properties.length; i += 2) {
            user.setProperty(properties[i], properties[i + 1]);
        }
        request.setUserProperties(user);
        return new MavenSession(mock(RepositorySystemSession.class), request, new DefaultMavenExecutionResult());
    }

    private static Plugin plugin(String artifactId, String version) {
        Plugin plugin = new Plugin();
        plugin.setGroupId(PLUGINS);
        plugin.setArtifactId(artifactId);
        plugin.setVersion(version);
        return plugin;
    }

    private static MojoExecution execution(String version, String api) {
        PluginDescriptor plugin = new PluginDescriptor();
        plugin.setGroupId(PLUGINS);
        plugin.setArtifactId(COMPILER);
        plugin.setVersion(version);
        List<Artifact> artifacts = api == null
                ? List.of()
                : List.of(new DefaultArtifact(
                        SourceOrder.PLEXUS_GROUP,
                        SourceOrder.PLEXUS_API,
                        api,
                        "runtime",
                        "jar",
                        null,
                        new DefaultArtifactHandler("jar")));
        plugin.setArtifacts(artifacts);
        MojoDescriptor mojo = new MojoDescriptor();
        mojo.setGoal("compile");
        mojo.setPluginDescriptor(plugin);
        return new MojoExecution(mojo);
    }

    @Test
    void compilerPluginsBefore313GetTheSortingPlexusCompiler() {
        MavenSession session = session(AllErrorsMode.ENABLED, "true");
        for (String version : List.of("3.10.1", "3.11.0", "3.12.1")) {
            Plugin plugin = plugin(COMPILER, version);
            Plugin realm = SourceOrder.realmPlugin(session, plugin);
            assertEquals(
                    List.of(
                            "org.codehaus.plexus:plexus-compiler-api:2.15.0",
                            "org.codehaus.plexus:plexus-compiler-manager:2.15.0",
                            "org.codehaus.plexus:plexus-compiler-javac:2.15.0"),
                    realm.getDependencies().stream()
                            .map(d -> d.getGroupId() + ':' + d.getArtifactId() + ':' + d.getVersion())
                            .toList(),
                    version);
            assertTrue(plugin.getDependencies().isEmpty(), "the declared plugin stays as it is");
            assertEquals(plugin.getId(), realm.getId());
        }
    }

    @Test
    void everythingElseKeepsItsRealm() {
        MavenSession on = session(AllErrorsMode.ENABLED, "true");
        for (Plugin plugin : List.of(
                plugin(COMPILER, "3.13.0"),
                plugin(COMPILER, "3.16.0"),
                plugin(COMPILER, "4.0.0-beta-5"),
                plugin(COMPILER, "3.8.1"),
                plugin("maven-surefire-plugin", "3.2.5"))) {
            assertSame(plugin, SourceOrder.realmPlugin(on, plugin), plugin.getId());
        }
        Plugin own = plugin(COMPILER, "3.12.1");
        Dependency eclipse = new Dependency();
        eclipse.setGroupId(SourceOrder.PLEXUS_GROUP);
        eclipse.setArtifactId("plexus-compiler-eclipse");
        eclipse.setVersion("2.14.2");
        own.addDependency(eclipse);
        assertSame(own, SourceOrder.realmPlugin(on, own), "a plexus-compiler the POM declares stays");
        Plugin old = plugin(COMPILER, "3.12.1");
        assertSame(old, SourceOrder.realmPlugin(session(), old), "without all-errors the build is unchanged");
        assertSame(
                old,
                SourceOrder.realmPlugin(
                        session(AllErrorsMode.ENABLED, "true", AllErrorsMode.SOURCE_ORDER, "plugin"), old),
                "sourceOrder=plugin keeps the plugin's own order");
        assertSame(old, SourceOrder.realmPlugin(null, old));
        assertEquals(SourceOrder.SORTED, SourceOrder.of(on));
        assertEquals(SourceOrder.PLUGIN, SourceOrder.of(session(AllErrorsMode.SOURCE_ORDER, " Plugin ")));
    }

    @Test
    void anExecutionWithAnUnsortingPlexusCompilerIsNamed() {
        Optional<String> unsorted = SourceOrder.unsorted(execution("3.12.1", "2.14.2"));
        assertTrue(unsorted.isPresent());
        assertEquals(
                "javac source order follows the checkout directory: maven-compiler-plugin 3.12.1 with"
                        + " plexus-compiler-api 2.14.2 (sorted from 2.15.0, maven-compiler-plugin 3.13.0); exact"
                        + " counts only within one checkout directory",
                unsorted.get());
        assertEquals(Optional.empty(), SourceOrder.unsorted(execution("3.12.1", "2.15.0")), "the override took");
        assertEquals(Optional.empty(), SourceOrder.unsorted(execution("3.16.0", "2.17.0")));
        assertEquals(Optional.empty(), SourceOrder.unsorted(execution("4.0.0-beta-5", null)), "no plexus-compiler");
        assertTrue(SourceOrder.unsorted(execution("3.8.1", "2.8.8")).isPresent(), "too old for the override");
    }
}
