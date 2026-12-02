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
package org.apache.maven.api.services;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import org.apache.maven.api.services.M3ExternalBuildService.Change;
import org.apache.maven.api.services.M3ExternalBuildService.ChangeKind;
import org.apache.maven.api.services.M3ExternalBuildService.Generation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Source-owner wire contract; no IDE process or Maven task is executed. */
final class M3ExternalBuildWireTest {
    private static final String A = "a".repeat(64);

    @Test
    void canonicalRoundTripPreservesOriginalChangesAndUtf8() throws Exception {
        var captured = new M3ExternalBuildWire.Envelope(
                "eclipse.m2e",
                "résumé",
                "INCREMENTAL",
                true,
                List.of(
                        new Change("src/A.java", ChangeKind.ADDED, null),
                        new Change("src/é.java", ChangeKind.MODIFIED, null)));
        byte[] original = M3ExternalBuildWire.encode(captured);
        assertTrue(new String(original, StandardCharsets.UTF_8).startsWith("M3-IDE-DELTA-V1\n"));
        assertEquals(captured, M3ExternalBuildWire.decode(original));
        assertArrayEquals(original, M3ExternalBuildWire.encode(M3ExternalBuildWire.decode(original)));
    }

    @Test
    void missingAndUntrustedContextCanNeverBecomeACompleteDelta() throws Exception {
        var host = new M3ExternalBuildWire.Envelope(
                "eclipse.m2e", "example", "AUTO", false, List.of(new Change("src/A.java", ChangeKind.MODIFIED, null)));
        Generation previous = generation(1, true);
        var request = M3ExternalBuildWire.bind(host, previous, generation(2, true));
        assertFalse(request.current().deltaComplete());
        assertEquals(1, request.changes().size());
        assertEquals(previous, request.previous());
        assertFalse(M3ExternalBuildWire.bind(host, previous, generation(2, false))
                .current()
                .deltaComplete());
    }

    @Test
    void foreignOwnerOrInvalidOrderingCannotRebindIdentity() {
        var host = new M3ExternalBuildWire.Envelope("eclipse.m2e", "example", "AUTO", true, List.of());
        assertThrows(
                IllegalArgumentException.class,
                () -> M3ExternalBuildWire.bind(
                        host, null, new Generation("visualstudio.msbuild", "example", 1, A, A, A, A, true)));
        assertThrows(
                IllegalArgumentException.class,
                () -> new M3ExternalBuildWire.Envelope(
                        "eclipse.m2e",
                        "example",
                        "INCREMENTAL",
                        true,
                        List.of(
                                new Change("z.java", ChangeKind.ADDED, null),
                                new Change("a.java", ChangeKind.MODIFIED, null))));
        assertThrows(
                IllegalArgumentException.class,
                () -> new M3ExternalBuildWire.Envelope("eclipse.m2e", "example", "FULL", true, List.of()));
        assertThrows(
                IllegalArgumentException.class,
                () -> new M3ExternalBuildWire.Envelope(
                        "eclipse.m2e",
                        "example",
                        "INCREMENTAL",
                        true,
                        List.of(new Change("a.java", ChangeKind.MODIFIED, A))));
    }

    @Test
    void malformedSchemaRowsEncodingAndLineEndingsRefuse() {
        var envelope = new M3ExternalBuildWire.Envelope(
                "eclipse.m2e", "example", "AUTO", true, List.of(new Change("src/a.java", ChangeKind.ADDED, null)));
        byte[] valid = M3ExternalBuildWire.encode(envelope);
        for (String invalid : List.of(
                "\ufeff" + new String(valid, StandardCharsets.UTF_8),
                new String(valid, StandardCharsets.UTF_8).replace("M3-IDE-DELTA-V1", "M3-IDE-DELTA-V2"),
                new String(valid, StandardCharsets.UTF_8).replace("complete\ttrue", "complete\tTRUE"),
                new String(valid, StandardCharsets.UTF_8).replace("src/a.java", "../escape.java"),
                new String(valid, StandardCharsets.UTF_8).replace("change\tADDED", "change\tUNKNOWN"),
                new String(valid, StandardCharsets.UTF_8).replace("\n", "\r\n"))) {
            assertThrows(
                    IOException.class, () -> M3ExternalBuildWire.decode(invalid.getBytes(StandardCharsets.UTF_8)));
        }
        assertThrows(IOException.class, () -> M3ExternalBuildWire.decode(new byte[] {(byte) 0xc3, 0x28}));
        assertThrows(IOException.class, () -> M3ExternalBuildWire.decode(new byte[0]));
    }

    @Test
    void acceptsMaximumBoundedRowsAndRejectsTheNextRow() throws Exception {
        var rows = new ArrayList<Change>(M3ExternalBuildService.MAX_CHANGES);
        for (int index = 0; index < M3ExternalBuildService.MAX_CHANGES; index++) {
            rows.add(new Change(
                    "src/" + String.format(Locale.ROOT, "%05d", index) + ".java", ChangeKind.MODIFIED, null));
        }
        var envelope = new M3ExternalBuildWire.Envelope("eclipse.m2e", "project", "AUTO", true, rows);
        byte[] packet = M3ExternalBuildWire.encode(envelope);
        assertEquals(
                M3ExternalBuildService.MAX_CHANGES, M3ExternalBuildWire.decode(packet).changes().size());
        String beyond = new String(packet, StandardCharsets.UTF_8) + "change\tMODIFIED\tsrc/65536.java\n";
        assertThrows(IOException.class, () -> M3ExternalBuildWire.decode(beyond.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void refusesOversizedHeadersRowsAndExtraColumns() {
        var empty = new M3ExternalBuildWire.Envelope("eclipse.m2e", "project", "AUTO", true, List.of());
        String header = new String(M3ExternalBuildWire.encode(empty), StandardCharsets.UTF_8);
        String largeHeader = "M3-IDE-DELTA-V1\nprovider\t"
                + "x".repeat(5_000)
                + "\n"
                + header.substring(header.indexOf("project64\t"));
        assertThrows(
                IOException.class, () -> M3ExternalBuildWire.decode(largeHeader.getBytes(StandardCharsets.UTF_8)));
        String largeRow = header + "change\tMODIFIED\t" + "x".repeat(5_000) + "\n";
        assertThrows(IOException.class, () -> M3ExternalBuildWire.decode(largeRow.getBytes(StandardCharsets.UTF_8)));
        String extraColumn = header + "change\tADDED\tsrc/A.java\tother\n";
        assertThrows(
                IOException.class, () -> M3ExternalBuildWire.decode(extraColumn.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void refusesOversizedOutputBeforeMaterializingEntirePacket() {
        var rows = new ArrayList<Change>();
        String padding = "x".repeat(2_029);
        for (int index = 0; index < 5_000; index++) {
            rows.add(new Change(
                    "src/" + String.format(Locale.ROOT, "%05d", index) + padding, ChangeKind.ADDED, null));
        }
        var envelope = new M3ExternalBuildWire.Envelope("eclipse.m2e", "project", "AUTO", true, rows);
        assertThrows(IllegalArgumentException.class, () -> M3ExternalBuildWire.encode(envelope));
    }

    @Test
    void deterministicRandomizedRoundTripIsByteCanonical() throws Exception {
        Random random = new Random(20261129L);
        for (int scenario = 0; scenario < 300; scenario++) {
            List<Change> rows = new ArrayList<>();
            int count = random.nextInt(96);
            for (int index = 0; index < count; index++) {
                String relativePath = "src/" + String.format(Locale.ROOT, "%05d", index)
                        + (random.nextBoolean() ? "é" : "雪");
                rows.add(new Change(relativePath, ChangeKind.values()[random.nextInt(3)], null));
            }
            var original = new M3ExternalBuildWire.Envelope("eclipse.m2e", "résumé 雪", "AUTO", true, rows);
            byte[] serialized = M3ExternalBuildWire.encode(original);
            var decoded = M3ExternalBuildWire.decode(serialized);
            assertEquals(original, decoded);
            assertArrayEquals(serialized, M3ExternalBuildWire.encode(decoded));
        }
    }

    @Test
    void refusesOversizedOwnerListWithoutAccessingAnyChange() {
        List<Change> untrusted = new AbstractList<>() {
            @Override
            public int size() {
                return M3ExternalBuildService.MAX_CHANGES + 1;
            }

            @Override
            public Change get(int index) {
                throw new AssertionError("oversized list must not be traversed or copied");
            }
        };
        assertThrows(
                IllegalArgumentException.class,
                () -> new M3ExternalBuildWire.Envelope("eclipse.m2e", "project", "AUTO", true, untrusted));
    }

    @Test
    void refusesInconsistentOwnerListWhoseCopyExceedsReportedSize() {
        Change entry = new Change("src/A.java", ChangeKind.ADDED, null);
        List<Change> untrusted = new AbstractList<>() {
            @Override
            public int size() {
                return 1;
            }

            @Override
            public Change get(int index) {
                if (index == 0) {
                    return entry;
                }
                throw new IndexOutOfBoundsException();
            }

            @Override
            public Object[] toArray() {
                Object[] actual = new Object[M3ExternalBuildService.MAX_CHANGES + 1];
                Arrays.fill(actual, entry);
                return actual;
            }
        };
        assertEquals(M3ExternalBuildService.MAX_CHANGES + 1, List.copyOf(untrusted).size());
        var refused = assertThrows(
                IllegalArgumentException.class,
                () -> new M3ExternalBuildWire.Envelope("eclipse.m2e", "project", "AUTO", true, untrusted));
        assertEquals("external delta row budget exceeded", refused.getMessage());
    }

    private static Generation generation(long number, boolean complete) {
        return new Generation("eclipse.m2e", "example", number, A, A, A, A, complete);
    }
}
