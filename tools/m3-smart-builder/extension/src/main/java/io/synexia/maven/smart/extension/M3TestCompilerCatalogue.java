// SPDX-License-Identifier: Apache-2.0
package io.synexia.maven.smart.extension;

import io.synexia.maven.smart.graph.JavaBodyChangeGuard;
import io.synexia.maven.smart.graph.JavaBodyChangeGuard.Stamp;
import io.synexia.maven.smart.extension.M3TestClassInventory.OwnedClass;
import io.synexia.maven.smart.extension.M3TestSourceDependencies.Occurrence;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** A single qualified test compiler generation with source, output and attributed dependency evidence. */
final class M3TestCompilerCatalogue {
    private static final byte[] MAGIC = "M3TCAT".getBytes(StandardCharsets.US_ASCII);
    private static final int VERSION = 1;
    private static final int DIGEST_BYTES = 32;
    private static final int MAX_WIRE = 8 << 20;
    private static final int MAX_SOURCE_BYTES = 4 << 20;
    private static final int MAX_STAMP_BYTES = 2 << 20;
    private static final int MAX_PATHS = 65_536;
    private static final int MAX_OCCURRENCES = 250_000;
    private static final int MAX_WORD_BYTES = 4_096;
    private static final HexFormat HEX = HexFormat.of();
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{64}");
    private static final String NAME = "[A-Za-z_$][A-Za-z0-9_$]*";
    private static final Pattern PATH_STEM = Pattern.compile("(?:" + NAME + "/)*(?:" + NAME + "|package-info)");
    private static final Pattern BINARY = Pattern.compile("(?:" + NAME + "\\.)*" + NAME);
    private static final Set<String> SYMBOL_KINDS = Set.of("ANNOTATION_TYPE", "CLASS", "ENUM", "INTERFACE",
            "RECORD", "CONSTRUCTOR", "ENUM_CONSTANT", "FIELD", "METHOD", "RECORD_COMPONENT");
    private static final Set<String> SYNTAX_KINDS =
            Set.of("IMPORT", "IDENTIFIER", "MEMBER_SELECT", "MEMBER_REFERENCE", "NEW_CLASS");
    private static final JavaBodyChangeGuard.CompileContext BODY_CONTEXT = new JavaBodyChangeGuard.CompileContext(
            17, JavaBodyChangeGuard.SourceKind.TRACKED_TEST, true, true, true);

    /** A null stamp marks an opaque source. Its exact SHA still identifies an unchanged input. */
    record Source(String sha256, Stamp stamp) {}

    record Observation(Map<String, Source> sources, Set<String> edited, boolean bodyOnly, int reused, int computed) {
        Observation {
            sources = ordered(sources);
            edited = Collections.unmodifiableSet(new TreeSet<>(edited));
        }
    }

    private final String contextSha256;
    private final Map<String, Source> sources;
    private final Map<String, OwnedClass> classes;
    private final List<Occurrence> dependencies;

    private M3TestCompilerCatalogue(String contextSha256, Map<String, Source> sources,
            Map<String, OwnedClass> classes, List<Occurrence> dependencies) {
        this.contextSha256 = contextSha256;
        this.sources = sources;
        this.classes = classes;
        this.dependencies = dependencies;
    }

    String contextSha256() { return contextSha256; }
    Map<String, Source> sources() { return sources; }
    Map<String, OwnedClass> classes() { return classes; }
    List<Occurrence> dependencies() { return dependencies; }

    /**
     * The source digests must come from a qualified observation of the current compiler inputs.
     * Reuses an unchanged row only within the same compiler context. Newly parsed snapshots are
     * read again and matched against their observed digest before accepting a structural stamp.
     */
    static Observation observe(Path sourceRoot, String contextSha256, Map<String, String> sourceDigests,
            M3TestCompilerCatalogue prior) throws IOException {
        checkSha(contextSha256);
        if (sourceDigests.size() > MAX_PATHS) throw new IOException("Test compiler source budget exceeded");
        Path root = sourceRoot.toAbsolutePath().normalize();
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) || !root.toRealPath().equals(root)) {
            throw new IOException("Test compiler source root is not an ordinary directory");
        }
        Map<String, Source> current = new TreeMap<>();
        Set<String> edited = new TreeSet<>();
        Set<String> folded = new HashSet<>();
        boolean sameContext = prior != null && contextSha256.equals(prior.contextSha256);
        Map<String, Source> previous = prior == null ? Map.of() : prior.sources;
        boolean bodyOnly = sameContext && previous.keySet().equals(sourceDigests.keySet());
        int reused = 0;
        int computed = 0;
        for (var entry : new TreeMap<>(sourceDigests).entrySet()) {
            String source = entry.getKey();
            checkPath(source, ".java");
            uniquePath(folded, source);
            String sha = entry.getValue();
            checkSha(sha);
            Source old = previous.get(source);
            boolean unchanged = old != null && sha.equals(old.sha256());
            if (sameContext && unchanged) {
                current.put(source, old);
                reused++;
                continue;
            }
            if (!unchanged) edited.add(source);
            byte[] bytes = readSource(root, source, sha);
            var captured = JavaBodyChangeGuard.stamp(bytes, BODY_CONTEXT);
            Stamp stamp = captured.stamp();
            current.put(source, new Source(sha, stamp));
            computed++;
            if (bodyOnly && !unchanged && (old.stamp() == null || stamp == null
                    || JavaBodyChangeGuard.compare(old.stamp(), stamp).status()
                            != JavaBodyChangeGuard.Status.BODY_ONLY)) {
                bodyOnly = false;
            }
        }
        for (String previousPath : previous.keySet()) {
            if (!current.containsKey(previousPath)) edited.add(previousPath);
        }
        return new Observation(current, edited, bodyOnly, reused, computed);
    }

    static M3TestCompilerCatalogue create(String contextSha256, Map<String, Source> sources,
            Map<String, OwnedClass> classes, List<Occurrence> dependencies) throws IOException {
        checkSha(contextSha256);
        if (sources.size() > MAX_PATHS || classes.size() > MAX_PATHS || dependencies.size() > MAX_OCCURRENCES) {
            throw new IOException("Test compiler catalogue item budget exceeded");
        }
        var sourceRows = ordered(sources);
        var classRows = ordered(classes);
        var dependencyRows = List.copyOf(dependencies);
        Set<String> folded = new HashSet<>();
        for (var entry : sourceRows.entrySet()) {
            String path = entry.getKey();
            checkPath(path, ".java");
            uniquePath(folded, path);
            Source source = entry.getValue();
            if (source == null) throw new IOException("Missing test compiler source row");
            checkSha(source.sha256());
            Stamp stamp = source.stamp();
            if (stamp != null && (!source.sha256().equals(stamp.sourceSha256())
                    || stamp.release() != BODY_CONTEXT.release() || stamp.sourceKind() != BODY_CONTEXT.sourceKind())) {
                throw new IOException("Test compiler body stamp does not match its source");
            }
        }
        folded.clear();
        for (var entry : classRows.entrySet()) {
            String path = entry.getKey();
            checkPath(path, ".class");
            uniquePath(folded, path);
            OwnedClass owner = entry.getValue();
            if (owner == null) throw new IOException("Missing test compiler class owner");
            Source source = sourceRows.get(owner.sourcePath());
            if (source == null || !source.sha256().equals(owner.sourceSha256())
                    || !directory(path).equals(directory(owner.sourcePath()))) {
                throw new IOException("Test compiler class owner does not match its source");
            }
            checkSha(owner.classSha256());
        }
        Occurrence previous = null;
        for (Occurrence row : dependencyRows) {
            if (previous != null && previous.compareTo(row) >= 0) {
                throw new IOException("Test dependency occurrences must be unique and ordered");
            }
            checkDependency(row, sourceRows, classRows);
            previous = row;
        }
        return new M3TestCompilerCatalogue(contextSha256, sourceRows, classRows, dependencyRows);
    }

    byte[] encode() throws IOException {
        var output = new ByteArrayOutputStream();
        try (var wire = new DataOutputStream(output)) {
            wire.write(MAGIC);
            wire.writeByte(VERSION);
            writeSha(wire, contextSha256);
            wire.writeInt(sources.size());
            for (var entry : sources.entrySet()) {
                writeWord(wire, entry.getKey());
                writeSha(wire, entry.getValue().sha256());
                Stamp stamp = entry.getValue().stamp();
                byte[] encoded = stamp == null ? new byte[0] : JavaBodyChangeGuard.encode(stamp);
                budget(wire, Integer.BYTES + encoded.length);
                wire.writeInt(encoded.length);
                wire.write(encoded);
            }
            budget(wire, Integer.BYTES);
            wire.writeInt(classes.size());
            for (var entry : classes.entrySet()) {
                writeWord(wire, entry.getKey());
                writeWord(wire, entry.getValue().sourcePath());
                writeSha(wire, entry.getValue().sourceSha256());
                writeSha(wire, entry.getValue().classSha256());
            }
            budget(wire, Integer.BYTES);
            wire.writeInt(dependencies.size());
            for (Occurrence row : dependencies) {
                writeWord(wire, row.consumer());
                writeWord(wire, row.provider());
                writeWord(wire, row.declaringBinary());
                writeWord(wire, row.symbolKind());
                writeWord(wire, row.symbol());
                writeWord(wire, row.syntaxKind());
                budget(wire, 2 * Long.BYTES);
                wire.writeLong(row.line());
                wire.writeLong(row.column());
            }
            wire.write(digest().digest(output.toByteArray()));
        }
        return output.toByteArray();
    }

    static M3TestCompilerCatalogue decode(byte[] encoded) throws IOException {
        if (encoded == null || encoded.length < MAGIC.length + 1 + 2 * DIGEST_BYTES + 3 * Integer.BYTES
                || encoded.length > MAX_WIRE) {
            throw new IOException("Invalid test compiler catalogue size");
        }
        byte[] stable = encoded.clone();
        int payloadLength = stable.length - DIGEST_BYTES;
        var checksum = digest();
        checksum.update(stable, 0, payloadLength);
        if (!MessageDigest.isEqual(checksum.digest(), Arrays.copyOfRange(stable, payloadLength, stable.length))) {
            throw new IOException("Test compiler catalogue digest mismatch");
        }
        try (var wire = new DataInputStream(new ByteArrayInputStream(stable, 0, payloadLength))) {
            if (!Arrays.equals(wire.readNBytes(MAGIC.length), MAGIC) || wire.readUnsignedByte() != VERSION) {
                throw new IOException("Unsupported test compiler catalogue version");
            }
            String context = readSha(wire);
            Map<String, Source> sources = new TreeMap<>();
            String previousPath = null;
            int sourceCount = readCount(wire, MAX_PATHS, 2 + DIGEST_BYTES + Integer.BYTES);
            for (int i = 0; i < sourceCount; i++) {
                String path = readWord(wire);
                checkOrder(previousPath, path);
                String sha = readSha(wire);
                int length = readCount(wire, MAX_STAMP_BYTES, 1);
                Stamp stamp = length == 0 ? null : JavaBodyChangeGuard.decode(wire.readNBytes(length));
                sources.put(path, new Source(sha, stamp));
                previousPath = path;
            }
            Map<String, OwnedClass> classes = new TreeMap<>();
            previousPath = null;
            int classCount = readCount(wire, MAX_PATHS, 4 + 2 * DIGEST_BYTES);
            for (int i = 0; i < classCount; i++) {
                String path = readWord(wire);
                checkOrder(previousPath, path);
                classes.put(path, new OwnedClass(readWord(wire), readSha(wire), readSha(wire)));
                previousPath = path;
            }
            List<Occurrence> dependencies = new ArrayList<>();
            int occurrenceCount = readCount(wire, MAX_OCCURRENCES, 12 + 2 * Long.BYTES);
            for (int i = 0; i < occurrenceCount; i++) {
                dependencies.add(new Occurrence(readWord(wire), readWord(wire), readWord(wire),
                        readWord(wire), readWord(wire), readWord(wire), wire.readLong(), wire.readLong()));
            }
            if (wire.read() != -1) throw new IOException("Trailing test compiler catalogue data");
            return create(context, sources, classes, dependencies);
        }
    }

    private static void checkDependency(Occurrence row, Map<String, Source> sources, Map<String, OwnedClass> classes)
            throws IOException {
        String consumer = row.consumer();
        String provider = row.provider();
        String binary = row.declaringBinary();
        if (!sources.containsKey(consumer) || (!provider.startsWith("test/") && !provider.startsWith("main/"))
                || !BINARY.matcher(binary).matches() || !SYMBOL_KINDS.contains(row.symbolKind())
                || !SYNTAX_KINDS.contains(row.syntaxKind()) || row.line() <= 0 || row.column() <= 0
                || row.symbol().codePoints().anyMatch(Character::isISOControl)) {
            throw new IOException("Invalid test dependency occurrence");
        }
        String providerPath = provider.substring(5);
        checkPath(providerPath, ".java");
        String classPath = binary.replace('.', '/') + ".class";
        if (!directory(providerPath).equals(directory(classPath))) {
            throw new IOException("Test dependency binary is outside the declared provider package");
        }
        if (provider.startsWith("test/")) {
            OwnedClass owned = classes.get(classPath);
            if (!sources.containsKey(providerPath) || consumer.equals(providerPath)
                    || owned == null || !providerPath.equals(owned.sourcePath())) {
                throw new IOException("Unbound test dependency provider");
            }
        }
    }

    private static byte[] readSource(Path root, String source, String sha) throws IOException {
        Path path = root.resolve(source);
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || !path.toRealPath().equals(path)) {
            throw new IOException("Test compiler source is not an ordinary owned file: " + source);
        }
        byte[] bytes;
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            bytes = input.readNBytes(MAX_SOURCE_BYTES + 1);
        }
        if (bytes.length > MAX_SOURCE_BYTES || !sha.equals(HEX.formatHex(digest().digest(bytes)))
                || !path.toRealPath().equals(path)) {
            throw new IOException("Test compiler source changed after observation: " + source);
        }
        return bytes;
    }

    private static <V> Map<String, V> ordered(Map<String, V> rows) {
        return Collections.unmodifiableMap(new TreeMap<>(rows));
    }

    private static String directory(String path) {
        return path.substring(0, path.lastIndexOf('/') + 1);
    }

    private static void checkPath(String path, String suffix) throws IOException {
        if (path.length() > MAX_WORD_BYTES || !path.endsWith(suffix)
                || !PATH_STEM.matcher(path.substring(0, path.length() - suffix.length())).matches()) {
            throw new IOException("Invalid test compiler path identity");
        }
    }

    private static void uniquePath(Set<String> folded, String path) throws IOException {
        if (!folded.add(path.toLowerCase(Locale.ROOT))) throw new IOException("Ambiguous test compiler path identity");
    }

    private static void checkOrder(String prior, String path) throws IOException {
        if (prior != null && prior.compareTo(path) >= 0) throw new IOException("Unordered test compiler path rows");
    }

    private static void checkSha(String hex) throws IOException {
        if (hex == null || !SHA.matcher(hex).matches()) throw new IOException("Invalid test compiler SHA-256");
    }

    private static int readCount(DataInputStream wire, int maximum, int minimumBytes) throws IOException {
        int count = wire.readInt();
        if (count < 0 || count > maximum || count > wire.available() / minimumBytes) {
            throw new IOException("Invalid test compiler catalogue item count");
        }
        return count;
    }

    private static String readWord(DataInputStream wire) throws IOException {
        int length = wire.readUnsignedShort();
        if (length > MAX_WORD_BYTES || length > wire.available()) {
            throw new IOException("Invalid test compiler catalogue word length");
        }
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(wire.readNBytes(length))).toString();
    }

    private static void writeWord(DataOutputStream wire, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_WORD_BYTES) throw new IOException("Test compiler catalogue word budget exceeded");
        budget(wire, Short.BYTES + bytes.length);
        wire.writeShort(bytes.length);
        wire.write(bytes);
    }

    private static String readSha(DataInputStream wire) throws IOException {
        byte[] digest = new byte[DIGEST_BYTES];
        wire.readFully(digest);
        return HEX.formatHex(digest);
    }

    private static void writeSha(DataOutputStream wire, String hash) throws IOException {
        budget(wire, DIGEST_BYTES);
        wire.write(HEX.parseHex(hash));
    }

    private static void budget(DataOutputStream wire, int extra) throws IOException {
        if (wire.size() > MAX_WIRE - DIGEST_BYTES - extra) {
            throw new IOException("Test compiler catalogue wire budget exceeded");
        }
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
