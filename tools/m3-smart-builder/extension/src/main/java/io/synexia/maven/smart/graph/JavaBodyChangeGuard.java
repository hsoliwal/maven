// SPDX-License-Identifier: Apache-2.0
package io.synexia.maven.smart.graph;

import com.sun.source.tree.AssertTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.SwitchExpressionTree;
import com.sun.source.tree.SwitchTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import javax.lang.model.element.Modifier;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;

/** Recognizes a conservative subset of Java source changes for graph admission. */
public final class JavaBodyChangeGuard {
    private static final int MAX_SOURCE_BYTES = 4 << 20;
    private static final int MAX_BODY_STAMPS = 32_768;
    private static final int SHA_BYTES = 32;
    private static final int BODY_BYTES = SHA_BYTES + 1;
    private static final int FORMAT_VERSION = 1;
    private static final byte[] MAGIC = "M3JBODY".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] DECLARATION_DOMAIN = "M3-JAVA-OUTSIDE-BODIES-V1".getBytes(StandardCharsets.US_ASCII);
    private static final int HEADER_BYTES = MAGIC.length + 1 + 1 + 2 + 3 * SHA_BYTES + 4;
    private static final URI INPUT = URI.create("mem:///GuardInput.java");

    public enum SourceKind {
        TRACKED_MAIN, TRACKED_TEST, OTHER
    }

    /** The caller must authenticate these facts for the exact snapshots and compiler execution. */
    public record CompileContext(int release, SourceKind sourceKind, boolean sameCompilerAndBuildInputs,
                                 boolean processorsDisabled, boolean noGeneratedOrNativeInputs) {}

    public enum Status {
        UNCHANGED, BODY_ONLY, UNSUPPORTED_CONTEXT, INVALID_INPUT, UNSUPPORTED_UNICODE_ESCAPE,
        PARSE_FAILED, UNSUPPORTED_SOURCE, OUTSIDE_BODY_CHANGED, UNSUPPORTED_BODY
    }

    public record Result(Status status, int changedBodies) {
        public boolean accepted() {
            return status == Status.UNCHANGED || status == Status.BODY_ONLY;
        }
    }

    private JavaBodyChangeGuard() {}

    /** Inspects verified snapshots of the same existing source path. This does not authorize a compile skip. */
    public static Result inspect(byte[] previous, byte[] current, CompileContext context) {
        if (!supportedContext(context)) {
            return refused(Status.UNSUPPORTED_CONTEXT);
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            return refused(Status.UNSUPPORTED_CONTEXT);
        }
        if (!sourceSizeAllowed(previous) || !sourceSizeAllowed(current)) {
            return refused(Status.INVALID_INPUT);
        }
        try {
            String before = decodeSource(previous);
            String after = decodeSource(current);
            if (before.indexOf('\0') >= 0 || after.indexOf('\0') >= 0
                    || before.charAt(0) == '\ufeff' || after.charAt(0) == '\ufeff') {
                return refused(Status.INVALID_INPUT);
            }
            if (before.contains("\\u") || after.contains("\\u")) {
                return refused(Status.UNSUPPORTED_UNICODE_ESCAPE);
            }
            Parsed parsedBefore = parse(compiler, before, context.release());
            if (parsedBefore.status() != Status.UNCHANGED) {
                return refused(parsedBefore.status());
            }
            if (before.equals(after)) {
                return new Result(Status.UNCHANGED, 0);
            }
            Parsed parsedAfter = parse(compiler, after, context.release());
            if (parsedAfter.status() != Status.UNCHANGED) {
                return refused(parsedAfter.status());
            }
            return compare(before, after, parsedBefore.bodies(), parsedAfter.bodies());
        } catch (CharacterCodingException malformedUtf8) {
            return refused(Status.INVALID_INPUT);
        } catch (IOException | RuntimeException | StackOverflowError parserFailure) {
            return refused(Status.PARSE_FAILED);
        }
    }

    /** A supported source has a stamp and uses the original UNCHANGED status. */
    public record StampResult(Status status, Stamp stamp) {
        public boolean supported() {
            return stamp != null;
        }
    }

    /** Versioned parser facts. Contains digests and flags, with no source text or path. */
    public static final class Stamp {
        private final Facts facts;

        private Stamp(Facts facts) {
            this.facts = facts;
        }

        public int release() { return facts.release(); }
        public SourceKind sourceKind() { return facts.kind(); }
        public String producerSha256() { return facts.producer(); }
        public String sourceSha256() { return facts.source(); }
        public String declarationSha256() { return facts.declaration(); }
        public int bodyCount() { return facts.bodies().size(); }

        @Override
        public boolean equals(Object other) {
            return other instanceof Stamp stamp && facts.equals(stamp.facts);
        }

        @Override
        public int hashCode() {
            return facts.hashCode();
        }
    }

    /** Parses and captures facts for one verified source snapshot. */
    public static StampResult stamp(byte[] source, CompileContext context) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (!supportedContext(context) || compiler == null) {
            return stampRefused(Status.UNSUPPORTED_CONTEXT);
        }
        if (!sourceSizeAllowed(source)) {
            return stampRefused(Status.INVALID_INPUT);
        }
        try {
            String text = decodeSource(source);
            if (text.indexOf('\0') >= 0 || text.charAt(0) == '\ufeff') {
                return stampRefused(Status.INVALID_INPUT);
            }
            if (text.contains("\\u")) {
                return stampRefused(Status.UNSUPPORTED_UNICODE_ESCAPE);
            }
            Parsed parsed = parse(compiler, text, context.release());
            if (parsed.status() != Status.UNCHANGED) {
                return stampRefused(parsed.status());
            }
            if (parsed.bodies().size() > MAX_BODY_STAMPS) {
                return stampRefused(Status.UNSUPPORTED_SOURCE);
            }
            MessageDigest declaration = digest();
            declaration.update(DECLARATION_DOMAIN);
            addLength(declaration, parsed.bodies().size() + 1);
            List<BodyStamp> bodies = new ArrayList<>(parsed.bodies().size());
            int offset = 0;
            for (Body body : parsed.bodies()) {
                addSegment(declaration, text.substring(offset, body.start()));
                byte[] content = text.substring(body.start(), body.end()).getBytes(StandardCharsets.UTF_8);
                bodies.add(new BodyStamp(hex(digest().digest(content)), createsUnsupportedOutput(body.tree())));
                offset = body.end();
            }
            addSegment(declaration, text.substring(offset));
            Facts facts = new Facts(context.release(), context.sourceKind(), producer(compiler),
                    hex(digest().digest(source)), hex(declaration.digest()), List.copyOf(bodies));
            return new StampResult(Status.UNCHANGED, new Stamp(facts));
        } catch (CharacterCodingException malformedUtf8) {
            return stampRefused(Status.INVALID_INPUT);
        } catch (IOException | RuntimeException | StackOverflowError parserFailure) {
            return stampRefused(Status.PARSE_FAILED);
        }
    }

    /** Compares two parsed snapshots without accessing either Java source. */
    public static Result compare(Stamp prior, Stamp current) {
        if (prior == null || current == null) {
            return refused(Status.INVALID_INPUT);
        }
        Facts before = prior.facts;
        Facts after = current.facts;
        if (before.release() != after.release() || before.kind() != after.kind()
                || !before.producer().equals(after.producer())) {
            return refused(Status.UNSUPPORTED_CONTEXT);
        }
        if (before.source().equals(after.source())) {
            return before.equals(after) ? new Result(Status.UNCHANGED, 0) : refused(Status.INVALID_INPUT);
        }
        if (!before.declaration().equals(after.declaration()) || before.bodies().size() != after.bodies().size()) {
            return refused(Status.OUTSIDE_BODY_CHANGED);
        }
        int changed = 0;
        for (int i = 0; i < before.bodies().size(); i++) {
            BodyStamp oldBody = before.bodies().get(i);
            BodyStamp newBody = after.bodies().get(i);
            if (!oldBody.sha256().equals(newBody.sha256())) {
                if (oldBody.unsupported() || newBody.unsupported()) {
                    return refused(Status.UNSUPPORTED_BODY);
                }
                changed++;
            } else if (!oldBody.equals(newBody)) {
                return refused(Status.INVALID_INPUT);
            }
        }
        return changed == 0 ? refused(Status.INVALID_INPUT) : new Result(Status.BODY_ONLY, changed);
    }

    /** Reuses unchanged source facts by exact byte digest; only changed source enters javac. */
    public static Result compare(Stamp prior, byte[] current, CompileContext context) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (!supportedContext(context) || compiler == null) {
            return refused(Status.UNSUPPORTED_CONTEXT);
        }
        if (prior == null || !sourceSizeAllowed(current)) {
            return refused(Status.INVALID_INPUT);
        }
        if (prior.release() != context.release() || prior.sourceKind() != context.sourceKind()
                || !prior.producerSha256().equals(producer(compiler))) {
            return refused(Status.UNSUPPORTED_CONTEXT);
        }
        if (prior.sourceSha256().equals(hex(digest().digest(current)))) {
            return new Result(Status.UNCHANGED, 0);
        }
        StampResult parsed = stamp(current, context);
        return parsed.supported() ? compare(prior, parsed.stamp()) : refused(parsed.status());
    }

    /** Canonical, bounded serialization. The caller must supply separate artifact authentication. */
    public static byte[] encode(Stamp stamp) {
        Facts facts = stamp.facts;
        var output = new ByteArrayOutputStream(HEADER_BYTES + BODY_BYTES * facts.bodies().size() + SHA_BYTES);
        try (var out = new DataOutputStream(output)) {
            out.write(MAGIC);
            out.writeByte(FORMAT_VERSION);
            out.writeByte(facts.kind() == SourceKind.TRACKED_MAIN ? 1 : 2);
            out.writeShort(facts.release());
            writeSha(out, facts.producer());
            writeSha(out, facts.source());
            writeSha(out, facts.declaration());
            out.writeInt(facts.bodies().size());
            for (BodyStamp body : facts.bodies()) {
                writeSha(out, body.sha256());
                out.writeByte(body.unsupported() ? 1 : 0);
            }
            out.write(digest().digest(output.toByteArray()));
        } catch (IOException impossible) {
            throw new IllegalStateException("cannot encode body facts", impossible);
        }
        return output.toByteArray();
    }

    /** Decodes one exact record, checking version, framing, field bounds and payload checksum. */
    public static Stamp decode(byte[] wire) throws IOException {
        if (wire == null || wire.length < HEADER_BYTES + SHA_BYTES
                || wire.length > HEADER_BYTES + MAX_BODY_STAMPS * BODY_BYTES + SHA_BYTES) {
            throw new IOException("body facts wire length outside qualified bounds");
        }
        byte[] input = wire.clone();
        int payloadSize = input.length - SHA_BYTES;
        MessageDigest checksum = digest();
        checksum.update(input, 0, payloadSize);
        if (!MessageDigest.isEqual(checksum.digest(), Arrays.copyOfRange(input, payloadSize, input.length))) {
            throw new IOException("body facts checksum mismatch");
        }
        try (var in = new DataInputStream(new ByteArrayInputStream(input, 0, payloadSize))) {
            if (!Arrays.equals(MAGIC, in.readNBytes(MAGIC.length)) || in.readUnsignedByte() != FORMAT_VERSION) {
                throw new IOException("unsupported body facts version");
            }
            SourceKind kind = switch (in.readUnsignedByte()) {
                case 1 -> SourceKind.TRACKED_MAIN;
                case 2 -> SourceKind.TRACKED_TEST;
                default -> throw new IOException("unsupported body facts source kind");
            };
            int release = in.readUnsignedShort();
            if (release != 17 && release != 21) {
                throw new IOException("unsupported body facts source release");
            }
            String producer = readSha(in);
            String source = readSha(in);
            String declaration = readSha(in);
            int count = in.readInt();
            if (count < 0 || count > MAX_BODY_STAMPS || payloadSize != HEADER_BYTES + count * BODY_BYTES) {
                throw new IOException("invalid body facts record count");
            }
            List<BodyStamp> bodies = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                String hash = readSha(in);
                int flags = in.readUnsignedByte();
                if (flags != 0 && flags != 1) {
                    throw new IOException("invalid body facts flags");
                }
                bodies.add(new BodyStamp(hash, flags == 1));
            }
            return new Stamp(new Facts(release, kind, producer, source, declaration, List.copyOf(bodies)));
        }
    }

    private static boolean supportedContext(CompileContext context) {
        return context != null && (context.sourceKind() == SourceKind.TRACKED_MAIN
                || context.sourceKind() == SourceKind.TRACKED_TEST) && context.sameCompilerAndBuildInputs()
                && context.processorsDisabled() && context.noGeneratedOrNativeInputs()
                && (context.release() == 17 || context.release() == 21)
                && Runtime.version().feature() >= context.release();
    }

    private static StampResult stampRefused(Status status) {
        return new StampResult(status, null);
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 not available", missing);
        }
    }

    private static String producer(JavaCompiler compiler) {
        MessageDigest producer = digest();
        addSegment(producer, "M3-JAVA-BODY-FACTS-PRODUCER-V1");
        addSegment(producer, Runtime.version().toString());
        addSegment(producer, System.getProperty("java.vendor", ""));
        addSegment(producer, compiler.getClass().getName());
        return hex(producer.digest());
    }

    private static void addSegment(MessageDigest digest, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        addLength(digest, bytes.length);
        digest.update(bytes);
    }

    private static void addLength(MessageDigest digest, int size) {
        digest.update((byte) (size >>> 24));
        digest.update((byte) (size >>> 16));
        digest.update((byte) (size >>> 8));
        digest.update((byte) size);
    }

    private static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }

    private static void writeSha(DataOutputStream out, String hash) throws IOException {
        out.write(HexFormat.of().parseHex(hash));
    }

    private static String readSha(DataInputStream in) throws IOException {
        byte[] hash = new byte[SHA_BYTES];
        in.readFully(hash);
        return hex(hash);
    }

    private record BodyStamp(String sha256, boolean unsupported) {}

    private record Facts(int release, SourceKind kind, String producer, String source, String declaration,
                         List<BodyStamp> bodies) {}

    private static Result compare(String before, String after, List<Body> oldBodies, List<Body> newBodies) {
        if (oldBodies.size() != newBodies.size()) {
            return refused(Status.OUTSIDE_BODY_CHANGED);
        }
        int oldCursor = 0;
        int newCursor = 0;
        int changed = 0;
        boolean unsupportedBody = false;
        for (int index = 0; index < oldBodies.size(); index++) {
            Body oldBody = oldBodies.get(index);
            Body newBody = newBodies.get(index);
            if (!sameRange(before, oldCursor, oldBody.start(), after, newCursor, newBody.start())) {
                return refused(Status.OUTSIDE_BODY_CHANGED);
            }
            if (!sameRange(before, oldBody.start(), oldBody.end(), after, newBody.start(), newBody.end())) {
                changed++;
                unsupportedBody |= createsUnsupportedOutput(oldBody.tree()) || createsUnsupportedOutput(newBody.tree());
            }
            oldCursor = oldBody.end();
            newCursor = newBody.end();
        }
        if (!sameRange(before, oldCursor, before.length(), after, newCursor, after.length())) {
            return refused(Status.OUTSIDE_BODY_CHANGED);
        }
        if (unsupportedBody) {
            return refused(Status.UNSUPPORTED_BODY);
        }
        return new Result(Status.BODY_ONLY, changed);
    }

    private static boolean sameRange(String left, int leftStart, int leftEnd, String right, int rightStart, int rightEnd) {
        int length = leftEnd - leftStart;
        return length == rightEnd - rightStart && left.regionMatches(leftStart, right, rightStart, length);
    }

    private static boolean sourceSizeAllowed(byte[] bytes) {
        return bytes != null && bytes.length > 0 && bytes.length <= MAX_SOURCE_BYTES;
    }

    private static String decodeSource(byte[] bytes) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }

    private static Parsed parse(JavaCompiler compiler, String source, int release) throws IOException {
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var unit = new SimpleJavaFileObject(INPUT, JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return source;
            }
        };
        try (var manager = compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
            JavacTask task = (JavacTask) compiler.getTask(new StringWriter(), manager, diagnostics,
                    List.of("-proc:none", "--release", Integer.toString(release)), null, List.of(unit));
            var trees = task.parse().iterator();
            if (!trees.hasNext()) {
                return new Parsed(Status.PARSE_FAILED, List.of());
            }
            CompilationUnitTree tree = trees.next();
            if (trees.hasNext() || diagnostics.getDiagnostics().stream().anyMatch(d -> d.getKind() == Diagnostic.Kind.ERROR)) {
                return new Parsed(Status.PARSE_FAILED, List.of());
            }
            if (tree.getModule() != null) {
                return new Parsed(Status.UNSUPPORTED_SOURCE, List.of());
            }
            var memberBodies = new MemberBodies(tree, Trees.instance(task).getSourcePositions(), source);
            for (Tree declaration : tree.getTypeDecls()) {
                if (declaration instanceof ClassTree owner) {
                    memberBodies.collect(owner);
                }
            }
            if (memberBodies.unsupported) {
                return new Parsed(Status.UNSUPPORTED_SOURCE, List.of());
            }
            return new Parsed(Status.UNCHANGED, List.copyOf(memberBodies.bodies));
        }
    }

    private static final class MemberBodies {
        private final CompilationUnitTree unit;
        private final SourcePositions positions;
        private final String source;
        private final List<Body> bodies = new ArrayList<>();
        private boolean unsupported;

        MemberBodies(CompilationUnitTree unit, SourcePositions positions, String source) {
            this.unit = unit;
            this.positions = positions;
            this.source = source;
        }

        void collect(ClassTree type) {
            for (Tree member : type.getMembers()) {
                if (member instanceof ClassTree nested) {
                    collect(nested);
                } else if (member instanceof MethodTree method) {
                    if (method.getModifiers().getFlags().contains(Modifier.NATIVE)) {
                        unsupported = true;
                    }
                    if (method.getBody() != null) {
                        collectBody(method.getBody());
                    }
                }
            }
        }

        private void collectBody(BlockTree block) {
            long start = positions.getStartPosition(unit, block);
            long end = positions.getEndPosition(unit, block);
            if (start < 0 || end <= start + 1 || end > source.length()
                    || (!bodies.isEmpty() && start <= bodies.get(bodies.size() - 1).end())
                    || source.charAt((int) start) != '{' || source.charAt((int) end - 1) != '}') {
                unsupported = true;
                return;
            }
            // Keep both outer braces in their exact surrounding source ranges.
            bodies.add(new Body((int) start + 1, (int) end - 1, block));
        }
    }

    private static boolean createsUnsupportedOutput(BlockTree tree) {
        return Boolean.TRUE.equals(new TreeScanner<Boolean, Void>() {
            @Override
            public Boolean reduce(Boolean first, Boolean second) {
                return Boolean.TRUE.equals(first) || Boolean.TRUE.equals(second);
            }

            @Override
            public Boolean visitClass(ClassTree nested, Void unused) {
                return true;
            }

            @Override
            public Boolean visitLambdaExpression(LambdaExpressionTree lambda, Void unused) {
                return true;
            }

            @Override
            public Boolean visitMemberReference(MemberReferenceTree reference, Void unused) {
                return true;
            }

            @Override
            public Boolean visitAssert(AssertTree assertion, Void unused) {
                return true;
            }

            @Override
            public Boolean visitSwitch(SwitchTree statement, Void unused) {
                return true;
            }

            @Override
            public Boolean visitSwitchExpression(SwitchExpressionTree expression, Void unused) {
                return true;
            }
        }.scan(tree, null));
    }

    private static Result refused(Status status) {
        return new Result(status, 0);
    }

    private record Body(int start, int end, BlockTree tree) {}

    private record Parsed(Status status, List<Body> bodies) {}
}
