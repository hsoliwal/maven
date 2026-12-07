/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

// SPDX-License-Identifier: Apache-2.0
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
    @Parameter(property = "m3.smart.lintPackages")
    private String packages;
    @Parameter(property = "m3.smart.lintIncludes")
    private String includes;
    @Parameter(property = "m3.smart.lintExcludes")
    private String excludes;
    @Parameter(property = "m3.smart.lintFocusPackages")
    private String focusPackages;
    @Parameter(property = "m3.smart.lintFocusIncludes")
    private String focusIncludes;
    @Parameter(property = "m3.smart.lintFocusExcludes")
    private String focusExcludes;
    @Parameter(property = "m3.smart.lintCodePatterns")
    private String codePatterns;
    @Parameter(property = "m3.smart.lintSeverities")
    private String severities;
    @Parameter(property = "m3.smart.lintBatchSize", defaultValue = "64")
    private int batchSize;

    @Override public void execute() throws MojoExecutionException {
        try {
            Path base = baseDir.toPath().toAbsolutePath().normalize();
            Path requested = sourceRoot == null ? base : sourceRoot.toPath();
            Path root = (requested.isAbsolute() ? requested : base.resolve(requested)).normalize();
            AllSourceSelection selection = AllSourceSelection.of(packages, includes, excludes);
            AllSourceSelection focus = AllSourceSelection.of(focusPackages, focusIncludes, focusExcludes);
            AllSourceTriage.Policy view = AllSourceTriage.Policy.of(codePatterns, severities, batchSize, focus);
            AllSourceLint.Result result = AllSourceLint.scan(baseDir.toPath(), root, selection);
            Path directory = SafeBuildOutput.directory(baseDir.toPath(), buildDir.toPath());
            AllSourceTriage.Plan triage = AllSourceTriage.plan(result, view);
            Path report = SafeBuildOutput.write(directory, "lint-all.json", result.json());
            Path triageReport = SafeBuildOutput.write(directory, "lint-all-triage.json", triage.json());
            getLog().info("M3 lint-all: " + result.discoveredFiles() + " discovered, "
                    + result.matchedPaths() + " path-matched, "
                    + result.scannedFiles() + " package-selected Java files, "
                    + result.errors() + " syntax errors. Reports: " + report + ", " + triageReport);
            if (result.scannedFiles() == 0) {
                getLog().warn("M3 lint-all selected no Java files; inspect lintRoot/packages/includes/excludes");
            }
            if (result.unresolvedPackageFiles() > 0) {
                getLog().warn("M3 lint-all: " + result.unresolvedPackageFiles()
                        + " error-bearing sources without a parsed package were excluded by package filters");
            }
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
