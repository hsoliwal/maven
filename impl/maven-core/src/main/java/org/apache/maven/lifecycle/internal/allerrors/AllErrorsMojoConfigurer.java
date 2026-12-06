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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.maven.api.xml.XmlNode;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.descriptor.MojoDescriptor;
import org.apache.maven.project.MavenProject;

/**
 * Rewrites the effective configuration of {@code maven-compiler-plugin} {@code compile}/{@code testCompile} in
 * all-errors mode: compiler failure deferred ({@code failOnError=false}), javac error and warning limits lifted,
 * javac kept going after the first failing stage ({@code -XDshould-stop.ifError}) and, with lint-all, every lint. Only parameters the plugin declares are touched; added
 * {@code compilerArgs} come last so they win over earlier values of the same javac option.
 */
public final class AllErrorsMojoConfigurer {
    static final String COMPILER_PLUGIN = "org.apache.maven.plugins:maven-compiler-plugin";
    static final Set<String> COMPILER_GOALS = Set.of("compile", "testCompile");
    static final String UNLIMITED = Integer.toString(Integer.MAX_VALUE);
    private static final Pattern EXPRESSION = Pattern.compile("^\\$\\{([^}]+)}$");

    /**
     * Options of one rewrite.
     *
     * @param javac whether the compiler is javac ({@code compilerId} resolves to {@code javac})
     * @param lint whether lint-all is on
     * @param shouldStop javac {@code should-stop.ifError} policy, or {@code null}
     */
    record Options(boolean javac, boolean lint, String shouldStop) {}

    private AllErrorsMojoConfigurer() {}

    /** {@return whether the execution is a compiler goal this mode rewrites} */
    static boolean isCompiler(MojoExecution execution) {
        return COMPILER_PLUGIN.equals(execution.getGroupId() + ':' + execution.getArtifactId())
                && COMPILER_GOALS.contains(execution.getGoal());
    }

    /**
     * Rewrites the finalized configuration of a compiler execution when the mode is enabled; otherwise does nothing.
     *
     * @param session the session
     * @param project the project the execution belongs to, may be {@code null}
     * @param execution the execution with its finalized configuration
     */
    public static void configure(MavenSession session, MavenProject project, MojoExecution execution) {
        if (!AllErrorsMode.isEnabled(session)
                || execution == null
                || execution.getMojoDescriptor() == null
                || execution.getConfiguration() == null
                || !isCompiler(execution)) {
            return;
        }
        XmlNode configuration = execution.getConfiguration().getDom();
        Properties projectProperties = project != null ? project.getProperties() : null;
        String compilerId = resolve(configuration.child("compilerId"), session, projectProperties, "javac");
        Options options = new Options(
                "javac".equals(compilerId), AllErrorsMode.isLint(session), AllErrorsMode.shouldStop(session));
        MojoDescriptor descriptor = execution.getMojoDescriptor();
        Map<String, ?> declared = descriptor.getParameterMap();
        execution.setConfiguration(rewrite(configuration, options, declared::containsKey));
    }

    /**
     * Pure rewrite of a finalized mojo configuration.
     *
     * @param configuration the configuration element
     * @param options the rewrite options
     * @param declared whether the mojo declares a parameter
     * @return the rewritten configuration
     */
    static XmlNode rewrite(XmlNode configuration, Options options, Predicate<String> declared) {
        Map<String, XmlNode> replacements = new HashMap<>();
        if (declared.test("failOnError")) {
            replacements.put("failOnError", XmlNode.newInstance("failOnError", "false"));
        }
        if (options.lint() && declared.test("showWarnings")) {
            replacements.put("showWarnings", XmlNode.newInstance("showWarnings", "true"));
        }
        List<String> arguments = javacArguments(options);
        boolean addArguments = !arguments.isEmpty() && declared.test("compilerArgs");
        List<XmlNode> children = new ArrayList<>();
        boolean argumentsDone = false;
        for (XmlNode child : configuration.children()) {
            if (addArguments && child.name().equals("compilerArgs")) {
                children.add(appendArguments(child, arguments));
                argumentsDone = true;
            } else {
                children.add(replacements.getOrDefault(child.name(), child));
                replacements.remove(child.name());
            }
        }
        children.addAll(replacements.values());
        if (addArguments && !argumentsDone) {
            children.add(appendArguments(XmlNode.newInstance("compilerArgs"), arguments));
        }
        return XmlNode.newInstance(
                configuration.name(),
                configuration.value(),
                configuration.attributes(),
                children,
                configuration.inputLocation());
    }

    /** {@return the javac options this mode adds, in order} */
    static List<String> javacArguments(Options options) {
        List<String> arguments = new ArrayList<>();
        if (!options.javac()) {
            return arguments;
        }
        arguments.addAll(List.of("-Xmaxerrs", UNLIMITED, "-Xmaxwarns", UNLIMITED));
        if (options.shouldStop() != null) {
            arguments.add("-XDshould-stop.ifError=" + options.shouldStop());
        }
        if (options.lint()) {
            arguments.add("-Xlint:all");
            arguments.add("-Xdoclint:all");
        }
        return arguments;
    }

    private static XmlNode appendArguments(XmlNode compilerArgs, List<String> arguments) {
        List<XmlNode> children = new ArrayList<>(compilerArgs.children());
        arguments.forEach(argument -> children.add(XmlNode.newInstance("arg", argument)));
        return XmlNode.newInstance(
                compilerArgs.name(), null, compilerArgs.attributes(), children, compilerArgs.inputLocation());
    }

    /**
     * Resolves a parameter value that is a literal or a single {@code ${property}} expression: user, system and
     * project properties first, then the parameter's {@code default-value}, then the fallback.
     */
    static String resolve(XmlNode parameter, MavenSession session, Properties projectProperties, String fallback) {
        if (parameter == null) {
            return fallback;
        }
        String value = parameter.value();
        String defaultValue = parameter.attribute("default-value");
        if (value == null || value.isBlank()) {
            return defaultValue != null ? defaultValue.trim() : fallback;
        }
        Matcher expression = EXPRESSION.matcher(value.trim());
        if (!expression.matches()) {
            return value.trim();
        }
        String key = expression.group(1);
        String resolved = AllErrorsMode.property(session, key);
        if (resolved == null && projectProperties != null) {
            resolved = projectProperties.getProperty(key);
        }
        if (resolved == null) {
            resolved = defaultValue;
        }
        return resolved != null ? resolved.trim() : fallback;
    }
}
