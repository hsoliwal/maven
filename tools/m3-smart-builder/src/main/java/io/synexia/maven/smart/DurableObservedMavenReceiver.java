// SPDX-License-Identifier: Apache-2.0
// Derived from Synexia MopDurableInvocation and ObservedMavenReceiver; see PROVENANCE.tsv.
package io.synexia.maven.smart;

import com.synexia.ai.m3.M3LlmInvocationLedger;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Host-only proof composition. No raw transport, fallback, or promotion authority. */
final class DurableObservedMavenReceiver {
    record Outcome(String workKey, String packetRoot, M3LlmInvocationGate.Candidate candidate) { }
    private static final class Attempt {
        final String key;
        M3LlmInvocationLedger.Claim claim;
        String packet;
        byte[] reply;
        M3LlmInvocationGate.GrantWindow window;
        boolean entered;
        Attempt(String key) { this.key = key; }
    }
    private final ThreadLocal<Attempt> active = new ThreadLocal<>();
    private final M3LlmInvocationLedger ledger;
    private final MavenInvocationObservation observation;
    private final MavenInvocationObservation.Roots admitted;
    private final String provider;
    private final Duration configuredTimeout;
    private final M3LlmInvocationGate gate;

    DurableObservedMavenReceiver(String runId, MavenInvocationObservation observation,
            MavenInvocationObservation.Roots admitted, M3LlmInvocationLedger ledger,
            Map<String, M3LlmInvocationGate.Residue> residues, Instant expiry, int credits, Clock clock)
            throws IOException {
        this.observation = Objects.requireNonNull(observation);
        this.admitted = Objects.requireNonNull(admitted);
        this.ledger = Objects.requireNonNull(ledger);
        provider = ObservedMavenReceiver.providerId(admitted);
        configuredTimeout = Duration.ofSeconds(observation.provider().timeoutSeconds());
        // The trusted host supplies previously admitted roots; observation must match them.
        var binding = ObservedMavenReceiver.require(observation, admitted);
        gate = new M3LlmInvocationGate(runId, binding, residues, Map.of(provider,
                (M3LlmInvocationGate.DeadlineTransport) this::exchange), expiry, credits, clock);
    }
    M3LlmInvocationGate.Permit rootPermit() { return gate.rootPermit(); }
    M3LlmInvocationGate.Permit delegate(M3LlmInvocationGate.Permit parent, Set<String> residues,
            Instant expiry, int credits) {
        return gate.delegate(parent, residues, Set.of(provider), expiry, credits);
    }
    void revoke(M3LlmInvocationGate.Permit permit) { gate.revoke(permit); }

    /** Same-JVM receiving boundary. Neither CLI options nor a prompt can mint a permit. */
    Outcome invokeBuildHook(Path project, Path selected, McpAdviser.Config config,
            M3LlmInvocationGate.Permit permit, String stableWorkKey, String residue, String task)
            throws Exception {
        if (!observation.matchesBuildSelection(project, selected, config))
            throw new IOException("MOP_HOLD: BuildHook selection differs from admitted custody");
        return invoke(permit, stableWorkKey, residue, task);
    }

    /** stableWorkKey is a host-owned SHA-256 work identity, retained across runs and changed packets. */
    Outcome invoke(M3LlmInvocationGate.Permit permit, String stableWorkKey, String residue, String task)
            throws Exception {
        if (stableWorkKey == null || !stableWorkKey.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("trusted work identity required");
        if (active.get() != null) throw new IllegalStateException("reentrant invocation refused");
        Attempt attempt = new Attempt(stableWorkKey);
        active.set(attempt);
        try {
            var candidate = gate.invoke(permit, ObservedMavenReceiver.require(observation, admitted),
                    residue, provider, task);
            // Gate publication has already linearized against revocation. A ledger candidate is evidence only.
            if (attempt.claim == null || !attempt.claim.acquired() || attempt.reply == null
                    || !provider.equals(candidate.provider()) || !attempt.packet.equals(candidate.requestSha256())
                    || !sha(attempt.reply).equals(candidate.responseSha256())
                    || !MessageDigest.isEqual(attempt.reply, candidate.text().getBytes(StandardCharsets.UTF_8)))
                throw new IOException("candidate custody mismatch");
            ObservedMavenReceiver.require(observation, admitted);
            live(attempt.window);
            attempt.claim.complete(attempt.reply);
            live(attempt.window); // Late durable evidence is never returned as a live grant.
            return new Outcome(attempt.key, attempt.packet, candidate);
        } catch (InterruptedException interrupted) {
            Thread.interrupted();
            try { terminal(attempt, true); }
            finally { Thread.currentThread().interrupt(); }
            throw interrupted;
        } catch (Exception failure) {
            boolean interrupted = Thread.interrupted();
            try { terminal(attempt, interrupted); }
            finally { if (interrupted) Thread.currentThread().interrupt(); }
            throw new IOException("MOP_HOLD: durable local invocation refused or unresolved");
        } finally { active.remove(); }
    }
    private String exchange(M3LlmInvocationGate.Request request, M3LlmInvocationGate.GrantWindow window)
            throws Exception {
        Attempt a = active.get();
        if (a == null || a.entered) throw new IOException("no single active work attempt");
        a.entered = true;
        a.window = window;
        live(window);
        if (!provider.equals(request.provider()) || !request.binding().equals(ObservedMavenReceiver.require(observation, admitted)))
            throw new IOException("independent custody differs");
        // Independent calculation of existing gate's exact length-framed role digest, not a model-supplied hash.
        a.packet = roles(request.system(), request.user());
        a.claim = ledger.claim(a.key, a.packet);
        if (!a.claim.acquired()) throw new IOException("durable replay refused");
        live(window);
        var authority = new MavenDispatchAuthority(observation, admitted, request, window, ledger, a.claim);
        String reply = McpAdviser.proposeAdmitted(authority);
        ObservedMavenReceiver.require(observation, admitted);
        live(window);
        a.reply = reply.getBytes(StandardCharsets.UTF_8);
        if (a.reply.length == 0 || a.reply.length > ledger.maxCandidateBytes())
            throw new IOException("ledger response bound");
        return reply;
    }
    private void live(M3LlmInvocationGate.GrantWindow window) throws IOException, InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("MOP interrupted");
        if (window == null || window.nanosLeft(configuredTimeout) <= 0)
            throw new IOException("grant expired");
    }
    private static void terminal(Attempt a, boolean cancel) throws IOException {
        if (a.claim == null || !a.claim.acquired() || a.claim.state() != M3LlmInvocationLedger.State.DISPATCHED) return;
        if (cancel) a.claim.cancel("CALLER_INTERRUPTED");
        else a.claim.fail("INVOCATION_REFUSED_OR_FAILED");
    }
    static String roles(String system, String user) throws Exception {
        byte[] a = system.getBytes(StandardCharsets.UTF_8), b = user.getBytes(StandardCharsets.UTF_8);
        return sha(ByteBuffer.allocate(8+a.length+b.length).putInt(a.length).put(a).putInt(b.length).put(b).array());
    }
    static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
