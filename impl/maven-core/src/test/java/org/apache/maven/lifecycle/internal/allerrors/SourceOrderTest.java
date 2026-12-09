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

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Round 4 regression (census depends on the checkout path): maven-compiler-plugin up to 3.12.x hands javac the
 * sources in hash order of their absolute paths, and javac's default policy writes class files only up to the first
 * class with an error, so tests and dependants of a broken module saw a different subset of its classes per
 * checkout path. These tests run the real javac with both source orders and with a checkout path longer than
 * Windows' 260-character limit.
 */
class SourceOrderTest {
    private static final int CLASSES = 10;

    @TempDir
    Path temp;

    /** What one javac run left behind: class files and diagnostics, both relative to the checkout root. */
    record Result(List<String> classFiles, List<String> diagnostics) {}

    private static AllErrorsMojoConfigurer.Options options(String compilePolicy) {
        return new AllErrorsMojoConfigurer.Options(true, false, "FLOW", false, compilePolicy);
    }

    /** Writes Api, K00..K09 and Broken (one javac error) under {@code root}; {@return the sources, Broken last} */
    private static List<Path> sources(Path root) throws IOException {
        Path dir = Files.createDirectories(root.resolve("src/main/java/com/acme/order"));
        List<Path> files = new ArrayList<>();
        files.add(write(dir.resolve("Api.java"), "package com.acme.order;\npublic interface Api { int value(); }\n"));
        for (int i = 0; i < CLASSES; i++) {
            String name = String.format(Locale.ROOT, "K%02d", i);
            files.add(write(
                    dir.resolve(name + ".java"),
                    "package com.acme.order;\npublic class " + name + " implements Api {\n"
                            + "    public int value() { return " + i + "; }\n}\n"));
        }
        files.add(write(
                dir.resolve("Broken.java"),
                "package com.acme.order;\nclass Broken {\n    int value() { return seededMissing; }\n}\n"));
        return files;
    }

    private static Path write(Path file, String text) throws IOException {
        return Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    /** Compiles the files in the given order with the given extra options. */
    private static Result compile(Path root, List<Path> files, List<String> extra) throws IOException {
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        Path out = Files.createDirectories(root.resolve("target/classes"));
        DiagnosticCollector<JavaFileObject> collector = new DiagnosticCollector<>();
        List<String> options = new ArrayList<>(List.of("-d", out.toString(), "-proc:none", "-XDrawDiagnostics"));
        options.addAll(extra);
        try (StandardJavaFileManager fileManager =
                javac.getStandardFileManager(null, Locale.ROOT, StandardCharsets.UTF_8)) {
            javac.getTask(
                            new StringWriter(),
                            fileManager,
                            collector,
                            options,
                            null,
                            fileManager.getJavaFileObjectsFromPaths(files))
                    .call();
        }
        List<String> diagnostics = collector.getDiagnostics().stream()
                .filter(d -> d.getKind() == Diagnostic.Kind.ERROR)
                .map(d -> relative(root, Path.of(d.getSource().toUri())) + ':' + d.getLineNumber() + ':' + d.getCode())
                .sorted()
                .toList();
        try (Stream<Path> classes = Files.walk(out)) {
            return new Result(
                    classes.filter(Files::isRegularFile)
                            .map(file -> relative(root, file))
                            .sorted()
                            .toList(),
                    diagnostics);
        }
    }

    private static String relative(Path root, Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    private static List<Path> brokenFirst(List<Path> files) {
        List<Path> reordered = new ArrayList<>(files.subList(files.size() - 1, files.size()));
        reordered.addAll(files.subList(0, files.size() - 1));
        return reordered;
    }

    @Test
    void javacDefaultPolicyWritesClassesUpToTheFirstErrorInSourceOrder() throws IOException {
        List<String> before = AllErrorsMojoConfigurer.javacArguments(options(null));
        Path last = Files.createDirectories(tempRoot("last"));
        Path first = Files.createDirectories(tempRoot("first"));

        Result brokenLast = compile(last, sources(last), before);
        Result brokenFirst = compile(first, brokenFirst(sources(first)), before);

        assertEquals(CLASSES + 1, brokenLast.classFiles().size(), "Api and every K class precede Broken");
        assertEquals(List.of(), brokenFirst.classFiles(), "Broken first: nothing is written");
        assertEquals(brokenLast.diagnostics(), brokenFirst.diagnostics(), "should-stop FLOW: same errors");
        assertNotEquals(brokenLast, brokenFirst, "the round-3 census depended on the source order");
    }

    @Test
    void allErrorsArgumentsWriteNoClassFromACompilationWithErrorsInAnyOrder() throws IOException {
        List<String> arguments = AllErrorsMojoConfigurer.javacArguments(options(AllErrorsMode.DEFAULT_COMPILE_POLICY));
        assertTrue(arguments.contains("-XDcompilePolicy=simple"), arguments.toString());
        Path last = Files.createDirectories(tempRoot("last"));
        Path first = Files.createDirectories(tempRoot("first"));

        Result brokenLast = compile(last, sources(last), arguments);
        Result brokenFirst = compile(first, brokenFirst(sources(first)), arguments);

        assertEquals(List.of(), brokenLast.classFiles());
        assertEquals(brokenLast, brokenFirst);
        assertEquals(
                List.of("src/main/java/com/acme/order/Broken.java:3:compiler.err.cant.resolve.location"),
                brokenLast.diagnostics());
    }

    @Test
    void checkoutPathLongerThanWindowsMaxPathGivesTheSameResult() throws IOException {
        List<String> arguments = AllErrorsMojoConfigurer.javacArguments(options(AllErrorsMode.DEFAULT_COMPILE_POLICY));
        Path shallow = Files.createDirectories(tempRoot("s"));
        Path deep = tempRoot("d");
        while (deep.toAbsolutePath().toString().length() < 240) {
            deep = deep.resolve("segment-of-a-deep-checkout-path");
        }
        Files.createDirectories(deep);

        Result atShallow = compile(shallow, sources(shallow), arguments);
        List<Path> deepSources = sources(deep);
        Result atDeep = compile(deep, deepSources, arguments);
        assertEquals(atShallow, atDeep, "same diagnostics, same (no) class files");

        Result clean = compile(deep, deepSources.subList(0, deepSources.size() - 1), arguments);
        assertEquals(CLASSES + 1, clean.classFiles().size(), "every class file is written past 260 characters");
        assertTrue(deep.resolve("target/classes/com/acme/order/K00.class")
                        .toAbsolutePath()
                        .toString()
                        .length()
                > 260);
    }

    private Path tempRoot(String name) {
        return temp.resolve(name);
    }
}
