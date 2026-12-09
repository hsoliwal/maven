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

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Compiler crashes: detection, message, the standard error tee, and crash reports that are not diagnostics. */
class CompilerCrashTest {
    /** What javac 21 prints when a {@code Plugin} service names a class that cannot be loaded. */
    static final String JAVAC_CRASH = "An exception has occurred in the compiler (21.0.12.1). Please file a bug against"
            + " the Java compiler via the Java bug reporting page (https://bugreport.java.com) after checking the Bug"
            + " Database (https://bugs.java.com) for duplicates. Include your program, the following diagnostic, and"
            + " the parameters passed to the Java compiler in your report. Thank you.\n"
            + "java.util.ServiceConfigurationError: com.sun.source.util.Plugin: Provider com.acme.MissingPlugin not"
            + " found\n"
            + "\tat java.base/java.util.ServiceLoader.fail(ServiceLoader.java:593)\n"
            + "\tat jdk.compiler/com.sun.tools.javac.api.BasicJavacTask.initPlugins(BasicJavacTask.java:221)\n"
            + "\tat jdk.compiler/com.sun.tools.javac.api.JavacTaskImpl.call(JavacTaskImpl.java:94)\n";

    private static final String PROVIDER =
            "java.util.ServiceConfigurationError: com.sun.source.util.Plugin: Provider com.acme.MissingPlugin not found";

    @Test
    void crashNeedsACrashReportOrNoErrorDiagnosticAndASignal() {
        CompilerCrash.Run clean = new CompilerCrash.Run();
        assertFalse(CompilerCrash.crashed(clean, "", null), "a clean compile is no crash");
        assertTrue(CompilerCrash.crashed(clean, JAVAC_CRASH, null), "javac's crash report alone is a crash");
        assertTrue(CompilerCrash.crashed(clean, "", new IllegalStateException("boom")), "a failure alone is a crash");

        CompilerCrash.Run unknown = new CompilerCrash.Run();
        unknown.text("An unknown compilation problem occurred");
        assertTrue(CompilerCrash.crashed(unknown, "", null), "an error that is not a diagnostic is a crash");

        CompilerCrash.Run diagnosed = new CompilerCrash.Run();
        diagnosed.error();
        diagnosed.text("COMPILATION ERROR: Cannot compile g:a:jar:1 main classes.");
        assertFalse(
                CompilerCrash.crashed(diagnosed, "", new IllegalStateException("x")),
                "with an error diagnostic and no crash report the module fails on its diagnostics");
        assertTrue(
                CompilerCrash.crashed(diagnosed, JAVAC_CRASH, null),
                "a crash report after errors: javac stopped early, its later sources report nothing");

        CompilerCrash.Run forked = new CompilerCrash.Run();
        forked.error();
        forked.text(JAVAC_CRASH);
        assertTrue(CompilerCrash.crashed(forked, "", null), "a forked javac logs its crash report as an error text");
    }

    @Test
    void partialNamesTheErrorsBeforeTheCrash() {
        assertEquals(
                "javac stopped after 1 error; the sources it had not checked yet report nothing",
                CompilerCrash.partial(1));
        assertEquals(
                "javac stopped after 2 errors; the sources it had not checked yet report nothing",
                CompilerCrash.partial(2));
    }

    @Test
    void javacCrashIsRecognisedByBannerOrByJavacFrames() {
        assertTrue(CompilerCrash.isJavacCrash(JAVAC_CRASH));
        String localised = "Une exception s'est produite\n" + PROVIDER + "\n"
                + "\tat jdk.compiler/com.sun.tools.javac.api.BasicJavacTask.initPlugins(BasicJavacTask.java:221)\n";
        assertTrue(CompilerCrash.isJavacCrash(localised), "the banner is localised, the frames are not");
        assertFalse(
                CompilerCrash.isJavacCrash("java.lang.IllegalStateException: x\n\tat com.acme.Foo.bar(Foo.java:1)"));
        assertFalse(CompilerCrash.isJavacCrash(null));
    }

    @Test
    void messageOfAnInProcessCrashNamesTheProvider() {
        assertEquals(
                "An unknown compilation problem occurred | An exception has occurred in the compiler (21.0.12.1)"
                        + " | caused by: " + PROVIDER,
                CompilerCrash.message(List.of("An unknown compilation problem occurred"), JAVAC_CRASH, null));
        assertEquals(
                "An exception has occurred in the compiler (21.0.12.1) | caused by: " + PROVIDER,
                CompilerCrash.message(List.of(JAVAC_CRASH), "", null),
                "the Maven-4-API compiler logs the crash report itself");
        assertEquals("the compiler failed without a message", CompilerCrash.message(List.of(), "", null));
    }

    @Test
    void messageOfAThrownFailureKeepsOutermostAndRootCause() {
        IllegalStateException root = new IllegalStateException("seeded crash: CrashingProcessor.process");
        RuntimeException javac = new RuntimeException(root);
        Exception plexus = new Exception(javac.getMessage(), javac);
        Exception mojo = new Exception("Fatal error compiling", plexus);
        assertEquals(
                List.of("java.lang.Exception: Fatal error compiling", root.toString()), CompilerCrash.causes(mojo));
        assertEquals(
                "java.lang.Exception: Fatal error compiling | caused by: " + root,
                CompilerCrash.message(List.of(), "", mojo));
        assertEquals("java.lang.Exception: Fatal error compiling\n" + root, CompilerCrash.describe(mojo));
    }

    @Test
    void stackTraceLinesAreCausesNotContext() {
        String logged = "COMPILATION ERROR: Cannot compile g:a:jar:1 main classes.";
        String thrown = CompilerCrash.describe(new IllegalStateException("boom", new Error("root")));
        assertEquals(
                logged + " | caused by: java.lang.IllegalStateException: boom | caused by: java.lang.Error: root",
                CompilerCrash.message(List.of(thrown, logged), "", null));
        assertEquals(
                List.of(PROVIDER, "java.lang.Error: inner"),
                CompilerCrash.exceptionLines(PROVIDER + "\n\tat x.Y.z(Y.java:1)\nCaused by: java.lang.Error: inner"));
    }

    @Test
    void runKeepsABoundedNumberOfTexts() {
        CompilerCrash.Run run = new CompilerCrash.Run();
        for (int i = 0; i < CompilerCrash.MAX_TEXTS + 5; i++) {
            run.text("text " + i);
        }
        run.text(" ");
        run.text(null);
        assertEquals(CompilerCrash.MAX_TEXTS, run.texts().size());
        assertEquals("text 0", run.texts().get(0));
        assertEquals(0, run.errors());
    }

    @Test
    void crashReportOfTheMaven4CompilerIsNotADiagnostic() {
        assertTrue(
                CompilerMessageParser.parse(JAVAC_CRASH, DiagnosticRecord.ERROR).isEmpty(),
                "a stack frame is not an 'at path[line,column]' location");
        CompilerMessageParser.Parsed located = CompilerMessageParser.parse(
                        "cannot find symbol\n    at m1/src/main/java/A.java[3,5]", DiagnosticRecord.ERROR)
                .orElseThrow();
        assertEquals("m1/src/main/java/A.java", located.file());
        assertEquals(3, located.line());
    }

    @Test
    void sourcePathOfANonPathIsNull() {
        assertNull(AllErrorsCollector.sourcePath(Paths.get("."), null));
        assertNull(
                AllErrorsCollector.sourcePath(Paths.get("."), "a\u0000b"), "the report survives a non-path file text");
        assertEquals(Paths.get(".").resolve("A.java"), AllErrorsCollector.sourcePath(Paths.get("."), "A.java"));
    }

    @Test
    void stderrTeeKeepsTheCapturingThreadsTextAndForwardsEverything() throws Exception {
        PrintStream original = System.err;
        ByteArrayOutputStream forwarded = new ByteArrayOutputStream();
        PrintStream sink = new PrintStream(forwarded, true, StandardCharsets.UTF_8);
        System.setErr(sink);
        try {
            StderrCapture.begin();
            System.err.println("mine");
            AtomicReference<String> other = new AtomicReference<>();
            Thread thread = new Thread(() -> {
                System.err.println("theirs");
                other.set(StderrCapture.current());
            });
            thread.start();
            thread.join();
            System.err.write('!');
            System.err.flush();
            String captured = StderrCapture.end();
            assertEquals("mine" + System.lineSeparator() + "!", captured);
            assertEquals("", other.get(), "another thread's output is not captured");
            assertEquals("", StderrCapture.current(), "capture stopped");
            String all = forwarded.toString(StandardCharsets.UTF_8);
            assertTrue(all.contains("mine") && all.contains("theirs") && all.endsWith("!"), all);
            StderrCapture.uninstall();
            assertSame(sink, System.err, "uninstall restores the previous stream");
        } finally {
            StderrCapture.uninstall();
            System.setErr(original);
        }
    }

    @Test
    void stderrCaptureIsBounded() {
        PrintStream original = System.err;
        System.setErr(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        try {
            StderrCapture.begin();
            byte[] chunk = new byte[4096];
            for (int i = 0; i < 20; i++) {
                System.err.write(chunk, 0, chunk.length);
            }
            assertEquals(StderrCapture.LIMIT, StderrCapture.end().length());
        } finally {
            StderrCapture.uninstall();
            System.setErr(original);
        }
    }
}
