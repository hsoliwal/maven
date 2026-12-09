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
import java.nio.charset.Charset;

/**
 * Keeps what one thread writes to {@link System#err} while a compiler execution runs on it. An in-process javac that
 * gets no writer of its own (maven-compiler-plugin 3.x) prints its crash report there ({@code An exception has
 * occurred in the compiler} and the stack trace) and returns without any diagnostic; this is the only place the
 * cause of such a crash can be read.
 *
 * <p>{@link #begin()} installs a tee as {@code System.err} (once) and starts a bounded per-thread buffer; every
 * byte is still written to the previous stream unchanged, from every thread. {@link #end()} returns the text and
 * stops the buffer; {@link #uninstall()} puts the previous stream back if the tee is still installed. A quiet capture
 * ({@link #begin(boolean)}, for the probes of {@link CrashIsolation}) keeps what its thread writes without forwarding
 * it: a probe that crashes javac again does not print the crash report again.
 */
final class StderrCapture {
    /** Bytes kept per compiler execution; the head of a crash report is what names its cause. */
    static final int LIMIT = 64 * 1024;

    private static final ThreadLocal<ByteArrayOutputStream> BUFFER = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> QUIET = new ThreadLocal<>();
    private static PrintStream previous;
    private static Tee installed;

    private StderrCapture() {}

    /** The tee: forwards to the previous stream, keeps a copy for the writing thread if it captures. */
    private static final class Tee extends PrintStream {
        Tee(PrintStream previous) {
            super(previous, true);
        }

        @Override
        public void write(int b) {
            if (QUIET.get() == null) {
                super.write(b);
            }
            keep(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] buf, int off, int len) {
            if (QUIET.get() == null) {
                super.write(buf, off, len);
            }
            keep(buf, off, len);
        }

        private static void keep(byte[] buf, int off, int len) {
            ByteArrayOutputStream buffer = BUFFER.get();
            if (buffer != null && buffer.size() < LIMIT) {
                buffer.write(buf, off, Math.min(len, LIMIT - buffer.size()));
            }
        }
    }

    /** Installs the tee if needed and starts (or restarts) the calling thread's buffer. */
    static void begin() {
        begin(false);
    }

    /**
     * Installs the tee if needed and starts (or restarts) the calling thread's buffer; a quiet one does not forward
     * what the thread writes until {@link #end()}.
     */
    static void begin(boolean quiet) {
        install();
        BUFFER.set(new ByteArrayOutputStream());
        if (quiet) {
            QUIET.set(Boolean.TRUE);
        } else {
            QUIET.remove();
        }
    }

    /** {@return what the calling thread wrote since {@link #begin()}, empty if it does not capture} */
    static String current() {
        ByteArrayOutputStream buffer = BUFFER.get();
        return buffer != null ? buffer.toString(Charset.defaultCharset()) : "";
    }

    /** {@return what the calling thread wrote since {@link #begin()}}; its capture stops */
    static String end() {
        String text = current();
        BUFFER.remove();
        QUIET.remove();
        return text;
    }

    private static synchronized void install() {
        if (installed != null && System.err == installed) {
            return;
        }
        previous = System.err;
        installed = new Tee(previous);
        System.setErr(installed);
    }

    /** Puts the stream back that was {@code System.err} before the tee, unless something replaced the tee since. */
    static synchronized void uninstall() {
        if (installed != null && System.err == installed) {
            System.setErr(previous);
        }
        installed = null;
        previous = null;
    }
}
