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

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Round 9 (E): errors that rest on a supertype, argument or parameter type erroneous because of a failed upstream. */
class SupertypeCascadeTest {
    private static final String UPSTREAM = "upstream";
    private static final String COMMIT = "85105a2a46bbf856fb01fb80ad5135a80fa55d28";

    @TempDir
    Path temp;

    private static final String A = String.join(
            "\n",
            "package p;",
            "",
            "import q.Missing;",
            "",
            "final class A implements Missing {",
            "    @Override",
            "    public void run() {}",
            "}",
            "",
            "final class B implements Runnable {",
            "    @Override",
            "    public void run() {}",
            "",
            "    @Override",
            "    public void stop() {}",
            "}",
            "",
            "final class C {",
            "    Object o = new Missing() {",
            "        @Override",
            "        public void go() {}",
            "    };",
            "}",
            "",
            "abstract class Base {",
            "    abstract void m();",
            "}",
            "",
            "final class D extends Base implements Missing {}",
            "",
            "final class E extends Base {}",
            "",
            "final class G implements Gone {",
            "    @Override",
            "    public void run() {}",
            "}",
            "");

    private static final String T = "package p;\n\nimport q.Missing;\n\nfinal class T {\n"
            + "\tstatic final class N implements Missing {\n\t\t@Override\n\t\tpublic void run() {}\n\t}\n}\n";

    private static final String R = String.join(
            "\n",
            "package p;",
            "",
            "import q.Catalog;",
            "import q.Converter;",
            "import q.Transpiler;",
            "",
            "final class R {",
            "    private final Object value;",
            "",
            "    R(Catalog catalog, Converter converter) {",
            "        this(new Transpiler(catalog, converter), \"x\");",
            "    }",
            "",
            "    R(Transpiler transpiler, String name) {",
            "        this.value = transpiler;",
            "    }",
            "",
            "    R(int a) {",
            "        this(a);",
            "    }",
            "}",
            "");

    /**
     * Compiles the sources with javac and returns its errors as records: an unresolved symbol of package {@code q}
     * CASCADE (as {@link CascadeClassifier} marks a symbol of a failed upstream module), {@code Gone} a root.
     */
    private List<CascadeClassifier.Classified> compile(Map<String, String> sources) throws IOException {
        Path root = temp.resolve("src");
        List<Path> files = new ArrayList<>();
        for (Map.Entry<String, String> source : sources.entrySet()) {
            Path file = root.resolve(source.getKey());
            Files.createDirectories(file.getParent());
            Files.writeString(file, source.getValue(), StandardCharsets.UTF_8);
            files.add(file);
        }
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager manager =
                javac.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
            List<String> options =
                    List.of("-d", temp.resolve("classes").toString(), "-proc:none", "-XDshould-stop.ifError=FLOW");
            javac.getTask(null, manager, diagnostics, options, null, manager.getJavaFileObjectsFromPaths(files))
                    .call();
        }
        List<CascadeClassifier.Classified> records = new ArrayList<>();
        for (Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
            if (d.getSource() == null) {
                continue;
            }
            String message = d.getMessage(Locale.ROOT);
            String file =
                    root.relativize(Path.of(d.getSource().toUri())).toString().replace('\\', '/');
            boolean upstream = d.getCode().startsWith("compiler.err.cant.resolve") && !message.contains("Gone")
                    || d.getCode().equals("compiler.err.doesnt.exist");
            DiagnosticRecord record = new DiagnosticRecord(
                    "m",
                    "m",
                    "compile",
                    "javac",
                    file,
                    (int) d.getLineNumber(),
                    (int) d.getColumnNumber(),
                    DiagnosticRecord.ERROR,
                    d.getCode(),
                    message,
                    upstream,
                    null,
                    null);
            records.add(new CascadeClassifier.Classified(record, upstream ? UPSTREAM : null, upstream ? "q" : null));
        }
        return records;
    }

    private List<String> marked(List<CascadeClassifier.Classified> before, List<CascadeClassifier.Classified> after) {
        assertEquals(before.size(), after.size());
        List<String> marked = new ArrayList<>();
        for (int i = 0; i < before.size(); i++) {
            DiagnosticRecord record = after.get(i).record();
            if (!before.get(i).record().cascade() && record.cascade()) {
                assertEquals(UPSTREAM, after.get(i).suspect(), "the cause of the CASCADE record it rests on");
                assertEquals("q", after.get(i).token());
                marked.add(record.file() + ":" + record.line() + ":" + record.column() + " " + record.code());
            } else {
                assertEquals(before.get(i), after.get(i), "unchanged");
            }
        }
        return marked;
    }

    @Test
    void marksOnlyErrorsThatRestOnAnUpstreamErroneousType() throws IOException {
        List<CascadeClassifier.Classified> before = compile(Map.of("p/A.java", A, "p/T.java", T, "p/R.java", R));
        List<String> candidates = before.stream()
                .map(CascadeClassifier.Classified::record)
                .filter(r -> SupertypeCascade.CODES.contains(r.code()))
                .map(r -> r.file() + ":" + r.line() + ":" + r.column() + " " + r.code())
                .sorted()
                .toList();
        assertEquals(
                List.of(
                        "p/A.java:14:5 " + SupertypeCascade.OVERRIDE,
                        "p/A.java:20:9 " + SupertypeCascade.OVERRIDE,
                        "p/A.java:29:7 " + SupertypeCascade.ABSTRACT,
                        "p/A.java:31:7 " + SupertypeCascade.ABSTRACT,
                        "p/A.java:34:5 " + SupertypeCascade.OVERRIDE,
                        "p/A.java:6:5 " + SupertypeCascade.OVERRIDE,
                        "p/R.java:11:9 " + SupertypeCascade.RECURSIVE,
                        "p/R.java:19:9 " + SupertypeCascade.RECURSIVE,
                        "p/T.java:7:17 " + SupertypeCascade.OVERRIDE),
                candidates,
                "what javac 21 reports");

        Path root = temp.resolve("src");
        Function<DiagnosticRecord, Path> source = r -> root.resolve(r.file());
        List<CascadeClassifier.Classified> after = new SupertypeCascade().apply(before, DiagnosticRecord::code, source);

        assertEquals(
                List.of(
                        "p/A.java:20:9 " + SupertypeCascade.OVERRIDE,
                        "p/A.java:29:7 " + SupertypeCascade.ABSTRACT,
                        "p/A.java:6:5 " + SupertypeCascade.OVERRIDE,
                        "p/R.java:11:9 " + SupertypeCascade.RECURSIVE,
                        "p/T.java:7:17 " + SupertypeCascade.OVERRIDE),
                marked(before, after).stream().sorted().toList(),
                "A (implements), C (anonymous), D (abstract), N (tab-indented), R(Catalog, Converter) (arguments);"
                        + " not B, E: resolved supertypes; G: Gone is a root; R(int): no erroneous type in its"
                        + " argument or in the parameters of a constructor of that arity");
    }

    @Test
    void anUnreadableSourceOrAnotherCodeMarksNothing() throws IOException {
        List<CascadeClassifier.Classified> before = compile(Map.of("p/A.java", A));
        List<CascadeClassifier.Classified> gone =
                new SupertypeCascade().apply(before, DiagnosticRecord::code, r -> temp.resolve("none.java"));
        assertEquals(before, gone, "no source");
        List<CascadeClassifier.Classified> unknown = new SupertypeCascade()
                .apply(before, r -> null, r -> temp.resolve("src").resolve(r.file()));
        assertEquals(before, unknown, "no code");
    }

    @Test
    void varargsConstructorsTakeTheirArityOrMore() throws IOException {
        Path file = temp.resolve("V.java");
        Files.writeString(
                file,
                "class V {\n    V(Missing... all) {}\n    V(int a, int b) {\n        this(a, b);\n    }\n}\n",
                StandardCharsets.UTF_8);
        List<long[]> spans =
                new SupertypeCascade().spans(file, SupertypeCascade.RECURSIVE, SupertypeCascade.position(4, 9));
        assertTrue(
                spans.stream().anyMatch(s -> s[0] == SupertypeCascade.position(2, 7)),
                "the varargs constructor takes two arguments");
        assertFalse(spans.isEmpty());
    }

    @Test
    void identityRecordsItAndCompareRefusesMixedStates() {
        ReportIdentity off = new ReportIdentity(
                COMMIT, "5eed", true, false, "simple", "FLOW", "off", "sorted", CheckoutRoot.TOKEN, null, null);
        ReportIdentity on = new ReportIdentity(
                COMMIT,
                "5eed",
                true,
                false,
                "simple",
                "FLOW",
                "off",
                "sorted",
                CheckoutRoot.TOKEN,
                null,
                null,
                false,
                true);
        assertFalse(off.pairs().containsKey(ReportIdentity.SUPERTYPE_CASCADE), "written only when on");
        assertEquals("true", on.pairs().get(ReportIdentity.SUPERTYPE_CASCADE));
        List<String> refusals = DiagnosticsCompare.refusals(off.pairs(), on.pairs(), new ArrayList<>());
        assertEquals(
                List.of("supertype cascades differ: identity.supertypeCascade A=false B=true (it marks rows CASCADE"
                        + " that are roots without it)"),
                refusals);
        assertEquals(List.of(), DiagnosticsCompare.refusals(on.pairs(), on.pairs(), null));
    }
}
