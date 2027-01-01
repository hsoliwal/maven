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
package org.apache.maven.plugin.compiler;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LintAllSourceEvidenceTest {
    @TempDir
    Path workspace;

    @Test
    void recordsOnlySelectedPathsAndExactBytesInDeterministicOrder() throws Exception {
        Path z = javaSource("z", "class Z {}\n");
        Path a = javaSource("a", "class A {}\n");
        javaSource("other", "class Other {}\n");
        Set<File> files = new LinkedHashSet<>();
        files.add(z.toFile());
        files.add(a.toFile());

        String observed = new LintAllSourceEvidence(workspace, () -> files, true).finish();
        String before = prefixRow(observed, "# source-boundary\tbefore\t");
        String after = prefixRow(observed, "# source-boundary\tafter\t");
        assertEquals(before.replace("\tbefore\t", "\tafter\t"), after);
        assertTrue(before.startsWith("# source-boundary\tbefore\tRECORDED\t2\t22\t"), observed);
        String path =
                Base64.getUrlEncoder().withoutPadding().encodeToString("a/Leaf.java".getBytes(StandardCharsets.UTF_8));
        String source = prefixRow(observed, "# source-file\tbefore\t");
        StringBuilder expected = new StringBuilder();
        for (byte value : MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(a))) {
            expected.append(String.format("%02x", value & 0xff));
        }
        assertEquals("# source-file\tbefore\t" + path + "\t11\t" + expected, source);
        assertFalse(observed.contains(Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString("other/Leaf.java".getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    void detectsSourceByteChangesAtSameLengthAndRestoredTimestamp() throws Exception {
        Path file = javaSource("first", "class Aa {}\n");
        BasicFileAttributes initial = Files.readAttributes(file, BasicFileAttributes.class);
        LintAllSourceEvidence evidence =
                new LintAllSourceEvidence(workspace, () -> Collections.singleton(file.toFile()), true);
        Files.write(file, "class Bb {}\n".getBytes(StandardCharsets.UTF_8));
        Files.setLastModifiedTime(file, initial.lastModifiedTime());
        assertTrue(evidence.finish().contains("\tSOURCE_BYTES_CHANGED\n"));
    }

    @Test
    void distinguishesFileReplacementFromByteEquality() throws Exception {
        Path file = javaSource("initial", "class Leaf {}\n");
        Path replacement = javaSource("replacement", "class Leaf {}\n");
        Object initialKey =
                Files.readAttributes(file, BasicFileAttributes.class).fileKey();
        LintAllSourceEvidence evidence =
                new LintAllSourceEvidence(workspace, () -> Collections.singleton(file.toFile()), true);
        Files.move(replacement, file, StandardCopyOption.REPLACE_EXISTING);
        Object replacementKey =
                Files.readAttributes(file, BasicFileAttributes.class).fileKey();
        String status = initialKey == null || replacementKey == null
                ? "MATCHED_BYTES_FILE_KEYS_UNAVAILABLE"
                : "SOURCE_FILE_REPLACED";
        assertTrue(evidence.finish().contains("\t" + status + "\n"));
    }

    @Test
    void identifiesChangedMembershipAndUnverifiedBoundaries() throws Exception {
        Path before = javaSource("before", "class Leaf {}\n");
        Path after = javaSource("after", "class Leaf {}\n");
        AtomicReference<Set<File>> selection = new AtomicReference<>(Collections.singleton(before.toFile()));
        LintAllSourceEvidence observed = new LintAllSourceEvidence(workspace, selection::get, true);
        selection.set(Collections.singleton(after.toFile()));
        assertTrue(observed.finish().contains("\tSOURCE_SET_CHANGED\n"));
        Files.delete(after);
        assertTrue(observed.finish().contains("# source-boundary\tafter\tSOURCE_INPUT_UNREADABLE\t"));
        assertTrue(new LintAllSourceEvidence(workspace, Collections::emptySet, true)
                .finish()
                .contains("\tNO_EXPLICIT_SOURCE_LIST\t"));
        assertTrue(new LintAllSourceEvidence(workspace, selection::get, false)
                .finish()
                .contains("\tUNSUPPORTED_COMPILER\t"));
        assertTrue(new LintAllSourceEvidence(workspace.resolve("before"), selection::get, true)
                .finish()
                .contains("\tUNVERIFIED_SOURCE_PATH\t"));
    }

    private Path javaSource(String dir, String source) throws Exception {
        Path path = workspace.resolve(dir).resolve("Leaf.java");
        Files.createDirectories(path.getParent());
        return Files.write(path, source.getBytes(StandardCharsets.UTF_8));
    }

    private static String prefixRow(String evidence, String prefix) {
        for (String line : evidence.split("\n")) {
            if (line.startsWith(prefix)) {
                return line;
            }
        }
        throw new AssertionError("No row with prefix " + prefix + " in " + evidence);
    }
}
