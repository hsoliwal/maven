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

import java.io.Closeable;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.apache.maven.plugins.clustering.AtomFrontEnd;
import org.apache.maven.plugins.clustering.AtomPlanes;
import org.apache.maven.plugins.clustering.AtomPlanes.Atom;
import org.eclipse.lsp4j.jsonrpc.Launcher;
import org.eclipse.lsp4j.launch.LSPLauncher;
import org.eclipse.lsp4j.services.LanguageClient;

/**
 * The LSP front end against an in-process server over a loopback socket. It checks the initialize capabilities,
 * the symbols that become atoms (TYPE, METHOD, a qualified method name), the logic plane of a renamed copy, the
 * fallback to the built-in front ends when the server cannot start, service discovery, and the configuration parser.
 * If clangd is on the PATH, it also atomizes a C++ file through it. Argument: a scratch directory.
 */
public final class LspFrontEndTest {
    private static final String JS = String.join("\n", "class Bag {", "  size(items) {", "    return items.length;", "  }",
            "}", "function sum(values) {", "  let total = 0;", "  for (const v of values) { total += v; }",
            "  return total;", "}", "function add(xs) {", "  let acc = 0;", "  for (const x of xs) { acc += x; }",
            "  return acc;", "}", "");
    private static final String CPP = String.join("\n", "struct Point {", "  double x, y;",
            "  double norm() const { return x * x + y * y; }", "};", "int sum(const int* v, int n) {",
            "  int total = 0;", "  for (int i = 0; i < n; i++) { total += v[i]; }", "  return total;", "}",
            "int add(const int* w, int m) {", "  int acc = 0;", "  for (int j = 0; j < m; j++) { acc += w[j]; }",
            "  return acc;", "}", "");
    private static int failures;

    private LspFrontEndTest() { }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args.length > 0 ? args[0] : "target/lsp-test").toAbsolutePath();
        Path src = dir.resolve("src");
        Files.createDirectories(src);
        Files.writeString(src.resolve("a.js"), JS, StandardCharsets.UTF_8);
        FakeLanguageServer fake = new FakeLanguageServer();
        LoopbackFixture transport = new LoopbackFixture(fake);
        try (transport) {
            LspFrontEnd lsp = new LspFrontEnd(Map.of("js", List.of("fake")), Duration.ofSeconds(20),
                    transport::connect);
            List<Atom> atoms = AtomPlanes.scan(List.of(src), List.of(lsp));
            String names = atoms.stream().map(a -> a.kind() + "#" + a.symbol()).sorted().collect(Collectors.joining(" "));
            check("hierarchical symbols requested", fake.initialized && fake.symbolRequests == 1);
            check("atoms " + names, names.equals("METHOD#Bag.size(1) METHOD#add(1) METHOD#sum(1) TYPE#Bag"));
            Atom sum = find(atoms, "sum(1)");
            Atom add = find(atoms, "add(1)");
            check("logic: renamed copy through the server", sum.logic().equals(add.logic()) && !sum.exact().equals(add.exact()));
            Atom bag = find(atoms, "Bag");
            Atom size = find(atoms, "Bag.size(1)");
            check("lines from the server's ranges: Bag 1-5, Bag.size 2-4, sum 6-10", bag.line() == 1 && bag.endLine() == 5
                    && size.line() == 2 && size.endLine() == 4 && sum.line() == 6 && sum.endLine() == 10);
        }
        check("in-process socket reader and server workers terminated", transport.stopped());
        LspFrontEnd broken = new LspFrontEnd(Map.of("js", List.of("no-such-language-server-binary")), Duration.ofSeconds(5),
                LspSession::start);
        List<Atom> fallback = AtomPlanes.scan(List.of(src), List.of(broken));
        check("fallback to lexical when the server cannot start: " + fallback.size(), fallback.size() == 4);
        check("parse configuration", LspConfiguration.parse("c,H=clangd;py=pyright-langserver --stdio;bad", m -> { }).equals(Map.of(
                "c", List.of("clangd"), "h", List.of("clangd"), "py", List.of("pyright-langserver", "--stdio"))));
        System.setProperty("clustering.lsp.servers", "js=x");
        check("service discovery", AtomFrontEnd.all().stream().anyMatch(f -> f.name().equals("lsp")));
        System.clearProperty("clustering.lsp.servers");
        LspInitializationCleanupTest.run(dir.resolve("initialization-cleanup"));
        LspRequestCancellationTest.run(dir.resolve("request-cancellation"));
        clangd(dir);
        if (failures > 0) throw new AssertionError(failures + " LSP front end checks failed");
        System.err.println("lsp front end: all checks passed");
    }

    /**
     * Owns only this test's loopback transport. Synchronous connect/accept prevents a connection from racing
     * past cleanup. The successful LspSession still owns its executor; this fixture closes its sockets and
     * observes the exact reader/worker threads after that session has closed.
     */
    private static final class LoopbackFixture implements AutoCloseable {
        private static final int CONNECT_MILLIS = 20_000;
        private static final int CLEANUP_SECONDS = 5;
        private final List<Thread> workers = new CopyOnWriteArrayList<>();
        private final AtomicReference<Thread> clientReader = new AtomicReference<>();
        private final ExecutorService threads = Executors.newCachedThreadPool(r -> {
            Thread thread = new Thread(r, "fake-server");
            thread.setDaemon(true);
            workers.add(thread);
            return thread;
        });
        private ServerSocket listener;
        private Socket client;
        private Socket connection;
        private Future<Void> listening;

        private LoopbackFixture(FakeLanguageServer fake) throws IOException {
            try {
                listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                listener.setSoTimeout(CONNECT_MILLIS);
                client = new Socket();
                client.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), listener.getLocalPort()),
                        CONNECT_MILLIS);
                connection = listener.accept();
                Launcher<LanguageClient> launcher = new LSPLauncher.Builder<LanguageClient>().setLocalService(fake)
                        .setRemoteInterface(LanguageClient.class).setInput(connection.getInputStream())
                        .setOutput(connection.getOutputStream()).setExecutorService(threads).create();
                listening = launcher.startListening();
            } catch (IOException | RuntimeException | Error failure) {
                try {
                    close();
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }

        private LspSession connect(List<String> command, Path root, Duration timeout) throws IOException {
            InputStream input = new FilterInputStream(client.getInputStream()) {
                @Override public int read() throws IOException {
                    recordReader();
                    return super.read();
                }

                @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                    recordReader();
                    return super.read(bytes, offset, length);
                }
            };
            return LspSession.connect(input, client.getOutputStream(), root, timeout);
        }

        private void recordReader() throws IOException {
            Thread current = Thread.currentThread();
            clientReader.compareAndSet(null, current);
            if (clientReader.get() != current) throw new IOException("test socket has more than one client reader");
        }

        @Override public void close() throws IOException {
            IOException failure = closeSocket(client, null);
            try {
                if (listening != null) listening.get(CLEANUP_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                failure = append(failure, e);
            } catch (CancellationException | ExecutionException | TimeoutException e) {
                failure = append(failure, e);
            }
            failure = closeSocket(connection, failure);
            failure = closeSocket(listener, failure);
            threads.shutdownNow();
            try {
                if (!threads.awaitTermination(CLEANUP_SECONDS, TimeUnit.SECONDS)) {
                    throw new IOException("test server executor did not terminate");
                }
                for (Thread worker : workers) awaitStopped(worker);
                Thread reader = clientReader.get();
                if (reader != null) awaitStopped(reader);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                failure = append(failure, e);
            } catch (IOException e) {
                failure = append(failure, e);
            }
            if (failure != null) throw failure;
        }

        private boolean stopped() {
            Thread reader = clientReader.get();
            return reader != null && !reader.isAlive() && threads.isTerminated()
                    && workers.stream().noneMatch(Thread::isAlive);
        }

        private static void awaitStopped(Thread thread) throws InterruptedException, IOException {
            TimeUnit.SECONDS.timedJoin(thread, CLEANUP_SECONDS);
            if (thread.isAlive()) throw new IOException("test transport thread did not terminate: " + thread.getName());
        }

        private static IOException closeSocket(Closeable socket, IOException failure) {
            try {
                if (socket != null) socket.close();
            } catch (IOException e) {
                return append(failure, e);
            }
            return failure;
        }

        private static IOException append(IOException failure, Exception next) {
            IOException recorded = next instanceof IOException io ? io : new IOException("test transport cleanup failed", next);
            if (failure == null) return recorded;
            failure.addSuppressed(recorded);
            return failure;
        }
    }

    /** A real language core: clangd (Eclipse CDT's LSP server), when installed. */
    private static void clangd(Path dir) throws Exception {
        Path src = dir.resolve("cpp");
        Files.createDirectories(src);
        try {
            LspSession.start(List.of("clangd"), src, Duration.ofSeconds(60)).close();
            System.err.println("clangd answers initialize");
        } catch (IOException e) {
            System.err.println("SKIP clangd cannot start here: " + e.getMessage());
            return;
        }
        Files.writeString(src.resolve("p.cpp"), CPP, StandardCharsets.UTF_8);
        int[] sessions = {0};
        LspFrontEnd lsp = new LspFrontEnd(Map.of("cpp", List.of("clangd")), Duration.ofSeconds(60), (cmd, root, timeout) -> {
            LspSession session = LspSession.start(cmd, root, timeout);
            sessions[0]++;
            return session;
        });
        List<Atom> atoms = AtomPlanes.scan(List.of(src), List.of(lsp));
        String names = atoms.stream().map(a -> a.kind() + "#" + a.symbol()).sorted().collect(Collectors.joining(" "));
        check("clangd session ran", sessions[0] == 1);
        check("clangd atoms " + names, names.contains("TYPE#Point") && names.contains("METHOD#Point.norm(0)")
                && names.contains("METHOD#sum(2)") && names.contains("METHOD#add(2)"));
        Atom sum = find(atoms, "sum(2)");
        Atom add = find(atoms, "add(2)");
        check("clangd logic: renamed copy", sum != null && add != null && sum.logic().equals(add.logic()));
    }

    private static Atom find(List<Atom> atoms, String symbol) {
        return atoms.stream().filter(a -> a.symbol().equals(symbol)).findFirst().orElse(null);
    }

    private static void check(String name, boolean ok) {
        if (!ok) failures++;
        System.err.println((ok ? "PASS " : "FAIL ") + name);
    }
}
