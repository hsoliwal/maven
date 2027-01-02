/*
 * SPDX-FileCopyrightText: 2026 Contributors to the Synexia Project
 * SPDX-License-Identifier: Apache-2.0
 */
package io.synexia.maven.polyglot;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/** Phase allowlists for manifest targets and generated Maven profiles. */
public final class PolyglotPhases {
    private static final List<String> LEGACY_EXTENSION = List.of("validate", "compile", "test", "package", "verify");
    private static final List<String> LEGACY_MAVENIZER = List.of("validate", "compile", "test", "package");
    private static final List<String> EXPANDED = List.of("validate", "initialize", "generate-sources", "generate-resources",
            "compile", "process-classes", "test", "package", "verify");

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

    private PolyglotPhases() { }

    /** Add explicit M3 design targets without changing the native phase policy. */
    public static List<String> withDesign(List<String> nativePhases, boolean design) {
        return design ? Stream.concat(nativePhases.stream(), DESIGN.stream()).toList() : nativePhases;
    }

    /** Preserve the existing extension behavior unless the additional opt-in is set. */
    public static List<String> extension(boolean expanded) {
        return expanded ? EXPANDED : LEGACY_EXTENSION;
    }

    /** Preserve existing generated bindings and permit new phase-named steps when explicitly selected. */
    public static List<String> mavenizer(boolean expanded) {
        return expanded ? EXPANDED : LEGACY_MAVENIZER;
    }

    /** Select only actually declared targets, in native Maven phase order. */
    public static List<String> selected(Set<String> names, List<String> allowed) {
        return allowed.stream().filter(names::contains).toList();
    }
}
