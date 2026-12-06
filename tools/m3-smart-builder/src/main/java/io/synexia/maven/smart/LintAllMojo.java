/*
 * SPDX-License-Identifier: Apache-2.0
 */
package io.synexia.maven.smart;

import java.io.File;
import java.nio.file.Path;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;

/** Opt-in, non-mutating, reactor-independent whole-tree Java syntax diagnostics. */
@Mojo(name = "lint-all", threadSafe = true, requiresProject = true, aggregator = true)
public final class LintAllMojo extends AbstractMojo {
    @Parameter(defaultValue = "${project.basedir}", readonly = true, required = true)
    private File baseDir;
    @Parameter(defaultValue = "${project.build.directory}", readonly = true, required = true)
    private File buildDir;
    @Parameter(property = "m3.smart.lintRoot")
    private File sourceRoot;
    @Parameter(property = "m3.smart.lintFailOnError", defaultValue = "false")
    private boolean failOnError;

    @Override public void execute() throws MojoExecutionException {
        try {
            Path root = sourceRoot == null ? baseDir.toPath().resolve("src") : sourceRoot.toPath();
            AllSourceLint.Result result = AllSourceLint.scan(baseDir.toPath(), root);
            Path directory = SafeBuildOutput.directory(baseDir.toPath(), buildDir.toPath());
            Path report = SafeBuildOutput.write(directory, "lint-all.json", result.json());
            getLog().info("M3 lint-all: " + result.scannedFiles() + " Java files, "
                    + result.errors() + " syntax errors. Report: " + report);
            if (failOnError && result.errors() > 0) {
                throw new MojoExecutionException("M3 lint-all found " + result.errors()
                        + " syntax errors (report preserved at " + report + ")");
            }
        } catch (MojoExecutionException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new MojoExecutionException("M3 lint-all failed: " + failure.getMessage(), failure);
        }
    }
}
