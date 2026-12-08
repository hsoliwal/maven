// SPDX-License-Identifier: Apache-2.0
package io.synexia.maven.smart;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import javax.tools.ToolProvider;

/** JDK-only lifecycle runner for the existing admission proofs, with real forked JVMs. */
public final class MopAdmissionVerifyMain {
    private static final String PREFIX = "io.synexia.maven.smart.";
    private static final long TIMEOUT_SECONDS = 240;
    private final Path work;
    private final String javaLauncher;
    private final String classpath;
    private record Child(Process process, Path log) { }

    private MopAdmissionVerifyMain(Path work) {
        this.work = work;
        javaLauncher = Path.of(System.getProperty("java.home"), "bin", "java").toAbsolutePath().toString();
        // exec:exec starts a real JVM. Resolve its classpath before changing child cwd.
        var entries = new ArrayList<String>();
        for (String entry : System.getProperty("java.class.path").split(Pattern.quote(File.pathSeparator), -1))
            entries.add(Path.of(entry.isEmpty() ? "." : entry).toAbsolutePath().normalize().toString());
        classpath = String.join(File.pathSeparator, entries);
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("module directory and build directory required");
        if (!"Linux".equals(System.getProperty("os.name"))) {
            System.out.println("MOP_ADMISSION_VERIFY NOT_QUALIFIED: governed provider profile requires Linux");
            return;
        }
        Path module = Path.of(args[0]).toRealPath();
        Path build = Files.createDirectories(Path.of(args[1]).toAbsolutePath()).toRealPath();
        // Fresh per-run directories prevent stale markers and concurrent verify collisions.
        Path work = Files.createTempDirectory(build, "mop-admission-");
        System.out.println("MOP_ADMISSION_EVIDENCE " + work);
        Files.createDirectory(work.resolve("tmp"));
        var suite = new MopAdmissionVerifyMain(work);
        Path protocol = fixture(module, work, "fixture", "protocol");
        Path admission = fixture(module, work, "fixture-mop-admission", "admission");
        for (String mode : List.of("normal", "interpreted")) suite.runMode(mode, protocol, admission);
        System.out.println("MOP_ADMISSION_VERIFY PASS modes=2 races=2 crash_restarts=2 fixture_only=true");
    }

    private static Path fixture(Path module, Path work, String tree, String name) throws IOException {
        Path src = module.resolve("src/test/" + tree);
        Path classes = Files.createDirectory(work.resolve(name + "-classes"));
        List<String> args = new ArrayList<>(List.of("--release", "21", "-encoding", "UTF-8",
                "-Xlint:all", "-Werror", "-d", classes.toString()));
        args.add(src.resolve("module-info.java").toString());
        args.add(src.resolve("io/synexia/chromellm/standalone/StandaloneMain.java").toString());
        var compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null || compiler.run(null, System.out, System.err, args.toArray(String[]::new)) != 0)
            throw new IOException("fixture compilation failed: " + name);
        Path jar = work.resolve(name + ".jar");
        var jarTool = java.util.spi.ToolProvider.findFirst("jar").orElseThrow();
        if (jarTool.run(System.out, System.err, "--create", "--file", jar.toString(), "-C", classes.toString(), ".") != 0)
            throw new IOException("fixture archive failed: " + name);
        return jar;
    }

    private Child start(String label, String mode, String main, String property, String... args) throws IOException {
        List<String> command = new ArrayList<>(List.of(javaLauncher, "-Dfile.encoding=UTF-8", "-Djava.io.tmpdir=" + work.resolve("tmp")));
        if (mode.equals("interpreted")) command.add("-Xint");
        if (property != null) command.add(property);
        command.addAll(List.of("-cp", classpath, PREFIX + main));
        command.addAll(List.of(args));
        Path log = work.resolve(label + ".log");
        // Keep all output in the test build directory, including failure output.
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile());
        builder.directory(work.toFile());
        builder.environment().keySet().removeIf(name -> "JDK_JAVA_OPTIONS".equalsIgnoreCase(name)
                || "JAVA_TOOL_OPTIONS".equalsIgnoreCase(name) || "_JAVA_OPTIONS".equalsIgnoreCase(name));
        Process child = builder.start();
        try { child.getOutputStream().close(); }
        catch (IOException ex) { retire(child); throw ex; }
        return new Child(child, log);
    }

    private static void retire(Process child) {
        // Best-effort fixture cleanup; not an OS process containment mechanism.
        child.descendants().forEach(ProcessHandle::destroyForcibly);
        if (child.isAlive()) child.destroyForcibly();
    }

    private static String finish(Child child, int expected, long deadline) throws Exception {
        try {
            long remaining = deadline - System.nanoTime();
            if (!child.process().waitFor(Math.max(0, remaining), TimeUnit.NANOSECONDS))
                throw new IOException("test process timed out: " + child.log());
            if (child.process().exitValue() != expected)
                throw new IOException("unexpected exit " + child.process().exitValue() + " (expected " + expected
                        + "): " + child.log());
            return Files.readString(child.log(), StandardCharsets.UTF_8);
        } finally { retire(child.process()); }
    }

    private static void require(boolean condition, String label) throws IOException {
        if (!condition) throw new IOException("admission verify assertion failed: " + label);
    }

    private String run(String label, String mode, String main, String property, int exit, String marker,
            String... args) throws Exception {
        String output = finish(start(label + "-" + mode, mode, main, property, args), exit,
                System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS));
        if (marker != null) require(output.lines().anyMatch(line -> line.startsWith(marker)), label + " marker");
        if (marker != null) System.out.println(mode + " " + output.lines().filter(line -> line.startsWith(marker)).findFirst().orElseThrow());
        return output;
    }

    private void runMode(String mode, Path protocol, Path admission) throws Exception {
        String fixtureProperty = "-Dm3.smart.fixtureJar=" + protocol;
        run("build-hook", mode, "BuildHookTest", fixtureProperty, 0, "BUILD HOOK TESTS PASS:");
        String atom = run("atom-pattern", mode, "AtomPatternEvidenceTest", fixtureProperty, 0,
                "ATOM PATTERN EVIDENCE TESTS PASS:");
        require(atom.contains("(synthetic provider observed)"), "atom-pattern provider fixture was not executed");
        run("preparation", mode, "CanonicalPreparationEvidenceTestMain", null, 0,
                "CANONICAL_PREPARATION_EVIDENCE_PASS checks=10");
        run("raw", mode, "RawDispatchProbe", null, 0, "RAW_DISPATCH candidate checks=13 actual_fixture_launches=0",
                "candidate", work.resolve("raw-" + mode).toString(), admission.toString());
        run("authority", mode, "AuthorityProbe", null, 0, "AUTHORITY PASS checks=20 actual_fixture_launches=1",
                work.resolve("authority-" + mode).toString(), admission.toString());
        run("hook-admission", mode, "BuildHookAdmissionTestMain", null, 0, "BUILD_HOOK_ADMISSION PASS checks=42 provider_launches=1",
                work.resolve("hook-" + mode).toString(), admission.toString());
        run("durable", mode, "DurableCustodyProbe", null, 0, "DURABLE_OBSERVED_CUSTODY PASS checks=45 real_child_launches=7",
                "suite", work.resolve("durable-" + mode).toString(), admission.toString());
        race(mode, admission);
        Path crash = work.resolve("crash-" + mode);
        run("crash-init", mode, "DurableCustodyProbe", null, 0, null, "init", crash.toString(), admission.toString());
        run("crash-halt", mode, "DurableCustodyProbe", null, 23, null, "crash", crash.toString(), admission.toString());
        run("crash-restart", mode, "DurableCustodyProbe", null, 0, "CRASH_RESTART PASS checks=3",
                "restart", crash.toString(), admission.toString());
    }

    private void race(String mode, Path admission) throws Exception {
        Path race = work.resolve("race-" + mode);
        run("race-init", mode, "DurableCustodyProbe", null, 0, null, "init", race.toString(), admission.toString());
        List<Child> children = new ArrayList<>();
        int winners = 0, refused = 0;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        try {
            for (int i = 0; i < 4; i++) children.add(start("race-" + mode + "-" + i, mode, "DurableCustodyProbe", null,
                    "race", race.toString(), admission.toString()));
            for (Child child : children) {
                String answer = finish(child, 0, deadline).strip();
                if (answer.equals("WIN")) winners++;
                else if (answer.equals("REFUSED")) refused++;
                else throw new IOException("unexpected race transcript: " + child.log());
            }
        } finally { for (Child child : children) retire(child.process()); }
        require(winners == 1 && refused == 3 && Files.readAllLines(race.resolve("bin.launch")).equals(List.of("launch")),
                "four-process race exactly one provider launch");
        System.out.println(mode + " CROSS_JVM_RACE PASS winners=1 refused=3 provider_launches=1");
    }
}
