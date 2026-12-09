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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Round 6: a distribution is named by its jars, not by its directory name. */
class DistIdTest {
    private static final String COMMIT = "1ece8252a336701eb3ff5197b6368c70ab715859";
    private static final Map<String, String> SELECTORS =
            new ReportScope(List.of(), List.of(), List.of(), List.of(), null).describe();

    @TempDir
    Path temp;

    private record Result(int status, String out, String err) {}

    private static String sha256(byte[] bytes) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    /** {@return a distribution: boot and lib jars, a jar in lib/ext, files that are not jars, and its DIST_ID} */
    private Path dist(String name) throws IOException {
        Path home = temp.resolve(name);
        write(home.resolve("boot/plexus-classworlds.jar"), "classworlds");
        write(home.resolve("lib/maven-core.jar"), "core");
        write(home.resolve("lib/ext/smart-maven-extension.jar"), "ext");
        write(home.resolve("lib/maven-core.jar.license"), "not a jar");
        write(home.resolve("conf/settings.xml"), "<settings/>");
        DistId.main(
                new String[] {home.toString(), COMMIT, home.resolve(DistId.FILE).toString()});
        return home;
    }

    private Path copy(Path from, String name) throws IOException {
        Path to = temp.resolve(name);
        try (Stream<Path> walk = Files.walk(from)) {
            walk.forEach(path -> {
                try {
                    Files.copy(path, to.resolve(from.relativize(path).toString()));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }
        return to;
    }

    private Path report(String name, Path home, DiagnosticRecord... rows) throws IOException {
        ReportIdentity identity = new ReportIdentity(
                COMMIT,
                DistId.of(home.toString()),
                true,
                false,
                "simple",
                "FLOW",
                "off",
                "sorted",
                CheckoutRoot.TOKEN,
                ReportIdentity.distName(home.toString()),
                temp.toString());
        Path directory = temp.resolve("reports").resolve(name);
        DiagnosticsReport.write(
                directory,
                new DiagnosticsReport.Summary(0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
                SELECTORS,
                identity,
                List.of(new DiagnosticsReport.ModuleStatus("core", "core", "core", "FAILED", false, List.of(), 0, 0)),
                List.of(rows),
                PatternRules.NONE);
        return directory.resolve(DiagnosticsReport.TSV);
    }

    private static DiagnosticRecord root() {
        return new DiagnosticRecord(
                "core",
                "core",
                "compile",
                "javac",
                "F.java",
                1,
                1,
                DiagnosticRecord.ERROR,
                "k",
                "m",
                false,
                null,
                null);
    }

    private static Result compare(Path a, Path b) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int status = DiagnosticsCompare.run(
                new String[] {a.toString(), b.toString()},
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return new Result(status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    @Test
    void digestIsTheShellDefinition() throws Exception {
        Path home = dist("maven-allerrors2-r6");
        List<String> lines = List.of(
                sha256("classworlds".getBytes(StandardCharsets.UTF_8)) + "  boot/plexus-classworlds.jar\n",
                sha256("ext".getBytes(StandardCharsets.UTF_8)) + "  lib/ext/smart-maven-extension.jar\n",
                sha256("core".getBytes(StandardCharsets.UTF_8)) + "  lib/maven-core.jar\n");
        assertEquals(lines, DistId.lines(home), "every jar under boot/ and lib/, by path; no other file");
        String digest = sha256(String.join("", lines).getBytes(StandardCharsets.UTF_8));
        assertEquals(digest, DistId.digest(home));
        assertEquals(
                "commit=" + COMMIT + "\njars.sha256=" + digest + "\n",
                Files.readString(home.resolve(DistId.FILE), StandardCharsets.UTF_8));
        assertEquals(digest, DistId.of(home.toString()));
        assertEquals(digest, DistId.of(home + "/"), "a trailing separator names the same home");
    }

    @Test
    void twoCopiesUnderOtherNamesCompareAndARebuiltDistIsRefused() throws IOException {
        Path r6 = dist("maven-allerrors2-r6");
        Path release = copy(r6, "apache-maven-4.2.0-SNAPSHOT");
        assertEquals(DistId.of(r6.toString()), DistId.of(release.toString()));

        Path a = report("a", r6, root());
        Result same = compare(a, report("b", release, root()));
        assertEquals(DiagnosticsCompare.SAME, same.status(), same.err());
        assertTrue(
                same.out()
                        .startsWith("# maven-all-errors/2 compare: identity.commit=" + COMMIT + "; identity.distId="
                                + DistId.of(r6.toString()) + ";"),
                same.out());
        assertTrue(same.out().lines().noneMatch(line -> line.contains("info.distDir")), "the directory name is info");
        Result different = compare(a, report("c", release, root(), root()));
        assertEquals(DiagnosticsCompare.DIFFERENT, different.status(), different.err());

        Path rebuilt = copy(r6, "maven-allerrors2-r6b");
        write(rebuilt.resolve("lib/maven-core.jar"), "core, rebuilt");
        DistId.main(new String[] {
            rebuilt.toString(), COMMIT, rebuilt.resolve(DistId.FILE).toString()
        });
        assertNotEquals(DistId.of(r6.toString()), DistId.of(rebuilt.toString()));
        Result refused = compare(a, report("d", rebuilt, root()));
        assertEquals(DiagnosticsCompare.REFUSED, refused.status(), refused.out());
        assertTrue(refused.err().contains("refused: dist identity differs: identity.distId A="), refused.err());
    }

    @Test
    void aChangedJarOrAMissingDistIdIsNoIdentity() throws IOException {
        Path r6 = dist("maven-allerrors2-r6");
        Path a = report("a", r6, root());

        Path patched = copy(r6, "patched");
        write(patched.resolve("lib/ext/smart-maven-extension.jar"), "ext, swapped");
        assertEquals(DistId.MODIFIED, DistId.of(patched.toString()));
        Result modified = compare(a, report("m", patched, root()));
        assertEquals(DiagnosticsCompare.REFUSED, modified.status());
        assertTrue(
                modified.err()
                        .contains("refused: B names no distribution content (identity.distId=MODIFIED: its jars"
                                + " differ from its DIST_ID)"),
                modified.err());

        Path bare = copy(r6, "bare");
        Files.delete(bare.resolve(DistId.FILE));
        assertEquals(ReportIdentity.UNKNOWN, DistId.of(bare.toString()));
        assertEquals(ReportIdentity.UNKNOWN, DistId.of(null));
        Result unknown = compare(report("u", bare, root()), a);
        assertEquals(DiagnosticsCompare.REFUSED, unknown.status());
        assertTrue(
                unknown.err().contains("refused: A names no distribution content (identity.distId=unknown)"),
                unknown.err());
    }
}
