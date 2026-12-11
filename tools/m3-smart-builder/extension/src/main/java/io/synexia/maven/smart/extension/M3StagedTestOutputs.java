// SPDX-License-Identifier: Apache-2.0
package io.synexia.maven.smart.extension;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Validates and promotes the exact class files owned by the selected test sources. */
final class M3StagedTestOutputs {
    private final Path sources;
    private final Path output;
    private final M3TestClassInventory.Inventory baseline;
    private final Map<String, String> selectedOwners;

    M3StagedTestOutputs(Path sources, Path output, Map<String, String> priorDigests, List<String> selected)
            throws IOException {
        this.sources = sources;
        this.output = output;
        baseline = M3TestClassInventory.inspect(sources, output);
        Map<String, String> actualDigests = new TreeMap<>();
        selectedOwners = new TreeMap<>();
        for (var entry : baseline.classes().entrySet()) {
            var owned = entry.getValue();
            actualDigests.put(entry.getKey(), owned.classSha256());
            if (selected.contains(owned.sourcePath())) {
                selectedOwners.put(entry.getKey(), owned.sourcePath());
            }
        }
        if (!actualDigests.equals(priorDigests)
                || !selectedOwners.values().containsAll(selected) || selectedOwners.size() > 32) {
            throw new IOException("test class ownership or prior bytes differ");
        }
    }

    int verifyAndInstall(Path staged, Path rollback) throws IOException {
        var candidate = M3TestClassInventory.inspect(sources, staged);
        candidate.requireOwners(selectedOwners);
        if (!candidate.sources().equals(baseline.sources())
                || !baseline.equals(M3TestClassInventory.inspect(sources, output))) {
            throw new IOException("test inputs or installed classes changed during isolated compilation");
        }

        for (String relative : selectedOwners.keySet()) {
            Path copy = rollback.resolve(relative);
            Files.createDirectories(copy.getParent());
            Files.copy(output.resolve(relative), copy, LinkOption.NOFOLLOW_LINKS);
        }
        var saved = M3TestClassInventory.inspect(sources, rollback);
        saved.requireOwners(selectedOwners);
        for (String relative : selectedOwners.keySet()) {
            if (!saved.classes().get(relative).equals(baseline.classes().get(relative))) {
                throw new IOException("test output rollback bytes differ");
            }
        }

        List<String> installed = new ArrayList<>();
        try {
            for (String relative : selectedOwners.keySet()) {
                move(staged.resolve(relative), output.resolve(relative));
                installed.add(relative);
            }
            var confirmed = M3TestClassInventory.inspect(sources, output);
            var expected = new TreeMap<>(baseline.classes());
            expected.putAll(candidate.classes());
            if (!confirmed.sources().equals(baseline.sources()) || !confirmed.classes().equals(expected)) {
                throw new IOException("installed test output differs from the verified candidate");
            }
        } catch (IOException failure) {
            for (int i = installed.size() - 1; i >= 0; i--) {
                String relative = installed.get(i);
                try {
                    move(rollback.resolve(relative), output.resolve(relative));
                } catch (IOException recoveryFailure) {
                    failure.addSuppressed(recoveryFailure);
                }
            }
            throw failure;
        }
        return installed.size();
    }

    private static void move(Path from, Path to) throws IOException {
        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
}
