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
    INSTANCE;

    static final String ENABLED = "maven.m3.lifecycle.enabled";

    private static final List<String> NAMES = List.of(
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
            "m3-publish");
    private static final List<Phase> PHASES = orderedPhases();

    private static List<Phase> orderedPhases() {
        List<Phase> result = new ArrayList<>(NAMES.size());
        result.add(phase(NAMES.get(0)));
        for (int i = 1; i < NAMES.size(); i++) {
            result.add(phase(NAMES.get(i), after(NAMES.get(i - 1))));
        }
        return List.copyOf(result);
    }

    @Override
    public String id() {
        return "m3";
    }

    @Override
    public Collection<Phase> phases() {
        return PHASES;
    }

    @Override
    public Collection<Alias> aliases() {
        return List.of();
    }

    // The sequential and concurrent builders resolve duplicates in different orders.
    static void checkCompatibility(Lifecycle other) {
        if (INSTANCE.id().equals(other.id())) {
            throw new IllegalArgumentException("Lifecycle 'm3' is already registered");
        }
        other.allPhases().forEach(p -> checkName(p.name()));
        other.v3phases().stream().flatMap(Phase::allPhases).forEach(p -> checkName(p.name()));
        other.aliases().forEach(alias -> checkName(alias.v3Phase()));
    }

    private static void checkName(String name) {
        if (NAMES.contains(name)) {
            throw new IllegalArgumentException("Lifecycle phase '" + name + "' is already registered");
        }
    }
}
