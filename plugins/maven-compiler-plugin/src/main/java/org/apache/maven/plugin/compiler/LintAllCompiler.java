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

import java.io.File;
import java.util.List;

import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.logging.Log;
import org.codehaus.plexus.compiler.Compiler;
import org.codehaus.plexus.compiler.CompilerConfiguration;
import org.codehaus.plexus.compiler.CompilerException;
import org.codehaus.plexus.compiler.CompilerMessage;
import org.codehaus.plexus.compiler.CompilerOutputStyle;
import org.codehaus.plexus.compiler.CompilerResult;
import org.codehaus.plexus.compiler.javac.JavacCompiler;

/**
 * The compiler of a mojo execution in lint-all mode (see {@link LintAllMode}). It wraps the configured plexus
 * compiler, so the mojo itself only needs three hooks: it wraps the compiler it looks up, treats this compiler as
 * "do not fail on compile errors", and recompiles every source. Everything else is delegated unchanged.
 * <p>
 * {@link #performCompile} adds the lint-all javac options, runs the compilation (through
 * {@link LintAllJavacCompiler} for an in-process {@code javac}, which keeps diagnostic codes), records every
 * diagnostic and appends the module's lint-all files.
 */
final class LintAllCompiler implements Compiler {

    /** Implemented by the compiler mojos that carry the {@code lintAll} parameter. */
    interface Option {
        boolean isLintAll();
    }

    private final Compiler delegate;
    private final LintAllMode mode;
    private final Log log;

    LintAllCompiler(Compiler delegate, LintAllMode mode, Log log) {
        this.delegate = delegate;
        this.mode = mode;
        this.log = log;
    }

    /**
     * Returns the compiler for this mojo execution: the given compiler itself when lint-all is off (the default),
     * otherwise a {@code LintAllCompiler} around it. Starting lint-all truncates the module's lint-all files at the
     * first compiler execution of the project in this session.
     */
    static Compiler wrap(
            AbstractCompilerMojo mojo,
            MavenSession session,
            MojoExecution execution,
            File buildDirectory,
            Compiler compiler) {
        boolean parameter = mojo instanceof Option && ((Option) mojo).isLintAll();
        LintAllMode mode =
                LintAllMode.resolve(parameter, session, mojo.getProject(), buildDirectory, mojo.isTestCompile());
        if (mode == null || compiler == null) {
            return compiler;
        }
        mode.bind(session, execution);
        mode.begin(mojo.getProject(), mojo.getLog());
        return new LintAllCompiler(compiler, mode, mojo.getLog());
    }

    /** The incremental rebuild cause in lint-all mode, so that every source is compiled; otherwise {@code null}. */
    static String recompileCause(Compiler compiler) {
        return compiler instanceof LintAllCompiler ? "lint-all mode" : null;
    }

    @Override
    public CompilerResult performCompile(CompilerConfiguration configuration) throws CompilerException {
        try {
            mode.sources(configuration.getSourceLocations(), configuration.getGeneratedSourcesDirectory());
            List<String> added = mode.addCompilerArguments(configuration, !configuration.isFork());
            log.info("lint-all: recording every diagnostic"
                    + (added.isEmpty() ? "" : "; javac options " + String.join(" ", added))
                    + "; filters: " + mode.filter.describe());
            LintAllJavacCompiler tee = delegate.getClass() == JavacCompiler.class
                            && !configuration.isFork()
                            && !configuration.isForceJavacCompilerUse()
                    ? new LintAllJavacCompiler(mode)
                    : null;
            mode.captured("failed");
            mode.captureExplicitSources(configuration, delegate.getClass() == JavacCompiler.class);
            CompilerResult result = (tee != null ? tee : delegate).performCompile(configuration);
            if (tee != null && tee.captured()) {
                mode.captured("javax.tools");
            } else {
                mode.captured("compiler-messages");
                mode.recordMessages(result.getCompilerMessages());
            }
            int errors = 0;
            for (CompilerMessage message : result.getCompilerMessages()) {
                errors += message.getKind() == CompilerMessage.Kind.ERROR ? 1 : 0;
            }
            if (!result.isSuccess() || errors > 0) {
                // the module has errors: say so, but keep building so that every diagnostic is collected
                log.error("lint-all: " + errors + " compile errors (" + mode.scope() + "), " + mode.recorded()
                        + " diagnostics recorded in " + mode.diagnosticsFile()
                        + "; the build continues to collect diagnostics");
            }
            return result;
        } finally {
            mode.finish(log);
        }
    }

    @Override
    public CompilerOutputStyle getCompilerOutputStyle() {
        return delegate.getCompilerOutputStyle();
    }

    @Override
    public String getInputFileEnding(CompilerConfiguration configuration) throws CompilerException {
        return delegate.getInputFileEnding(configuration);
    }

    @Override
    public String getOutputFileEnding(CompilerConfiguration configuration) throws CompilerException {
        return delegate.getOutputFileEnding(configuration);
    }

    @Override
    public String getOutputFile(CompilerConfiguration configuration) throws CompilerException {
        return delegate.getOutputFile(configuration);
    }

    @Override
    public boolean canUpdateTarget(CompilerConfiguration configuration) throws CompilerException {
        return delegate.canUpdateTarget(configuration);
    }

    @Override
    public String[] createCommandLine(CompilerConfiguration config) throws CompilerException {
        return delegate.createCommandLine(config);
    }

    @Override
    public boolean supportsIncrementalCompilation() {
        return delegate.supportsIncrementalCompilation();
    }
}
