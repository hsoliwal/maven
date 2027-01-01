#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Replay the invocation-local receipt hooks on the sealed CLI reporter."""

from hashlib import sha256
from pathlib import Path
import sys


PRE = "97e5b95410cc8a5dbccfd2d4cd071f6c6469a7191c32a6108e27e97205e66538"
POST = "ec8082e2c68322a9ba42c1643e39a01d257de94b4765750f523a5d0ffbfaf82a"

ATOMS = (
    (
        "    private volatile MavenSession session;\n",
        "    private final LintAllInvocationReceipts invocationReceipts = new LintAllInvocationReceipts();\n"
        "    private volatile MavenSession session;\n",
    ),
    (
        "        report.console(directory).forEach(info);\n",
        "        report.console(directory).forEach(info);\n"
        "        if (current != null && buildDirectory != null) {\n"
        "            invocationReceipts.publish(buildDirectory.resolve(DIRECTORY), filters, info, warn);\n"
        "        }\n",
    ),
    (
        "    private static Path buildDirectory(MavenProject project) {\n",
        "    static Path buildDirectory(MavenProject project) {\n",
    ),
    (
        "            delegate.sessionStarted(event);\n",
        "            invocationReceipts.attach(event.getSession());\n"
        "            delegate.sessionStarted(event);\n",
    ),
    (
        "            delegate.sessionEnded(event);\n",
        "            invocationReceipts.detach(event.getSession());\n"
        "            delegate.sessionEnded(event);\n",
    ),
    (
        "            delegate.mojoStarted(event);\n",
        "            invocationReceipts.started(event);\n"
        "            delegate.mojoStarted(event);\n",
    ),
    (
        "            delegate.mojoSucceeded(event);\n",
        "            invocationReceipts.ended(event);\n"
        "            delegate.mojoSucceeded(event);\n",
    ),
    (
        "            delegate.mojoFailed(event);\n",
        "            invocationReceipts.ended(event);\n"
        "            delegate.mojoFailed(event);\n",
    ),
)


def apply(raw):
    digest = sha256(raw).hexdigest()
    if digest == POST:
        return raw
    if digest != PRE:
        raise ValueError("LintAllReport invocation-receipt preimage drift")
    source = raw.decode("utf-8")
    for before, after in ATOMS:
        if source.count(before) != 1:
            raise ValueError("nonunique LintAllReport invocation-receipt atom")
        source = source.replace(before, after, 1)
    result = source.encode("utf-8")
    if sha256(result).hexdigest() != POST:
        raise ValueError("LintAllReport invocation-receipt postimage drift")
    return result


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit("usage: lint_all_report_invocation_receipts_source_sealed_20261214.py INPUT OUTPUT")
    source, output = map(Path, sys.argv[1:])
    output.write_bytes(apply(source.read_bytes()))
