/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

// SPDX-License-Identifier: Apache-2.0
package io.synexia.maven.smart;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;

/** Content-verified, no-overwrite artifact cache; never executes downloaded bytes. */
public final class ArtifactStore {
    @FunctionalInterface
    public interface Transfer { InputStream open(ArtifactManifest.Entry entry) throws IOException; }
    private final Path cache;
    private final Transfer transfer;

    public ArtifactStore(Path approvedExistingCache, Transfer transfer) throws IOException {
        if (approvedExistingCache == null || !approvedExistingCache.isAbsolute()
                || !Files.isDirectory(approvedExistingCache, LinkOption.NOFOLLOW_LINKS)
                || !Files.isWritable(approvedExistingCache)
                || approvedExistingCache.getParent() == null)
            throw new IOException("cache must be an existing approved absolute writable directory");
        this.cache = approvedExistingCache.toRealPath(LinkOption.NOFOLLOW_LINKS);
        this.transfer = java.util.Objects.requireNonNull(transfer);
    }
    public static Transfer httpsTransfer() {
        HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(15)).build();
        return entry -> {
            HttpRequest req = HttpRequest.newBuilder(entry.uri()).timeout(Duration.ofMinutes(30))
                    .header("Accept", "application/octet-stream").GET().build();
            try {
                HttpResponse<InputStream> res = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
                if (res.statusCode() != 200) {
                    res.body().close();
                    throw new IOException("artifact HTTP status " + res.statusCode());
                }
                return res.body();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("artifact transfer interrupted", e);
            }
        };
    }
    public Path verifyOrAcquire(ArtifactManifest.Entry entry, boolean offline) throws IOException {
        Path target = cache.resolve(entry.cacheName());
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            check(target, entry);
            return target;
        }
        if (offline) throw new IOException("offline artifact missing: " + entry.id());
        Path part = Files.createTempFile(cache, ".m3-download-", ".part");
        try {
            long total = 0L;
            try (InputStream source = transfer.open(entry);
                 var output = Files.newOutputStream(part)) {
                byte[] buffer = new byte[65536];
                int n;
                while ((n = source.read(buffer)) != -1) {
                    if (n == 0) continue;
                    if (total > entry.maxBytes() - n) throw new IOException("artifact exceeded byte bound");
                    total += n;
                    output.write(buffer, 0, n);
                }
            }
            // Seal the actual staged bytes after both streams close, not merely the transfer stream.
            // This retains one digest pass for a cold acquisition and detects a replaced or altered part.
            check(part, entry);
            try { Files.createLink(target, part); }
            catch (FileAlreadyExistsException concurrent) { check(target, entry); }
            return target;
        } finally { Files.deleteIfExists(part); }
    }
    /**
     * WHAT: Verify the bytes of a staged or cached artifact.
     * HOW: Open a bounded ordinary file without following links, hash its bytes,
     *      then recheck its observed identity, size and modification time.
     * WHY: Only materialized bytes, not transfer-stream claims, authorize cache reuse.
     * IN: A cache-owned path and its approved manifest entry.
     * OUT: Return only for matching bytes; otherwise fail closed.
     * EFFECTS: Read only. This is a cooperative cache check, not an adversarial filesystem transaction.
     * COST: One byte pass, bounded by the manifest maximum; fixed 64 KiB buffer.
     */
    private static void check(Path file, ArtifactManifest.Entry entry) throws IOException {
        BasicFileAttributes before = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!before.isRegularFile() || before.size() > entry.maxBytes())
            throw new IOException("corrupt cached artifact: " + entry.id());
        MessageDigest digest = Hashes.digest();
        long total = 0L;
        try (InputStream input = Files.newInputStream(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            byte[] buffer = new byte[65536];
            int n;
            while ((n = input.read(buffer)) != -1) {
                if (n == 0) continue;
                if (total > entry.maxBytes() - n)
                    throw new IOException("artifact exceeded byte bound");
                total += n;
                digest.update(buffer, 0, n);
            }
        }
        BasicFileAttributes after = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!after.isRegularFile() || total != before.size() || after.size() != before.size()
                || !before.lastModifiedTime().equals(after.lastModifiedTime())
                || !java.util.Objects.equals(before.fileKey(), after.fileKey())
                || !entry.sha256().equals(HexFormat.of().formatHex(digest.digest())))
            throw new IOException("corrupt cached artifact: " + entry.id());
    }
}
