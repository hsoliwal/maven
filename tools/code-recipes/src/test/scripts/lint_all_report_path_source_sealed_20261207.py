#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
# Exact CI witness of the Synexia #20715 relative-path recipe, not the Rewrite runtime.
import hashlib
import pathlib
import sys

PRE = "2720235975e3f7bf4d0ef9340bf593d6eb3f76896f1a083440971d07e92bf98c"
POST = "ebd80340998d82e8eeb6732f1f512013787ca95b5859648633790f3b77c3faf5"
ATOMS = [('        Path directory = top != null && top.getBuild() != null && top.getBuild().getDirectory() != null\n                ? Paths.get(top.getBuild().getDirectory()).resolve(DIRECTORY)\n                : null;', '        Path buildDirectory = buildDirectory(top);\n        Path directory = buildDirectory != null ? buildDirectory.resolve(DIRECTORY) : null;'), ('            String directory = project.getBuild() != null ? project.getBuild().getDirectory() : null;\n            inputs.add(new ModuleInput(\n                    id(project),\n                    directory != null ? Paths.get(directory) : null,', '            inputs.add(new ModuleInput(\n                    id(project),\n                    buildDirectory(project),'), ('        return inputs;\n    }\n\n    private static String id(MavenProject project) {', '        return inputs;\n    }\n\n    /** Resolve relative build directories against the owning Maven project, never the process directory. */\n    private static Path buildDirectory(MavenProject project) {\n        if (project == null || project.getBuild() == null || project.getBuild().getDirectory() == null) {\n            return null;\n        }\n        Path directory = Paths.get(project.getBuild().getDirectory());\n        if (directory.isAbsolute()) {\n            return directory;\n        }\n        Path base = project.getBaseDirectory();\n        return base != null ? base.resolve(directory) : null;\n    }\n\n    private static String id(MavenProject project) {')]


def apply(raw):
    digest = hashlib.sha256(raw).hexdigest()
    if digest == POST:
        return raw
    if digest != PRE:
        raise ValueError("relative-path recipe preimage drift")
    source = raw.decode("utf-8")
    for old, new in ATOMS:
        if source.count(old) != 1:
            raise ValueError("relative-path recipe requires a unique anchor")
        source = source.replace(old, new, 1)
    result = source.encode("utf-8")
    if hashlib.sha256(result).hexdigest() != POST:
        raise ValueError("relative-path recipe postimage mismatch")
    return result


if __name__ == "__main__":
    source, output = map(pathlib.Path, sys.argv[1:3])
    output.write_bytes(apply(source.read_bytes()))
