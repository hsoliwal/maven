// SPDX-License-Identifier: Apache-2.0
package io.synexia.maven.smart;

import com.synexia.ai.m3.M3LlmInvocationLedger;
import java.io.IOException;
import java.time.Duration;
import java.util.Objects;

/** One-shot local dispatch authority in the trusted proof package. Not a security sandbox. */
final class MavenDispatchAuthority {
    record Dispatch(McpAdviser.Config config, String system, String user, long deadlineNanos) { }
    private final MavenInvocationObservation observation;
    private final MavenInvocationObservation.Roots admitted;
    private final M3LlmInvocationGate.Request request;
    private final M3LlmInvocationGate.GrantWindow window;
    private final M3LlmInvocationLedger ledger;
    private final M3LlmInvocationLedger.Claim claim;
    private final Thread owner = Thread.currentThread();
    private boolean consumed;

    // Only the trusted host package constructs this, inside a reserved gate callback.
    MavenDispatchAuthority(MavenInvocationObservation observation, MavenInvocationObservation.Roots admitted,
            M3LlmInvocationGate.Request request, M3LlmInvocationGate.GrantWindow window,
            M3LlmInvocationLedger ledger, M3LlmInvocationLedger.Claim claim) {
        this.observation = Objects.requireNonNull(observation);
        this.admitted = Objects.requireNonNull(admitted);
        this.request = Objects.requireNonNull(request);
        this.window = Objects.requireNonNull(window);
        this.ledger = Objects.requireNonNull(ledger);
        this.claim = Objects.requireNonNull(claim);
    }

    /** A failed owner-thread attempt burns the authority. The plan alone is never an admission API. */
    synchronized Dispatch consume() throws Exception {
        if (Thread.currentThread() != owner || consumed)
            throw new IOException("MOP_HOLD: foreign or consumed dispatch authority");
        consumed = true;
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("MOP interrupted");
        McpAdviser.Config config = observation.provider();
        Duration timeout = Duration.ofSeconds(config.timeoutSeconds());
        if (window.nanosLeft(timeout) <= 0) throw new IOException("MOP_HOLD: grant expired");
        if (!request.provider().equals(ObservedMavenReceiver.providerId(admitted))
                || !request.binding().equals(ObservedMavenReceiver.require(observation, admitted)))
            throw new IOException("MOP_HOLD: independent identity differs");
        String packet = DurableObservedMavenReceiver.roles(request.system(), request.user());
        if (!claim.acquired() || claim.state() != M3LlmInvocationLedger.State.DISPATCHED
                || !claim.packetRoot().equals(packet))
            throw new IOException("MOP_HOLD: winning claim required");
        // Read actual durable record, not merely in-memory claim status. UNKNOWN here is
        // the expected replay view of a still-owned, forced, nonterminal dispatch claim.
        var recorded = ledger.read(claim.key(), packet);
        if (recorded.state() != M3LlmInvocationLedger.State.UNKNOWN || recorded.candidate().isPresent())
            throw new IOException("MOP_HOLD: claim is not unresolved");
        claim.consumeDispatch(); // same durable winner cannot grant a second physical launch
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("MOP interrupted");
        if (window.nanosLeft(timeout) <= 0) throw new IOException("MOP_HOLD: grant expired");
        Duration cap = timeout.compareTo(window.remainingAtStart()) < 0 ? timeout : window.remainingAtStart();
        return new Dispatch(config, request.system(), request.user(), window.started()+cap.toNanos());
    }
}
