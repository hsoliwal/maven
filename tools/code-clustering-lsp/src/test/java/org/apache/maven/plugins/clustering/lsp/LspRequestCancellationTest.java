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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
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
