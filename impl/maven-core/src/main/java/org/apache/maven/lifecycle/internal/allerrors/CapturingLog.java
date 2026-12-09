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

import org.apache.maven.plugin.logging.Log;

/**
 * Passes every call to the mojo's own {@link Log} unchanged and hands each warning and error text, with its
 * severity, to a consumer; an error-level throwable is handed over as its cause chain. Output, levels and order of
 * the original log are not altered.
 */
final class CapturingLog implements Log {
    private final Log delegate;
    private final BiConsumer<String, String> sink;

    CapturingLog(Log delegate, BiConsumer<String, String> sink) {
        this.delegate = delegate;
        this.sink = sink;
    }

    Log delegate() {
        return delegate;
    }

    private void capture(String severity, CharSequence content) {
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
    public boolean isWarnEnabled() {
        return delegate.isWarnEnabled();
    }

    @Override
    public void warn(CharSequence content) {
        delegate.warn(content);
        capture(DiagnosticRecord.WARNING, content);
    }

    @Override
    public void warn(CharSequence content, Throwable error) {
        delegate.warn(content, error);
        capture(DiagnosticRecord.WARNING, content);
    }

    @Override
    public void warn(Throwable error) {
        delegate.warn(error);
    }

    @Override
    public boolean isErrorEnabled() {
        return delegate.isErrorEnabled();
    }

    @Override
    public void error(CharSequence content) {
        delegate.error(content);
        capture(DiagnosticRecord.ERROR, content);
    }

    @Override
    public void error(CharSequence content, Throwable error) {
        delegate.error(content, error);
        capture(DiagnosticRecord.ERROR, content);
        capture(error);
    }

    @Override
    public void error(Throwable error) {
        delegate.error(error);
        capture(error);
    }
}
