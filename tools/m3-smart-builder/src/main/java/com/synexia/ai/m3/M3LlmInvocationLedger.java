// SPDX-FileCopyrightText: 2026 Hitesh Soliwal and Contributors to the Synexia Project
// SPDX-License-Identifier: Apache-2.0
package com.synexia.ai.m3;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;

/**
 * Create-only, local-file custody for one provider dispatch per immutable invocation key.
 * A claim is forced before its owner receives dispatch authority. Reopening an unresolved claim
 * reports UNKNOWN and never grants a new permit. Candidate bytes are forced before their terminal
 * record. FileChannel.force is local filesystem evidence, not distributed consensus or a promise
 * that a filesystem preserves directory entries through every power failure. Keep this directory
 * across process restarts; external deletion of the entire ledger cannot be detected by this API.
 * This class grants no source mutation, compilation or promotion authority.
 */
public final class M3LlmInvocationLedger {
    public static final int MAX_CANDIDATE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_RECORD_BYTES = 1024;
    private static final String SCHEMA = "M3_LLM_INVOCATION_V1";
    private static final String ABSENT = "-";

    public enum State { DISPATCHED, CANDIDATE, FAILED, CANCELLED, UNKNOWN }

    private final Path root;
    private final int maxCandidateBytes;
    private final Object rootFileKey;

    public M3LlmInvocationLedger(Path root) throws IOException {
        this(root, MAX_CANDIDATE_BYTES);
    }

    public M3LlmInvocationLedger(Path root, int maxCandidateBytes) throws IOException {
        this.root = Objects.requireNonNull(root, "root").toAbsolutePath().normalize();
        if (maxCandidateBytes < 1 || maxCandidateBytes > MAX_CANDIDATE_BYTES) {
            throw new IllegalArgumentException("M3_LLM_LEDGER_CANDIDATE_LIMIT");
        }
        this.maxCandidateBytes = maxCandidateBytes;
        createDirectoriesWithoutLinks(this.root);
        rootFileKey = attributes(this.root).fileKey();
    }

    /** Immutable byte ceiling for candidates this ledger instance can durably store. */
    public int maxCandidateBytes() { return maxCandidateBytes; }

    /** Only the CREATE_NEW winner receives acquired=true; replay cannot authorize dispatch. */
    public Claim claim(String key, String packetRoot) throws IOException {
        requireHash(key, "key");
        requireHash(packetRoot, "packetRoot");
        checkRoot();
        Path claimFile = file(key, ".claim");
        byte[] expected = claimBytes(key, packetRoot);
        if (exists(claimFile)) return replay(key, packetRoot, expected);
        rejectResidue(key);
        if (!createForced(claimFile, expected)) return replay(key, packetRoot, expected);
        requireExact(claimFile, expected);
        return new Claim(key, packetRoot, true, State.DISPATCHED, null, ABSENT);
    }

    /** Read existing custody only; an absent claim is refused without spending a new permit. */
    public Claim read(String key, String packetRoot) throws IOException {
        requireHash(key, "key");
        requireHash(packetRoot, "packetRoot");
        checkRoot();
        if (!exists(file(key, ".claim"))) throw hold("CLAIM_MISSING");
        return replay(key, packetRoot, claimBytes(key, packetRoot));
    }

    /** An unforgeable handle: only this ledger can construct a dispatch-capable instance. */
    public final class Claim {
        private final String key;
        private final String packetRoot;
        private final boolean acquired;
        private volatile State state;
        private volatile byte[] candidate;
        private volatile String detailSha256;
        private boolean terminalAttempted;
        private boolean dispatchConsumed;

        private Claim(String key, String packetRoot, boolean acquired, State state,
                      byte[] candidate, String detailSha256) {
            this.key = key;
            this.packetRoot = packetRoot;
            this.acquired = acquired;
            this.state = state;
            this.candidate = candidate == null ? null : candidate.clone();
            this.detailSha256 = detailSha256;
        }

        public String key() { return key; }
        public String packetRoot() { return packetRoot; }
        public boolean acquired() { return acquired; }
        public State state() { return state; }
        public String detailSha256() { return detailSha256; }
        public Optional<byte[]> candidate() {
            byte[] value = candidate;
            return value == null ? Optional.empty() : Optional.of(value.clone());
        }

        /** Consume the live CREATE_NEW winner once at a physical transport boundary.
         * Existing completion ABI is preserved; host routes must call this before egress.
         */
        public synchronized void consumeDispatch() throws IOException {
            if (!acquired || terminalAttempted || state != State.DISPATCHED || dispatchConsumed)
                throw hold("DISPATCH_AUTHORITY_CONSUMED");
            dispatchConsumed = true;
            checkRoot();
            requireExact(file(key, ".claim"), claimBytes(key, packetRoot));
            rejectResidue(key);
        }

        /** Exact candidate custody; no source interpretation or source installation occurs. */
        public synchronized void complete(byte[] value) throws IOException {
            Objects.requireNonNull(value, "candidate");
            if (value.length < 1 || value.length > maxCandidateBytes) {
                throw new IllegalArgumentException("M3_LLM_LEDGER_CANDIDATE_BUDGET");
            }
            byte[] bytes = value.clone();
            beginTerminal();
            try {
                requireCreated(file(key, ".candidate"), bytes);
                Terminal terminal = new Terminal(State.CANDIDATE, sha256(bytes), bytes.length, ABSENT);
                requireCreated(file(key, ".terminal"), terminalBytes(key, packetRoot, terminal));
                requireExact(file(key, ".claim"), claimBytes(key, packetRoot));
                requireExact(file(key, ".candidate"), bytes);
                candidate = bytes;
                state = State.CANDIDATE;
            } catch (IOException | RuntimeException failure) {
                state = State.UNKNOWN;
                throw failure;
            }
        }

        public synchronized void fail(String failureType) throws IOException {
            finishWithoutCandidate(State.FAILED, failureType);
        }

        public synchronized void cancel(String reason) throws IOException {
            finishWithoutCandidate(State.CANCELLED, reason);
        }

        private void finishWithoutCandidate(State terminalState, String reason) throws IOException {
            String digest = detailHash(reason);
            beginTerminal();
            try {
                Terminal terminal = new Terminal(terminalState, ABSENT, 0, digest);
                requireCreated(file(key, ".terminal"), terminalBytes(key, packetRoot, terminal));
                requireExact(file(key, ".claim"), claimBytes(key, packetRoot));
                detailSha256 = digest;
                state = terminalState;
            } catch (IOException | RuntimeException failure) {
                state = State.UNKNOWN;
                throw failure;
            }
        }

        private void beginTerminal() throws IOException {
            if (!acquired || terminalAttempted || state != State.DISPATCHED) {
                throw new IOException("M3_LLM_LEDGER_TERMINAL_AUTHORITY_CONSUMED");
            }
            terminalAttempted = true;
            state = State.UNKNOWN;
            checkRoot();
            requireExact(file(key, ".claim"), claimBytes(key, packetRoot));
            rejectResidue(key);
        }
    }

    private Claim replay(String key, String packetRoot, byte[] expected) throws IOException {
        requireExact(file(key, ".claim"), expected);
        Path terminalFile = file(key, ".terminal");
        if (!exists(terminalFile)) {
            if (exists(file(key, ".candidate"))) throw hold("PARTIAL_COMPLETION");
            return new Claim(key, packetRoot, false, State.UNKNOWN, null, ABSENT);
        }
        Terminal terminal = readTerminal(key, packetRoot, readBounded(terminalFile, MAX_RECORD_BYTES));
        byte[] candidate = null;
        if (terminal.state() == State.CANDIDATE) {
            candidate = readBounded(file(key, ".candidate"), maxCandidateBytes);
            if (candidate.length != terminal.candidateBytes()
                    || !sha256(candidate).equals(terminal.candidateSha256())) throw hold("CANDIDATE_DRIFT");
        } else if (exists(file(key, ".candidate"))) {
            throw hold("UNEXPECTED_CANDIDATE");
        }
        requireExact(file(key, ".claim"), expected);
        return new Claim(key, packetRoot, false, terminal.state(), candidate, terminal.detailSha256());
    }

    private record Terminal(State state, String candidateSha256, int candidateBytes, String detailSha256) {}

    private Terminal readTerminal(String key, String packet, byte[] bytes) throws IOException {
        String[] lines = new String(bytes, StandardCharsets.US_ASCII).split("\n", -1);
        if (lines.length != 8) throw hold("TERMINAL_FORMAT");
        try {
            State state = State.valueOf(field(lines[3], "state="));
            String candidateHash = field(lines[4], "candidateSha256=");
            int length = Integer.parseInt(field(lines[5], "candidateBytes="));
            String detail = field(lines[6], "detailSha256=");
            Terminal terminal = new Terminal(state, candidateHash, length, detail);
            if (state == State.CANDIDATE) {
                requireHash(candidateHash, "candidateSha256");
                if (length < 1 || length > maxCandidateBytes || !ABSENT.equals(detail)) throw hold("TERMINAL_VALUES");
            } else {
                requireHash(detail, "detailSha256");
                if ((state != State.FAILED && state != State.CANCELLED)
                        || length != 0 || !ABSENT.equals(candidateHash)) throw hold("TERMINAL_VALUES");
            }
            if (!Arrays.equals(bytes, terminalBytes(key, packet, terminal))) throw hold("TERMINAL_CONFLICT");
            return terminal;
        } catch (IllegalArgumentException failure) {
            throw new IOException("M3_LLM_LEDGER_HOLD_TERMINAL_FORMAT", failure);
        }
    }

    private static String field(String line, String prefix) throws IOException {
        if (!line.startsWith(prefix)) throw hold("TERMINAL_FIELD");
        return line.substring(prefix.length());
    }

    private static byte[] claimBytes(String key, String packet) {
        return (header(key, packet) + "state=DISPATCHED\n").getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] terminalBytes(String key, String packet, Terminal terminal) {
        return (header(key, packet) + "state=" + terminal.state() + "\ncandidateSha256="
                + terminal.candidateSha256() + "\ncandidateBytes=" + terminal.candidateBytes()
                + "\ndetailSha256=" + terminal.detailSha256() + "\n").getBytes(StandardCharsets.US_ASCII);
    }

    private static String header(String key, String packet) {
        return "schema=" + SCHEMA + "\nkey=" + key + "\npacket=" + packet + "\n";
    }

    private void rejectResidue(String key) throws IOException {
        if (exists(file(key, ".candidate")) || exists(file(key, ".terminal"))) throw hold("EXISTING_TERMINAL_OR_RESIDUE");
    }

    private Path file(String key, String suffix) { return root.resolve(key + suffix); }
    private static boolean exists(Path path) { return Files.exists(path, LinkOption.NOFOLLOW_LINKS); }

    private void requireCreated(Path file, byte[] bytes) throws IOException {
        if (!createForced(file, bytes)) throw hold("EXISTING_FILE");
        requireExact(file, bytes);
    }

    private boolean createForced(Path file, byte[] bytes) throws IOException {
        checkRoot();
        final FileChannel channel;
        try {
            channel = FileChannel.open(file, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        } catch (FileAlreadyExistsException exists) {
            return false;
        }
        try (channel) {
            ByteBuffer data = ByteBuffer.wrap(bytes);
            while (data.hasRemaining()) channel.write(data);
            channel.force(true);
        }
        checkRoot();
        return true;
    }

    private void requireExact(Path file, byte[] expected) throws IOException {
        if (!MessageDigest.isEqual(expected, readBounded(file, Math.max(MAX_RECORD_BYTES, expected.length)))) {
            throw hold("CLAIM_OR_FILE_CONFLICT");
        }
    }

    private byte[] readBounded(Path file, int maximum) throws IOException {
        checkRoot();
        if (!attributes(file).isRegularFile()) throw hold("NON_REGULAR_FILE");
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long size = channel.size();
            if (size < 1 || size > maximum) throw hold("FILE_BYTE_BUDGET");
            ByteBuffer data = ByteBuffer.allocate((int) size);
            while (data.hasRemaining()) if (channel.read(data) < 0) throw hold("TRUNCATED_FILE");
            if (channel.size() != size || channel.read(ByteBuffer.allocate(1)) != -1) throw hold("FILE_CHANGED");
            checkRoot();
            return data.array();
        }
    }

    private void checkRoot() throws IOException {
        for (Path path = root; path != null; path = path.getParent()) {
            if (!attributes(path).isDirectory()) throw hold("NON_DIRECTORY_ANCESTOR");
        }
        Object current = attributes(root).fileKey();
        if (rootFileKey != null && !rootFileKey.equals(current)) throw hold("DIRECTORY_REPLACED");
    }

    private static void createDirectoriesWithoutLinks(Path root) throws IOException {
        ArrayList<Path> paths = new ArrayList<>();
        for (Path path = root; path != null; path = path.getParent()) paths.add(path);
        for (int index = paths.size() - 1; index >= 0; index--) {
            Path path = paths.get(index);
            if (!exists(path)) {
                try { Files.createDirectory(path); }
                catch (FileAlreadyExistsException concurrentCreator) { /* Validate below. */ }
            }
            if (!attributes(path).isDirectory()) throw hold("NON_DIRECTORY_ANCESTOR");
        }
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        BasicFileAttributes value = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (value.isSymbolicLink()) throw hold("SYMLINK");
        return value;
    }

    private static String detailHash(String reason) {
        String value = Objects.requireNonNull(reason, "reason");
        if (value.length() > MAX_RECORD_BYTES || value.isBlank()
                || !StandardCharsets.UTF_8.newEncoder().canEncode(value)
                || value.getBytes(StandardCharsets.UTF_8).length > MAX_RECORD_BYTES) {
            throw new IllegalArgumentException("M3_LLM_LEDGER_DETAIL_BUDGET");
        }
        return sha256(value.getBytes(StandardCharsets.UTF_8));
    }

    private static void requireHash(String value, String field) {
        if (value == null || value.length() != 64 || !value.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("M3_LLM_LEDGER_" + field);
        }
    }

    private static String sha256(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static IOException hold(String reason) { return new IOException("M3_LLM_LEDGER_HOLD_" + reason); }
}
