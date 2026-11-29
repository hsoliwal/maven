/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import org.apache.maven.api.services.M3ExternalBuildWire;
import org.apache.maven.api.services.M3ExternalBuildService;
import org.apache.maven.api.services.M3ExternalBuildService.Change;
import org.apache.maven.api.services.M3ExternalBuildService.ChangeKind;
import org.apache.maven.api.services.M3ExternalBuildService.Generation;
import org.apache.maven.api.services.M3ExternalBuildService.Reason;
import org.apache.maven.api.services.M3ExternalBuildService.Disposition;
import org.apache.maven.impl.DefaultM3ExternalBuildService;

/** Executes the exact checked-out Maven API and its existing JUnit tests with minimal JUnit adapters. */
public final class IdeWireContractMain {
    private static final String SHA = "a".repeat(64);
    private static int checks;
    private IdeWireContractMain() {}

    @FunctionalInterface
    interface Action { void run() throws Throwable; }

    private static void ok(boolean value, String reason) {
        if (!value) throw new AssertionError(reason);
        checks++;
    }

    private static void invalid(String context, Action action) throws Throwable {
        try { action.run(); }
        catch (IllegalArgumentException | IOException expected) { checks++; return; }
        throw new AssertionError("accepted invalid wire: " + context);
    }

    private static M3ExternalBuildWire.Envelope envelope(List<Change> rows) {
        return new M3ExternalBuildWire.Envelope("eclipse.m2e", "résumé 雪", "INCREMENTAL", true, rows);
    }

    private static void roundtrip(List<Change> rows) throws IOException {
        var original = envelope(rows);
        byte[] before = M3ExternalBuildWire.encode(original);
        var decoded = M3ExternalBuildWire.decode(before);
        ok(original.equals(decoded), "roundtrip envelope lost data");
        ok(Arrays.equals(before, M3ExternalBuildWire.encode(decoded)), "roundtrip changed wire bytes");
    }

    private static int runCheckedOutJUnit() throws Exception {
        Class<?> tests = Class.forName("org.apache.maven.api.services.M3ExternalBuildWireTest");
        var ctor = tests.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object fixture = ctor.newInstance();
        int run = 0;
        for (Method method : tests.getDeclaredMethods()) {
            if (!method.isAnnotationPresent(org.junit.jupiter.api.Test.class)) continue;
            method.setAccessible(true);
            try { method.invoke(fixture); }
            catch (InvocationTargetException error) {
                throw new AssertionError("JUnit method " + method.getName() + " failed", error.getCause());
            }
            run++;
        }
        ok(run >= 7, "expected original 4 + 3 bounded JUnit methods, found=" + run);
        return run;
    }

    public static void main(String[] args) throws Throwable {
        int original = runCheckedOutJUnit();
        roundtrip(List.of());
        roundtrip(List.of(new Change("src/é雪😀.java", ChangeKind.MODIFIED, null)));
        roundtrip(List.of(new Change("src/A.java", ChangeKind.ADDED, null),
                new Change("src/Z.java", ChangeKind.DELETED, null)));

        String header = new String(M3ExternalBuildWire.encode(envelope(List.of())), StandardCharsets.UTF_8);
        invalid("trailing extra LF", () -> M3ExternalBuildWire.decode((header + "\n").getBytes(StandardCharsets.UTF_8)));
        invalid("missing LF", () -> M3ExternalBuildWire.decode(header.substring(0, header.length() - 1).getBytes(StandardCharsets.UTF_8)));
        invalid("unknown schema", () -> M3ExternalBuildWire.decode(header.replace("V1", "V2").getBytes(StandardCharsets.UTF_8)));
        invalid("extra column", () -> M3ExternalBuildWire.decode((header + "change\tADDED\tsrc/A.java\textra\n").getBytes(StandardCharsets.UTF_8)));
        invalid("missing kind", () -> M3ExternalBuildWire.decode((header + "change\t\tsrc/A.java\n").getBytes(StandardCharsets.UTF_8)));
        invalid("missing path", () -> M3ExternalBuildWire.decode((header + "change\tADDED\t\n").getBytes(StandardCharsets.UTF_8)));
        invalid("duplicate paths", () -> M3ExternalBuildWire.decode((header + "change\tADDED\tsrc/A.java\nchange\tMODIFIED\tsrc/A.java\n").getBytes(StandardCharsets.UTF_8)));
        invalid("out of order", () -> M3ExternalBuildWire.decode((header + "change\tADDED\tsrc/Z.java\nchange\tMODIFIED\tsrc/A.java\n").getBytes(StandardCharsets.UTF_8)));
        invalid("CRLF", () -> M3ExternalBuildWire.decode(header.replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8)));
        invalid("malformed UTF8", () -> M3ExternalBuildWire.decode(new byte[] {(byte) 0xc3, 0x28}));

        var max = new ArrayList<Change>(M3ExternalBuildService.MAX_CHANGES);
        for (int i = 0; i < M3ExternalBuildService.MAX_CHANGES; ++i) {
            max.add(new Change("src/" + String.format(Locale.ROOT, "%05d", i) + ".java", ChangeKind.MODIFIED, null));
        }
        roundtrip(max);
        StringBuilder over = new StringBuilder(header);
        for (int i = 0; i <= M3ExternalBuildService.MAX_CHANGES; i++) {
            over.append("change\tADDED\tsrc/").append(String.format(Locale.ROOT, "%05d", i)).append(".java\n");
        }
        invalid("row limit", () -> M3ExternalBuildWire.decode(over.toString().getBytes(StandardCharsets.UTF_8)));
        var massive = new ArrayList<Change>();
        String pad = "x".repeat(2029);
        for (int i = 0; i < 5_000; i++) massive.add(new Change(
                "src/" + String.format(Locale.ROOT, "%05d", i) + pad, ChangeKind.ADDED, null));
        invalid("encoder bound", () -> M3ExternalBuildWire.encode(envelope(massive)));

        Random rng = new Random(20261129L);
        for (int scenario = 0; scenario < 300; scenario++) {
            var changes = new ArrayList<Change>();
            for (int row = 0, count = rng.nextInt(96); row < count; row++) {
                changes.add(new Change("src/" + String.format(Locale.ROOT, "%05d", row)
                                + (rng.nextBoolean() ? "é" : "雪"), ChangeKind.values()[rng.nextInt(3)], null));
            }
            roundtrip(changes);
        }
        var provider = new DefaultM3ExternalBuildService();
        Generation previous = new Generation("eclipse.m2e", "résumé 雪", 8, SHA, SHA, SHA, SHA, true);
        Generation current = new Generation("eclipse.m2e", "résumé 雪", 9, SHA, SHA, SHA, SHA, true);
        var packet = M3ExternalBuildWire.encode(envelope(List.of(new Change("src/A.java", ChangeKind.MODIFIED, null))));
        var delta = provider.assess(M3ExternalBuildWire.bind(M3ExternalBuildWire.decode(packet), previous, current));
        ok(delta.disposition() == Disposition.HOST_DELTA_AVAILABLE, "good change must be advisory");
        ok(!delta.authorizesMavenGoalSkipping(), "IDE event cannot skip Mojo");
        Generation incomplete = new Generation("eclipse.m2e", "résumé 雪", 8, SHA, SHA, SHA, SHA, false);
        var rejected = provider.assess(M3ExternalBuildWire.bind(M3ExternalBuildWire.decode(packet), incomplete, current));
        ok(rejected.disposition() == Disposition.MAVEN_RECONCILIATION, "incomplete baseline must reconcile");
        ok(rejected.reasons().contains(Reason.INCOMPLETE_DELTA), "incomplete baseline reason missing");
        System.out.printf(Locale.ROOT, "M3_IDE_WIRE_EXACT_SOURCE_PASS junit=%d assertions=%d maxRows=%d%n",
                original, checks, max.size());
    }
}
