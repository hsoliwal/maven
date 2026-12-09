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

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The content identity of a Maven distribution. {@value #FILE} at the distribution root names the commit it was built
 * from and the digest of its jars; {@code apache-maven/pom.xml} writes it while it assembles the distribution
 * ({@code write-dist-id}), and the report identity checks it against the jars at the end of every all-errors build
 * ({@link #of(String)}). Two copies of one distribution under different directory names have one identity; a
 * distribution with a rebuilt or replaced jar has another.
 *
 * <p>The digest is the SHA-256 of the lines {@code <SHA-256 of the jar>  <path>\n}, one per {@code *.jar} under
 * {@code boot/} and {@code lib/} (sub-directories included), the path relative to the distribution root with
 * {@code /} separators, lines sorted by path. In a shell:
 *
 * <pre>cd $MAVEN_HOME &amp;&amp; find boot lib -name '*.jar' | LC_ALL=C sort | while read -r f; do
 *   printf '%s  %s\n' "$(sha256sum &lt; "$f" | cut -c1-64)" "$f"; done | sha256sum</pre>
 *
 * <p>Writing the file: {@code java -cp maven-core.jar org.apache.maven.lifecycle.internal.allerrors.DistId
 * <distribution directory> <commit> <DIST_ID file>}.
 */
public final class DistId {
    /** The file at the distribution root. */
    static final String FILE = "DIST_ID";

    /** The key of the commit in {@value #FILE}. */
    static final String COMMIT = "commit";

    /** The key of the jar digest in {@value #FILE}. */
    static final String JARS = "jars.sha256";

    /** The identity of a distribution whose jars no longer have the digest its {@value #FILE} records. */
    static final String MODIFIED = "MODIFIED";

    private static final List<String> ROOTS = List.of("boot", "lib");

    private DistId() {}

    /**
     * Writes {@value #FILE} for an assembled distribution.
     *
     * @param args the distribution directory, the commit, the file to write
     * @throws IOException if the jars cannot be read or the file cannot be written
     */
    public static void main(String[] args) throws IOException {
        if (args.length != 3) {
            throw new IllegalArgumentException("usage: DistId <distribution directory> <commit> <DIST_ID file>");
        }
        Path out = Paths.get(args[2]).toAbsolutePath();
        Files.createDirectories(out.getParent());
        Files.writeString(out, content(args[1], digest(Paths.get(args[0]))), StandardCharsets.UTF_8);
    }

    /** {@return the text of {@value #FILE}: the commit and the jar digest, one {@code key=value} per line} */
    static String content(String commit, String digest) {
        return COMMIT + '=' + ReportIdentity.token(commit) + '\n' + JARS + '=' + digest + '\n';
    }

    /**
     * {@return the identity of the distribution at a Maven home: the jar digest when {@value #FILE} records the same
     * one, {@value #MODIFIED} when it records another, {@code unknown} without a home, a file or a digest}
     */
    static String of(String mavenHome) {
        if (mavenHome == null || mavenHome.isBlank()) {
            return ReportIdentity.UNKNOWN;
        }
        try {
            Path home = Paths.get(mavenHome.trim());
            Path file = home.resolve(FILE);
            if (!Files.isRegularFile(file)) {
                return ReportIdentity.UNKNOWN;
            }
            String recorded = read(file).get(JARS);
            if (recorded == null || recorded.isBlank()) {
                return ReportIdentity.UNKNOWN;
            }
            return recorded.trim().equals(digest(home)) ? recorded.trim() : MODIFIED;
        } catch (IOException | InvalidPathException e) {
            return ReportIdentity.UNKNOWN;
        }
    }

    /** {@return the {@code key=value} lines of a {@value #FILE}} */
    static Map<String, String> read(Path file) throws IOException {
        Properties properties = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            properties.load(in);
        }
        return properties.stringPropertyNames().stream().collect(Collectors.toMap(key -> key, properties::getProperty));
    }

    /**
     * {@return the digest of the jars under {@code boot/} and {@code lib/} of a distribution}
     *
     * @throws IOException if there is no jar or one cannot be read
     */
    static String digest(Path home) throws IOException {
        List<String> lines = lines(home);
        if (lines.isEmpty()) {
            throw new IOException("no *.jar under boot/ or lib/ of " + home);
        }
        MessageDigest total = sha256();
        lines.forEach(line -> total.update(line.getBytes(StandardCharsets.UTF_8)));
        return HexFormat.of().formatHex(total.digest());
    }

    /** {@return one {@code <SHA-256>  <path>\n} line per jar, sorted by path} */
    static List<String> lines(Path home) throws IOException {
        try {
            return ROOTS.stream()
                    .map(home::resolve)
                    .filter(Files::isDirectory)
                    .flatMap(DistId::jars)
                    .map(jar -> home.relativize(jar).toString().replace('\\', '/'))
                    .sorted(Comparator.naturalOrder())
                    .map(path -> hash(home.resolve(path)) + "  " + path + '\n')
                    .toList();
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    private static Stream<Path> jars(Path directory) {
        try (Stream<Path> walk = Files.walk(directory)) {
            return walk
                    .filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".jar"))
                    .toList()
                    .stream();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String hash(Path file) {
        MessageDigest digest = sha256();
        try (InputStream in = new DigestInputStream(Files.newInputStream(file), digest)) {
            in.transferTo(OutputStream.nullOutputStream());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
