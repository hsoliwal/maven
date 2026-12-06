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
package org.apache.maven.plugin.compiler;

import javax.lang.model.SourceVersion;
import javax.tools.DiagnosticListener;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileManager;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

import java.io.InputStream;
import java.io.OutputStream;
import java.io.Writer;
import java.nio.charset.Charset;
import java.util.Locale;
import java.util.Set;

import org.codehaus.plexus.compiler.javac.InProcessCompiler;
import org.codehaus.plexus.compiler.javac.JavacCompiler;
import org.codehaus.plexus.compiler.javac.JavaxToolsCompiler;

/**
 * The plexus {@code javac} compiler for lint-all mode. It compiles exactly like {@link JavacCompiler} with its
 * {@link JavaxToolsCompiler} in-process path (same arguments, same {@code CompilerMessage} results), and also
 * hands every {@link javax.tools.Diagnostic} to a sink, which keeps {@code Diagnostic.getCode()} that the
 * plexus messages drop. Used only for an in-process, non-legacy {@code javac} compilation.
 */
final class LintAllJavacCompiler extends JavacCompiler {

    private final TeeInProcessCompiler inProcess;

    LintAllJavacCompiler(DiagnosticListener<JavaFileObject> sink) {
        this.inProcess = new TeeInProcessCompiler(sink);
    }

    @Override
    protected InProcessCompiler inProcessCompiler() {
        return inProcess;
    }

    /** Whether a compilation task actually ran through the tee. */
    boolean captured() {
        return inProcess.used;
    }

    /** The plexus javax.tools in-process compiler, with a tee on the task's diagnostic listener. */
    static final class TeeInProcessCompiler extends JavaxToolsCompiler {
        // assigned after JavaxToolsCompiler's constructor has already called newJavaCompiler(); read lazily
        private volatile DiagnosticListener<JavaFileObject> sink;
        private volatile boolean used;

        TeeInProcessCompiler(DiagnosticListener<JavaFileObject> sink) {
            this.sink = sink;
        }

        @Override
        protected JavaCompiler newJavaCompiler() {
            JavaCompiler system = ToolProvider.getSystemJavaCompiler();
            return system == null ? null : new TeeJavaCompiler(system, this);
        }
    }

    /** Forwards every call; {@code getTask} reports each diagnostic to the sink and then to the caller's listener. */
    static final class TeeJavaCompiler implements JavaCompiler {
        private final JavaCompiler delegate;
        private final TeeInProcessCompiler owner;

        TeeJavaCompiler(JavaCompiler delegate, TeeInProcessCompiler owner) {
            this.delegate = delegate;
            this.owner = owner;
        }

        @Override
        public CompilationTask getTask(
                Writer out,
                JavaFileManager fileManager,
                DiagnosticListener<? super JavaFileObject> diagnosticListener,
                Iterable<String> options,
                Iterable<String> classes,
                Iterable<? extends JavaFileObject> compilationUnits) {
            owner.used = true;
            final DiagnosticListener<JavaFileObject> sink = owner.sink;
            DiagnosticListener<JavaFileObject> tee = diagnostic -> {
                if (sink != null) {
                    sink.report(diagnostic);
                }
                if (diagnosticListener != null) {
                    diagnosticListener.report(diagnostic);
                }
            };
            return delegate.getTask(out, fileManager, tee, options, classes, compilationUnits);
        }

        @Override
        public StandardJavaFileManager getStandardFileManager(
                DiagnosticListener<? super JavaFileObject> diagnosticListener, Locale locale, Charset charset) {
            return delegate.getStandardFileManager(diagnosticListener, locale, charset);
        }

        @Override
        public int isSupportedOption(String option) {
            return delegate.isSupportedOption(option);
        }

        @Override
        public int run(InputStream in, OutputStream out, OutputStream err, String... arguments) {
            return delegate.run(in, out, err, arguments);
        }

        @Override
        public Set<SourceVersion> getSourceVersions() {
            return delegate.getSourceVersions();
        }
    }
}
