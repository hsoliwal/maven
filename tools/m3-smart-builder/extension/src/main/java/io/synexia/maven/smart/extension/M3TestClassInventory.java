// SPDX-License-Identifier: Apache-2.0
package io.synexia.maven.smart.extension;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** Exact fingerprints and declared source ownership for ordinary Java 17 test class files. */
public final class M3TestClassInventory {
    private static final int MAX_FILE_BYTES = 4 << 20;
    private static final int MAX_ENTRIES = 65_536;
    private static final Pattern JAVA_PATH = Pattern.compile(
            "(?:[A-Za-z_$][A-Za-z0-9_$]*/)*(?:[A-Za-z_$][A-Za-z0-9_$]*|package-info)");

    private M3TestClassInventory() {}

    public record OwnedClass(String sourcePath, String sourceSha256, String classSha256) {}

    public record Inventory(Map<String, String> sources, Map<String, OwnedClass> classes) {
        public Inventory {
            sources = Collections.unmodifiableMap(new TreeMap<>(sources));
            classes = Collections.unmodifiableMap(new TreeMap<>(classes));
        }

        public Set<String> outputPaths(String sourcePath) {
            Set<String> paths = new TreeSet<>();
            classes.forEach((path, owner) -> {
                if (owner.sourcePath().equals(sourcePath)) {
                    paths.add(path);
                }
            });
            return Collections.unmodifiableSet(paths);
        }

        /** Checks complete output membership and ownership without expecting class bytes to be unchanged. */
        public void requireOwners(Map<String, String> expectedClassToSource) throws IOException {
            Map<String, String> actual = new TreeMap<>();
            classes.forEach((path, owner) -> actual.put(path, owner.sourcePath()));
            if (!actual.equals(expectedClassToSource)) {
                throw new IOException("test class output paths or source owners differ from the sealed inventory");
            }
        }
    }

    /**
     * Class outputs may be a subset of the sources. Supplying the prior stock SHA inventory and
     * authenticating the compiler run remain the caller's responsibility.
     */
    public static Inventory inspect(Path testSourceRoot, Path classRoot) throws IOException {
        Path source = checkedRoot(testSourceRoot);
        Path classes = checkedRoot(classRoot);
        if (source.startsWith(classes) || classes.startsWith(source)) {
            throw new IOException("source and class inventories overlap");
        }
        Map<String, String> sources = new TreeMap<>();
        scan(source, ".java", (file, path, bytes) -> {
            String stem = path.substring(0, path.length() - ".java".length());
            requireJavaPath(stem, path);
            sources.put(path, sha256(bytes));
        });
        Map<String, OwnedClass> owned = new TreeMap<>();
        scan(classes, ".class", (file, path, bytes) -> {
            ClassIdentity identity;
            try {
                identity = readClass(bytes);
            } catch (IOException malformed) {
                throw new IOException("unsupported test class file: " + path, malformed);
            }
            requireJavaPath(identity.binary(), path);
            if (!path.equals(identity.binary() + ".class")) {
                throw new IOException("test class path does not match its binary name: " + path);
            }
            if (identity.source().contains("/") || !identity.source().endsWith(".java")) {
                throw new IOException("invalid test class SourceFile attribute: " + path);
            }
            int separator = path.lastIndexOf('/');
            String owner = path.substring(0, separator + 1) + identity.source();
            String sourceSha = sources.get(owner);
            if (sourceSha == null) {
                throw new IOException("test class has no owned source: " + path);
            }
            owned.put(path, new OwnedClass(owner, sourceSha, sha256(bytes)));
        });
        return new Inventory(sources, owned);
    }

    private static Path checkedRoot(Path requested) throws IOException {
        Path absolute = requested.toAbsolutePath().normalize();
        for (Path path = absolute; path != null; path = path.getParent()) {
            if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path)) {
                throw new IOException("test inventory root has an invalid path component: " + path);
            }
        }
        if (!absolute.toRealPath().equals(absolute)) {
            throw new IOException("test inventory root resolves through an alias: " + absolute);
        }
        return absolute;
    }

    private static void scan(Path root, String suffix, ReadFile consume) throws IOException {
        Set<String> names = new HashSet<>();
        Set<Object> fileKeys = new HashSet<>();
        boolean unix = root.getFileSystem().supportedFileAttributeViews().contains("unix");
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            private int entries;

            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes meta) throws IOException {
                check(directory, meta);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes meta) throws IOException {
                check(file, meta);
                if (!meta.isRegularFile()) {
                    throw new IOException("nonregular file in test inventory: " + file);
                }
                // Other regular files belong to the caller's resource inventory.
                String name = root.relativize(file).toString().replace(file.getFileSystem().getSeparator(), "/");
                if (name.toLowerCase(Locale.ROOT).endsWith(suffix)) {
                    if (!name.endsWith(suffix)) {
                        throw new IOException("unexpected class/source extension case: " + file);
                    }
                    if (unix && !Integer.valueOf(1).equals(Files.getAttribute(file, "unix:nlink", LinkOption.NOFOLLOW_LINKS))) {
                        throw new IOException("hard-linked class/source file: " + file);
                    }
                    consume.read(file, name, snapshot(file, meta));
                }
                return FileVisitResult.CONTINUE;
            }

            private void check(Path path, BasicFileAttributes meta) throws IOException {
                String key = root.relativize(path).toString().toLowerCase(Locale.ROOT);
                if (++entries > MAX_ENTRIES || !names.add(key) || meta.isSymbolicLink() || meta.isOther()
                        || !path.toRealPath().equals(path) || (meta.fileKey() != null && !fileKeys.add(meta.fileKey()))) {
                    throw new IOException("aliased, duplicate or excessive test inventory entry: " + path);
                }
            }
        });
    }

    private static byte[] snapshot(Path file, BasicFileAttributes before) throws IOException {
        if (before.size() < 1 || before.size() > MAX_FILE_BYTES) {
            throw new IOException("unsupported test inventory file size: " + file);
        }
        byte[] bytes;
        try (var in = Files.newInputStream(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            bytes = in.readNBytes((int) before.size() + 1);
        }
        BasicFileAttributes after = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (bytes.length != before.size() || after.size() != before.size() || !after.isRegularFile()
                || !before.lastModifiedTime().equals(after.lastModifiedTime()) || !file.toRealPath().equals(file)
                || !java.util.Objects.equals(before.fileKey(), after.fileKey())) {
            throw new IOException("test inventory file changed while reading: " + file);
        }
        return bytes;
    }

    private static ClassIdentity readClass(byte[] bytes) throws IOException {
        try (DataInputStream data = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (data.readInt() != 0xcafebabe || data.readUnsignedShort() != 0 || data.readUnsignedShort() != 61) {
                throw new IOException("expected a non-preview Java 17 class file");
            }
            ConstantPool pool = new ConstantPool(data);
            int access = data.readUnsignedShort();
            if ((access & 0x8000) != 0) {
                throw new IOException("module descriptors are outside test class ownership");
            }
            String binary = pool.className(data.readUnsignedShort());
            int superClass = data.readUnsignedShort();
            if (superClass != 0 || !binary.equals("java/lang/Object")) {
                pool.className(superClass);
            }
            int interfaces = data.readUnsignedShort();
            for (int i = 0; i < interfaces; i++) {
                pool.className(data.readUnsignedShort());
            }
            skipMembers(data, pool);
            skipMembers(data, pool);
            String source = null;
            int attributeCount = data.readUnsignedShort();
            for (int i = 0; i < attributeCount; i++) {
                String name = pool.utf8(data.readUnsignedShort());
                long size = Integer.toUnsignedLong(data.readInt());
                if (name.equals("SourceFile")) {
                    if (source != null || size != 2) {
                        throw new IOException("duplicate or malformed class SourceFile attribute");
                    }
                    source = pool.utf8(data.readUnsignedShort());
                } else {
                    data.skipNBytes(size);
                }
            }
            if (source == null || data.read() != -1) {
                throw new IOException("missing class SourceFile attribute or trailing class file bytes");
            }
            return new ClassIdentity(binary, source);
        }
    }

    private static void skipMembers(DataInputStream data, ConstantPool pool) throws IOException {
        int count = data.readUnsignedShort();
        for (int i = 0; i < count; i++) {
            data.readUnsignedShort(); // access flags
            pool.utf8(data.readUnsignedShort()); // member name
            pool.utf8(data.readUnsignedShort()); // member descriptor
            int attributes = data.readUnsignedShort();
            for (int k = 0; k < attributes; k++) {
                pool.utf8(data.readUnsignedShort());
                data.skipNBytes(Integer.toUnsignedLong(data.readInt()));
            }
        }
    }

    private static final class ConstantPool {
        private final String[] text;
        private final int[] classes;

        ConstantPool(DataInputStream data) throws IOException {
            int count = data.readUnsignedShort();
            text = new String[count];
            classes = new int[count];
            for (int i = 1; i < count; i++) {
                int tag = data.readUnsignedByte();
                switch (tag) {
                    case 1 -> text[i] = data.readUTF();
                    case 3, 4, 9, 10, 11, 12, 17, 18 -> data.skipNBytes(4);
                    case 5, 6 -> {
                        if (++i >= count) {
                            throw new IOException("bad double-width class constant");
                        }
                        data.skipNBytes(8);
                    }
                    case 7 -> classes[i] = data.readUnsignedShort();
                    case 8, 16, 19, 20 -> data.skipNBytes(2);
                    case 15 -> data.skipNBytes(3);
                    default -> throw new IOException("unknown JVM constant tag: " + tag);
                }
            }
        }

        String utf8(int index) throws IOException {
            if (index <= 0 || index >= text.length || text[index] == null) {
                throw new IOException("invalid JVM UTF-8 constant reference");
            }
            return text[index];
        }

        String className(int index) throws IOException {
            if (index <= 0 || index >= classes.length || classes[index] == 0) {
                throw new IOException("invalid JVM class constant reference");
            }
            return utf8(classes[index]);
        }
    }

    private static void requireJavaPath(String name, String path) throws IOException {
        if (!JAVA_PATH.matcher(name).matches()) {
            throw new IOException("unsupported binary or source path: " + path);
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Java SHA-256 provider is missing", impossible);
        }
    }

    private record ClassIdentity(String binary, String source) {}

    @FunctionalInterface
    private interface ReadFile {
        void read(Path file, String path, byte[] bytes) throws IOException;
    }
}
