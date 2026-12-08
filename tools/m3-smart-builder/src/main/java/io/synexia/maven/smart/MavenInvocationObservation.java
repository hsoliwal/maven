// SPDX-License-Identifier: Apache-2.0
package io.synexia.maven.smart;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestOutputStream;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/** Observes local host-selected bytes; it neither issues permits nor proves semantic contracts. */
public final class MavenInvocationObservation {
    private static final long EVIDENCE_LIMIT = 1_048_576L;
    private static final long PROVIDER_LIMIT = 64L * 1024 * 1024 * 1024;
    private static final int BUFFER_BYTES = 65_536;

    /** Exact files admitted by a trusted host; all five receipts must be outside the source tree. */
    public record Evidence(Path policy, Path plan, Path inventory, Path contract, Path pattern) { }
    /** Six gate roots and a separate local provider-custody root; observation is not admission. */
    public record Roots(String policy, String plan, String inventory, String source,
                        String contract, String pattern, String provider) { }
    private record FileFact(Path path, long size, String sha256) { }

    private final Path base;
    private final Path source;
    private final Evidence evidence;
    private final McpAdviser.Config provider;
    private final long providerBudget;

    public MavenInvocationObservation(Path base, Path source, Evidence evidence,
            McpAdviser.Config provider, long providerBudget) throws IOException {
        this.base = ordinary(base, true);
        this.source = ordinary(source, true);
        this.evidence = Objects.requireNonNull(evidence);
        this.provider = Objects.requireNonNull(provider);
        if (!this.source.startsWith(this.base) || this.source.equals(this.base))
            throw new IOException("source outside admitted project");
        if (providerBudget < 1 || providerBudget > PROVIDER_LIMIT)
            throw new IOException("invalid provider observation budget");
        this.providerBudget = providerBudget;
        for (Path file : evidenceFiles()) evidencePath(file);
        for (Path file : providerFiles()) ordinary(file, false);
        requireSingleModulePath();
    }

    /** Exact immutable local transport configuration selected by the host. */
    public McpAdviser.Config provider() { return provider; }

    /** Verify that the real BuildHook selects the independently admitted project and provider. */
    boolean matchesBuildSelection(Path project, Path selected, McpAdviser.Config config) {
        return base.equals(project) && source.equals(selected) && provider.equals(config);
    }

    /** Re-observe exact content. The caller compares against separately admitted immutable roots. */
    public Roots observe() throws IOException {
        ordinary(base, true);
        ordinary(source, true);
        requireSingleModulePath();
        SourceInventory.Selected selected = SourceInventory.inspectSelected(base, source);
        if (selected.files().isEmpty()) throw new IOException("empty source selection");
        var docs = new java.util.ArrayList<FileFact>(5);
        for (Path file : evidenceFiles()) docs.add(fingerprint(evidencePath(file), EVIDENCE_LIMIT));
        long remaining = providerBudget;
        var files = new java.util.ArrayList<FileFact>(3);
        for (Path file : providerFiles()) {
            FileFact fact = fingerprint(file, remaining);
            remaining -= fact.size();
            files.add(fact);
        }
        // Recheck membership/content across the observation. This is not a filesystem lease.
        if (!selected.equals(SourceInventory.inspectSelected(base, source)))
            throw new IOException("source changed during observation");
        return new Roots(docs.get(0).sha256(), docs.get(1).sha256(), docs.get(2).sha256(),
                selected.summary().digest(), docs.get(3).sha256(), docs.get(4).sha256(), providerRoot(files));
    }

    private List<Path> evidenceFiles() {
        return List.of(evidence.policy(), evidence.plan(), evidence.inventory(), evidence.contract(), evidence.pattern());
    }
    private List<Path> providerFiles() { return List.of(provider.moduleJar(), provider.binary(), provider.model()); }

    private Path evidencePath(Path path) throws IOException {
        Path real = ordinary(path, false);
        if (!real.startsWith(base) || real.startsWith(source))
            throw new IOException("evidence outside admitted project or inside source");
        return real;
    }

    /** A Java launcher module-path is a list, not a single arbitrary path string. */
    private void requireSingleModulePath() throws IOException {
        if (provider.moduleJar().toString().indexOf(File.pathSeparatorChar) >= 0)
            throw new IOException("ambiguous provider module-path list coordinate");
    }

    private static Path ordinary(Path path, boolean directory) throws IOException {
        if (path == null || !path.isAbsolute() || !path.equals(path.normalize()))
            throw new IOException("absolute canonical path required");
        // The transport uses Path.toString() and the default filesystem in the child.
        // Native malformed bytes and foreign filesystem paths must not alias that coordinate.
        String coordinate = path.toString();
        try {
            if (!StandardCharsets.UTF_8.newEncoder().canEncode(coordinate)
                    || !Path.of(coordinate).equals(path))
                throw new IOException("ambiguous native transport path");
        } catch (InvalidPathException invalid) {
            throw new IOException("ambiguous native transport path", invalid);
        }
        Path cursor = path.getRoot();
        for (Path part : path) {
            cursor = cursor.resolve(part);
            if (Files.isSymbolicLink(cursor)) throw new IOException("symbolic link refused");
        }
        if (!path.toRealPath().equals(path) || (directory
                ? !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
                : !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)))
            throw new IOException("ordinary canonical path required");
        return path;
    }

    private static FileFact fingerprint(Path path, long limit) throws IOException {
        Path real = ordinary(path, false);
        BasicFileAttributes before = Files.readAttributes(real, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!before.isRegularFile() || before.size() < 1 || before.size() > limit)
            throw new IOException("file outside observation byte budget");
        var digest = Hashes.digest();
        byte[] buffer = new byte[BUFFER_BYTES];
        long total = 0;
        try (var input = Files.newInputStream(real, LinkOption.NOFOLLOW_LINKS)) {
            for (int n; (n = input.read(buffer)) != -1;) {
                if (n > limit - total) throw new IOException("file exceeds observation budget");
                digest.update(buffer, 0, n);
                total += n;
            }
        }
        ordinary(real, false);
        BasicFileAttributes after = Files.readAttributes(real, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!after.isRegularFile() || total != before.size() || total != after.size()
                || !Objects.equals(before.fileKey(), after.fileKey())
                || !before.lastModifiedTime().equals(after.lastModifiedTime())
                || !before.creationTime().equals(after.creationTime()))
            throw new IOException("file changed during observation");
        return new FileFact(real, total, HexFormat.of().formatHex(digest.digest()));
    }

    private String providerRoot(List<FileFact> files) throws IOException {
        var digest = Hashes.digest();
        try (var out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
            out.writeUTF("m3.maven.local-provider-custody.v1");
            out.writeUTF(provider.backend());
            out.writeInt(provider.timeoutSeconds());
            for (FileFact file : files) {
                out.writeUTF(file.path().toString());
                out.writeLong(file.size());
                out.writeUTF(file.sha256());
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
