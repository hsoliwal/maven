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
import java.util.Properties;

import org.apache.maven.execution.DefaultMavenExecutionRequest;
import org.apache.maven.execution.DefaultMavenExecutionResult;
import org.apache.maven.execution.MavenSession;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReportScopeTest {

    private static boolean pkg(String glob, String name) {
        return ReportScope.packageGlob(glob).matcher(name).matches();
    }

    private static boolean path(String glob, String file) {
        return ReportScope.pathGlob(glob).matcher(file).matches();
    }

    @Test
    void packageGlobsCountSegments() {
        assertTrue(pkg("jdk.m3.collections.**", "jdk.m3.collections"));
        assertTrue(pkg("jdk.m3.collections.**", "jdk.m3.collections.map.impl"));
        assertFalse(pkg("jdk.m3.collections.**", "jdk.m3.collectionsx"));
        assertTrue(pkg("com.synexia.algo.*", "com.synexia.algo.sort"));
        assertFalse(pkg("com.synexia.algo.*", "com.synexia.algo"));
        assertFalse(pkg("com.synexia.algo.*", "com.synexia.algo.sort.radix"));
        assertTrue(pkg("**.impl", "impl"));
        assertTrue(pkg("**.impl", "a.b.impl"));
        assertTrue(pkg("a.**.c", "a.c"));
        assertTrue(pkg("a.**.c", "a.x.y.c"));
        assertFalse(pkg("a.**.c", "a.x.cc"));
        assertTrue(pkg("**", "any.thing"));
        assertTrue(pkg("com.acme.ser*", "com.acme.service"));
        assertFalse(pkg("com.acme", "com.acme.service"));
    }

    @Test
    void pathGlobsAreAntStyle() {
        assertTrue(path("**/M3*.java", "M3List.java"));
        assertTrue(path("**/M3*.java", "mod/src/main/java/jdk/m3/M3List.java"));
        assertFalse(path("**/M3*.java", "mod/src/main/java/jdk/m3/XM3List.java"));
        assertTrue(path("src/main/**", "src/main/java/A.java"));
        assertFalse(path("src/*/A.java", "src/main/java/A.java"));
        assertTrue(path("src\\?ain/**", "src/main/x"));
    }

    @Test
    void selectorsCombineWithAndValuesWithOr() {
        ReportScope scope = new ReportScope(
                List.of("com.acme.web", "com.acme.core.**"),
                List.of("**/*.java"),
                List.of("**/Many.java"),
                List.of("compiler.err.*", "compiler.warn.unchecked*"),
                null);
        String web = "m4-web/src/main/java/com/acme/web/Web.java";
        assertTrue(scope.accepts("com.acme.web", web, "src/main/java/com/acme/web/Web.java", "compiler.err.expected"));
        assertFalse(
                scope.accepts("com.acme.web", "m4-web/src/main/java/com/acme/web/Many.java", null, "compiler.err.x"));
        assertFalse(scope.accepts("com.acme.service", web, null, "compiler.err.x"), "package");
        assertFalse(scope.accepts("com.acme.web", web, null, "compiler.warn.raw.class.use"), "key");
        assertTrue(scope.accepts("com.acme.core.impl", web, null, "compiler.warn.unchecked.call.mbr.of.raw.type"));
        assertFalse(scope.accepts(null, null, null, "compiler.err.x"), "no file: outside a package/path scope");
        assertFalse(scope.accepts("com.acme.web", web, null, null), "no key: outside a key scope");
        assertTrue(ReportScope.ALL.accepts(null, null, null, null));
        assertTrue(ReportScope.ALL.isAll());
        assertFalse(scope.isAll());
    }

    @Test
    void includesMayBeRelativeToTheModule() {
        ReportScope scope = new ReportScope(List.of(), List.of("src/main/java/**"), List.of(), List.of(), null);
        assertTrue(scope.accepts(null, "m4-web/src/main/java/A.java", "src/main/java/A.java", null));
        assertFalse(scope.accepts(null, "m4-web/src/test/java/A.java", "src/test/java/A.java", null));
    }

    @Test
    void readsSessionPropertiesAndDescribesThemInOrder() {
        DefaultMavenExecutionRequest request = new DefaultMavenExecutionRequest();
        Properties user = new Properties();
        user.setProperty(AllErrorsMode.PACKAGES, "jdk.m3.collections.**,com.synexia.algo.*");
        user.setProperty(AllErrorsMode.KEYS, "compiler.err.*");
        user.setProperty(AllErrorsMode.PATTERNS, "rules/RULES.tsv");
        request.setUserProperties(user);
        ReportScope scope = ReportScope.of(new MavenSession(null, null, request, new DefaultMavenExecutionResult()));
        assertEquals(List.of("jdk.m3.collections.**", "com.synexia.algo.*"), scope.packages());
        assertEquals(
                "{packages=jdk.m3.collections.**,com.synexia.algo.*, includes=, excludes=, keys=compiler.err.*,"
                        + " patterns=rules/RULES.tsv}",
                scope.describe().toString());
    }
}
