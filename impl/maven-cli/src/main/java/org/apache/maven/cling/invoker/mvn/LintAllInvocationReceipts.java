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
package org.apache.maven.cling.invoker.mvn;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import org.apache.maven.execution.ExecutionEvent;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.project.MavenProject;

/** Records diagnostics supplied by compiler executions observed in this Maven invocation. */
final class LintAllInvocationReceipts {
    private static final String BRIDGE = "org.apache.maven.lint-all.invocation-receipts";
    private static final String SCHEMA = "maven-lint-all-invocation-v1";
    private static final long MAX_RECEIPT_BYTES = 64L << 20;

    private final String id = UUID.randomUUID().toString();
    private final List<Occurrence> occurrences = new ArrayList<>();
    private final Map<MojoExecution, BiConsumer<String, String>> active = new ConcurrentHashMap<>();

    void attach(MavenSession session) {
        session.getRequest().getData().put(BRIDGE, active);
    }

    void detach(MavenSession session) {
        session.getRequest().getData().remove(BRIDGE, active);
        active.values().forEach(LintAllInvocationReceipts::close);
        active.clear();
    }

    synchronized void started(ExecutionEvent event) {
        MojoExecution execution = event.getMojoExecution();
        MavenProject project = event.getProject();
        if (project == null || !isCompiler(execution)) {
            return;
        }
        MavenProject top = event.getSession().getTopLevelProject();
        Path directory = top != null ? LintAllReport.buildDirectory(top) : null;
        Occurrence occurrence = new Occurrence(
                occurrences.size() + 1, project.getId(), execution.getGoal(), execution.getExecutionId(), directory);
        if (active.putIfAbsent(execution, occurrence) == null) {
            occurrences.add(occurrence);
        }
    }

    void ended(ExecutionEvent event) {
        if (event.getMojoExecution() != null) {
            close(active.remove(event.getMojoExecution()));
        }
    }

    private static void close(BiConsumer<String, String> receiver) {
        if (receiver instanceof Occurrence occurrence) {
            occurrence.close();
        }
    }

    private static boolean isCompiler(MojoExecution execution) {
        return execution != null
                && "org.apache.maven.plugins".equals(execution.getGroupId())
                && "maven-compiler-plugin".equals(execution.getArtifactId())
                && ("compile".equals(execution.getGoal()) || "testCompile".equals(execution.getGoal()));
    }

    void publish(Path directory, List<String> filters, Consumer<String> info, Consumer<String> warn) {
        try {
            Path run = runDirectory(directory);
            StringBuilder index = new StringBuilder("# ")
                    .append(SCHEMA)
                    .append('\n')
                    .append("# invocation\t")
                    .append(id)
                    .append('\n')
                    .append("# filters\t")
                    .append(cell(String.join("; ", filters)))
                    .append('\n')
                    .append("occurrence\tmodule\tgoal\texecution\tobservation\tcapture\treceipt\tsha256\n");
            synchronized (this) {
                for (Occurrence occurrence : occurrences) {
                    index.append(occurrence.indexRow(run));
                }
            }
            Path path = run.resolve("INDEX.tsv");
            write(path, index.toString().getBytes(StandardCharsets.UTF_8));
            info.accept("lint-all: current invocation compiler receipts: " + path);
        } catch (IOException e) {
            warn.accept("lint-all: could not publish current invocation compiler receipts: " + e);
        }
    }

    private Path runDirectory(Path directory) throws IOException {
        Path run = directory.toAbsolutePath().normalize().resolve("invocation-" + id);
        Path current = run.getRoot();
        for (Path part : run) {
            current = current.resolve(part);
            try {
                Files.createDirectory(current);
            } catch (FileAlreadyExistsException existing) {
                if (!Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
                    throw existing;
                }
            }
        }
        return run;
    }

    private static void write(Path path, byte[] data) throws IOException {
        Path temporary = Files.createTempFile(path.getParent(), ".lint-all-", ".tmp");
        try {
            Files.write(temporary, data);
            Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static String cell(String value) {
        return value == null ? "" : value.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ');
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean matches(Path receipt, String sha256) {
        try {
            if (!Files.isRegularFile(receipt, LinkOption.NOFOLLOW_LINKS) || Files.size(receipt) > MAX_RECEIPT_BYTES) {
                return false;
            }
            try (InputStream input = Files.newInputStream(receipt, LinkOption.NOFOLLOW_LINKS);
                    DigestInputStream data = new DigestInputStream(input, sha256())) {
                data.transferTo(OutputStream.nullOutputStream());
                return sha256.equals(
                        HexFormat.of().formatHex(data.getMessageDigest().digest()));
            }
        } catch (IOException e) {
            return false;
        }
    }

    private final class Occurrence implements BiConsumer<String, String> {
        private final int ordinal;
        private final String module;
        private final String goal;
        private final String execution;
        private final Path directory;
        private final String file;
        private String capture = "";
        private String digest = "";
        private String state = "NO_CURRENT_RECEIPT";
        private boolean closed;

        Occurrence(int ordinal, String module, String goal, String execution, Path directory) {
            this.ordinal = ordinal;
            this.module = cell(module);
            this.goal = cell(goal);
            this.execution = cell(execution);
            this.directory = directory;
            this.file = "execution-" + ordinal + ".tsv";
        }

        synchronized void close() {
            closed = true;
        }

        @Override
        public synchronized void accept(String capture, String payload) {
            if (closed) {
                return;
            }
            if (!"NO_CURRENT_RECEIPT".equals(state)) {
                state = "DUPLICATE_RECEIPT";
                return;
            }
            this.capture = cell(capture);
            byte[] bytes = ("# " + SCHEMA + '\n' + "# invocation\t" + id + '\n' + "# occurrence\t" + ordinal + '\t'
                            + module + '\t' + goal + '\t' + execution + '\n' + payload)
                    .getBytes(StandardCharsets.UTF_8);
            if (directory == null || bytes.length > MAX_RECEIPT_BYTES) {
                state = "RECEIPT_UNAVAILABLE";
                return;
            }
            try {
                write(runDirectory(directory.resolve(LintAllReport.DIRECTORY)).resolve(file), bytes);
                digest = HexFormat.of().formatHex(sha256().digest(bytes));
                state = switch (capture) {
                    case "javax.tools", "compiler-messages" -> "OBSERVED";
                    case "failed" -> "COMPILER_FAILED";
                    default -> "RECEIPT_UNAVAILABLE";
                };
            } catch (IOException e) {
                state = "RECEIPT_UNAVAILABLE";
            }
        }

        synchronized String indexRow(Path run) {
            if (!digest.isEmpty() && !matches(run.resolve(file), digest)) {
                state = "RECEIPT_CHANGED";
                digest = "";
            }
            boolean admitted = "OBSERVED".equals(state) || "COMPILER_FAILED".equals(state);
            return ordinal + "\t" + module + "\t" + goal + "\t" + execution + "\t" + state + "\t" + capture + "\t"
                    + (admitted ? file : "") + "\t" + (admitted ? digest : "") + "\n";
        }
    }
}
