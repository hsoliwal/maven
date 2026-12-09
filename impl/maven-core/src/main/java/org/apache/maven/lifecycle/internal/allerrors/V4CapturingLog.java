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

import java.util.function.BiConsumer;
import java.util.function.Supplier;

import org.apache.maven.api.plugin.Log;

/**
 * Tee for the Maven 4 API mojo {@link Log}: forwards everything to the delegate and passes each error and warning
 * text, with its severity, to a consumer (the Maven-4-API compiler plugin logs every javac diagnostic through it);
 * an error-level throwable is handed over as its cause chain. Output, levels and order of the original log are not
 * altered.
 */
final class V4CapturingLog implements Log {
    private final Log delegate;
    private final BiConsumer<String, String> sink;

    V4CapturingLog(Log delegate, BiConsumer<String, String> sink) {
        this.delegate = delegate;
        this.sink = sink;
    }

    private void capture(String severity, Object content) {
        if (content != null) {
            sink.accept(severity, content.toString());
        }
    }

    /** An error-level throwable is kept as its cause chain: the only text a crashing compiler may log. */
    private void capture(Throwable error) {
        if (error != null) {
            sink.accept(DiagnosticRecord.ERROR, CompilerCrash.describe(error));
        }
    }

    @Override
    public boolean isTraceEnabled() {
        return delegate.isTraceEnabled();
    }

    @Override
    public void trace(CharSequence content) {
        delegate.trace(content);
    }

    @Override
    public void trace(CharSequence content, Throwable error) {
        delegate.trace(content, error);
    }

    @Override
    public void trace(Throwable error) {
        delegate.trace(error);
    }

    @Override
    public void trace(Supplier<String> content) {
        delegate.trace(content);
    }

    @Override
    public void trace(Supplier<String> content, Throwable error) {
        delegate.trace(content, error);
    }

    @Override
    public boolean isDebugEnabled() {
        return delegate.isDebugEnabled();
    }

    @Override
    public void debug(CharSequence content) {
        delegate.debug(content);
    }

    @Override
    public void debug(CharSequence content, Throwable error) {
        delegate.debug(content, error);
    }

    @Override
    public void debug(Throwable error) {
        delegate.debug(error);
    }

    @Override
    public void debug(Supplier<String> content) {
        delegate.debug(content);
    }

    @Override
    public void debug(Supplier<String> content, Throwable error) {
        delegate.debug(content, error);
    }

    @Override
    public boolean isInfoEnabled() {
        return delegate.isInfoEnabled();
    }

    @Override
    public void info(CharSequence content) {
        delegate.info(content);
    }

    @Override
    public void info(CharSequence content, Throwable error) {
        delegate.info(content, error);
    }

    @Override
    public void info(Throwable error) {
        delegate.info(error);
    }

    @Override
    public void info(Supplier<String> content) {
        delegate.info(content);
    }

    @Override
    public void info(Supplier<String> content, Throwable error) {
        delegate.info(content, error);
    }

    @Override
    public boolean isWarnEnabled() {
        return delegate.isWarnEnabled();
    }

    @Override
    public void warn(CharSequence content) {
        capture(DiagnosticRecord.WARNING, content);
        delegate.warn(content);
    }

    @Override
    public void warn(CharSequence content, Throwable error) {
        capture(DiagnosticRecord.WARNING, content);
        delegate.warn(content, error);
    }

    @Override
    public void warn(Throwable error) {
        delegate.warn(error);
    }

    @Override
    public void warn(Supplier<String> content) {
        String text = content != null ? content.get() : null;
        capture(DiagnosticRecord.WARNING, text);
        delegate.warn(() -> text);
    }

    @Override
    public void warn(Supplier<String> content, Throwable error) {
        String text = content != null ? content.get() : null;
        capture(DiagnosticRecord.WARNING, text);
        delegate.warn(() -> text, error);
    }

    @Override
    public boolean isErrorEnabled() {
        return delegate.isErrorEnabled();
    }

    @Override
    public void error(CharSequence content) {
        capture(DiagnosticRecord.ERROR, content);
        delegate.error(content);
    }

    @Override
    public void error(CharSequence content, Throwable error) {
        capture(DiagnosticRecord.ERROR, content);
        capture(error);
        delegate.error(content, error);
    }

    @Override
    public void error(Throwable error) {
        capture(error);
        delegate.error(error);
    }

    @Override
    public void error(Supplier<String> content) {
        String text = content != null ? content.get() : null;
        capture(DiagnosticRecord.ERROR, text);
        delegate.error(() -> text);
    }

    @Override
    public void error(Supplier<String> content, Throwable error) {
        String text = content != null ? content.get() : null;
        capture(DiagnosticRecord.ERROR, text);
        capture(error);
        delegate.error(() -> text, error);
    }
}
