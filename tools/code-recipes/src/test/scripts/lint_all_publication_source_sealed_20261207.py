#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
# Mechanical source-bound witness, not actual OpenRewrite execution.
import hashlib
import pathlib
import sys

PRE = 'fe68e5c0aae2561b080b1de2ba0bf8174a6ff9f13ac55ec00efb22a4a69a88bf'
POST = '14d3f45ec3bdecb23f4e412c01dd379d806a2d8daec3fa985edf2d2d40b367a4'
ATOMS = [('import java.nio.file.Paths;\nimport java.util.ArrayList;\n', 'import java.nio.file.Paths;\nimport java.nio.file.StandardOpenOption;\nimport java.util.ArrayList;\n'), ('                Files.createDirectories(directory);\n                Files.writeString(directory.resolve(REPORT_TSV), report.tsv(), StandardCharsets.UTF_8);\n                Files.writeString(directory.resolve(REPORT_MD), report.markdown(), StandardCharsets.UTF_8);', '                // A rejected input directory must not become a report publication alias.\n                if (!Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) {\n                    requireReportDirectory(directory);\n                }\n                Files.createDirectories(directory);\n                requireReportDirectory(directory);\n                Path tsv = directory.resolve(REPORT_TSV);\n                Path markdown = directory.resolve(REPORT_MD);\n                // Admit both destinations before writing either report.\n                requireReportDestination(tsv);\n                requireReportDestination(markdown);\n                writeReport(tsv, report.tsv());\n                writeReport(markdown, report.markdown());'), ('        return directory == null || report.hasProblems();\n    }\n\n    // ------------------------------------------------------------------------------------------------------------\n    // Inputs\n', '        return directory == null || report.hasProblems();\n    }\n\n    private static void requireReportDirectory(Path directory) throws IOException {\n        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {\n            throw new IOException("lint-all report directory must be a real directory");\n        }\n    }\n\n    private static void requireReportDestination(Path target) throws IOException {\n        if (!Files.notExists(target, LinkOption.NOFOLLOW_LINKS)\n                && !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {\n            throw new IOException("lint-all report destination must be a regular non-symlink file: " + target);\n        }\n    }\n\n    private static void writeReport(Path target, String text) throws IOException {\n        Files.writeString(target, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE,\n                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);\n    }\n\n    // ------------------------------------------------------------------------------------------------------------\n    // Inputs\n')]

def apply(raw):
    digest = hashlib.sha256(raw).hexdigest()
    if digest == POST:
        return raw
    if digest != PRE:
        raise ValueError("publication preimage drift")
    source = raw.decode("utf-8")
    for old, new in ATOMS:
        if source.count(old) != 1:
            raise ValueError("nonunique publication atom")
        source = source.replace(old, new, 1)
    result = source.encode("utf-8")
    if hashlib.sha256(result).hexdigest() != POST:
        raise ValueError("publication postimage drift")
    return result

if __name__ == "__main__":
    source, output = map(pathlib.Path, sys.argv[1:3])
    output.write_bytes(apply(source.read_bytes()))
