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
package org.apache.maven.plugins.clustering.lsp;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.maven.plugins.clustering.AtomFrontEnd;
import org.apache.maven.plugins.clustering.AtomPlanes.Atom;
import org.eclipse.lsp4j.DidChangeTextDocumentParams;
import org.eclipse.lsp4j.DidCloseTextDocumentParams;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;
import org.eclipse.lsp4j.DidSaveTextDocumentParams;
import org.eclipse.lsp4j.DocumentSymbol;
import org.eclipse.lsp4j.DocumentSymbolParams;
import org.eclipse.lsp4j.InitializeParams;
import org.eclipse.lsp4j.InitializeResult;
import org.eclipse.lsp4j.ServerCapabilities;
import org.eclipse.lsp4j.SymbolInformation;
import org.eclipse.lsp4j.jsonrpc.Launcher;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.launch.LSPLauncher;
import org.eclipse.lsp4j.services.LanguageClient;
import org.eclipse.lsp4j.services.LanguageServer;
import org.eclipse.lsp4j.services.TextDocumentService;
import org.eclipse.lsp4j.services.WorkspaceService;

/** Real LSP4J loopback witness: interrupting a pending document-symbol call cancels its remote work. */
public final class LspRequestCancellationTest {
    private static final int WAIT = 10;

    private LspRequestCancellationTest() { }

    public static void main(String[] args) throws Exception {
        run(Path.of(args.length == 0 ? "target/lsp-request-cancellation" : args[0]).toAbsolutePath());
    }

    static void run(Path root) throws Exception {
        Files.createDirectories(root);
        Checks checks = new Checks("lsp request cancellation");
        scenario(root, checks, "interrupt", InterruptedException.class);
        scenario(root, checks, "timeout", TimeoutException.class);
        scenario(root, checks, "success", null);
        frontEndScenario(root.resolve("frontend-interrupt"), checks, true);
        frontEndScenario(root.resolve("frontend-timeout"), checks, false);
        interruptedBeforeStart(root, checks);
        checks.finish();
    }

    private static void scenario(Path root, Checks checks, String name, Class<?> cause) throws Exception {
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                Socket client = new Socket(InetAddress.getLoopbackAddress(), listener.getLocalPort());
                Socket peer = listener.accept()) {
            ExecutorService workers = Executors.newCachedThreadPool(r -> {
                Thread thread = new Thread(r, "request-fixture-server");
                thread.setDaemon(true);
                return thread;
            });
            PendingServer fake = new PendingServer();
            Launcher<LanguageClient> launcher = new LSPLauncher.Builder<LanguageClient>().setLocalService(fake)
                    .setRemoteInterface(LanguageClient.class).setInput(peer.getInputStream())
                    .setOutput(peer.getOutputStream()).setExecutorService(workers).create();
            var listening = launcher.startListening();
            LspSession session = null;
            AtomicReference<Throwable> failure = new AtomicReference<>();
            AtomicReference<List<Either<SymbolInformation, DocumentSymbol>>> result = new AtomicReference<>();
            AtomicBoolean interrupted = new AtomicBoolean();
            Thread caller = null;
            try {
                LspSession connected = LspSession.connect(client.getInputStream(), client.getOutputStream(), root,
                        Duration.ofSeconds(cause == TimeoutException.class ? 2 : 20));
                session = connected;
                caller = new Thread(() -> {
                    try {
                        result.set(connected.symbols(root.resolve("fixture.c"), "int value;", "c"));
                    } catch (Throwable rejected) {
                        failure.set(rejected);
                    } finally {
                        interrupted.set(Thread.currentThread().isInterrupted());
                    }
                }, "request-fixture-caller");
                caller.setDaemon(true);
                caller.start();
                if (!fake.request.await(WAIT, TimeUnit.SECONDS)) throw new IOException("missing original symbol request");
                if (cause == InterruptedException.class) caller.interrupt();
                if (cause == null) fake.answer.complete(List.of());
                caller.join(TimeUnit.SECONDS.toMillis(WAIT));
                if (caller.isAlive()) throw new IOException("original symbol call did not return");
                if (cause == null) {
                    checks.check(name + " original result returned", failure.get() == null && List.of().equals(result.get()));
                    checks.check(name + " no remote cancellation", !fake.answer.isCancelled());
                } else {
                    Throwable error = failure.get();
                    checks.check(name + " primary request failure retained", error instanceof IOException && cause.isInstance(error.getCause()));
                    // Observe the real server-side future BEFORE either transport is closed by the fixture.
                    checks.check(name + " remote pending request cancelled", fake.cancelled.await(2, TimeUnit.SECONDS)
                            && fake.answer.isCancelled());
                }
                checks.check(name + " document closed", fake.closed.await(WAIT, TimeUnit.SECONDS));
                checks.check(name + " caller interrupt state conserved", interrupted.get() == (cause == InterruptedException.class));
            } finally {
                // Finish a baseline's pending request only AFTER recording the negative witness.
                fake.answer.complete(List.of());
                if (caller != null && caller.isAlive()) caller.interrupt();
                try {
                    if (session != null) session.close();
                } finally {
                    disconnect(client, peer);
                    listening.cancel(true);
                    workers.shutdownNow();
                    if (caller != null) caller.join(TimeUnit.SECONDS.toMillis(WAIT));
                    if (!workers.awaitTermination(WAIT, TimeUnit.SECONDS)) throw new IOException("fixture workers did not terminate");
                }
            }
        }
    }

    /** Exercise the original receiving frontend, not just the individual request future. */
    private static void frontEndScenario(Path root, Checks checks, boolean interrupt) throws Exception {
        Files.createDirectories(root);
        Path file = root.resolve("fixture.c");
        Files.writeString(file, "int value() { return 1; }\n");
        List<Atom> lexical = new AtomFrontEnd.LexicalFrontEnd().atoms(root, List.of(file));
        if (lexical.isEmpty()) throw new AssertionError("fallback fixture must contain an atom");
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                Socket client = new Socket(InetAddress.getLoopbackAddress(), listener.getLocalPort());
                Socket peer = listener.accept()) {
            ExecutorService workers = Executors.newCachedThreadPool(r -> {
                Thread thread = new Thread(r, "frontend-cancellation-server");
                thread.setDaemon(true);
                return thread;
            });
            PendingServer fake = new PendingServer();
            Launcher<LanguageClient> launcher = new LSPLauncher.Builder<LanguageClient>().setLocalService(fake)
                    .setRemoteInterface(LanguageClient.class).setInput(peer.getInputStream())
                    .setOutput(peer.getOutputStream()).setExecutorService(workers).create();
            var listening = launcher.startListening();
            var outcomes = new CopyOnWriteArrayList<LspFrontEnd.Outcome>();
            Duration timeout = Duration.ofSeconds(interrupt ? 20 : 2);
            LspFrontEnd frontend = new LspFrontEnd(LspConfiguration.explicit(Map.of("c", List.of("fake")), timeout),
                    (command, dir, limit) -> LspSession.connect(client.getInputStream(), client.getOutputStream(), dir, limit),
                    outcomes::add);
            AtomicReference<Throwable> failure = new AtomicReference<>();
            AtomicReference<List<Atom>> result = new AtomicReference<>();
            AtomicBoolean interrupted = new AtomicBoolean();
            Thread caller = new Thread(() -> {
                try {
                    result.set(frontend.atoms(root, List.of(file)));
                } catch (Throwable rejected) {
                    failure.set(rejected);
                } finally {
                    interrupted.set(Thread.currentThread().isInterrupted());
                }
            }, "frontend-cancellation-caller");
            caller.setDaemon(true);
            String label = interrupt ? "frontend interrupt" : "frontend timeout";
            try {
                caller.start();
                if (!fake.request.await(WAIT, TimeUnit.SECONDS)) throw new IOException("missing frontend symbol request");
                if (interrupt) caller.interrupt();
                caller.join(TimeUnit.SECONDS.toMillis(WAIT));
                if (caller.isAlive()) throw new IOException("frontend call did not return");
                if (interrupt) {
                    Throwable error = failure.get();
                    checks.check(label + " original cancellation propagated", error instanceof IOException
                            && error.getCause() instanceof InterruptedException && result.get() == null);
                    checks.check(label + " no ordinary fallback outcome", outcomes.isEmpty());
                } else {
                    checks.check(label + " ordinary fallback atoms conserved", failure.get() == null && lexical.equals(result.get()));
                    checks.check(label + " ordinary fallback outcome", outcomes.size() == 1 && !outcomes.get(0).ok());
                }
                checks.check(label + " remote request cancelled", fake.cancelled.await(2, TimeUnit.SECONDS) && fake.answer.isCancelled());
                checks.check(label + " document closed", fake.closed.await(WAIT, TimeUnit.SECONDS));
                checks.check(label + " caller interrupt state conserved", interrupted.get() == interrupt);
            } finally {
                fake.answer.complete(List.of());
                if (caller.isAlive()) caller.interrupt();
                disconnect(client, peer);
                listening.cancel(true);
                workers.shutdownNow();
                caller.join(TimeUnit.SECONDS.toMillis(WAIT));
                if (!workers.awaitTermination(WAIT, TimeUnit.SECONDS)) throw new IOException("frontend fixture workers did not terminate");
            }
        }
    }

    private static void interruptedBeforeStart(Path root, Checks checks) throws Exception {
        Path file = root.resolve("pre-interrupted.c");
        Files.writeString(file, "int value() { return 1; }\n");
        AtomicBoolean started = new AtomicBoolean();
        var outcomes = new CopyOnWriteArrayList<LspFrontEnd.Outcome>();
        LspFrontEnd frontend = new LspFrontEnd(LspConfiguration.explicit(Map.of("c", List.of("fake")), Duration.ofSeconds(2)),
                (command, dir, limit) -> {
                    started.set(true);
                    throw new IOException("unwanted server start");
                }, outcomes::add);
        Throwable error = null;
        Thread.currentThread().interrupt();
        try {
            frontend.atoms(root, List.of(file));
        } catch (IOException rejected) {
            error = rejected;
        } finally {
            checks.check("frontend pre-interrupt flag conserved", Thread.interrupted());
        }
        checks.check("frontend pre-interrupt propagated", error instanceof IOException && error.getCause() instanceof InterruptedException);
        checks.check("frontend pre-interrupt no server or fallback", !started.get() && outcomes.isEmpty());
    }

    private static void disconnect(Socket client, Socket peer) throws IOException {
        try {
            client.close();
        } finally {
            peer.close();
        }
    }

    private static final class PendingServer implements LanguageServer, TextDocumentService {
        private final CountDownLatch request = new CountDownLatch(1);
        private final CountDownLatch closed = new CountDownLatch(1);
        private final CountDownLatch cancelled = new CountDownLatch(1);
        private final CompletableFuture<List<Either<SymbolInformation, DocumentSymbol>>> answer = new CompletableFuture<>();

        PendingServer() {
            answer.whenComplete((value, failure) -> { if (answer.isCancelled()) cancelled.countDown(); });
        }

        @Override public CompletableFuture<InitializeResult> initialize(InitializeParams params) {
            ServerCapabilities capabilities = new ServerCapabilities();
            capabilities.setDocumentSymbolProvider(true);
            return CompletableFuture.completedFuture(new InitializeResult(capabilities));
        }
        @Override public CompletableFuture<Object> shutdown() { return CompletableFuture.completedFuture(null); }
        @Override public void exit() { }
        @Override public TextDocumentService getTextDocumentService() { return this; }
        @Override public WorkspaceService getWorkspaceService() { return null; }
        @Override public void didOpen(DidOpenTextDocumentParams params) { }
        @Override public void didChange(DidChangeTextDocumentParams params) { }
        @Override public void didClose(DidCloseTextDocumentParams params) { closed.countDown(); }
        @Override public void didSave(DidSaveTextDocumentParams params) { }
        @Override public CompletableFuture<List<Either<SymbolInformation, DocumentSymbol>>> documentSymbol(DocumentSymbolParams params) {
            request.countDown();
            return answer;
        }
    }
}
