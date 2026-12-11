#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Contributors to the Synexia Project
# SPDX-License-Identifier: Apache-2.0
"""Read-only Windows LLVM proof trigger and preflight admission (no PyYAML)."""
from __future__ import annotations

import argparse
import re
from pathlib import Path

WORKFLOW = ".github/workflows/m3-llvm-windows-stl-compat.yml"
PREFLIGHT = ".github/scripts/require-m3-llvm-windows-stl.ps1"
SELF = ".github/scripts/verify-m3-llvm-windows-triggers.py"
POST_STEP_NAME = "Verify original Windows tool paths, bytes, archive pin and C++20 receipt after native execution"
LLVM_VERSION = "22.1.8"
ARCHIVE_SHA256 = "d96c2cc1736f4eb7fa43cb9bbdf56d93551a9ae0a9aadb9c99c3c3b2b712a234"
ARCHIVE_NAME = '$archiveName = "clang+llvm-$expectedVersion-x86_64-pc-windows-msvc.tar.xz"'
ARCHIVE_URL = '$archiveUrl = "https://github.com/llvm/llvm-project/releases/download/llvmorg-$expectedVersion/$archiveName"'
ARCHIVE_HASH = "$actualArchiveSha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $archivePath).Hash.ToLowerInvariant()"
ARCHIVE_CHECK = "if ($actualArchiveSha256 -ne $expectedArchiveSha256) {"
EXTRACT = "& $tar -xJf $archivePath -C $extractRoot"
TOOLS = "$tools = @('clang', 'clang++', 'llc', 'opt', 'llvm-as', 'llvm-link')"
REQUIRED = frozenset({
    ".gitattributes",
    ".github/workflows/maven.yml",
    ".github/workflows/m3-polyglot-verify.yml",
    WORKFLOW,
    PREFLIGHT,
    SELF,
    ".github/scripts/verify-m3-llvm-windows-receipt.py",
    ".github/scripts/test_verify_m3_llvm_windows_receipt.py",
    "tools/m3-polyglot-maven-plugin/docs/LLVM_WINDOWS_STL_COMPAT.md",
    "tools/m3-polyglot-maven-plugin/docs/LLVM_WINDOWS_BINARY_RECEIPT_CLOSURE.md",
    "tools/m3-polyglot-maven-plugin/pom.xml",
    "tools/m3-polyglot-maven-plugin/src/main/java/io/synexia/maven/polyglot/LlvmCompilerProvider.java",
    "tools/m3-polyglot-maven-plugin/src/main/java/io/synexia/maven/polyglot/M3ToolCapability.java",
    "tools/m3-polyglot-maven-plugin/src/main/java/io/synexia/maven/polyglot/M3ToolProvider.java",
    "tools/m3-polyglot-maven-plugin/src/main/java/io/synexia/maven/polyglot/M3ToolProviders.java",
    "tools/m3-polyglot-maven-plugin/src/main/java/io/synexia/maven/polyglot/M3ToolReuseInputs.java",
    "tools/m3-polyglot-maven-plugin/src/main/java/io/synexia/maven/polyglot/TaskRunner.java",
    "tools/m3-polyglot-maven-plugin/src/main/java/io/synexia/maven/polyglot/TaskManifest.java",
    "tools/m3-polyglot-maven-plugin/src/main/java/io/synexia/maven/polyglot/InputStamps.java",
    "tools/m3-polyglot-maven-plugin/src/main/java/io/synexia/maven/polyglot/BuildCache.java",
    "tools/m3-polyglot-maven-plugin/src/main/resources/META-INF/services/io.synexia.maven.polyglot.M3ToolProvider",
    "tools/m3-polyglot-maven-plugin/src/test/java/io/synexia/maven/polyglot/LlvmCompilerIntegrationTestMain.java",
    "tools/m3-polyglot-maven-plugin/src/test/java/io/synexia/maven/polyglot/LlvmCompilerSelectionContractTestMain.java",
    "tools/m3-polyglot-maven-plugin/src/test/java/io/synexia/maven/polyglot/LlvmInstallationSelectionContractTestMain.java",
})


def workflow_contract(source: str) -> None:
    """Accept a deliberately small, literal Actions event grammar; fail closed."""
    if len(source.encode("utf-8")) > 1024 * 1024:
        raise ValueError("workflow exceeds 1 MiB")
    lines = source.splitlines()
    toplevel: dict[str, int] = {}
    for i, line in enumerate(lines):
        if not line.strip() or line.lstrip().startswith("#") or line.startswith((" ", "\t")):
            continue
        m = re.fullmatch(r"([a-z][a-z_0-9-]*):(?: .*)?", line)
        if not m:
            raise ValueError("unrecognized top-level YAML mapping")
        key = m.group(1)
        if key in toplevel:
            raise ValueError("duplicate YAML mapping: " + key)
        toplevel[key] = i
    if "on" not in toplevel or "permissions" not in toplevel or "jobs" not in toplevel:
        raise ValueError("workflow missing on, permissions or jobs")
    if not (toplevel["on"] < toplevel["permissions"] < toplevel["jobs"]):
        raise ValueError("unexpected workflow mapping order")

    active = [line for line in lines[toplevel["on"] + 1:toplevel["permissions"]]
              if line.strip() and not line.lstrip().startswith("#")]
    if not active or active[0] != "  pull_request:":
        raise ValueError("expected pull_request event, not privileged or hidden event")
    if "  workflow_dispatch:" not in active or active.count("  workflow_dispatch:") != 1:
        raise ValueError("missing or duplicate manual dispatch")
    dispatch = active.index("  workflow_dispatch:")
    if active[dispatch + 1:]:
        raise ValueError("manual dispatch accepts no unreviewed inputs or nested actions")
    if active.count("  push:") != 1:
        raise ValueError("missing or duplicate master push qualification")
    push = active.index("  push:")
    if push >= dispatch or active[push + 1:dispatch] != ["    branches: [master]"]:
        raise ValueError("push qualification must cover every master revision only")
    prefix = active[1:push]
    if prefix[:3] != [
        "    types: [opened, reopened, synchronize, ready_for_review]",
        "    branches: [master]",
        "    paths:",
    ]:
        raise ValueError("unsafe pull_request activity, branch or paths selection")
    paths = []
    for line in prefix[3:]:
        m = re.fullmatch(r"      - '([a-zA-Z0-9._/-]+)'", line)
        if not m:
            raise ValueError("nonliteral path, wildcard, alias or unexpected trigger directive")
        path = m.group(1)
        if path.startswith("/") or ".." in Path(path).parts:
            raise ValueError("absolute or escaping owner path")
        paths.append(path)
    if len(paths) > 128 or len(set(paths)) != len(paths):
        raise ValueError("too many or duplicate trigger paths")
    if set(paths) != REQUIRED:
        raise ValueError("Windows LLVM proof trigger owner set differs: "
                         + repr(sorted(REQUIRED.symmetric_difference(paths))))

    perm_lines = [line for line in lines[toplevel["permissions"] + 1:toplevel["jobs"]]
                  if line.strip() and not line.lstrip().startswith("#")]
    if perm_lines != ["  contents: read"]:
        raise ValueError("Windows LLVM proof must have read-only repository permissions")
    if "  windows-msvc-llvm:" not in lines[toplevel["jobs"] + 1:]:
        raise ValueError("missing original Windows native test job")
    if "LlvmCompilerIntegrationTestMain --required" not in source:
        raise ValueError("native Maven integration must be required")
    if "python -B .github/scripts/verify-m3-llvm-windows-receipt.py" not in source:
        raise ValueError("missing post-native executable digest verification")
    post_step = f"      - name: {POST_STEP_NAME}\n        if: always()\n"
    if source.count(post_step) != 1:
        raise ValueError("post-native receipt check must always execute exactly once")
    post_body = source.split(post_step, 1)[1].split("      - name: ", 1)[0]
    for required in ("post-native-binary-identity.log", "Tee-Object -FilePath $closureLog",
                     "if ($LASTEXITCODE -ne 0)"):
        if required not in post_body:
            raise ValueError("post-native receipt transcript is not retained: " + required)
    if "Join-Path $env:GITHUB_WORKSPACE '.github/scripts/require-m3-llvm-windows-stl.ps1'" not in source:
        raise ValueError("absolute checkout PowerShell preflight invocation absent")
    for forbidden in ("_ALLOW_COMPILER_AND_STL_VERSION_MISMATCH", "-Dspotless.skip", "-DskipTests"):
        if forbidden in source:
            raise ValueError("Windows native CI suppression: " + forbidden)


def preflight_contract(source: str) -> None:
    lines = [line.strip() for line in source.splitlines()
             if line.strip() and not line.lstrip().startswith("#")]
    live = "\n".join(lines)
    if "<#" in live or "#>" in live:
        raise ValueError("unexpected block comment in Windows host-toolchain proof")
    required_lines = (
        f"$expectedVersion = '{LLVM_VERSION}'",
        f"$expectedArchiveSha256 = '{ARCHIVE_SHA256}'",
        ARCHIVE_NAME,
        ARCHIVE_URL,
        '$distributionRootName = "clang+llvm-$expectedVersion-x86_64-pc-windows-msvc"',
        "$archivePath = Join-Path $installRoot $archiveName",
        "$llvmHome = Join-Path $extractRoot $distributionRootName",
        "$llvmBin = Join-Path $llvmHome 'bin'",
        TOOLS,
        '$receipt = @("host_toolchain`tLLVM $expectedVersion", "upstream_archive_sha256`t$expectedArchiveSha256")',
        "foreach ($tool in $tools) {",
        '$file = Join-Path $llvmBin "$tool.exe"',
        "if (-not (Test-Path -LiteralPath $file -PathType Leaf)) {",
        "$digest = (Get-FileHash -Algorithm SHA256 -LiteralPath $file).Hash.ToLowerInvariant()",
        '$receipt += "$tool`t$digest`t$file"',
        "foreach ($compiler in @('clang', 'clang++')) {",
        "consteval int answer() { return 42; }",
        'Add-Content -LiteralPath $env:GITHUB_ENV -Value "M3_POLYGLOT_LLVM_TEST_HOME=$llvmHome" -Encoding utf8',
    )
    for token in required_lines:
        if lines.count(token) != 1:
            raise ValueError("missing or duplicate Windows host-toolchain evidence: " + token)

    for variable in ("expectedVersion", "expectedArchiveSha256", "archiveName", "archiveUrl",
                     "archivePath", "actualArchiveSha256"):
        assignment = re.compile(r"^\$(?:(?:global|local|private|script):)?" + variable
                                + r"\s*(?:\?\?|[-+*/%])?=", re.IGNORECASE)
        if sum(assignment.match(line) is not None for line in lines) != 1:
            raise ValueError("missing or reassigned Windows LLVM archive variable: $" + variable)

    archive_proof = (
        "Invoke-WebRequest -Uri $archiveUrl -OutFile $archivePath",
        ARCHIVE_HASH,
        ARCHIVE_CHECK,
        'throw "Pinned LLVM distribution archive SHA-256 mismatch: $actualArchiveSha256"',
        "}",
        "$tar = (Get-Command tar.exe -ErrorAction Stop).Source",
        EXTRACT,
        "if ($LASTEXITCODE -ne 0) {",
        'throw "Pinned LLVM distribution extraction failed: $LASTEXITCODE"',
        "}",
    )
    if (("\n".join(archive_proof) not in live)
            or live.count("Invoke-WebRequest") != 1 or live.count(" -xJf ") != 1):
        raise ValueError("official Windows LLVM archive must be downloaded and SHA-256 checked before extraction")
    for bad in ("_ALLOW_COMPILER_AND_STL_VERSION_MISMATCH", "-DskipTests", "-Dspotless.skip",
                "--allow-downgrade", "choco install", "$expectedInstallerSha256", "upstream_installer_sha256"):
        if bad.lower() in live.lower():
            raise ValueError("Windows host-toolchain bypass: " + bad)


def self_test(workflow: str, preflight: str) -> None:
    workflow_contract(workflow)
    preflight_contract(preflight)
    owner = "      - '" + WORKFLOW + "'"
    role_owner = "      - 'tools/m3-polyglot-maven-plugin/src/main/java/io/synexia/maven/polyglot/M3ToolCapability.java'"
    mutations = {
        "duplicate on": workflow + "\non:\n  workflow_dispatch:\n",
        "privileged event": workflow.replace("  pull_request:\n", "  pull_request_target:\n", 1),
        "bad activity": workflow.replace("ready_for_review]", "closed]", 1),
        "bad branch": workflow.replace("branches: [master]", "branches: [other]", 1),
        "missing dispatch": workflow.replace("  workflow_dispatch:\n", "", 1),
        "missing master push": workflow.replace("  push:\n    branches: [master]\n", "", 1),
        "duplicate push": workflow.replace("  push:\n", "  push:\n  push:\n", 1),
        "wrong push branch": workflow.replace("  push:\n    branches: [master]\n",
                                              "  push:\n    branches: [other]\n", 1),
        "filtered master push": workflow.replace("  push:\n    branches: [master]\n",
                                                 "  push:\n    branches: [master]\n    paths: []\n", 1),
        "manual inputs": workflow.replace("  workflow_dispatch:\n", "  workflow_dispatch:\n    inputs:\n", 1),
        "missing path": workflow.replace(owner + "\n", "", 1),
        "missing provider role owner": workflow.replace(role_owner + "\n", "", 1),
        "duplicated owner": workflow.replace(owner, owner + "\n" + owner, 1),
        "wildcard": workflow.replace(owner, "      - 'tools/**'", 1),
        "negated path": workflow.replace(owner, "      - '!src/main/java'", 1),
        "alias": workflow.replace("    paths:\n", "    paths: &unchecked\n", 1),
        "write permissions": workflow.replace("  contents: read", "  contents: write", 1),
        "no native assertion": workflow.replace("LlvmCompilerIntegrationTestMain --required",
                                                "LlvmCompilerIntegrationTestMain", 1),
        "no post-digest": workflow.replace("python -B .github/scripts/verify-m3-llvm-windows-receipt.py",
                                            "python -B .github/scripts/unverified-hash.py", 1),
        "no post-audit log": workflow.replace("post-native-binary-identity.log",
                                               "discarded-receipt.log", 1),
        "no post-audit tee": workflow.replace("Tee-Object -FilePath $closureLog",
                                               "Out-Null", 1),
        "post-audit not always": workflow.replace(
            f"{POST_STEP_NAME}\n        if: always()",
            f"{POST_STEP_NAME}\n        if: success()", 1),
        "skip tests": workflow + "\n# mutation at executable location\n  - run: mvn -DskipTests\n",
    }
    for name, changed in mutations.items():
        if changed == workflow:
            raise AssertionError("inactive workflow mutation: " + name)
        try:
            workflow_contract(changed)
        except ValueError:
            continue
        raise AssertionError("admitted unsafe workflow mutation: " + name)
    scripts = {
        "wrong LLVM version": preflight.replace(f"$expectedVersion = '{LLVM_VERSION}'",
                                                "$expectedVersion = '20.1.8'", 1),
        "wrong archive SHA": preflight.replace(ARCHIVE_SHA256, "0" * 64, 1),
        "LLVM version reassigned": preflight.replace(
                f"$expectedVersion = '{LLVM_VERSION}'",
                f"$expectedVersion = '{LLVM_VERSION}'\n$EXPECTEDVERSION = '20.1.8'", 1),
        "archive SHA reassigned": preflight.replace(
                f"$expectedArchiveSha256 = '{ARCHIVE_SHA256}'",
                f"$expectedArchiveSha256 = '{ARCHIVE_SHA256}'\n$script:ExpectedArchiveSha256 = '{'0' * 64}'", 1),
        "archive name reassigned": preflight.replace(
                ARCHIVE_NAME, ARCHIVE_NAME + "\n$ARCHIVENAME += '.other'", 1),
        "archive URL reassigned": preflight.replace(
                ARCHIVE_URL, ARCHIVE_URL + "\n$ArchiveUrl = 'https://example.invalid/other'", 1),
        "archive path reassigned": preflight.replace(
                "$archivePath = Join-Path $installRoot $archiveName",
                "$archivePath = Join-Path $installRoot $archiveName\n$ARCHIVEPATH = $otherPath", 1),
        "computed archive hash reassigned": preflight.replace(
                ARCHIVE_HASH, ARCHIVE_HASH + "\n$ActualArchiveSha256 = $expectedArchiveSha256", 1),
        "wrong archive name": preflight.replace(ARCHIVE_NAME,
                ARCHIVE_NAME.replace("x86_64-pc-windows-msvc", "aarch64-pc-windows-msvc"), 1),
        "wrong release source": preflight.replace(ARCHIVE_URL,
                ARCHIVE_URL.replace("github.com/llvm/llvm-project", "example.invalid/llvm"), 1),
        "download to unverified path": preflight.replace("-OutFile $archivePath", "-OutFile $otherPath", 1),
        "checksum disabled": preflight.replace(ARCHIVE_HASH, ARCHIVE_HASH.replace("SHA256", "MD5"), 1),
        "hashes a different file": preflight.replace(ARCHIVE_HASH, ARCHIVE_HASH.replace("$archivePath", "$otherPath"), 1),
        "archive hash comparison removed": preflight.replace(ARCHIVE_CHECK, "if ($false) {", 1),
        "archive hash mismatch ignored": preflight.replace(
                'throw "Pinned LLVM distribution archive SHA-256 mismatch: $actualArchiveSha256"',
                'Write-Warning "archive hash mismatch ignored"', 1),
        "extraction before verification": preflight.replace(ARCHIVE_HASH, EXTRACT + "\n" + ARCHIVE_HASH, 1),
        "commented-out verification": preflight.replace(ARCHIVE_CHECK, "# " + ARCHIVE_CHECK, 1),
        "missing full-distribution tool": preflight.replace(TOOLS, TOOLS.replace(", 'llvm-link'", ""), 1),
        "missing binary digest": preflight.replace(
                'Get-FileHash -Algorithm SHA256 -LiteralPath $file', 'Get-FileHash -Algorithm MD5 -LiteralPath $file', 1),
        "only one clang driver": preflight.replace("@('clang', 'clang++')", "@('clang')", 1),
        "legacy installer fallback": preflight + "\nchoco install llvm --allow-downgrade\n",
        "unmatched STL": preflight + "\n_ALLOW_COMPILER_AND_STL_VERSION_MISMATCH=1\n",
    }
    for name, changed in scripts.items():
        if changed == preflight:
            raise AssertionError("inactive preflight mutation: " + name)
        try:
            preflight_contract(changed)
        except ValueError:
            continue
        raise AssertionError("admitted unsafe preflight mutation: " + name)
    print(f"PASS: Windows LLVM trigger self-test, {len(mutations) + len(scripts)} negative mutations rejected")


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    ap.add_argument("--self-test", action="store_true")
    args = ap.parse_args()
    root = args.root.resolve(strict=True)
    workflow = (root / WORKFLOW).read_text(encoding="utf-8")
    script = (root / PREFLIGHT).read_text(encoding="utf-8")
    if args.self_test:
        self_test(workflow, script)
        return
    workflow_contract(workflow)
    preflight_contract(script)
    for name in REQUIRED:
        path = root
        for component in Path(name).parts:
            path = path / component
            if path.is_symlink():
                raise ValueError("aliased Windows LLVM owner or ancestor: " + name)
        if not path.is_file() or not path.resolve(strict=True).is_relative_to(root):
            raise ValueError("missing or escaping Windows LLVM owner: " + name)
    print(f"PASS: {len(REQUIRED)} literal native owners, read-only CI, SHA-256 and required native execution")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, AssertionError) as exc:
        raise SystemExit("FAIL: " + str(exc)) from exc
