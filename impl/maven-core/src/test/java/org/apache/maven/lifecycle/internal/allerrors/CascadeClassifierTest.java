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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CascadeClassifierTest {
    private static final String CORE = "g:core:1";
    private static final String SERVICE = "g:service:1";

    private static void source(Path root, String relative) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "// test\n");
    }

    private static DiagnosticRecord error(String key, String phase, String tool, String code, String message) {
        return new DiagnosticRecord(
                key, key, phase, tool, "F.java", 1, 1, DiagnosticRecord.ERROR, code, message, false, null, null);
    }

    private CascadeClassifier classifier(Path core, Path service) {
        Map<String, Path> roots = Map.of(CORE, core, SERVICE, service);
        Map<String, String> artifactIds = Map.of(CORE, "core", SERVICE, "service");
        return new CascadeClassifier(key -> List.of(roots.get(key)), artifactIds::get);
    }

    @Test
    void upstreamSymbolsAreCascadeAndIndependentErrorsAreNot(@TempDir Path dir) throws IOException {
        Path core = dir.resolve("core");
        Path service = dir.resolve("service");
        source(core, "com/acme/core/CoreApi.java");
        source(core, "com/acme/core/CoreBroken.java");
        source(service, "com/acme/service/Svc.java");
        source(service, "com/acme/service/Helper.java");

        List<DiagnosticRecord> records = List.of(
                error(SERVICE, "compile", "javac", "compiler.err.doesnt.exist", "com.acme.core"),
                error(
                        SERVICE,
                        "compile",
                        "javac",
                        "compiler.err.cant.resolve.location",
                        "kindname.class, CoreApi, , , (compiler.misc.location: kindname.class, com.acme.service.Svc, null)"),
                error(
                        SERVICE,
                        "compile",
                        "javac",
                        "compiler.err.cant.resolve.location",
                        "kindname.variable, undefinedVar, , , (compiler.misc.location: kindname.class, com.acme.service.Helper, null)"),
                error(SERVICE, "compile", "javac", "compiler.err.missing.ret.stmt", ""),
                error(SERVICE, "-", "maven", "x.DependencyResolutionException", "Could not resolve g:core:jar:1"),
                error(
                        CORE,
                        "compile",
                        "javac",
                        "compiler.err.cant.resolve.location",
                        "kindname.class, Missing, , , x"));

        List<DiagnosticRecord> out = classifier(core, service)
                .classify(records, key -> key.equals(SERVICE) ? Set.of(CORE) : Set.of(), Set.of(CORE));

        assertTrue(out.get(0).cascade(), "missing upstream package");
        assertTrue(out.get(1).cascade(), "missing upstream type");
        assertFalse(
                out.get(2).cascade(), "own symbols only, though com.acme.service shares a prefix with com.acme.core");
        assertFalse(out.get(3).cascade(), "flow error without symbols");
        assertTrue(out.get(4).cascade(), "maven failure naming the failed upstream artifact");
        assertFalse(out.get(5).cascade(), "no failed upstream");
    }

    @Test
    void testSourcesCascadeFromOwnFailedMainSources(@TempDir Path dir) throws IOException {
        Path core = dir.resolve("core");
        source(core, "com/acme/core/CoreApi.java");
        List<DiagnosticRecord> out = classifier(core, dir.resolve("none"))
                .classify(
                        List.of(
                                error(
                                        CORE,
                                        "test-compile",
                                        "javac",
                                        "compiler.err.cant.resolve.location",
                                        "kindname.class, CoreApi, , , x"),
                                error(
                                        CORE,
                                        "compile",
                                        "javac",
                                        "compiler.err.cant.resolve.location",
                                        "kindname.class, CoreApi, , , x")),
                        key -> Set.of(),
                        Set.of(CORE));
        assertTrue(out.get(0).cascade());
        assertFalse(out.get(1).cascade(), "main sources are not their own upstream");
    }

    @Test
    void namesDeclaredByTheModuleItselfAreNotCounted(@TempDir Path dir) throws IOException {
        Path core = dir.resolve("core");
        Path service = dir.resolve("service");
        source(core, "com/acme/core/Util.java");
        source(service, "com/acme/service/Util.java");
        List<DiagnosticRecord> out = classifier(core, service)
                .classify(
                        List.of(error(SERVICE, "compile", "javac", "compiler.err.cant.apply.symbol", "Util")),
                        key -> key.equals(SERVICE) ? Set.of(CORE) : Set.of(),
                        Set.of());
        assertFalse(out.get(0).cascade());
        assertEquals(1, out.size());
    }

    @Test
    void lintRowsNamingUpstreamSymbolsAreNeverCascade(@TempDir Path dir) throws IOException {
        Path core = dir.resolve("core");
        Path service = dir.resolve("service");
        source(core, "com/acme/core/CoreApi.java");
        source(service, "com/acme/service/Svc.java");
        List<DiagnosticRecord> out = classifier(core, service)
                .classify(
                        List.of(
                                error(SERVICE, "validate", "pmd", "LawOfDemeter", "call on CoreApi"),
                                error(SERVICE, "compile", "javac", "compiler.err.cant.resolve", "CoreApi")),
                        key -> key.equals(SERVICE) ? Set.of(CORE) : Set.of(),
                        Set.of());
        assertFalse(out.get(0).cascade(), "a PMD row is a lint finding, not a consequence of the broken upstream");
        assertTrue(out.get(1).cascade());
    }
}
