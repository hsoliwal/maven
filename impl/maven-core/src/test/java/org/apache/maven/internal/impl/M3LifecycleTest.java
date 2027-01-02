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

import java.util.Collection;
import java.util.List;
import java.util.stream.Stream;

import org.apache.maven.api.Lifecycle;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import static org.apache.maven.internal.impl.Lifecycles.alias;
import static org.apache.maven.internal.impl.Lifecycles.phase;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
class M3LifecycleTest {
    private static final List<String> ORDER = List.of(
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

    private static final String DESIGN_SWITCH = "maven.m3.design.enabled";
    private static final List<String> DESIGN = List.of(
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
            "m3-refine");

    private String prior;
    private String priorDesign;

    @BeforeEach
    void clearSwitch() {
        prior = System.clearProperty(M3Lifecycle.ENABLED);
        priorDesign = System.clearProperty(DESIGN_SWITCH);
    }

    @AfterEach
    void restoreSwitch() {
        if (priorDesign == null) {
            System.clearProperty(DESIGN_SWITCH);
        } else {
            System.setProperty(DESIGN_SWITCH, priorDesign);
        }
        if (prior == null) {
            System.clearProperty(M3Lifecycle.ENABLED);
        } else {
            System.setProperty(M3Lifecycle.ENABLED, prior);
        }
    }

    @Test
    void registrationIsExplicitAndScopedToEachRegistry() {
        var original = new DefaultLifecycleRegistry();
        System.setProperty(M3Lifecycle.ENABLED, "yes");
        assertTrue(new DefaultLifecycleRegistry().lookup("m3").isEmpty());
        var enabled = enable();
        System.setProperty(M3Lifecycle.ENABLED, "false");
        assertTrue(new DefaultLifecycleRegistry().lookup("m3").isEmpty());
        assertTrue(original.lookup("m3").isEmpty());
        assertTrue(enabled.lookup("m3").isPresent());
        assertEquals(original.stream().count() + 1, enabled.stream().count());
        original.stream()
                .forEach(lifecycle -> assertEquals(
                        original.computePhases(lifecycle),
                        enabled.computePhases(enabled.lookup(lifecycle.id()).orElseThrow())));
    }

    @Test
    void sequentialBuilderGetsExactlyThreeBindingsPerPhase() {
        var registry = enable();
        Lifecycle lifecycle = registry.lookup("m3").orElseThrow();
        assertTrue(lifecycle.aliases().isEmpty());
        assertEquals(
                ORDER.stream()
                        .flatMap(name -> Stream.of("before:" + name, name, "after:" + name))
                        .toList(),
                registry.computePhases(lifecycle));
        assertThrows(UnsupportedOperationException.class, lifecycle.phases()::clear);
    }

    @Test
    void concurrentBuilderGetsOneOrderedChainWithoutImplicitGoals() {
        List<Lifecycle.Phase> phases =
                enable().lookup("m3").orElseThrow().allPhases().toList();
        assertEquals(ORDER, phases.stream().map(Lifecycle.Phase::name).toList());
        assertTrue(phases.get(0).links().isEmpty());
        for (int i = 0; i < phases.size(); i++) {
            Lifecycle.Phase current = phases.get(i);
            assertTrue(current.plugins().isEmpty());
            if (i > 0) {
                assertEquals(1, current.links().size());
                Lifecycle.Link edge = current.links().iterator().next();
                assertEquals(Lifecycle.Link.Kind.AFTER, edge.kind());
                assertEquals(Lifecycle.Pointer.Type.PROJECT, edge.pointer().type());
                assertEquals(ORDER.get(i - 1), edge.pointer().phase());
            }
        }
    }

    @Test
    void otherProvidersCannotSilentlyShadowTheEnabledLifecycle() {
        var duplicateId = new Other("m3", List.of(), List.of());
        var duplicateName = new Other("custom", List.of(phase("group", phase("m3-test"))), List.of());
        var duplicateAlias = new Other("custom", List.of(phase("mine")), List.of(alias("m3-lint", "mine")));
        assertTrue(new DefaultLifecycleRegistry(List.of(() -> List.of(duplicateName)))
                .lookup("custom")
                .isPresent());
        System.setProperty(M3Lifecycle.ENABLED, "true");
        for (Other other : List.of(duplicateId, duplicateName, duplicateAlias)) {
            assertThrows(
                    IllegalArgumentException.class, () -> new DefaultLifecycleRegistry(List.of(() -> List.of(other))));
        }
        Other independent = new Other("extra", List.of(phase("extra-step")), List.of());
        assertTrue(new DefaultLifecycleRegistry(List.of(() -> List.of(independent)))
                .lookup("extra")
                .isPresent());
    }

    @Test
    void designRegistrationIsIndependentAndScoped() {
        var baseline = new DefaultLifecycleRegistry();
        assertTrue(baseline.lookup("m3-design").isEmpty());
        System.setProperty(DESIGN_SWITCH, "yes");
        assertTrue(enable().lookup("m3-design").isEmpty());
        System.clearProperty(M3Lifecycle.ENABLED);
        System.setProperty(DESIGN_SWITCH, "true");
        var designOnly = new DefaultLifecycleRegistry();
        assertTrue(designOnly.lookup("m3").isEmpty());
        var both = enable();
        System.clearProperty(DESIGN_SWITCH);
        assertTrue(new DefaultLifecycleRegistry().lookup("m3-design").isEmpty());
        assertEquals(baseline.stream().count() + 2, both.stream().count());
        assertTrue(designOnly.lookup("m3-design").isPresent());
        assertTrue(both.lookup("m3-design").isPresent());
        assertEquals(ORDER, phaseNames(both.lookup("m3").orElseThrow()));
        baseline.stream()
                .forEach(lifecycle -> assertEquals(
                        baseline.computePhases(lifecycle),
                        both.computePhases(both.lookup(lifecycle.id()).orElseThrow())));
    }

    @Test
    void bothBuildersSeeTheSameDesignOrderWithoutImplicitGoals() {
        System.setProperty(DESIGN_SWITCH, "true");
        var registry = enable();
        Lifecycle design = registry.lookup("m3-design").orElseThrow();
        assertEquals(DESIGN, phaseNames(design));
        assertTrue(design.aliases().isEmpty());
        assertThrows(UnsupportedOperationException.class, design.phases()::clear);
        assertEquals(
                DESIGN.stream()
                        .flatMap(name -> Stream.of("before:" + name, name, "after:" + name))
                        .toList(),
                registry.computePhases(design));
        var phases = design.allPhases().toList();
        assertTrue(phases.get(0).links().isEmpty());
        assertTrue(phases.stream().allMatch(p -> p.plugins().isEmpty()));
        for (int i = 1; i < phases.size(); i++) {
            var links = phases.get(i).links();
            assertEquals(1, links.size());
            var link = links.iterator().next();
            assertEquals(Lifecycle.Link.Kind.AFTER, link.kind());
            assertEquals(Lifecycle.Pointer.Type.PROJECT, link.pointer().type());
            assertEquals(DESIGN.get(i - 1), link.pointer().phase());
        }
    }

    @Test
    void onlyEnabledDesignNamesAndHooksAreReserved() {
        var id = new Other("m3-design", List.of(), List.of());
        var nested = new Other("custom", List.of(phase("sub", phase("m3-faq"))), List.of());
        var hook = new Other("custom", List.of(phase("mine")), List.of(alias("before:m3-refine", "mine")));
        var v3 = new Other("custom", List.of(phase("mine")), List.of(alias("m3-donors", "mine")));
        for (Other other : List.of(id, nested, hook, v3)) {
            System.clearProperty(DESIGN_SWITCH);
            assertTrue(new DefaultLifecycleRegistry(List.of(() -> List.of(other)))
                    .lookup(other.id())
                    .isPresent());
            System.setProperty(DESIGN_SWITCH, "true");
            assertThrows(
                    IllegalArgumentException.class, () -> new DefaultLifecycleRegistry(List.of(() -> List.of(other))));
        }
    }

    @Test
    void executionAliasesCannotShadowQualifiedHookPositions() {
        System.setProperty(M3Lifecycle.ENABLED, "true");
        for (String prefix : List.of("before:", "after:", "at:")) {
            var other = new Other("custom", List.of(phase("mine")), List.of(alias(prefix + "m3-test", "mine")));
            assertThrows(
                    IllegalArgumentException.class, () -> new DefaultLifecycleRegistry(List.of(() -> List.of(other))));
        }
    }

    private static List<String> phaseNames(Lifecycle lifecycle) {
        return lifecycle.allPhases().map(Lifecycle.Phase::name).toList();
    }

    private DefaultLifecycleRegistry enable() {
        System.setProperty(M3Lifecycle.ENABLED, "true");
        return new DefaultLifecycleRegistry();
    }

    private record Other(String id, Collection<Lifecycle.Phase> phases, Collection<Lifecycle.Alias> aliases)
            implements Lifecycle {}
}
