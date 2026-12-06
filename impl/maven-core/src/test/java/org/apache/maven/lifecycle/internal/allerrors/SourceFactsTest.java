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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Package declarations, source regions, pattern rule tables and javac key recovery. */
class SourceFactsTest {

    @Test
    void packageComesFromTheDeclarationNotTheComments() {
        assertEquals(
                "jdk.m3.collections",
                SourceFacts.packageName(
                        "/* package wrong.one; */\n// package wrong.two;\npackage jdk . m3\n.collections ;\n"));
        assertEquals(SourceFacts.DEFAULT_PACKAGE, SourceFacts.packageName("class A { String s = \"package x.y;\"; }"));
        assertEquals("a.b", SourceFacts.packageName("@Deprecated\npackage a.b;"));
    }

    @Test
    void regionIsClippedToTheFile(@TempDir Path dir) throws IOException {
        Path file = Files.writeString(
                dir.resolve("A.java"), "package p;\nclass A {\n  int x = (y & (y - 1)) == 0 ? 1 : 0;\n}\n");
        SourceFacts facts = new SourceFacts();
        assertEquals("p", facts.packageOf(file));
        assertEquals("  int x = (y & (y - 1)) == 0 ? 1 : 0;", facts.region(file, 3, 0));
        assertEquals("package p;\nclass A {", facts.region(file, 1, 1));
        assertNull(facts.region(file, 0, 0));
        assertNull(facts.packageOf(dir.resolve("missing.java")));
        assertNull(facts.packageOf(Files.writeString(dir.resolve("a.txt"), "package q;")));
    }

    @Test
    void ruleTableTagsRegionsAndRejectsBadRegexes(@TempDir Path dir) throws IOException {
        Path table = Files.writeString(
                dir.resolve("RULES.tsv"),
                "id\tcategory\tname\tpcre2\tcanonical_candidate\tcontract_caveat\n"
                        + "B01\tbit-mask\tIS_POW2_MANUAL\t\\(\\s*(\\w+)\\s*&\\s*\\(\\s*\\1\\s*-\\s*1\\s*\\)\\s*\\)\\s*==\\s*0"
                        + "\tInteger.bitCount(x)==1\tdiffers at x==0\n"
                        + "B99\tbad\tBROKEN\t(unclosed\tx\ty\n"
                        + "short\n");
        PatternRules rules = PatternRules.read(table);
        assertEquals(1, rules.rules().size());
        assertEquals(2, rules.rejected().size());
        assertEquals(List.of("B01"), rules.idsFor("  int x = (y & (y - 1)) == 0 ? 1 : 0;"));
        assertEquals(List.of(), rules.idsFor("int x = y & 1;"));
        assertEquals(List.of(), rules.idsFor(null));
    }

    @Test
    void javacKeysAreRecoveredFromMessageTemplates() {
        JavacKeyResolver resolver = new JavacKeyResolver(List.of(
                Map.entry("compiler.err.cant.resolve", "cannot find symbol\nsymbol: {0} {1}"),
                Map.entry("compiler.err.cant.resolve.location", "cannot find symbol\nsymbol:   {0} {1}\nlocation: {4}"),
                Map.entry(
                        "compiler.err.cant.resolve.location.args",
                        "cannot find symbol\nsymbol:   {0} {1}({3})\nlocation: {4}"),
                Map.entry("compiler.err.expected", "{0} expected"),
                Map.entry("compiler.err.proc.messager", "{0}"),
                Map.entry(
                        "compiler.warn.raw.class.use",
                        "found raw type: {0}\nmissing type arguments for generic class {1}"),
                Map.entry("compiler.err.cant.apply.symbol", "it''s {0}")));
        assertEquals(6, resolver.size(), "{0} alone carries no evidence");
        String location = "cannot find symbol\n  symbol:   variable undef1\n  location: class com.acme.web.Many";
        assertEquals(
                "compiler.err.cant.resolve.location",
                resolver.resolve("error", location).orElseThrow());
        assertEquals(
                "compiler.err.cant.resolve.location.args",
                resolver.resolve("error", "cannot find symbol\n  symbol:   method f(int)\n  location: class A")
                        .orElseThrow());
        assertEquals(
                "compiler.err.expected",
                resolver.resolve("error", "';' expected").orElseThrow());
        assertEquals(
                "compiler.warn.raw.class.use",
                resolver.resolve(
                                "warning",
                                "[rawtypes] found raw type: java.util.List\n  missing type arguments for generic class java.util.List<E>")
                        .orElseThrow());
        assertTrue(resolver.resolve("warning", location).isEmpty(), "severity selects the key family");
        assertTrue(resolver.resolve("error", "something javac never says").isEmpty());
        assertEquals(
                "compiler.err.cant.apply.symbol",
                resolver.resolve("error", "it's x").orElseThrow());
    }

    @Test
    void runningJdkTemplatesAreReadable() {
        JavacKeyResolver jdk = JavacKeyResolver.jdk();
        assertTrue(jdk.size() > 500, "templates read from jdk.compiler: " + jdk.size());
        assertEquals(
                "compiler.err.prob.found.req",
                jdk.resolve("error", "incompatible types: int cannot be converted to java.lang.String")
                        .orElseThrow());
        assertEquals(
                "compiler.err.missing.ret.stmt",
                jdk.resolve("error", "missing return statement").orElseThrow());
    }
}
