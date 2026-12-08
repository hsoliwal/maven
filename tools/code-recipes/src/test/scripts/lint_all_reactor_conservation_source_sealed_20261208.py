#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
# Exact mechanical source replay, not the OpenRewrite runtime.
import hashlib
import pathlib
import sys

PRE = '14d3f45ec3bdecb23f4e412c01dd379d806a2d8daec3fa985edf2d2d40b367a4'
POST = 'ea1ccb3d93bb9b83d8d52a8e7de716b01ad615ee919227690514f8d806597be6'
ATOMS = [('        boolean invalidReceipt;\n        boolean otherToolProblem;', '        boolean invalidReceipt;\n        boolean ambiguousIdentity;\n        boolean otherToolProblem;'), ('        Map<String, ModuleResult> byId = new LinkedHashMap<>();\n        for (ModuleInput input : inputs) {', '        List<ModuleResult> modules = new ArrayList<>();\n        Map<String, ModuleResult> firstById = new HashMap<>();\n        for (ModuleInput input : inputs) {'), ('            module.status = status(module);\n            byId.put(input.id(), module);\n        }\n        for (ModuleResult module : byId.values()) {\n            for (String upstream : module.input.upstream()) {\n                ModuleResult other = byId.get(upstream);\n                if (other != null && other.problem()) {\n                    module.upstreamWithProblems.add(upstream);\n                }\n            }\n        }\n        return new Report(new ArrayList<>(byId.values()), root, filters);', '            // Legacy compiler receipts identify GA, while Maven\'s reactor identifies GAV.\n            // Do not silently replace a previous module or certify ambiguous attribution.\n            ModuleResult first = firstById.putIfAbsent(input.id(), module);\n            if (first != null) {\n                markAmbiguous(first);\n                markAmbiguous(module);\n            }\n            modules.add(module);\n        }\n        Set<String> problemIds = new LinkedHashSet<>();\n        for (ModuleResult module : modules) {\n            module.status = status(module);\n            if (module.problem()) {\n                problemIds.add(module.input.id());\n            }\n        }\n        for (ModuleResult module : modules) {\n            // The V1 upstream coordinate is also GA; conservatively retain any problem.\n            for (String upstream : module.input.upstream()) {\n                if (problemIds.contains(upstream)) {\n                    module.upstreamWithProblems.add(upstream);\n                }\n            }\n        }\n        return new Report(modules, root, filters);\n    }\n\n    private static void markAmbiguous(ModuleResult module) {\n        module.ambiguousIdentity = true;\n        module.invalidReceipt = true;\n        module.custody = "INVALID";'), ('        final int errors;\n        final int warnings;\n        final int other;\n        final int notRecorded;', '        final long errors;\n        final long warnings;\n        final long other;\n        final long notRecorded;'), ('            this.errors = modules.stream().mapToInt(m -> m.errors).sum();\n            this.warnings = modules.stream().mapToInt(m -> m.warnings).sum();\n            this.other = modules.stream().mapToInt(m -> m.other).sum();\n            this.notRecorded = modules.stream()\n                    .mapToInt(m -> Math.max(0, m.seen - m.recorded))', '            this.errors = modules.stream().mapToLong(m -> m.errors).sum();\n            this.warnings = modules.stream().mapToLong(m -> m.warnings).sum();\n            this.other = modules.stream().mapToLong(m -> m.other).sum();\n            this.notRecorded = modules.stream()\n                    .mapToLong(m -> Math.max(0, m.seen - m.recorded))'), ('                if (m.errors == 0 && m.failed()) {\n                    sb.append("; the build failed without compiler diagnostics, see the Maven error summary");\n                }\n                if (!m.upstreamWithProblems.isEmpty()) {', '                if (m.errors == 0 && m.failed()) {\n                    sb.append("; the build failed without compiler diagnostics, see the Maven error summary");\n                }\n                if (m.ambiguousIdentity) {\n                    sb.append("; ambiguous groupId:artifactId in legacy v1 receipts");\n                }\n                if (!m.upstreamWithProblems.isEmpty()) {'), ('                if (m.failed()) {\n                    sb.append(" build=FAILURE");\n                }\n                if (!m.upstreamWithProblems.isEmpty()) {', '                if (m.failed()) {\n                    sb.append(" build=FAILURE");\n                }\n                if (m.ambiguousIdentity) {\n                    sb.append(" (ambiguous legacy v1 module identity)");\n                }\n                if (!m.upstreamWithProblems.isEmpty()) {')]

def apply(raw):
    digest = hashlib.sha256(raw).hexdigest()
    if digest == POST:
        return raw
    if digest != PRE:
        raise ValueError("reactor conservation preimage drift")
    source = raw.decode("utf-8")
    for old, new in ATOMS:
        if source.count(old) != 1:
            raise ValueError("nonunique reactor conservation atom")
        source = source.replace(old, new, 1)
    result = source.encode("utf-8")
    if hashlib.sha256(result).hexdigest() != POST:
        raise ValueError("reactor conservation postimage drift")
    return result

if __name__ == "__main__":
    source, output = map(pathlib.Path, sys.argv[1:3])
    output.write_bytes(apply(source.read_bytes()))
