/*
 * SPDX-FileCopyrightText: 2026 Contributors to the Synexia Project
 * SPDX-License-Identifier: Apache-2.0
 */
package io.synexia.maven.polyglot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

/** Mavenizer detection, project layout, file safety, and the runner rules it relies on. No build tool runs. */
public final class MavenizerContractTestMain {
    private static int passed;

    private MavenizerContractTestMain() {}

    public static void main(String[] ignored) throws Exception {
        // macOS /var/folders is reachable through a /var symlink; preserve real argv identity.
        Path temp = Files.createTempDirectory("mavenizer-test-").toRealPath();
        try {
            detectsEachToolFamily(temp.resolve("detect"));
            selectsOnlyDeclaredLifecycleTargets();
            generatesExtendedProfile(temp.resolve("extended"));
            checksDesignAllowlist();
            generatesDesignProfile(temp.resolve("design"));
            rejectsMalformedDesignManifest(temp.resolve("malformed"));
            selectsForkLLVMForCMake(temp.resolve("llvm-cmake"));
            mavenizesANestedRepositoryWithoutOverwriting(temp.resolve("repo"));
            mavenizesAGradleMultiProjectBuildAsOneProject(temp.resolve("gradle-multi"));
            pointsClangdAtTheCMakeCompileDatabase(temp.resolve("clangd"));
            neverSkipsATaskWithoutDeclaredInputs(temp.resolve("noinputs"));
            resolvesBareToolNames(temp.resolve("tools"));
            System.out.println("PASS: " + passed + " Mavenizer contract cases");
        } finally {
            erase(temp);
        }
    }

    private static void selectsOnlyDeclaredLifecycleTargets() {
        List<String> expanded = List.of("validate", "initialize", "generate-sources", "generate-resources",
                "compile", "process-classes", "test", "package", "verify");
        require(PolyglotPhases.extension(false).equals(List.of("validate", "compile", "test", "package", "verify")),
                "existing extension targets");
        require(PolyglotPhases.mavenizer(false).equals(List.of("validate", "compile", "test", "package")),
                "existing profile targets");
        require(PolyglotPhases.extension(true).equals(expanded) && PolyglotPhases.mavenizer(true).equals(expanded),
                "same extended order for both entry points");
        var names = java.util.Set.of("verify", "install", "deploy", "clean", "initialize", "test", "other");
        require(PolyglotPhases.selected(names, expanded).equals(List.of("initialize", "test", "verify")),
                "select only supported targets in Maven order");
        require(PolyglotPhases.selected(java.util.Set.of(), expanded).isEmpty(), "no implicit targets");
        List<Mavenizer.Step> steps = List.of(
                new Mavenizer.Step("initialize", "probe", "make", List.of("probe")),
                new Mavenizer.Step("generate-sources", "generate", "make", List.of("generate")));
        require(!Mavenizer.manifest(steps).contains("task\tinitialize\t"), "legacy aggregation is unchanged");
        require(Mavenizer.manifest(steps, expanded).contains("dep\tgenerate-sources\tgenerate\n"),
                "expanded phase aggregation names the original command");
        passed++;
    }

    private static void generatesExtendedProfile(Path root) throws Exception {
        String manifest = TaskManifest.MAGIC + "\n"
                + "task\tverify\t-\t.\ntask\tgenerate-sources\t-\t.\ntask\tinitialize\t-\t.\n"
                + "task\tclean\t-\t.\ntask\tinstall\t-\t.\ntask\tdeploy\t-\t.\n";
        Path nativeDir = dir(root, "native", "Makefile", "all:\n", "m3-build.tsv", manifest);
        Path pom = nativeDir.resolve("pom.xml");
        Mavenizer.mavenize(root, "g", "1", false, true);
        require(!Files.exists(pom) && !Files.exists(root.resolve("pom.xml")), "extended dry run does not write");
        Mavenizer.mavenize(root, "g", "1", true, true);
        var document = xml(pom);
        var expected = List.of("initialize", "generate-sources", "verify");
        for (String tag : List.of("phase", "target")) {
            var elements = document.getElementsByTagName(tag);
            require(elements.getLength() == expected.size(), "no undeclared targets or publishing bindings");
            for (int i = 0; i < expected.size(); i++) {
                require(expected.get(i).equals(elements.item(i).getTextContent()), tag + " order at " + i);
            }
        }
        require(!Files.readString(root.resolve("pom.xml")).contains("<executions>"), "no aggregator bindings");
        require(Files.readString(nativeDir.resolve("m3-build.tsv")).equals(manifest), "kept original manifest");
        String generated = Files.readString(pom);
        Mavenizer.mavenize(root, "g", "1", true);
        require(generated.equals(Files.readString(pom)), "preserved existing profile");
        passed++;
    }

    private static void checksDesignAllowlist() {
        List<String> expected = List.of(
                "m3-requirements",
                "m3-use-cases",
                "m3-nouns",
                "m3-verbs",
                "m3-constraints",
                "m3-hld",
                "m3-domains",
                "m3-services",
                "m3-interfaces",
                "m3-lld",
                "m3-stack",
                "m3-algorithms",
                "m3-donors",
                "m3-compose",
                "m3-faq",
                "m3-contracts",
                "m3-edge-cases",
                "m3-qualify",
                "m3-refine");
        for (boolean expanded : List.of(true, false)) {
            for (var nativePhases : List.of(PolyglotPhases.extension(expanded), PolyglotPhases.mavenizer(expanded))) {
                require(PolyglotPhases.withDesign(nativePhases, false).equals(nativePhases), "legacy order");
                var allowed = PolyglotPhases.withDesign(nativePhases, true);
                require(allowed.subList(0, nativePhases.size()).equals(nativePhases), "retains native order");
                require(allowed.subList(nativePhases.size(), allowed.size()).equals(expected), "all design phases");
            }
        }
        passed++;
    }

    private static void generatesDesignProfile(Path root) throws Exception {
        String manifest = TaskManifest.MAGIC + "\n"
                + "task\tm3-refine\t-\t.\ntask\tm3-publish\t-\t.\ntask\tverify\t-\t.\n"
                + "task\tm3-requirements\t-\t.\ntask\tm3-contracts\t-\t.\ntask\ttest\t-\t.\n";
        Path project = dir(root, "design", "m3-build.tsv", manifest);
        require(Mavenizer.scan(root).isEmpty(), "legacy scan ignores manifest-only folders");
        Mavenizer.mavenize(root, "g", "1", false, false, true);
        require(!Files.exists(project.resolve("pom.xml")), "dry run preserves manifest-only folder");
        Mavenizer.mavenize(root, "g", "1", true, false, true);
        var document = xml(project.resolve("pom.xml"));
        var expected = List.of("test", "m3-requirements", "m3-contracts", "m3-refine");
        for (String tag : List.of("phase", "target")) {
            var elements = document.getElementsByTagName(tag);
            require(elements.getLength() == expected.size(), "no extra native or publishing binding");
            for (int i = 0; i < expected.size(); i++) {
                require(expected.get(i).equals(elements.item(i).getTextContent()), tag + " candidate at " + i);
            }
        }
        require(Files.readString(project.resolve("m3-build.tsv")).equals(manifest), "manifest unchanged");
        require(modules(root.resolve("pom.xml")).equals(List.of("design")), "design module discovered");
        passed++;
    }

    private static void rejectsMalformedDesignManifest(Path root) throws Exception {
        Path project = dir(root, "design", "m3-build.tsv", TaskManifest.MAGIC + "\ntask\tm3-refine\n");
        try {
            Mavenizer.mavenize(project, "g", "1", true, false, true);
            throw new AssertionError("malformed manifest was accepted");
        } catch (IOException expected) {
            require(!Files.exists(project.resolve("pom.xml")), "no project written on invalid manifest");
        }
        passed++;
    }

    private static void detectsEachToolFamily(Path root) throws Exception {
        detectsNodeTools(root);
        detectsCargo(root);
        detectsNativeTools(root);
        detectsPython(root);
        detectsErlangAndPhp(root);
        detectsDotnet(root);
        attachesOnlyDotnetPackages(root);
        detectsJvmBuildTools(root);
        passed++;
    }

    private static void detectsNodeTools(Path root) throws Exception {
        expect(dir(root, "npm", "package.json", "{\"scripts\": {\"build\": \"tsc\", \"test\": \"vitest\"}}", "package-lock.json", "{}"),
                "validate npm-validate npm [ci]", "compile npm-compile npm [run, build]", "test npm-test npm [test]");
        expect(dir(root, "npm-script-braces", "package.json",
                "{\"scripts\": {\"lint\": \"node -e \\\"console.log({})\\\"\", "
                        + "\"build\": \"tsc\", \"test\": \"vitest\"}}"),
                "validate npm-validate npm [install]", "compile npm-compile npm [run, build]", "test npm-test npm [test]");
        expect(dir(root, "npm-script-string-delimiters", "package.json",
                "{\"scripts\": {\"build\": \"node -e \\\"console.log({})\\\"\", \"test\": \"vitest\"}}"),
                "validate npm-validate npm [install]", "compile npm-compile npm [run, build]", "test npm-test npm [test]");
        expect(dir(root, "npm-root-scripts", "package.json",
                "{\"config\":{\"scripts\":{\"lint\":\"eslint .\",\"test\":\"ignored\"}},"
                        + "\"scripts\":{\"lint\":\"node -e \\\"console.log({})\\\"\","
                        + "\"build\":\"tsc\",\"test\":\"vitest\"},"
                        + "\"later\":{\"scripts\":{\"test\":\"ignored\"}}}"),
                "validate npm-validate npm [install]", "compile npm-compile npm [run, build]", "test npm-test npm [test]");
        expect(dir(root, "npm-nested-scripts-only", "package.json",
                "{\"config\":[{\"scripts\":{\"build\":\"ignored\",\"test\":\"ignored\"}}]}"),
                "validate npm-validate npm [install]");
        expect(dir(root, "npm-placeholder", "package.json",
                "{\"scripts\": {\"test\": \"echo \\\"Error: no test specified\\\" && exit 1\"}}"),
                "validate npm-validate npm [install]");
        // A successful test script mentioning the placeholder words is not npm's generated failure.
        expect(dir(root, "npm-nonplaceholder-phrase", "package.json",
                "{\"scripts\":{\"test\":\"node --test && echo no test specified\"}}"),
                "validate npm-validate npm [install]", "test npm-test npm [test]");
        expect(dir(root, "npm-placeholder-exit-zero", "package.json",
                "{\"scripts\":{\"test\":\"echo \\\"Error: no test specified\\\" && exit 0\"}}"),
                "validate npm-validate npm [install]", "test npm-test npm [test]");
        // JSON Unicode escapes in known keys must not suppress existing native build phases.
        String jsonEscape = "\\";
        expect(dir(root, "npm-unicode-test-key", "package.json",
                "{\"scripts\":{\"" + jsonEscape + "u0074est\":\"node --test\"}}"),
                "validate npm-validate npm [install]", "test npm-test npm [test]");
        expect(dir(root, "npm-unicode-build-key", "package.json",
                "{\"scripts\":{\"" + jsonEscape + "u0062uild\":\"tsc\"}}"),
                "validate npm-validate npm [install]", "compile npm-compile npm [run, build]");
        expect(dir(root, "npm-unicode-scripts-key", "package.json",
                "{\"" + jsonEscape + "u0073cripts\":{\"test\":\"node --test\"}}"),
                "validate npm-validate npm [install]", "test npm-test npm [test]");
        expect(dir(root, "npm-unicode-mixed-keys", "package.json",
                "{\"s" + jsonEscape + "u0063ripts\":{\"t" + jsonEscape + "u0065st\":\"node --test\"}}"),
                "validate npm-validate npm [install]", "test npm-test npm [test]");
        // JSON Unicode escape hex digits are case-insensitive, unlike literal JSON key names.
        expect(dir(root, "npm-uppercase-hex-build", "package.json",
                "{\"scripts\":{\"bui" + jsonEscape + "u006Cd\":\"tsc\"}}"),
                "validate npm-validate npm [install]", "compile npm-compile npm [run, build]");
        // Only actual JSON string script values define executable npm build tasks.
        expect(dir(root, "npm-build-null", "package.json", "{\"scripts\":{\"build\":null}}"),
                "validate npm-validate npm [install]");
        expect(dir(root, "npm-build-false", "package.json", "{\"scripts\":{\"build\":false}}"),
                "validate npm-validate npm [install]");
        expect(dir(root, "npm-build-number", "package.json", "{\"scripts\":{\"build\":42}}"),
                "validate npm-validate npm [install]");
        expect(dir(root, "npm-build-array", "package.json", "{\"scripts\":{\"build\":[]}}"),
                "validate npm-validate npm [install]");
        expect(dir(root, "pnpm", "package.json", "{}", "pnpm-lock.yaml", ""), "validate pnpm-validate pnpm [install]");
    }

    private static void detectsCargo(Path root) throws Exception {
        expect(dir(root, "cargo", "Cargo.toml", "[package]"),
                "compile cargo-compile cargo [build]", "test cargo-test @m3:cargo:interpreter:rust [test, --no-fail-fast]",
                "package cargo-package cargo [build, --release]",
                "package cargo-package-2 cargo [package, --allow-dirty, --no-verify]");
        // A lock file makes every step --locked; a virtual workspace has no crate of its own to package.
        expect(dir(root, "cargo-workspace", "Cargo.toml", "[workspace]\nmembers = [\"a\"]\n\n[workspace.package]\n",
                "Cargo.lock", ""),
                "compile cargo-compile cargo [build, --locked]",
                "test cargo-test @m3:cargo:interpreter:rust [test, --no-fail-fast, --locked]",
                "package cargo-package cargo [build, --release, --locked]");
    }

    private static void detectsNativeTools(Path root) throws Exception {
        expect(dir(root, "go", "go.mod", "module x"), "compile go-compile go [build, ./...]", "test go-test go [test, ./...]");
        expect(dir(root, "make", "Makefile", "all:\n\tcc x.c\ntest: all\n\t./x\n"), "compile make-compile make []", "test make-test make [test]");
        expect(dir(root, "make-notest", "Makefile", "all:\n\tcc x.c\n"), "compile make-compile make []");
        expect(dir(root, "cmake", "CMakeLists.txt", "project(x)\nenable_testing()\n"),
                "validate cmake-validate cmake [-S, ., -B, build/cmake, -DCMAKE_EXPORT_COMPILE_COMMANDS=ON]",
                "compile cmake-compile cmake [--build, build/cmake, --config, Debug]",
                "test ctest-test @m3:surefire:interpreter:junit [target/ctest, target/surefire-reports, ctest, "
                        + "--test-dir, build/cmake, -C, Debug, --output-on-failure, --output-junit, "
                        + "../../target/ctest/ctest-junit.xml]");
        expect(dir(root, "cmake-notest", "CMakeLists.txt", "project(x)\n"),
                "validate cmake-validate cmake [-S, ., -B, build/cmake, -DCMAKE_EXPORT_COMPILE_COMMANDS=ON]",
                "compile cmake-compile cmake [--build, build/cmake, --config, Debug]");
    }

    private static void selectsForkLLVMForCMake(Path root) throws Exception {
        Path project = dir(root, "source", "CMakeLists.txt", "project(x LANGUAGES C CXX)\n");
        Path toolchain = Files.createDirectories(root.resolve("fork llvm/bin"));
        String extension = System.getProperty("os.name", "").startsWith("Windows") ? ".exe" : "";
        Path c = Files.writeString(toolchain.resolve("clang" + extension), "fixture clang");
        Path cpp = Files.writeString(toolchain.resolve("clang++" + extension), "fixture clang++");
        String previous = System.getProperty(LlvmCompilerProvider.HOME_PROPERTY);
        String previousPolyglot = System.getProperty(LlvmCompilerProvider.POLYGLOT_HOME_PROPERTY);
        try {
            System.clearProperty(LlvmCompilerProvider.POLYGLOT_HOME_PROPERTY);
            System.setProperty(LlvmCompilerProvider.HOME_PROPERTY, root.resolve("fork llvm").toString());
            expect(project, "validate cmake-validate cmake [-S, ., -B, build/cmake, "
                    + "-DCMAKE_EXPORT_COMPILE_COMMANDS=ON, -DCMAKE_C_COMPILER=" + c.toRealPath()
                    + ", -DCMAKE_CXX_COMPILER=" + cpp.toRealPath() + "]",
                    "compile cmake-compile cmake [--build, build/cmake, --config, Debug]");
            Path output = project.resolve("m3-build.tsv");
            Mavenizer.mavenize(project, "org.example", "1", true);
            String emitted = Files.readString(output);
            require(emitted.contains("arg\tcmake-validate\t-DCMAKE_C_COMPILER=" + c.toRealPath() + "\n")
                    && emitted.contains("arg\tcmake-validate\t-DCMAKE_CXX_COMPILER=" + cpp.toRealPath() + "\n"),
                    "real generated task manifest retains each LLVM executable path as one argument");
            System.setProperty(LlvmCompilerProvider.HOME_PROPERTY, root.resolve("absent").toString());
            System.setProperty(LlvmCompilerProvider.POLYGLOT_HOME_PROPERTY, root.resolve("fork llvm").toString());
            expect(project, "validate cmake-validate cmake [-S, ., -B, build/cmake, "
                    + "-DCMAKE_EXPORT_COMPILE_COMMANDS=ON, -DCMAKE_C_COMPILER=" + c.toRealPath()
                    + ", -DCMAKE_CXX_COMPILER=" + cpp.toRealPath() + "]",
                    "compile cmake-compile cmake [--build, build/cmake, --config, Debug]");
            System.clearProperty(LlvmCompilerProvider.POLYGLOT_HOME_PROPERTY);
            try {
                Mavenizer.steps(project);
                throw new AssertionError("missing LLVM home must fail closed");
            } catch (IOException expected) {
                require(expected.getMessage().contains("LLVM driver not found"), "specific missing LLVM refusal");
            }
        } finally {
            if (previous == null) System.clearProperty(LlvmCompilerProvider.HOME_PROPERTY);
            else System.setProperty(LlvmCompilerProvider.HOME_PROPERTY, previous);
            if (previousPolyglot == null) System.clearProperty(LlvmCompilerProvider.POLYGLOT_HOME_PROPERTY);
            else System.setProperty(LlvmCompilerProvider.POLYGLOT_HOME_PROPERTY, previousPolyglot);
        }
        passed++;
    }

    private static void detectsPython(Path root) throws Exception {
        Path python = dir(root, "python", "pyproject.toml", "[project]\nname='x'\n");
        Files.createDirectories(python.resolve("tests"));
        expect(python, "compile python-compile python [-m, compileall, -q, -x, (node_modules|venv|build|target), .]",
                "test python-test python [-m, unittest, discover, -s, tests, -t, .]");
        expect(dir(root, "pytest", "pyproject.toml", "[tool.pytest.ini_options]\n"),
                "compile python-compile python [-m, compileall, -q, -x, (node_modules|venv|build|target), .]",
                "test python-test python [-m, pytest]");
    }

    private static void detectsErlangAndPhp(Path root) throws Exception {
        // Known native build descriptors only; never guess an Erlang/PHP compiler
        // from an Eclipse nature or from a source file extension.
        Path erlang = dir(root, "erlang", "rebar.config", "{erl_opts, [debug_info]}.\n");
        expect(erlang, "compile rebar3-compile rebar3 [compile]");
        Files.createDirectories(erlang.resolve("test"));
        expect(erlang, "compile rebar3-compile rebar3 [compile]",
                "test rebar3-test rebar3 [eunit]");
        Path php = dir(root, "php", "composer.json", "{\"name\":\"example/app\"}");
        expect(php, "validate composer-validate composer [validate, --no-check-publish]");
        Files.writeString(php.resolve("phpunit.xml"), "<phpunit/>");
        expect(php, "validate composer-validate composer [validate, --no-check-publish]",
                "test composer-test composer [exec, phpunit]");
        expect(dir(root, "phpunit-alone", "phpunit.xml", "<phpunit/>"));

        // Mavenizing may write *only* source-owned POM and strict task manifest;
        // external Rebar3 and Composer processes remain explicitly opt-in.
        var planned = Mavenizer.mavenize(php, "org.example", "1.0-SNAPSHOT", false);
        require(planned.contains("PLAN pom.xml") && planned.contains("PLAN m3-build.tsv"),
                "PHP project Mavenizer plan is read-only");
        require(!Files.exists(php.resolve("pom.xml")) && !Files.exists(php.resolve("vendor")),
                "planning never invokes Composer or downloads packages");
        Mavenizer.mavenize(php, "org.example", "1.0-SNAPSHOT", true);
        String emitted = Files.readString(php.resolve("m3-build.tsv"));
        require(emitted.contains("task\tcomposer-validate\tcomposer\t.\n")
                && emitted.contains("arg\tcomposer-test\tphpunit\n"),
                "native PHP commands preserved as strict argument-vector tasks");
        require(Files.readString(php.resolve("pom.xml")).contains("<id>m3-polyglot</id>"),
                "native language lifecycle activation remains an explicit Maven profile");
        require(!Files.exists(php.resolve("vendor")),
                "Mavenizer never runs Composer install as a side effect");
    }

    private static void detectsDotnet(Path root) throws Exception {
        String dotnetTest = "test dotnet-test @m3:surefire:interpreter:trx [target/dotnet-test-results, "
                + "target/surefire-reports, dotnet, test, --logger, trx, --results-directory, target/dotnet-test-results]";
        String dotnetPack = "package dotnet-package dotnet [pack, --output, target/nuget]";
        expect(dir(root, "dotnet", "App.csproj", "<Project/>"), "validate dotnet-validate dotnet [restore]",
                "compile dotnet-compile dotnet [build]", dotnetTest, dotnetPack);
        expect(dir(root, "fsharp", "Lib.fsproj", "<Project/>", "packages.lock.json", "{}"),
                "validate dotnet-validate dotnet [restore, --locked-mode]", "compile dotnet-compile dotnet [build]",
                dotnetTest, dotnetPack);
        expect(dir(root, "vb", "Old.vbproj", "<Project/>"), "validate dotnet-validate dotnet [restore]",
                "compile dotnet-compile dotnet [build]", dotnetTest, dotnetPack);
        expect(dir(root, "dotnet-lookalike", "App.csproj.user", "<Project/>"));
    }

    /** Runs after detectsDotnet and detectsCargo, which create the folders. */
    private static void attachesOnlyDotnetPackages(Path root) throws Exception {
        List<Mavenizer.Step> dotnet = Mavenizer.steps(root.resolve("dotnet"));
        require(Mavenizer.pom("g", "a", "1", List.of("dotnet"), List.of(), dotnet).contains("<goal>attach</goal>"),
                "a packing .NET folder attaches its NuGet packages in the generated profile");
        require(!Mavenizer.pom("g", "a", "1", List.of("cargo"), List.of(), Mavenizer.steps(root.resolve("cargo")))
                .contains("<goal>attach</goal>"), "other tools attach nothing");
    }

    private static void detectsJvmBuildTools(Path root) throws Exception {
        expect(dir(root, "gradle", "build.gradle.kts", "", "gradlew.bat", ""),
                "compile gradle-compile gradlew [assemble]", "test gradle-test gradlew [test]");
        expect(dir(root, "ant", "build.xml", "<project><target name=\"test\"/></project>"),
                "compile ant-compile ant []", "test ant-test ant [test]");
        require(Mavenizer.steps(Files.createDirectories(root.resolve("empty"))).isEmpty(), "no descriptor, no steps");
        require(Mavenizer.artifactId(Path.of("My App+2")).equals("my-app-2"), "artifactId sanitized");
    }

    private static void mavenizesANestedRepositoryWithoutOverwriting(Path root) throws Exception {
        dir(root, "web", "package.json", "{\"scripts\": {\"test\": \"node t.js\"}}");
        dir(root, "svc", "go.mod", "module svc");
        dir(root, "lib", "pom.xml", "<project/>");
        dir(root.resolve("tools"), "native", "Makefile", "all:\n\techo ok\n");
        dir(root.resolve("web/node_modules"), "dep", "package.json", "{}");
        dir(root, ".hidden", "Cargo.toml", "[package]");
        List<String> plan = Mavenizer.mavenize(root, "org.example", "1.0-SNAPSHOT", false);
        require(plan.equals(List.of("PLAN pom.xml", "MAVEN lib (already a Maven project)", "PLAN svc/pom.xml",
                "PLAN svc/m3-build.tsv", "PLAN tools/pom.xml", "PLAN tools/native/pom.xml", "PLAN tools/native/m3-build.tsv",
                "PLAN web/pom.xml", "PLAN web/m3-build.tsv")), "plan: " + plan);
        require(!Files.exists(root.resolve("pom.xml")) && !Files.exists(root.resolve("web/pom.xml")), "a dry run writes nothing");
        List<String> written = Mavenizer.mavenize(root, "org.example", "1.0-SNAPSHOT", true);
        require(written.stream().filter(line -> line.startsWith("WRITE ")).count() == 8, "written: " + written);
        require(modules(root.resolve("pom.xml")).equals(List.of("lib", "svc", "tools", "web")), "root modules");
        require(modules(root.resolve("tools/pom.xml")).equals(List.of("native")), "intermediate aggregator");
        Document web = xml(root.resolve("web/pom.xml"));
        require(web.getElementsByTagName("artifactId").item(0).getTextContent().equals("web")
                && web.getElementsByTagName("groupId").item(0).getTextContent().equals("org.example")
                && web.getElementsByTagName("packaging").item(0).getTextContent().equals("pom"), "module pom coordinates");
        // A generated POM becomes an actual stock-Maven build only when the
        // operator selects the profile; the default lifecycle remains unchanged.
        require(web.getElementsByTagName("profile").getLength() == 1
                && web.getElementsByTagName("id").item(0).getTextContent().equals("m3-polyglot"),
                "native-language profile exists but is opt-in");
        require(web.getElementsByTagName("activeByDefault").getLength() == 0,
                "native-language execution is never active by default");
        Element plugin = (Element) web.getElementsByTagName("plugin").item(0);
        require(plugin != null
                && plugin.getElementsByTagName("artifactId").item(0).getTextContent()
                        .equals("m3-polyglot-maven-plugin"),
                "generated executions delegate to the original Maven polyglot plugin");
        List<String> bound = new ArrayList<>();
        for (int i = 0; i < web.getElementsByTagName("execution").getLength(); i++) {
            Element execution = (Element) web.getElementsByTagName("execution").item(i);
            bound.add(execution.getElementsByTagName("phase").item(0).getTextContent() + "/"
                    + execution.getElementsByTagName("target").item(0).getTextContent());
        }
        require(bound.equals(List.of("validate/validate", "test/test")),
                "only native steps bind, in Maven lifecycle order: " + bound);
        require(xml(root.resolve("pom.xml")).getElementsByTagName("execution").getLength() == 0,
                "the root aggregator does not run duplicate native tasks");
        require(xml(root.resolve("tools/pom.xml")).getElementsByTagName("execution").getLength() == 0,
                "intermediate aggregators do not run duplicate native tasks");
        require(Files.readString(root.resolve("lib/pom.xml")).equals("<project/>"), "an existing Maven project is untouched");
        TaskManifest manifest = TaskManifest.load(root.resolve("web/m3-build.tsv"));
        require(names(manifest.order("test")).equals(List.of("npm-test", "test")), "phase target runs its own steps only");
        require(names(manifest.order("validate")).equals(List.of("npm-validate", "validate")), "validate target");
        TaskManifest.load(root.resolve("svc/m3-build.tsv"));
        TaskManifest.load(root.resolve("tools/native/m3-build.tsv"));
        require(!Files.exists(root.resolve("web/node_modules/dep/pom.xml")) && !Files.exists(root.resolve(".hidden/pom.xml")),
                "skipped folders are not converted");
        Files.writeString(root.resolve("web/m3-build.tsv"), "edited", StandardCharsets.UTF_8);
        List<String> again = Mavenizer.mavenize(root, "org.example", "1.0-SNAPSHOT", true);
        require(again.stream().noneMatch(line -> line.startsWith("WRITE ")) && again.contains("KEEP web/m3-build.tsv (exists)"),
                "a second run keeps every file: " + again);
        require(Files.readString(root.resolve("web/m3-build.tsv")).equals("edited"), "an edited file is never overwritten");
        require(again.contains("MAVEN lib (already a Maven project)") && again.contains("KEEP pom.xml (exists)"),
                "a mavenized pom is recognised and scanned again; a hand-written one stops the scan: " + again);
        dir(root, "rust", "Cargo.toml", "[package]");
        List<String> grown = Mavenizer.mavenize(root, "org.example", "1.0-SNAPSHOT", true);
        require(grown.contains("WRITE rust/pom.xml") && grown.contains("WRITE rust/m3-build.tsv")
                && grown.contains("MISSING-MODULE rust in pom.xml (the pom is kept; add the module by hand)"),
                "a new sub-project is written and the kept parent names it: " + grown);
        require(modules(root.resolve("pom.xml")).equals(List.of("lib", "svc", "tools", "web")), "the kept root pom is unchanged");
        Path nothing = Files.createDirectories(root.resolve("../nothing"));
        require(Mavenizer.mavenize(nothing, "g", "1", true).get(0).startsWith("NOTHING "), "no build tool found");
        passed++;
    }

    /**
     * The layout of Eclipse buildship (a Gradle build with a wrapper): included projects, buildSrc, a test fixture
     * build under src/test/resources and a sample build with its own settings. All of it is one Gradle build run by
     * the root wrapper; mavenizing it per sub-folder ran Gradle 25+ times, mixed the wrapper with the PATH gradle and
     * turned buildSrc and fixtures into reactor modules.
     */
    private static void mavenizesAGradleMultiProjectBuildAsOneProject(Path root) throws Exception {
        dir(root, ".", "settings.gradle", "include 'core', 'ui'\n", "build.gradle", "", "gradlew", "", "gradlew.bat", "");
        dir(root, "core", "build.gradle", "");
        dir(root, "ui", "build.gradle.kts", "");
        dir(root, "buildSrc", "build.gradle", "");
        dir(root.resolve("core/src/test/resources/sample-projects"), "simple-multimodule", "settings.gradle", "",
                "build.gradle", "");
        dir(root.resolve("samples"), "custom-tapi-model", "settings.gradle.kts", "", "build.gradle.kts", "");
        List<String> plan = Mavenizer.mavenize(root, "org.example", "1.0-SNAPSHOT", false);
        require(plan.equals(List.of("PLAN pom.xml", "PLAN m3-build.tsv")), "one Gradle build, one project: " + plan);
        expect(root, "compile gradle-compile gradlew [assemble]", "test gradle-test gradlew [test]");
        Path standalone = dir(root.resolve(".."), "gradle-standalone", "build.gradle", "");
        dir(standalone, "nested", "settings.gradle", "", "gradlew", "");
        require(Mavenizer.mavenize(standalone, "g", "1", false).equals(List.of("PLAN pom.xml", "PLAN m3-build.tsv",
                "PLAN nested/pom.xml", "PLAN nested/m3-build.tsv")), "a build without settings still finds builds below");
        passed++;
    }

    private static void pointsClangdAtTheCMakeCompileDatabase(Path root) throws Exception {
        dir(root, "native", "CMakeLists.txt", "project(x)\nenable_testing()\n");
        dir(root, "kept", "CMakeLists.txt", "project(y)\n", ".clangd", "CompileFlags:\n  Add: [-Wall]\n");
        dir(root, "crate", "Cargo.toml", "[package]\n");
        List<String> plan = Mavenizer.mavenize(root, "org.example", "1", false);
        require(plan.contains("PLAN native/.clangd") && plan.contains("KEEP kept/.clangd (exists)")
                && plan.stream().noneMatch(line -> line.startsWith("PLAN crate/.clangd")), "plan: " + plan);
        Mavenizer.mavenize(root, "org.example", "1", true);
        require(Files.readString(root.resolve("native/.clangd")).equals("CompileFlags:\n  CompilationDatabase: build/cmake\n"),
                "the .clangd pointer names the configure step's build folder");
        require(Files.readString(root.resolve("kept/.clangd")).equals("CompileFlags:\n  Add: [-Wall]\n"),
                "an existing .clangd (cdt-lsp writes one too) is never replaced");
        crateTasksBindToTheirPhases(root);
        passed++;
    }

    /** The crate folder mavenized beside the CMake ones: tests through the provider, two package steps. */
    private static void crateTasksBindToTheirPhases(Path root) throws Exception {
        TaskManifest crate = TaskManifest.load(root.resolve("crate/m3-build.tsv"));
        require(names(crate.order("test")).equals(List.of("cargo-test", "test"))
                && crate.order("test").get(0).tool().equals(CargoTestProvider.TOOL), "cargo tests run through the provider");
        require(names(crate.order("package")).equals(List.of("cargo-package", "cargo-package-2", "package")),
                "release build and .crate both bind to package");
    }

    private static void neverSkipsATaskWithoutDeclaredInputs(Path project) throws Exception {
        Files.createDirectories(project);
        String jdk = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Files.writeString(project.resolve("Count.java"), "import java.nio.file.*;\npublic class Count { public static void main(String[] a)"
                + " throws Exception { Files.writeString(Path.of(\"runs.log\"), \"run\\n\", StandardOpenOption.CREATE,"
                + " StandardOpenOption.APPEND); } }\n", StandardCharsets.UTF_8);
        Path file = Files.writeString(project.resolve("m3-build.tsv"), TaskManifest.MAGIC + "\n"
                + "task\tcount\t" + jdk + "\t.\narg\tcount\tCount.java\n", StandardCharsets.UTF_8);
        TaskManifest manifest = TaskManifest.load(file);
        for (int i = 0; i < 2; i++) TaskRunner.run(manifest, project, "count", false, Duration.ofSeconds(60), false, true, line -> {});
        require(Files.readAllLines(project.resolve("runs.log")).size() == 2, "a task without declared inputs runs every time");
        require(!Files.exists(project.resolve(".m3/module.m3db")), "and records no reusable module state");
        passed++;
    }

    private static void resolvesBareToolNames(Path folder) throws Exception {
        Files.createDirectories(folder);
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        require(TaskRunner.resolveTool(java, folder).equals(java), "a path is passed unchanged");
        require(TaskRunner.resolveTool("no-such-tool-anywhere", folder).equals("no-such-tool-anywhere"), "an unknown name is unchanged");
        boolean windows = System.getProperty("os.name", "").startsWith("Windows");
        Path wrapper = folder.resolve(windows ? "wrapped.bat" : "wrapped");
        Files.writeString(wrapper, windows ? "@echo off\r\n" : "#!/bin/sh\n", StandardCharsets.UTF_8);
        if (!windows) wrapper.toFile().setExecutable(true);
        require(TaskRunner.resolveTool("wrapped", folder).equals(wrapper.toString()), "a wrapper in the working folder is found first");
        if (windows) {
            Files.writeString(folder.resolve("bare"), "#!/bin/sh\n", StandardCharsets.UTF_8);
            require(TaskRunner.resolveTool("bare", folder).equals("bare"), "on Windows an extensionless script is not a tool");
        }
        passed++;
    }

    private static void expect(Path dir, String... rows) throws IOException {
        List<String> actual = new ArrayList<>();
        for (Mavenizer.Step step : Mavenizer.steps(dir)) actual.add(step.phase() + " " + step.name() + " " + step.tool() + " " + step.args());
        require(actual.equals(List.of(rows)), dir.getFileName() + ": " + actual);
    }

    private static Path dir(Path parent, String name, String... files) throws IOException {
        Path dir = Files.createDirectories(parent.resolve(name));
        for (int i = 0; i < files.length; i += 2) Files.writeString(dir.resolve(files[i]), files[i + 1], StandardCharsets.UTF_8);
        return dir;
    }

    private static List<String> modules(Path pom) throws Exception {
        Document document = xml(pom);
        List<String> result = new ArrayList<>();
        for (int i = 0; i < document.getElementsByTagName("module").getLength(); i++) {
            result.add(document.getElementsByTagName("module").item(i).getTextContent());
        }
        return result;
    }

    private static Document xml(Path file) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        return factory.newDocumentBuilder().parse(file.toFile());
    }

    private static List<String> names(List<TaskManifest.Task> tasks) {
        return tasks.stream().map(TaskManifest.Task::name).toList();
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void erase(Path dir) throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }
}
