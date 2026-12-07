// SPDX-FileCopyrightText: 2026 Hitesh Soliwal and Contributors to the Synexia Project
// SPDX-License-Identifier: Apache-2.0
package io.synexia.maven.smart;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;

/** Explicit lifecycle binding for the same independently runnable CI hook. */
@Mojo(name = "build-hook", threadSafe = true, requiresProject = true)
public final class BuildHookMojo extends AbstractMojo {
    @Parameter(defaultValue = "${project.basedir}", readonly = true, required = true)
    private File baseDir;
    @Parameter(defaultValue = "${project.build.directory}", readonly = true, required = true)
    private File buildDir;
    @Parameter(property = "m3.smart.phase", required = true)
    private String phase;
    @Parameter(property = "m3.smart.buildOutcome")
    private String buildOutcome;
    @Parameter(property = "m3.smart.logFile")
    private File logFile;
    @Parameter(property = "m3.smart.sourceRoot")
    private File sourceRoot;
    @Parameter(property = "m3.smart.atomPatternManifest")
    private File atomPatternManifest;
    @Parameter(property = "m3.smart.requireAtomPattern", defaultValue = "false")
    private boolean requireAtomPattern;
    @Parameter(property = "m3.smart.preparationRequired", defaultValue = "false")
    private boolean preparationRequired;
    @Parameter(property = "m3.smart.preparationReport")
    private File preparationReport;
    @Parameter(property = "m3.smart.llmBackend", defaultValue = "none")
    private String llmBackend;
    @Parameter(property = "m3.smart.chromeLlmJar")
    private File chromeLlmJar;
    @Parameter(property = "m3.smart.llamaBin")
    private File llamaBin;
    @Parameter(property = "m3.smart.jniLib")
    private File jniLib;
    @Parameter(property = "m3.smart.modelPath")
    private File modelPath;
    @Parameter(property = "m3.smart.modelUrl")
    private String modelUrl;
    @Parameter(property = "m3.smart.modelSha256")
    private String modelSha256;
    @Parameter(property = "m3.smart.modelBytes")
    private String modelBytes;
    @Parameter(property = "m3.smart.modelCacheDir")
    private String modelCacheDir;
    @Parameter(property = "m3.smart.modelFollowRedirects")
    private String modelFollowRedirects;
    @Parameter(property = "m3.smart.modelDownloadTimeoutSeconds")
    private String modelDownloadTimeoutSeconds;
    @Parameter(property = "m3.smart.llmAllowDownloads", defaultValue = "false")
    private boolean llmAllowDownloads;
    @Parameter(defaultValue = "${session.request.offline}", readonly = true)
    private boolean offline;
    @Parameter(property = "m3.smart.llmTimeoutSeconds", defaultValue = "120")
    private int llmTimeoutSeconds;
    @Parameter(property = "m3.smart.summarizer")
    private String summarizer;
    @Parameter(property = "m3.smart.summarizerTimeoutSeconds")
    private Integer summarizerTimeoutSeconds;
    /** False for a hook bound into a POM's lifecycle: advice must never change the build result. */
    @Parameter(property = "m3.smart.failOnError", defaultValue = "true")
    private boolean failOnError = true;  // the same default when the mojo is built without Maven's injection

    @Override public void execute() throws MojoExecutionException {
        if (baseDir == null || buildDir == null || phase == null)
            throw new MojoExecutionException("build-hook requires project, build directory and phase");
        List<String> args = new ArrayList<>(List.of("--project-dir", baseDir.toString(),
                "--build-dir", buildDir.toString(), "--phase", phase,
                "--backend", llmBackend == null ? "none" : llmBackend,
                "--timeout-seconds", Integer.toString(llmTimeoutSeconds)));
        if (buildOutcome != null) args.addAll(List.of("--build-outcome", buildOutcome));
        add(args, "--log-file", logFile);
        add(args, "--source-root", sourceRoot);
        add(args, "--atom-pattern-manifest", atomPatternManifest);
        args.addAll(List.of("--require-atom-pattern", Boolean.toString(requireAtomPattern)));
        args.addAll(List.of("--preparation-required", Boolean.toString(preparationRequired)));
        add(args, "--preparation-report", preparationReport);
        add(args, "--chrome-llm-jar", chromeLlmJar);
        add(args, "--llama-bin", llamaBin);
        add(args, "--jni-lib", jniLib);
        add(args, "--model", modelPath);
        if (modelUrl != null) args.addAll(List.of("--model-url", modelUrl));
        if (modelSha256 != null) args.addAll(List.of("--model-sha256", modelSha256));
        if (modelBytes != null) args.addAll(List.of("--model-bytes", modelBytes));
        if (modelCacheDir != null) args.addAll(List.of("--model-cache-dir", modelCacheDir));
        if (modelFollowRedirects != null) args.addAll(List.of("--model-follow-redirects", modelFollowRedirects));
        if (modelDownloadTimeoutSeconds != null)
            args.addAll(List.of("--model-download-timeout-seconds", modelDownloadTimeoutSeconds));
        args.addAll(List.of("--offline", Boolean.toString(offline || !llmAllowDownloads)));
        if (summarizer != null && !summarizer.isBlank()) {
            args.addAll(List.of("--summarizer", summarizer));
            if (summarizerTimeoutSeconds != null) args.addAll(List.of("--summarizer-timeout-seconds", summarizerTimeoutSeconds.toString()));
        }
        int status = BuildHookMain.run(args.toArray(String[]::new), System.out, System.err);
        if (status == 0) return;
        if (failOnError) throw new MojoExecutionException("Build advice hook failed with status " + status);
        getLog().warn("Build advice hook did not complete (status " + status + "); the build result is unchanged");
    }

    private static void add(List<String> args, String name, File value) {
        if (value != null) args.addAll(List.of(name, value.toString()));
    }
}
