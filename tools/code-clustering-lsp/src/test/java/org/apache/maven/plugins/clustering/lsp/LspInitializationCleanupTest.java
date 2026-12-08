/*
 * SPDX-FileCopyrightText: 2026 Contributors to the Synexia Project (M3)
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
package org.apache.maven.plugins.clustering.lsp;

import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.eclipse.lsp4j.InitializeParams;
import org.eclipse.lsp4j.InitializeResult;
import org.eclipse.lsp4j.jsonrpc.Launcher;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.eclipse.lsp4j.launch.LSPLauncher;
import org.eclipse.lsp4j.services.LanguageClient;
import org.eclipse.lsp4j.services.LanguageServer;
import org.eclipse.lsp4j.services.TextDocumentService;
import org.eclipse.lsp4j.services.WorkspaceService;

/** Failure-before-return cleanup against the real LSP4J transport, not a replacement client. */
public final class LspInitializationCleanupTest {
    private static final int WAIT_SECONDS = 8;
    private static final String CLOSE_FAILURE = "fixture output close failure";

    private LspInitializationCleanupTest() { }

    public static void main(String[] args) throws Exception {
        run(Path.of(args.length > 0 ? args[0] : "target/lsp-initialization-cleanup").toAbsolutePath());
    }

    static void run(Path root) throws Exception {
        Files.createDirectories(root);
        Checks checks = new Checks("lsp initialization cleanup");
        connection(root, checks, "timeout", TimeoutException.class, false);
        connection(root, checks, "server error", ExecutionException.class, false);
        connection(root, checks, "interruption", InterruptedException.class, false);
        connection(root, checks, "close failure", ExecutionException.class, true);
        process(root.resolve("child"), checks);
        checks.finish();
    }

    private static void connection(Path root, Checks checks, String name, Class<?> cause, boolean closeFailure)
            throws Exception {
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                Socket client = new Socket(InetAddress.getLoopbackAddress(), listener.getLocalPort());
                Socket peer = listener.accept()) {
            ExecutorService workers = Executors.newCachedThreadPool(r -> {
                Thread thread = new Thread(r, "initialization-fixture-server");
                thread.setDaemon(true);
                return thread;
            });
            ControlledServer fake = new ControlledServer();
            Launcher<LanguageClient> launcher = new LSPLauncher.Builder<LanguageClient>().setLocalService(fake)
                    .setRemoteInterface(LanguageClient.class).setInput(peer.getInputStream())
                    .setOutput(peer.getOutputStream()).setExecutorService(workers).create();
            var listening = launcher.startListening();
            TrackingInput in = new TrackingInput(client.getInputStream());
            TrackingOutput out = new TrackingOutput(client.getOutputStream(), closeFailure);
            AtomicReference<Throwable> result = new AtomicReference<>();
            AtomicBoolean interruptPreserved = new AtomicBoolean();
            Thread caller = new Thread(() -> {
                try {
                    LspSession unexpected = LspSession.connect(in, out, root,
                            Duration.ofSeconds(cause == TimeoutException.class ? 2 : 20));
                    unexpected.close();
                    result.set(new AssertionError("failed handshake returned a session"));
                } catch (Throwable failure) {
                    result.set(failure);
                    interruptPreserved.set(Thread.currentThread().isInterrupted());
                }
            }, "initialization-fixture-caller");
            caller.setDaemon(true);
            try {
                caller.start();
                if (!fake.request.await(WAIT_SECONDS, TimeUnit.SECONDS)
                        || !in.entered.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                    throw new IOException("fixture did not observe initialize and client read");
                }
                if (cause == InterruptedException.class) caller.interrupt();
                if (cause == ExecutionException.class) {
                    fake.response.completeExceptionally(new ResponseErrorException(new ResponseError(
                            ResponseErrorCode.InternalError, "fixture initialize rejection", null)));
                }
                caller.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
                if (caller.isAlive()) throw new IOException("failed initialize did not return");
                Throwable failure = result.get();
                checks.check(name + " primary initialization failure retained",
                        failure instanceof IOException && cause.isInstance(failure.getCause()));
                checks.check(name + " both transport closes attempted", in.closed.get() && out.closed.get());
                Thread reader = in.reader.get();
                if (reader != null) reader.join(500);
                checks.check(name + " actual client reader terminated before fixture cleanup",
                        reader != null && !reader.isAlive());
                if (cause == InterruptedException.class) {
                    checks.check(name + " caller interrupt restored", interruptPreserved.get());
                }
                if (closeFailure) {
                    checks.check(name + " secondary close failure suppressed on primary", failure != null
                            && Arrays.stream(failure.getSuppressed()).anyMatch(e -> CLOSE_FAILURE.equals(e.getMessage())));
                }
            } finally {
                // Baseline also runs this cleanup, but only after observing the session's own behavior.
                disconnect(client, peer);
                listening.cancel(true);
                workers.shutdownNow();
                caller.interrupt();
                caller.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
                if (!workers.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS)) {
                    throw new IOException("fixture server workers did not terminate");
                }
                Thread reader = in.reader.get();
                // The historical leaking executor may retain its idle daemon worker.
                // The negative witness has already recorded that failure.
                if (reader != null) reader.join(500);
            }
        }
    }

    private static void disconnect(Socket client, Socket peer) throws IOException {
        try {
            client.close();
        } finally {
            peer.close();
        }
    }

    private static void process(Path root, Checks checks) throws Exception {
        Files.createDirectories(root);
        Path pidFile = root.resolve("fixture.pid");
        Files.deleteIfExists(pidFile);
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        if (!Files.exists(java)) java = java.resolveSibling("java.exe");
        Path classes = Path.of(SilentServer.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Throwable failure = null;
        try {
            LspSession unexpected = LspSession.start(List.of(java.toString(), "-cp", classes.toString(),
                    SilentServer.class.getName()), root, Duration.ofSeconds(3));
            unexpected.close();
        } catch (IOException rejected) {
            failure = rejected;
        }
        checks.check("process primary initialization timeout retained",
                failure instanceof IOException && failure.getCause() instanceof TimeoutException);
        if (!Files.isRegularFile(pidFile)) throw new IOException("fixture child did not start");
        long pid = Long.parseLong(Files.readString(pidFile).strip());
        try {
            checks.check("failed initialization child terminated before return",
                    ProcessHandle.of(pid).map(p -> !p.isAlive()).orElse(true));
        } finally {
            // Ensure no fixture child survives a negative baseline run.
            ProcessHandle.of(pid).ifPresent(p -> {
                if (p.isAlive()) p.destroyForcibly();
            });
        }
    }

    /** A harmless test process that never answers the initialize request. */
    public static final class SilentServer {
        private SilentServer() { }
        public static void main(String[] args) throws Exception {
            Files.writeString(Path.of("fixture.pid"), Long.toString(ProcessHandle.current().pid()));
            Thread.sleep(TimeUnit.MINUTES.toMillis(2));
        }
    }

    private static final class ControlledServer implements LanguageServer {
        private final CountDownLatch request = new CountDownLatch(1);
        private final CompletableFuture<InitializeResult> response = new CompletableFuture<>();
        @Override public CompletableFuture<InitializeResult> initialize(InitializeParams params) {
            request.countDown();
            return response;
        }
        @Override public CompletableFuture<Object> shutdown() { return CompletableFuture.completedFuture(null); }
        @Override public void exit() { }
        @Override public TextDocumentService getTextDocumentService() { return null; }
        @Override public WorkspaceService getWorkspaceService() { return null; }
    }

    private static final class TrackingInput extends FilterInputStream {
        private final AtomicReference<Thread> reader = new AtomicReference<>();
        private final CountDownLatch entered = new CountDownLatch(1);
        private final AtomicBoolean closed = new AtomicBoolean();
        private TrackingInput(InputStream input) { super(input); }
        private void record() { reader.compareAndSet(null, Thread.currentThread()); entered.countDown(); }
        @Override public int read() throws IOException { record(); return super.read(); }
        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
            record(); return super.read(bytes, offset, length);
        }
        @Override public void close() throws IOException { closed.set(true); super.close(); }
    }

    private static final class TrackingOutput extends FilterOutputStream {
        private final boolean closeFailure;
        private final AtomicBoolean closed = new AtomicBoolean();
        private TrackingOutput(OutputStream output, boolean closeFailure) {
            super(output);
            this.closeFailure = closeFailure;
        }
        @Override public void write(byte[] bytes, int offset, int length) throws IOException {
            out.write(bytes, offset, length);
        }
        @Override public void close() throws IOException {
            closed.set(true);
            out.close();
            if (closeFailure) throw new IOException(CLOSE_FAILURE);
        }
    }
}
