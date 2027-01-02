/*
 * SPDX-FileCopyrightText: 2026 Contributors to the Synexia Project
 * SPDX-License-Identifier: Apache-2.0
 */
package io.synexia.maven.polyglot;

import java.util.List;
import java.util.Set;

/** Phase allowlists for manifest targets and generated Maven profiles. */
public final class PolyglotPhases {
    private static final List<String> LEGACY_EXTENSION = List.of("validate", "compile", "test", "package", "verify");
    private static final List<String> LEGACY_MAVENIZER = List.of("validate", "compile", "test", "package");
    private static final List<String> EXPANDED = List.of("validate", "initialize", "generate-sources", "generate-resources",
            "compile", "process-classes", "test", "package", "verify");

    private PolyglotPhases() { }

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
