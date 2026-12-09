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

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.apache.maven.artifact.Artifact;
import org.apache.maven.artifact.versioning.ComparableVersion;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.model.Dependency;
import org.apache.maven.model.Plugin;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.descriptor.PluginDescriptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The order in which maven-compiler-plugin 3.x hands sources to javac. Up to 3.12.1 it uses plexus-compiler 2.14.2
 * or older, which passes them in {@code HashSet} order of their absolute paths: the order follows the checkout
 * directory. javac 21 swallows an exception thrown after its first error (it reports nothing for the sources it had
 * not checked yet), so the reported subset of a module where javac crashes followed the checkout directory too.
 * plexus-compiler 2.15.0 (maven-compiler-plugin 3.13.0 and later) sorts the absolute paths: the same order in any
 * directory.
 *
 * <p>With {@value AllErrorsMode#SOURCE_ORDER} {@code =sorted} (the default) the realm of maven-compiler-plugin
 * {@value #OLDEST} up to {@value #FIRST_SORTED} (exclusive) gets plexus-compiler-api, -manager and -javac
 * {@value #SORTED_PLEXUS} as plugin dependencies (the set maven-compiler-plugin 3.13.0 ships), as if the POM declared
 * them; a plugin that declares any plexus-compiler dependency itself is left alone. If they cannot be resolved the
 * plugin keeps its own. Every compiler execution whose realm still has plexus-compiler-api below
 * {@value #SORTED_PLEXUS} gets one {@value #CODE} warning row: its counts can follow the checkout directory.
 */
public final class SourceOrder {
    /** The default: sources in sorted order. */
    static final String SORTED = "sorted";

    /** The plugin's own order. */
    static final String PLUGIN = "plugin";

    /** The code of the warning row of a compiler execution whose source order follows the checkout directory. */
    static final String CODE = "source.order";

    /** The first maven-compiler-plugin version that sorts its sources. */
    static final String FIRST_SORTED = "3.13.0";

    /** The oldest maven-compiler-plugin version that is given the sorting plexus-compiler (tested). */
    static final String OLDEST = "3.10.1";

    /** The plexus-compiler version that sorts the sources. */
    static final String SORTED_PLEXUS = "2.15.0";

    static final String PLEXUS_GROUP = "org.codehaus.plexus";
    static final String PLEXUS_API = "plexus-compiler-api";
    static final List<String> PLEXUS_ARTIFACTS =
            List.of(PLEXUS_API, "plexus-compiler-manager", "plexus-compiler-javac");

    private static final String COMPILER_GROUP = "org.apache.maven.plugins";
    private static final String COMPILER_ARTIFACT = "maven-compiler-plugin";
    private static final Logger LOGGER = LoggerFactory.getLogger(SourceOrder.class);

    private SourceOrder() {}

    /** {@return {@value #PLUGIN} if the property says so, else {@value #SORTED}} */
    static String of(MavenSession session) {
        String value = AllErrorsMode.property(session, AllErrorsMode.SOURCE_ORDER);
        return value != null && PLUGIN.equals(value.trim().toLowerCase(Locale.ROOT)) ? PLUGIN : SORTED;
    }

    /**
     * {@return the plugin whose realm the session builds: with the sorting plexus-compiler added when the mode is
     * enabled with sorted sources and the plugin is a maven-compiler-plugin 3.x that does not sort, else the plugin}
     *
     * @param session the session, may be {@code null}
     * @param plugin the plugin
     */
    public static Plugin realmPlugin(MavenSession session, Plugin plugin) {
        if (session == null || !AllErrorsMode.isEnabled(session) || !SORTED.equals(of(session)) || !sorts(plugin)) {
            return plugin;
        }
        Plugin sorted = plugin.clone();
        PLEXUS_ARTIFACTS.forEach(artifactId -> sorted.addDependency(dependency(artifactId)));
        return sorted;
    }

    /**
     * Logs that the sorting plexus-compiler could not be resolved for a plugin, which then keeps its own.
     *
     * @param plugin the plugin
     * @param failure why
     */
    public static void unresolved(Plugin plugin, Exception failure) {
        LOGGER.warn(
                "all-errors: plexus-compiler {} for {} cannot be resolved ({}); javac source order follows the"
                        + " checkout directory",
                SORTED_PLEXUS,
                plugin.getId(),
                failure.getMessage());
    }

    /** {@return whether the plugin is a maven-compiler-plugin this class gives the sorting plexus-compiler} */
    static boolean sorts(Plugin plugin) {
        return isCompiler(plugin.getGroupId(), plugin.getArtifactId())
                && plugin.getVersion() != null
                && atLeast(plugin.getVersion(), OLDEST)
                && !atLeast(plugin.getVersion(), FIRST_SORTED)
                && plugin.getDependencies().stream()
                        .noneMatch(d -> PLEXUS_GROUP.equals(d.getGroupId())
                                && d.getArtifactId() != null
                                && d.getArtifactId().startsWith("plexus-compiler"));
    }

    /**
     * {@return why the sources of a maven-compiler-plugin 3.x execution reach javac in an order that follows the
     * checkout directory, or empty if they do not}
     *
     * @param execution the compiler execution
     */
    static Optional<String> unsorted(MojoExecution execution) {
        PluginDescriptor descriptor = execution.getMojoDescriptor() != null
                ? execution.getMojoDescriptor().getPluginDescriptor()
                : null;
        if (descriptor == null
                || !isCompiler(execution.getGroupId(), execution.getArtifactId())
                || execution.getVersion() == null
                || atLeast(execution.getVersion(), "4.0.0-alpha-1")) {
            return Optional.empty();
        }
        return api(descriptor.getArtifacts())
                .filter(version -> !atLeast(version, SORTED_PLEXUS))
                .map(version -> "javac source order follows the checkout directory: maven-compiler-plugin "
                        + execution.getVersion() + " with " + PLEXUS_API + " " + version + " (sorted from "
                        + SORTED_PLEXUS + ", maven-compiler-plugin " + FIRST_SORTED + "); exact counts only within"
                        + " one checkout directory");
    }

    /** {@return the plexus-compiler-api version among a realm's artifacts} */
    static Optional<String> api(Collection<Artifact> artifacts) {
        return artifacts == null
                ? Optional.empty()
                : artifacts.stream()
                        .filter(a -> PLEXUS_GROUP.equals(a.getGroupId()) && PLEXUS_API.equals(a.getArtifactId()))
                        .map(Artifact::getVersion)
                        .findFirst();
    }

    static boolean atLeast(String version, String floor) {
        return new ComparableVersion(version).compareTo(new ComparableVersion(floor)) >= 0;
    }

    private static boolean isCompiler(String groupId, String artifactId) {
        return COMPILER_GROUP.equals(groupId) && COMPILER_ARTIFACT.equals(artifactId);
    }

    private static Dependency dependency(String artifactId) {
        Dependency dependency = new Dependency();
        dependency.setGroupId(PLEXUS_GROUP);
        dependency.setArtifactId(artifactId);
        dependency.setVersion(SORTED_PLEXUS);
        return dependency;
    }
}
