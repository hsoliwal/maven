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
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import org.apache.maven.api.services.M3ExternalBuildService.Change;
import org.apache.maven.api.services.M3ExternalBuildService.ChangeKind;
import org.apache.maven.api.services.M3ExternalBuildWire;
import org.apache.maven.api.services.M3ExternalBuildWireBaseline;

/** Differential oracle against the exact pre-optimization Maven wire source. */
public final class OriginalWireParityMain {
    private static int compared;
    private OriginalWireParityMain() {}

    private static void equal(boolean okay, String description) {
        if (!okay) {
            throw new AssertionError(description + " at comparison " + compared);
        }
    }

    private static void test(byte[] packet) {
        M3ExternalBuildWire.Envelope actual = null;
        M3ExternalBuildWireBaseline.Envelope baseline = null;
        IOException actualError = null;
        IOException baselineError = null;
        try {
            actual = M3ExternalBuildWire.decode(packet);
        } catch (IOException error) {
            actualError = error;
        }
        try {
            baseline = M3ExternalBuildWireBaseline.decode(packet);
        } catch (IOException error) {
            baselineError = error;
        }
        equal((actualError == null) == (baselineError == null),
                "decode acceptance differs from pinned original Maven implementation");
        if (actualError == null) {
            equal(actual.providerId().equals(baseline.providerId()), "provider mismatch");
            equal(actual.projectId().equals(baseline.projectId()), "project mismatch");
            equal(actual.buildKind().equals(baseline.buildKind()), "build kind mismatch");
            equal(actual.deltaComplete() == baseline.deltaComplete(), "completeness mismatch");
            equal(actual.changes().equals(baseline.changes()), "change rows mismatch");
            equal(Arrays.equals(M3ExternalBuildWire.encode(actual),
                    M3ExternalBuildWireBaseline.encode(baseline)), "canonical output differs");
        }
        compared++;
    }

    private static M3ExternalBuildWire.Envelope envelope(Random rng, int count) {
        List<Change> changes = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            String path = "src/" + String.format(Locale.ROOT, "%05d", index)
                    + (rng.nextBoolean() ? "é" : "雪")
                    + (rng.nextBoolean() ? "😀" : "") + ".java";
            changes.add(new Change(path, ChangeKind.values()[rng.nextInt(3)], null));
        }
        return new M3ExternalBuildWire.Envelope("eclipse.m2e", "résumé 雪", "AUTO", true, changes);
    }

    private static M3ExternalBuildWireBaseline.Envelope baselineEnvelope(
            M3ExternalBuildWire.Envelope current) {
        return new M3ExternalBuildWireBaseline.Envelope(
                current.providerId(), current.projectId(), current.buildKind(),
                current.deltaComplete(), current.changes());
    }

    public static void main(String[] ignored) throws Exception {
        Random rng = new Random(20261129L);
        for (int scenario = 0; scenario < 800; scenario++) {
            M3ExternalBuildWire.Envelope original = envelope(rng, rng.nextInt(96));
            byte[] packet = M3ExternalBuildWire.encode(original);
            equal(Arrays.equals(packet, M3ExternalBuildWireBaseline.encode(baselineEnvelope(original))),
                    "new encoder changed original protocol bytes");
            test(packet);
            for (int mutation = 0; mutation < 6; mutation++) {
                byte[] corrupt = Arrays.copyOf(packet, packet.length);
                int index = rng.nextInt(corrupt.length);
                corrupt[index] ^= (byte) (1 << rng.nextInt(7));
                test(corrupt);
            }
        }
        var good = envelope(rng, 2);
        String valid = new String(M3ExternalBuildWire.encode(good), StandardCharsets.UTF_8);
        test((valid + "\n").getBytes(StandardCharsets.UTF_8));
        test(valid.replace("change\t", "change\tOTHER\t").getBytes(StandardCharsets.UTF_8));
        test(valid.replace("src/", "src/../").getBytes(StandardCharsets.UTF_8));
        test(valid.replace("complete\ttrue", "complete\tTRUE").getBytes(StandardCharsets.UTF_8));
        test(valid.replace("M3-IDE-DELTA-V1", "M3-IDE-DELTA-V2").getBytes(StandardCharsets.UTF_8));
        test(new byte[] {(byte) 0xc3, 0x28});
        System.out.printf(Locale.ROOT, "M3_IDE_BASELINE_DIFFERENTIAL_PASS comparisons=%d seed=20261129%n", compared);
    }
}
