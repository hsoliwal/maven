#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
# Mechanical exact production replay, not the OpenRewrite runtime.
import hashlib
import pathlib
import sys

PRE = 'aab556e5d003d7b597c69585c0199793bf780dba2fb28bf345f180ca280dbe11'
POST = 'bbf27486e6dc325a0ccdbcf5200cc316d7d3d34439ff93ecd5a4fccd714f6547'
ATOMS = [('        } else if (module.sources > 0 && module.matched == 0) {\n            return "SKIPPED_NO_MATCH";\n        } else if (module.errors > 0) {\n            return "ERRORS";\n        } else if (module.warnings > 0) {\n            return "WARNINGS";\n        } else if (module.sources == 0 && module.rows.isEmpty()) {', '        } else if (module.errors > 0) {\n            return "ERRORS";\n        } else if (module.warnings > 0) {\n            return "WARNINGS";\n        } else if (module.sources > 0 && module.matched == 0) {\n            return "SKIPPED_NO_MATCH";\n        } else if (module.sources == 0 && module.rows.isEmpty()) {'), ('            int sources = 0, matched = 0, seen = 0, recorded = 0;\n            for (String[] row : summaries.subList(1, summaries.size())) {', "            int sources = 0, matched = 0, seen = 0, recorded = 0;\n            // One summary per execution: preserve the producer's separate main/test lanes.\n            int[] remainingByScope = new int[2];\n            for (String[] row : summaries.subList(1, summaries.size())) {"), ('                recorded = Math.addExact(recorded, r);\n            }\n            if (recorded != findings.size() - 1) {', '                recorded = Math.addExact(recorded, r);\n                int scope = "test".equals(cell(row, sh, "scope")) ? 1 : 0;\n                remainingByScope[scope] = Math.addExact(remainingByScope[scope], r);\n            }\n            if (recorded != findings.size() - 1) {'), ('                checkedRow(row, dh, module.input.id());\n                String kind = cell(row, dh, "kind");', '                checkedRow(row, dh, module.input.id());\n                int scope = "test".equals(cell(row, dh, "scope")) ? 1 : 0;\n                if (remainingByScope[scope] == 0) {\n                    throw new IllegalArgumentException("scope record count mismatch");\n                }\n                remainingByScope[scope]--;\n                String kind = cell(row, dh, "kind");'), ('    private static boolean testReports(Path directory, List<String> outputs) {\n        if (!Files.isDirectory(directory)) {\n            return false;\n        }\n        long[] totals = new long[4];', '    private static boolean testReports(Path directory, List<String> outputs) {\n        if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) {\n            return false;\n        }\n        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {\n            outputs.add(directory.getFileName() + "=unreadable");\n            return true;\n        }\n        long[] totals = new long[4];'), ('                        for (int i = 0; i < TEST_COUNTERS.size(); i++) {\n                            String counter = TEST_COUNTERS.get(i);\n                            String value = reader.getAttributeValue(null, counter);\n                            totals[i] = Math.addExact(totals[i], testCounter(value, "skipped".equals(counter)));\n                        }\n                        return;', '                        long[] counts = new long[TEST_COUNTERS.size()];\n                        for (int i = 0; i < counts.length; i++) {\n                            String counter = TEST_COUNTERS.get(i);\n                            String value = reader.getAttributeValue(null, counter);\n                            counts[i] = testCounter(value, "skipped".equals(counter));\n                        }\n                        // Subtraction avoids overflow even at the largest admitted counter.\n                        if (counts[1] > counts[0] || counts[2] > counts[0] - counts[1]\n                                || counts[3] > counts[0] - counts[1] - counts[2]) {\n                            throw new IOException("inconsistent test report counters");\n                        }\n                        for (int i = 0; i < counts.length; i++) {\n                            totals[i] = Math.addExact(totals[i], counts[i]);\n                        }\n                        return;')]

def apply(raw):
    digest = hashlib.sha256(raw).hexdigest()
    if digest == POST:
        return raw
    if digest != PRE:
        raise ValueError("scope-conservation preimage drift")
    source = raw.decode("utf-8")
    for old, new in ATOMS:
        if source.count(old) != 1:
            raise ValueError("nonunique scope-conservation atom")
        source = source.replace(old, new, 1)
    result = source.encode("utf-8")
    if hashlib.sha256(result).hexdigest() != POST:
        raise ValueError("scope-conservation postimage drift")
    return result

if __name__ == "__main__":
    source, output = map(pathlib.Path, sys.argv[1:3])
    output.write_bytes(apply(source.read_bytes()))
