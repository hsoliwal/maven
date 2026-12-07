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
            Path llama = Files.writeString(project.resolve("llama fixture"), "not an executable");
            Path model = Files.writeString(project.resolve("mcp-valid.gguf"), "fixture model");
            for (Object mojo : java.util.List.of(plan, diagnose, hook)) {
                set(mojo, "llmBackend", "cli");
                set(mojo, "chromeLlmJar", Path.of(fixture).toFile());
                set(mojo, "llamaBin", llama.toFile());
                set(mojo, "modelPath", model.toFile());
                set(mojo, "llmTimeoutSeconds", 7);
            }
            plan.execute();
            diagnose.execute();
            hook.execute();
            for (String name : java.util.List.of("plan.json", "diagnose.json", "post-build.json")) {
                require(Files.readString(build.resolve("m3-smart").resolve(name)).contains("backend=cli timeout=7"),
                        "Maven adapter must select the real provider protocol arguments: " + name);
                count++;
            }
            Path observed = cache.resolve("lazy-fixture.gguf.arguments");
            set(hook, "modelPath", null);
            set(hook, "modelUrl", "https://example.invalid/licensed.gguf");
            set(hook, "modelSha256", digest);
            set(hook, "modelBytes", "4500000000");
            set(hook, "modelCacheDir", cache.toString());
            hook.execute();
            String selected = Files.readString(observed);
            require(selected.contains("--model-bytes=4500000000") && selected.contains(digest)
                    && selected.contains("--model-max-bytes=4500000000") && selected.contains("--offline=true")
                    && selected.contains("--model-follow-redirects=false"), "pinned 4 GB model with offline defaults");
            set(hook, "llmAllowDownloads", true);
            hook.execute();
            require(Files.readString(observed).contains("--offline=false")
                    && Files.readString(observed).contains("--model-download-timeout-seconds=3600"),
                    "first-use model transfer has its own bounded online deadline");
            set(hook, "modelDownloadTimeoutSeconds", "10");
            set(hook, "modelUrl", "https://example.invalid/slow-model.gguf");
            set(hook, "llmTimeoutSeconds", 1);
            hook.execute(); // The fixture takes 1.5 seconds before producing advice.
            require(Files.readString(observed).contains("--model-download-timeout-seconds=10"),
                    "cold model transfer can outlast the independent inference timeout");
            Files.write(cache.resolve(digest + ".gguf"), bytes);
            set(hook, "failOnError", false);
            hook.execute();
            Path report = build.resolve("m3-smart/post-build.json");
            require(Files.readString(observed).contains("--model-download-timeout-seconds=1")
                    && Files.readString(report).contains("\"adviceStatus\":\"failed\""),
                    "warm-cache advice retains its short wall timeout");
            set(hook, "llmTimeoutSeconds", 7);
            set(hook, "modelUrl", "https://example.invalid/licensed.gguf");
            set(hook, "offline", true);
            hook.execute();
            require(Files.readString(observed).contains("--offline=true")
                    && Files.readString(report).contains("\"adviceStatus\":\"available\""),
                    "subsequent offline execution reuses its normal budget");
            Files.delete(observed);
            set(hook, "modelPath", model.toFile());
            hook.execute();
            require(!Files.exists(observed) && Files.readString(report).contains("\"adviceStatus\":\"failed\""),
                    "competing model sources refused before launch without failing the optional build");
            set(hook, "modelPath", null);
            set(hook, "modelSha256", "missing-digest");
            hook.execute();
            require(!Files.exists(observed) && Files.readString(report).contains("\"buildOutcome\":\"failure\""),
                    "invalid integrity pin leaves the observed build result intact");
            set(hook, "modelSha256", digest);
            set(hook, "modelDownloadTimeoutSeconds", "3601");
            hook.execute();
            require(!Files.exists(observed) && Files.readString(report).contains("\"adviceStatus\":\"failed\""),
                    "out-of-range acquisition timeout refused before the provider starts");
            count += 8;
        }
        System.out.println("M3 SMART ADAPTER TESTS PASS: " + count);
    }
}
