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
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;

/** Execute opt-in goals against stub Maven injections; no network or real Maven runtime. */
public final class SmartBuilderAdapterTest {
    private SmartBuilderAdapterTest() { }
    private static void set(Object object, String fieldName, Object value) throws Exception {
        Field f = object.getClass().getDeclaredField(fieldName);
        f.setAccessible(true);
        f.set(object, value);
    }
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    private static void requireHostAdmission(AbstractMojo mojo) throws Exception {
        try {
            mojo.execute();
            throw new AssertionError(mojo.getClass().getSimpleName() + " admitted an untrusted invocation");
        } catch (MojoExecutionException expected) {
            require(expected.getCause() instanceof java.io.IOException
                            && "MOP_HOLD: host-admitted Maven invocation required".equals(expected.getCause().getMessage()),
                    "provider configuration must not substitute for host admission");
        }
    }

    public static void main(String[] args) throws Exception {
        Path parent = Path.of(System.getProperty("m3.smart.testRoot", "target")).toAbsolutePath();
        if (!Files.isDirectory(parent)) throw new IllegalArgumentException("existing test root required");
        Path project = Files.createTempDirectory(parent, "m3-adapter-fixture-");
        Files.writeString(project.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion><groupId>io.test</groupId>"
                        + "<artifactId>fixture</artifactId><version>1.0</version></project>\n", StandardCharsets.UTF_8);
        Path build = project.resolve("target");

        PlanMojo plan = new PlanMojo();
        set(plan, "baseDir", project.toFile());
        set(plan, "buildDir", build.toFile());
        set(plan, "profile", "none");
        plan.execute();
        String first = Files.readString(build.resolve("m3-smart/plan.json"));
        plan.execute();
        require(first.equals(Files.readString(build.resolve("m3-smart/plan.json"))), "plan should replay");
        require(first.contains("\"mode\": \"review-only\""), "plan must be advisory");

        Path source = Files.createDirectory(project.resolve("src"));
        Files.writeString(source.resolve("Smoke.java"), "public class Smoke { public native void f(); }\n");
        Path log = project.resolve("build.log");
        Files.writeString(log, "[ERROR] cannot find symbol secret=ADAPTER_TOKEN\n");
        DiagnoseMojo diagnose = new DiagnoseMojo();
        set(diagnose, "baseDir", project.toFile());
        set(diagnose, "buildDir", build.toFile());
        set(diagnose, "sourceRoot", source.toFile());
        set(diagnose, "logFile", log.toFile());
        diagnose.execute();
        String diagnosis = Files.readString(build.resolve("m3-smart/diagnose.json"));
        require(diagnosis.contains("cannot-find-symbol"), "diagnosis classification");
        require(!diagnosis.contains("ADAPTER_TOKEN"), "log content leakage");

        Path cache = Files.createDirectory(project.resolve("cache"));
        byte[] bytes = "approved fixture".getBytes(StandardCharsets.UTF_8);
        String digest = Hashes.sha256(bytes);
        Path manifest = project.resolve("m3-artifacts.tsv");
        Files.writeString(manifest,
                "id\tprofile\tkind\turl\tsha256\tmaxBytes\tlicenseApproved\n"
                        + "smoke\tlocal\tnative-bin\thttps://downloads.example.org/smoke.bin\t"
                        + digest + "\t1000\ttrue\n");
        Files.write(cache.resolve(digest + ".bin"), bytes);
        ProvisionMojo provision = new ProvisionMojo();
        set(provision, "baseDir", project.toFile());
        set(provision, "buildDir", build.toFile());
        set(provision, "manifest", manifest.toFile());
        set(provision, "profile", "local");
        set(provision, "cacheDir", cache.toFile());
        set(provision, "approveProvision", true);
        set(provision, "offline", true);
        provision.execute();
        String receipt = Files.readString(build.resolve("m3-smart/provision.json"));
        require(receipt.contains(digest) && receipt.contains("\"profile\": \"local\""),
                "offline provision receipt");
        require(Files.isRegularFile(cache.resolve(digest + ".bin")), "cache reused unchanged");
        BuildHookMojo hook = new BuildHookMojo();
        set(hook, "baseDir", project.toFile());
        set(hook, "buildDir", build.toFile());
        set(hook, "phase", "post-build");
        set(hook, "buildOutcome", "failure");
        set(hook, "logFile", log.toFile());
        set(hook, "sourceRoot", source.toFile());
        set(hook, "llmBackend", "none");
        set(hook, "llmTimeoutSeconds", 120);
        hook.execute();
        String hookReport = Files.readString(build.resolve("m3-smart/post-build.json"));
        require(hookReport.contains("\"buildOutcome\":\"failure\""), "hook must retain observed Maven outcome");
        require(!hookReport.contains("ADAPTER_TOKEN"), "hook must not serialize raw log");
        set(hook, "requireAtomPattern", true);
        try {
            hook.execute();
            throw new AssertionError("required Java checkpoint manifest was not forwarded");
        } catch (org.apache.maven.plugin.MojoExecutionException expected) {
            require(Files.readString(build.resolve("m3-smart/post-build.json")).contains("\"atomPatternError\":\"manifest-required\""),
                    "Maven required-evidence parameter reaches the controller");
        }
        set(hook, "failOnError", false);
        hook.execute();  // a lifecycle-bound hook: the refusal is reported and the build goes on
        require(Files.readString(build.resolve("m3-smart/post-build.json")).contains("\"atomPatternError\":\"manifest-required\""),
                "failOnError=false still writes the refused report");
        set(hook, "failOnError", true);
        set(hook, "atomPatternManifest", project.resolve("absent-checkpoints.tsv").toFile());
        try {
            hook.execute();
            throw new AssertionError("selected manifest path was not forwarded");
        } catch (org.apache.maven.plugin.MojoExecutionException expected) {
            require(Files.readString(build.resolve("m3-smart/post-build.json")).contains("\"atomPatternError\":\"unreadable-evidence\""),
                    "Maven manifest-path parameter reaches the controller");
        }
        set(hook, "requireAtomPattern", false);
        set(hook, "atomPatternManifest", null);
        CodeAgentMojo codeAgent = new CodeAgentMojo();
        set(codeAgent, "baseDir", project.toFile());
        set(codeAgent, "buildDir", build.toFile());
        set(codeAgent, "sourceRoot", source.toFile());
        set(codeAgent, "preparationReport", project.resolve("absent-preparation.json").toFile());
        set(codeAgent, "atomPatternManifest", project.resolve("absent-checkpoints.tsv").toFile());
        set(codeAgent, "recipeCatalog", project.resolve("absent-catalog.tsv").toFile());
        try {
            codeAgent.execute();
            throw new AssertionError("code-agent must require a source-bound producer receipt");
        } catch (org.apache.maven.plugin.MojoExecutionException expected) {
            require(Files.readString(build.resolve("m3-smart/code-agent.json")).contains("\"status\":\"refused\""),
                    "Maven code-agent adapter refuses evidence before any model launch");
        }
        CodeAgentVerifyMojo verify = new CodeAgentVerifyMojo();
        set(verify, "baseDir", project.toFile());
        set(verify, "buildDir", build.toFile());
        set(verify, "sourceRoot", source.toFile());
        set(verify, "preparationReport", project.resolve("absent-preparation.json").toFile());
        set(verify, "atomPatternManifest", project.resolve("absent-checkpoints.tsv").toFile());
        set(verify, "recipeCatalog", project.resolve("absent-catalog.tsv").toFile());
        set(verify, "approvedRecipeId", "an-explicit-operator-id");
        set(verify, "approveRecipeExecution", false);
        set(verify, "mavenExecutable", project.resolve("absent-mvn").toFile());
        set(verify, "mavenRepository", project.resolve("absent-m2").toFile());
        set(verify, "recipeCoordinates", "example.org:recipe:1.0.0");
        set(verify, "rewritePluginSha256", "a".repeat(64));
        try {
            verify.execute();
            throw new AssertionError("code-agent verification must refuse missing approval");
        } catch (org.apache.maven.plugin.MojoExecutionException expected) {
            require(Files.readString(build.resolve("m3-smart/code-agent-verify.json")).contains("\"status\":\"refused\""),
                    "Maven verifier cannot be invoked by default without operator approval");
        }
        MachineFingerprintMojo fingerprints = new MachineFingerprintMojo();
        set(fingerprints, "baseDir", project.toFile());
        set(fingerprints, "buildDir", build.toFile());
        set(fingerprints, "sourceRoot", source.toFile());
        set(fingerprints, "preparationReport", project.resolve("absent-preparation.json").toFile());
        set(fingerprints, "atomPatternManifest", project.resolve("absent-checkpoints.tsv").toFile());
        set(fingerprints, "machineWorkers", 2);
        try {
            fingerprints.execute();
            throw new AssertionError("machine-fingerprints must require current canonical producer receipts");
        } catch (org.apache.maven.plugin.MojoExecutionException expected) {
            require(Files.readString(build.resolve("m3-smart/machine-fingerprints.json")).contains("\"status\":\"refused\""),
                    "Maven AST producer cannot bypass canonical evidence gates");
        }
        // The actual Maven-adapter boundary must preserve both full syntax and
        // bounded triage reports, including on a failing diagnostic goal.
        Files.writeString(source.resolve("Broken.java"), "package com.example; class Broken { int x = ; }\n");
        LintAllMojo lint = new LintAllMojo();
        set(lint, "baseDir", project.toFile());
        set(lint, "buildDir", build.toFile());
        set(lint, "sourceRoot", source.toFile());
        set(lint, "packages", "com.example");
        set(lint, "includes", "**/*.java");
        set(lint, "codePatterns", "compiler.err.*");
        set(lint, "severities", "ERROR");
        set(lint, "batchSize", 1);
        set(lint, "failOnError", false);
        lint.execute();
        String wholeReport = Files.readString(build.resolve("m3-smart/lint-all.json"));
        String triageReport = Files.readString(build.resolve("m3-smart/lint-all-triage.json"));
        require(wholeReport.contains("\"scannedFiles\":1")
                        && wholeReport.contains("Broken.java")
                        && !wholeReport.contains("Smoke.java"),
                "Maven adapter forwards package and glob selectors to source scan");
        require(triageReport.contains("\"selectedDiagnostics\":1")
                        && triageReport.contains("\"sourceReportSha256\""),
                "Maven adapter publishes a source-bound bounded diagnostic batch");
        set(lint, "sourceRoot", new File("src"));
        lint.execute();
        require(Files.readString(build.resolve("m3-smart/lint-all.json")).equals(wholeReport),
                "relative lintRoot must resolve against Maven project basedir, not JVM working directory");
        set(lint, "sourceRoot", source.toFile());
        set(lint, "failOnError", true);
        try {
            lint.execute();
            throw new AssertionError("lintFailOnError=true must refuse after writing reports");
        } catch (org.apache.maven.plugin.MojoExecutionException expected) {
            require(Files.readString(build.resolve("m3-smart/lint-all.json")).equals(wholeReport),
                    "failing goal must retain deterministic full report");
        }
        set(lint, "failOnError", false);
        set(lint, "packages", "org.unrelated");
        lint.execute();
        require(Files.readString(build.resolve("m3-smart/lint-all.json"))
                        .contains("\"scannedFiles\":0"),
                "empty package view must not be presented as a clean whole-source scan");
        set(lint, "includes", "../outside/**/*.java");
        try {
            lint.execute();
            throw new AssertionError("invalid source glob reached filesystem walk");
        } catch (org.apache.maven.plugin.MojoExecutionException expected) {
            require(Files.readString(build.resolve("m3-smart/lint-all.json"))
                            .contains("\"scannedFiles\":0"),
                    "invalid selector does not overwrite the earlier published report");
        }
        int count = 11;
        String fixture = System.getProperty("m3.smart.fixtureJar");
        if (fixture != null) {
            Path fixtureJar = Path.of(fixture).toAbsolutePath();
            Path llama = Files.writeString(project.resolve("llama fixture"), "not an executable");
            Path model = Files.writeString(project.resolve("mcp-valid.gguf"), "fixture model");
            Path started = Path.of(model + ".started");
            for (Object mojo : List.of(plan, diagnose, hook)) {
                set(mojo, "llmBackend", "cli");
                set(mojo, "chromeLlmJar", fixtureJar.toFile());
                set(mojo, "llamaBin", llama.toFile());
                set(mojo, "modelPath", model.toFile());
                set(mojo, "llmTimeoutSeconds", 7);
            }
            requireHostAdmission(plan);
            requireHostAdmission(diagnose);
            require(Files.readString(build.resolve("m3-smart/plan.json")).equals(first)
                            && Files.readString(build.resolve("m3-smart/diagnose.json")).equals(diagnosis),
                    "blocked provider attempts leave the prior reports intact");
            try {
                hook.execute();
                throw new AssertionError("explicit build hook must require host admission");
            } catch (MojoExecutionException expected) {
                require(expected.getMessage().endsWith("status 2"), "required build hook reports refusal");
            }
            Path report = build.resolve("m3-smart/post-build.json");
            String blocked = Files.readString(report);
            require(blocked.contains("\"adviceStatus\":\"blocked-mop-admission\"")
                            && blocked.contains("\"llmCandidate\":\"\"") && Files.notExists(started),
                    "unadmitted Maven goals never launch the provider or supply advice");
            count += 5;

            Path observed = cache.resolve("lazy-fixture.gguf.started");
            set(hook, "modelPath", null);
            set(hook, "modelUrl", "https://example.invalid/licensed.gguf");
            set(hook, "modelSha256", digest);
            set(hook, "modelBytes", "4500000000");
            set(hook, "modelCacheDir", cache.toString());
            set(hook, "llmAllowDownloads", true);
            set(hook, "modelDownloadTimeoutSeconds", "10");
            set(hook, "failOnError", false);
            hook.execute();
            blocked = Files.readString(report);
            require(blocked.contains("\"adviceStatus\":\"blocked-mop-admission\"")
                            && blocked.contains("\"buildOutcome\":\"failure\"")
                            && Files.notExists(observed) && Files.notExists(started),
                    "optional hook preserves Maven failure and holds separately governed acquisition");
            count++;

            // Hosted Linux runs the same owner entry with the existing test-only host, gate and durable claim.
            if ("Linux".equals(System.getProperty("os.name"))) {
                int status = TestAdmission.hook(List.of("--project-dir", project.toString(), "--build-dir", build.toString(),
                        "--source-root", source.toString(), "--phase", "post-build", "--build-outcome", "failure",
                        "--log-file", log.toString(), "--backend", "cli", "--chrome-llm-jar", fixtureJar.toString(),
                        "--llama-bin", llama.toString(), "--model", model.toString(), "--timeout-seconds", "7"));
                require(status == 0 && Files.isRegularFile(started), "admitted hook starts the protocol fixture");
                String admitted = Files.readString(report);
                require(admitted.contains("\"adviceStatus\":\"available\"")
                                && admitted.contains("backend=cli timeout=7")
                                && admitted.contains("\"buildOutcome\":\"failure\"")
                                && admitted.contains("\"llmCandidateTrusted\":false"),
                        "admitted advice carries the configured transport and preserves the observed failure");
                count += 2;
            }
        }
        System.out.println("M3 SMART ADAPTER TESTS PASS: " + count);
    }
}
