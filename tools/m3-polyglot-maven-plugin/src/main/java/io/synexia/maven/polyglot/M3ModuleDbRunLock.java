/*
 * SPDX-FileCopyrightText: 2026 Contributors to the Synexia Project
 * SPDX-License-Identifier: Apache-2.0
 */
package io.synexia.maven.polyglot;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import javax.management.InstanceAlreadyExistsException;
import javax.management.JMException;
import javax.management.MBeanServer;
import javax.management.ObjectName;
import javax.management.StandardMBean;

/**
 * One module lease shared by every storage backend and all facade callers.
 * The lease covers fingerprinting, execution, invalidation and publication.
 * Duplicate owners are refused before opening another file descriptor, including
 * copies loaded in different Maven realms: on POSIX, closing a duplicate
 * descriptor can release the original process's locks on the same inode.
 */
final class M3ModuleDbRunLock implements AutoCloseable {
    static final String FILE = ".m3/module-state.run.lock";
    private static final int MAX_ROOT_CHARS = 8192;
    private static final String JVM_LEASE_DOMAIN = "io.synexia.maven.polyglot";
    private static final String JVM_LEASE_PREFIX = "io.synexia.maven.polyglot.ModuleStateDb.lease.v3.";

    private final Path root;
    private final MBeanServer registry;
    private final ObjectName name;
    private final LeaseMarker marker;
    private final FileChannel channel;
    private final FileLock lock;
    private boolean closed;

    private M3ModuleDbRunLock(Path root, MBeanServer registry, ObjectName name,
            LeaseMarker marker, FileChannel channel, FileLock lock) {
        this.root = root;
        this.registry = registry;
        this.name = name;
        this.marker = marker;
        this.channel = channel;
        this.lock = lock;
    }

    static M3ModuleDbRunLock acquire(Path moduleRoot) throws IOException {
        Path requested = moduleRoot.toAbsolutePath().normalize();
        if (!Files.isDirectory(requested, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("module cache root is not an ordinary directory");
        }
        Path root = requested.toRealPath();
        if (root.toString().length() > MAX_ROOT_CHARS) throw new IOException("module cache root exceeds limit");
        stateDirectory(root);
        Path path = root.resolve(FILE);
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("module cache lock is not a regular file");
        }
        // The platform registry is shared across Maven realms and remains stable
        // when plugins such as Surefire replace the JVM's Properties table.
        MBeanServer registry = ManagementFactory.getPlatformMBeanServer();
        ObjectName name = leaseName(root);
        LeaseMarker marker = new LeaseMarker();
        try {
            registry.registerMBean(marker, name);
        } catch (InstanceAlreadyExistsException busy) {
            throw new IOException("module build cache is already in use: " + root, busy);
        } catch (JMException failure) {
            throw new IOException("cannot register module build cache lease: " + root, failure);
        }
        FileChannel channel = null;
        try {
            channel = FileChannel.open(path, StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            FileLock lock;
            try {
                lock = channel.tryLock();
            } catch (OverlappingFileLockException busy) {
                throw new IOException("module build cache is already in use: " + root, busy);
            }
            if (lock == null) {
                throw new IOException("module build cache is already in use: " + root);
            }
            return new M3ModuleDbRunLock(root, registry, name, marker, channel, lock);
        } catch (IOException | RuntimeException | Error failure) {
            if (channel != null) {
                try { channel.close(); }
                catch (IOException | RuntimeException | Error suppressed) { failure.addSuppressed(suppressed); }
            }
            try { releaseJvmLease(registry, name, marker); }
            catch (IOException | RuntimeException | Error suppressed) { failure.addSuppressed(suppressed); }
            throw failure;
        }
    }

    /** Creates the ordinary {@code .m3} directory; consumer projects need no root .gitignore: it ignores itself. */
    private static void stateDirectory(Path root) throws IOException {
        Path directory = root.resolve(".m3");
        if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)
                && !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("module cache directory cannot be a symlink");
        }
        Files.createDirectories(directory);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("module cache directory is not an ordinary directory");
        }
        StateFiles.ignoreSelf(directory);
    }

    Path root() { return root; }

    synchronized boolean isValid() {
        return !closed && lock.isValid() && marker.registered;
    }

    static boolean isJvmLeaseProperty(String name) {
        if (name == null || name.length() != JVM_LEASE_PREFIX.length() + 64
                || !name.startsWith(JVM_LEASE_PREFIX)) return false;
        for (int i = JVM_LEASE_PREFIX.length(); i < name.length(); i++) {
            char ch = name.charAt(i);
            if (!(ch >= '0' && ch <= '9') && !(ch >= 'a' && ch <= 'f')) return false;
        }
        return true;
    }

    private static ObjectName leaseName(Path root) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(root.toString().getBytes(StandardCharsets.UTF_8));
            return ObjectName.getInstance(JVM_LEASE_DOMAIN, "moduleRunLease", HexFormat.of().formatHex(digest));
        } catch (NoSuchAlgorithmException | JMException impossible) {
            throw new AssertionError("Cannot encode module lease name", impossible);
        }
    }

    private static void releaseJvmLease(MBeanServer registry, ObjectName name, LeaseMarker marker)
            throws IOException {
        if (!marker.registered) return;
        marker.releaseThread = Thread.currentThread();
        try {
            registry.unregisterMBean(name);
        } catch (JMException failure) {
            throw new IOException("cannot release module build cache JVM lease", failure);
        } finally {
            marker.releaseThread = null;
        }
    }

    /** A process-local registration with no JMX attributes or operations. */
    public interface LeaseMarkerMBean {}

    private static final class LeaseMarker extends StandardMBean implements LeaseMarkerMBean {
        private volatile boolean registered = true;
        private volatile Thread releaseThread;

        private LeaseMarker() {
            super(LeaseMarkerMBean.class, false);
        }

        @Override public void preDeregister() throws Exception {
            if (releaseThread != Thread.currentThread()) {
                throw new IOException("only the module build cache owner may release its JVM lease");
            }
            super.preDeregister();
        }

        @Override public void postDeregister() {
            registered = false;
            super.postDeregister();
        }
    }

    @Override public synchronized void close() throws IOException {
        if (closed) return;
        closed = true;
        Throwable error = null;
        try {
            lock.release();
        } catch (IOException | RuntimeException | Error failure) {
            error = failure;
        }
        try {
            channel.close();
        } catch (IOException | RuntimeException | Error failure) {
            if (error == null) error = failure;
            else error.addSuppressed(failure);
        }
        try {
            releaseJvmLease(registry, name, marker);
        } catch (IOException | RuntimeException | Error failure) {
            if (error == null) error = failure;
            else error.addSuppressed(failure);
        }
        if (error instanceof IOException io) throw io;
        if (error instanceof RuntimeException runtime) throw runtime;
        if (error instanceof Error fatal) throw fatal;
    }
}
