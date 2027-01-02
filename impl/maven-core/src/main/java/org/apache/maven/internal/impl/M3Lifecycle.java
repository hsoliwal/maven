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
package org.apache.maven.internal.impl;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.apache.maven.api.Lifecycle;

import static org.apache.maven.internal.impl.Lifecycles.after;
import static org.apache.maven.internal.impl.Lifecycles.phase;

/**
 * Ordered, opt-in binding points for project-defined M3 goals. No default goals or aliases.
 * Use explicit edges as the concurrent builder follows dependencies rather than list order.
 */
enum M3Lifecycle implements Lifecycle {
    INSTANCE(
            "m3",
            List.of(
                    "m3-admission",
                    "m3-inventory",
                    "m3-extract",
                    "m3-atomize",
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
                    "m3-checkpoint",
                    "m3-publish")),
    DESIGN(
            "m3-design",
            List.of(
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
                    "m3-faq",
                    "m3-contracts",
                    "m3-edge-cases",
                    "m3-qualify",
                    "m3-refine"));

    static final String ENABLED = "maven.m3.lifecycle.enabled";
    static final String DESIGN_ENABLED = "maven.m3.design.enabled";

    private final String id;
    private final List<String> names;
    private final List<Phase> phases;

    M3Lifecycle(String id, List<String> names) {
        this.id = id;
        this.names = names;
        this.phases = orderedPhases(names);
    }

    /** Snapshot the independent JVM switches once per registry, including in embedded builds. */
    static List<M3Lifecycle> enabledLifecycles() {
        List<M3Lifecycle> enabled = new ArrayList<>(2);
        if (Boolean.getBoolean(ENABLED)) {
            enabled.add(INSTANCE);
        }
        if (Boolean.getBoolean(DESIGN_ENABLED)) {
            enabled.add(DESIGN);
        }
        return List.copyOf(enabled);
    }

    private static List<Phase> orderedPhases(List<String> names) {
        List<Phase> result = new ArrayList<>(names.size());
        result.add(phase(names.get(0)));
        for (int i = 1; i < names.size(); i++) {
            result.add(phase(names.get(i), after(names.get(i - 1))));
        }
        return List.copyOf(result);
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public Collection<Phase> phases() {
        return phases;
    }

    @Override
    public Collection<Alias> aliases() {
        return List.of();
    }

    // The sequential and concurrent builders resolve duplicates in different orders.
    void requireCompatible(Lifecycle other) {
        if (id.equals(other.id())) {
            throw new IllegalArgumentException("Lifecycle '" + id + "' is already registered");
        }
        other.allPhases().forEach(p -> checkName(p.name()));
        other.v3phases().stream().flatMap(Phase::allPhases).forEach(p -> checkName(p.name()));
        other.aliases().forEach(alias -> checkName(alias.v3Phase()));
    }

    private void checkName(String name) {
        if (names.contains(name) || conflictsWithHook(name)) {
            throw new IllegalArgumentException("Lifecycle phase '" + name + "' is already registered");
        }
    }

    private boolean conflictsWithHook(String name) {
        for (String prefix : List.of(BEFORE, AT, AFTER)) {
            if (name.startsWith(prefix) && names.contains(name.substring(prefix.length()))) {
                return true;
            }
        }
        return false;
    }
}
