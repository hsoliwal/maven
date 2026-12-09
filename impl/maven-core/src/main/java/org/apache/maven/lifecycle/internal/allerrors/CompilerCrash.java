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

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A compiler execution that ended without a single error diagnostic although the compile did not succeed: javac
 * crashed (an exception inside javac, e.g. a {@code ServiceConfigurationError} while loading a {@code Plugin} or
 * annotation processor named in a service file), the compiler threw out of the mojo, or the mojo logged an error that
 * is not a diagnostic ({@code An unknown compilation problem occurred}). Such an execution becomes one
 * {@code javac} error record with the code {@link #CODE} and the cause chain as its message.
 *
 * <p>Also an execution that javac stopped after it had reported errors: javac swallows an exception thrown after its
 * first error (its error recovery is known to be fragile) and ends as if the compile had only failed, so the sources
 * it had not checked yet report nothing. The all-errors mode passes {@code -XDdev}, which makes javac print its crash
 * report in that case too; the record then says after how many errors javac stopped ({@link #partial(int)}). Which
 * sources were checked follows the order javac got them in, which maven-compiler-plugin 3.x derives from their
 * absolute paths: the rows of such a module can differ between checkout directories.
 *
 * <p>One {@link Run} per compiler execution counts the error diagnostics, keeps its diagnostics (for
 * {@link CrashIsolation}) and the error texts that are not diagnostics; {@link #message(Collection, String, Throwable)} builds the record message from those texts, the
 * execution's standard error ({@link StderrCapture}) and the mojo's failure.
 */
final class CompilerCrash {
    /** The record code of a compiler crash. */
    static final String CODE = "compiler.crash";

    /** Error texts kept per execution; the first ones name the crash, the rest repeat it. */
    static final int MAX_TEXTS = 8;

    private static final int MAX_PARTS = 4;
    private static final String CAUSED_BY = " | caused by: ";
    private static final Pattern EXCEPTION_LINE =
            Pattern.compile("^\\s*(?:Caused by: |Exception in thread \"[^\"]*\" )?"
                    + "((?:[A-Za-z_$][\\w$]*\\.)+[\\w$]*(?:Exception|Error|Throwable)(?::.*)?)$");
    private static final Pattern JAVAC_FRAME =
            Pattern.compile("^\\s+at (?:jdk\\.compiler/)?com\\.sun\\.tools\\.javac\\.");
    private static final String JAVAC_BANNER = "An exception has occurred in the compiler";

    private CompilerCrash() {}

    /** What one compiler execution reported: error diagnostics and error texts that are not diagnostics. */
    static final class Run {
        private final AtomicInteger errors = new AtomicInteger();
        private final Queue<String> texts = new ConcurrentLinkedQueue<>();
        private final Queue<DiagnosticRecord> records = new ConcurrentLinkedQueue<>();

        /** Counts one error diagnostic of the execution. */
        void error() {
            errors.incrementAndGet();
        }

        /** Keeps an error-level text that is not a diagnostic (bounded). */
        void text(String text) {
            if (text != null && !text.isBlank() && texts.size() < MAX_TEXTS) {
                texts.add(text);
            }
        }

        /** Keeps a diagnostic of the execution. */
        void record(DiagnosticRecord record) {
            records.add(record);
        }

        /** {@return the diagnostics of the execution, in log order} */
        List<DiagnosticRecord> records() {
            return List.copyOf(records);
        }

        /** {@return the number of error diagnostics} */
        int errors() {
            return errors.get();
        }

        /** {@return the error texts that are not diagnostics, in log order} */
        List<String> texts() {
            return List.copyOf(texts);
        }
    }

    /**
     * Decides whether a compiler execution crashed: javac printed a crash report (on its standard error, or as an
     * error text of a forked javac), whatever it reported before; or it reported no error diagnostic, and it either
     * failed or logged an error that is not a diagnostic.
     *
     * @param run the execution's diagnostics
     * @param stderr what the execution's thread wrote to standard error
     * @param failure the mojo's failure, or {@code null}
     * @return whether the execution is a crash
     */
    static boolean crashed(Run run, String stderr, Throwable failure) {
        return isJavacCrash(stderr)
                || run.texts().stream().anyMatch(CompilerCrash::isJavacCrash)
                || run.errors() == 0 && (failure != null || !run.texts().isEmpty());
    }

    /**
     * {@return the first part of the message of a crash after errors: javac stopped after so many error diagnostics,
     * the sources it had not checked report nothing}
     */
    static String partial(int errors) {
        return "javac stopped after " + errors + (errors == 1 ? " error" : " errors")
                + "; the sources it had not checked yet report nothing";
    }

    /**
     * {@return whether a standard error text holds a javac crash report: javac's banner, or a stack trace with
     * javac frames (the banner is localised, the frames are not)}
     */
    static boolean isJavacCrash(String stderr) {
        if (stderr == null || stderr.isEmpty()) {
            return false;
        }
        return stderr.contains(JAVAC_BANNER)
                || stderr.lines().anyMatch(line -> JAVAC_FRAME.matcher(line).find());
    }

    /**
     * Builds the message of a crash record: what was logged (the first line of each error text that is not an
     * exception, javac's banner shortened to its version), joined by {@code " | "}, then the causes (the exception
     * lines of the texts, the cause chain of the failure, the exception lines of standard error), each once, joined
     * by {@code " | caused by: "}.
     *
     * @param texts the error texts that are not diagnostics, in log order
     * @param stderr what the execution's thread wrote to standard error, may be empty
     * @param failure the mojo's failure, or {@code null}
     * @return the message, never empty
     */
    static String message(Collection<String> texts, String stderr, Throwable failure) {
        List<String> context = new ArrayList<>();
        texts.stream()
                .map(CompilerCrash::headline)
                .filter(line -> !EXCEPTION_LINE.matcher(line).matches())
                .forEach(line -> addPart(context, line));
        String err = stderr != null ? stderr : "";
        err.lines().filter(line -> line.contains(JAVAC_BANNER)).forEach(line -> addPart(context, headline(line)));
        List<String> causes = new ArrayList<>();
        texts.forEach(text -> exceptionLines(text).forEach(line -> addPart(causes, line)));
        causes(failure).forEach(line -> addPart(causes, line));
        exceptionLines(err).forEach(line -> addPart(causes, line));
        causes.removeIf(cause -> context.stream().anyMatch(line -> line.contains(cause)));
        if (context.isEmpty() && causes.isEmpty()) {
            context.add("the compiler failed without a message");
        }
        String head = String.join(" | ", context.subList(0, Math.min(context.size(), MAX_PARTS)));
        String tail = String.join(CAUSED_BY, causes.subList(0, Math.min(causes.size(), MAX_PARTS)));
        return head.isEmpty() ? tail : tail.isEmpty() ? head : head + CAUSED_BY + tail;
    }

    /** {@return the first line of a text; javac's crash banner ends after the compiler version} */
    private static String headline(String text) {
        String line = AllErrorsCollector.firstLine(text);
        int banner = line.indexOf(JAVAC_BANNER);
        int end = banner >= 0 ? line.indexOf(". ", banner) : -1;
        return end > 0 ? line.substring(0, end) : line;
    }

    /**
     * {@return the cause chain of a failure as {@code Class: message} lines, outermost first; a wrapper whose line
     * only repeats a deeper cause (e.g. {@code RuntimeException: java.lang.IllegalStateException: boom}) is left
     * out, the outermost and the root cause are always kept}
     */
    static List<String> causes(Throwable failure) {
        List<Throwable> chain = new ArrayList<>();
        for (Throwable t = failure; t != null && chain.size() < 16 && !chain.contains(t); t = t.getCause()) {
            chain.add(t);
        }
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < chain.size(); i++) {
            String line = AllErrorsCollector.firstLine(chain.get(i).toString());
            boolean wrapper = i > 0
                    && chain.subList(i + 1, chain.size()).stream()
                            .anyMatch(deeper -> line.endsWith(AllErrorsCollector.firstLine(deeper.toString())));
            if (!wrapper) {
                lines.add(line);
            }
        }
        return lines;
    }

    /** {@return a failure as text for the error capture: its {@link #causes(Throwable)}, one per line} */
    static String describe(Throwable failure) {
        return String.join("\n", causes(failure));
    }

    /** {@return the lines of a text that start an exception or a {@code Caused by:} entry, without the prefix} */
    static List<String> exceptionLines(String text) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        return text.lines()
                .map(EXCEPTION_LINE::matcher)
                .filter(Matcher::matches)
                .map(m -> m.group(1).strip())
                .toList();
    }

    /** Adds a part unless it is blank or an earlier part already contains it. */
    private static void addPart(List<String> parts, String part) {
        if (part != null && !part.isBlank() && parts.stream().noneMatch(seen -> seen.contains(part))) {
            parts.add(part);
        }
    }
}
