// SPDX-License-Identifier: Apache-2.0
package io.synexia.maven.smart;

import java.io.IOException;
import java.util.Objects;

/** Existing grant owner remains authoritative. This adapter only binds independently observed bytes. */
final class ObservedMavenReceiver {
    private ObservedMavenReceiver() { }
    static M3LlmInvocationGate.Binding binding(MavenInvocationObservation.Roots r) {
        return new M3LlmInvocationGate.Binding(r.policy(), r.plan(), r.inventory(), r.source(), r.contract(), r.pattern());
    }
    static M3LlmInvocationGate.Binding require(MavenInvocationObservation observation,
            MavenInvocationObservation.Roots admitted) throws IOException {
        var observed = observation.observe();
        if (!Objects.equals(admitted, observed)) throw new IOException("admitted observation drift");
        return binding(observed);
    }
    /** Host registration ID commits the already admitted local provider root into Request and role hash. */
    static String providerId(MavenInvocationObservation.Roots admitted) {
        Objects.requireNonNull(admitted, "admitted");
        if (admitted.provider() == null || !admitted.provider().matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("provider SHA-256 root required");
        return "local.sha256." + admitted.provider();
    }

}
