#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Contributors to the Synexia Project
# SPDX-License-Identifier: Apache-2.0
"""Read-only admission of the original Windows LLVM host binary receipt.

This checks the binaries actually present *after* native Maven execution. It
never substitutes the upstream host toolchain for an exact-fork LLVM source
build, nor authorizes Maven output-cache or M3DB reuse.
"""

from __future__ import annotations

import argparse
import hashlib
import os
from pathlib import Path
import re

VERSION = "22.1.8"
ARCHIVE_SHA256 = "d96c2cc1736f4eb7fa43cb9bbdf56d93551a9ae0a9aadb9c99c3c3b2b712a234"
TOOLS = ("clang", "clang++", "llc", "opt", "llvm-as", "llvm-link")
ORDER = ("host_toolchain", "upstream_archive_sha256", *TOOLS,
         "windows_msvc_stl_cpp20_compile_link_run")
MAX_RECEIPT_BYTES = 32 * 1024
HEX_SHA256 = re.compile(r"[0-9a-f]{64}\Z")


def _file_sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        while chunk := stream.read(1024 * 1024):
            digest.update(chunk)
    return digest.hexdigest()


def _refuse_aliased_ancestors(path: Path, description: str) -> None:
    """Refuse aliases in any path component, including Windows junctions.

    Windows reparse-point attributes are checked as a fallback for Python
    runtimes without Path.is_junction(). Missing nodes are handled by the
    caller's original existence checks; inaccessible nodes fail closed.
    """
    for component in (path, *path.parents):
        if component.is_symlink() or (
            hasattr(component, "is_junction") and component.is_junction()
        ):
            raise ValueError("aliased " + description + " ancestor: " + str(component))
        try:
            attributes = getattr(component.lstat(), "st_file_attributes", 0)
        except FileNotFoundError:
            continue
        if attributes & 0x400:  # Windows FILE_ATTRIBUTE_REPARSE_POINT
            raise ValueError("aliased " + description + " ancestor: " + str(component))


def verify(receipt: Path, llvm_home: Path) -> dict[str, str]:
    """Refuse missing, forged, aliased, changed or incomplete Windows tools."""
    if not receipt.is_absolute():
        raise ValueError("relative Windows LLVM receipt path")
    if ".." in receipt.parts:
        raise ValueError("noncanonical Windows LLVM receipt traversal")
    _refuse_aliased_ancestors(receipt, "Windows LLVM receipt")
    if not receipt.is_file() or receipt.is_symlink():
        raise ValueError("missing or aliased Windows LLVM receipt")
    # Limit the read itself, not merely the size check after allocation.
    # A forged multi-gigabyte sparse receipt must not consume unbounded heap.
    with receipt.open("rb") as stream:
        raw = stream.read(MAX_RECEIPT_BYTES + 1)
    if not raw or len(raw) > MAX_RECEIPT_BYTES or raw.startswith(b"\xef\xbb\xbf"):
        raise ValueError("noncanonical Windows LLVM receipt size or BOM")
    if b"\x00" in raw or b"\r" in raw.replace(b"\r\n", b""):
        raise ValueError("invalid control characters in native receipt")
    if not raw.endswith(b"\n"):
        raise ValueError("native receipt must end with newline")
    try:
        lines = raw.decode("utf-8").splitlines()
    except UnicodeDecodeError as error:
        raise ValueError("native receipt is not UTF-8") from error
    if len(lines) != len(ORDER):
        raise ValueError("wrong native receipt record count")
    records = [line.split("\t") for line in lines]
    if tuple(parts[0] for parts in records) != ORDER:
        raise ValueError("missing, extra, duplicated or reordered native receipt records")
    if records[0] != ["host_toolchain", "LLVM " + VERSION]:
        raise ValueError("native host-toolchain version is not pinned")
    if records[1] != ["upstream_archive_sha256", ARCHIVE_SHA256]:
        raise ValueError("native host archive SHA-256 is not pinned")
    if records[-1] != ["windows_msvc_stl_cpp20_compile_link_run", "PASS"]:
        raise ValueError("real C++20 MSVC STL smoke proof is absent")
    if not llvm_home.is_absolute() or not llvm_home.is_dir():
        raise ValueError("selected LLVM home is absent, relative or aliased")
    if ".." in llvm_home.parts:
        raise ValueError("noncanonical selected LLVM home traversal")
    _refuse_aliased_ancestors(llvm_home, "selected LLVM home")
    canonical_home = llvm_home.resolve(strict=True)
    results: dict[str, str] = {}
    # Distinct LLVM roles must not be backed by the same filesystem file.
    # Clang and Clang++ alone may share an inode (hardlink or legal symlink)
    # because LLVM selects the language driver from its executable name.
    seen_file_ids: dict[tuple[int, int], str] = {}
    for tool, row in zip(TOOLS, records[2:-1], strict=True):
        if len(row) != 3 or not HEX_SHA256.fullmatch(row[1]):
            raise ValueError("missing or malformed native executable digest: " + tool)
        name, expected_digest, specified = row
        if name != tool or not specified:
            raise ValueError("native executable record does not match tool: " + tool)
        binary = Path(specified)
        expected_binary = llvm_home / "bin" / (tool + ".exe")
        if not binary.is_absolute() or ".." in binary.parts or binary != expected_binary:
            raise ValueError("native receipt selected a different executable: " + tool)
        if not binary.is_file():
            raise ValueError("selected native executable missing: " + tool)
        resolved = binary.resolve(strict=True)
        if not resolved.is_relative_to(canonical_home):
            raise ValueError("native executable resolves outside selected toolchain: " + tool)
        # Pin the actual bin directory, not merely the installation root.
        # A junction or symlink to another in-home directory would otherwise
        # satisfy the textual bin/<tool>.exe path and SHA-256 identity.
        _refuse_aliased_ancestors(binary.parent, "selected LLVM bin")
        if binary.is_symlink():
            # Clang++ is deliberately installed as a symlink to Clang on some
            # LLVM installations: argv[0] still selects the C++ driver.
            # Other tool aliases have no such admitted role equivalence.
            clang_target = llvm_home / "bin" / "clang.exe"
            if tool != "clang++" or resolved != clang_target.resolve(strict=True):
                raise ValueError("unapproved LLVM tool symlink: " + tool)
        elif (hasattr(binary, "is_junction") and binary.is_junction()) or (
            getattr(binary.lstat(), "st_file_attributes", 0) & 0x400
        ):
            raise ValueError("aliased LLVM tool reparse point: " + tool)
        metadata = binary.stat()
        # A zero inode or zero links supplies no reliable identity even when
        # six distinct path spellings and six matching digests are recorded.
        if metadata.st_ino <= 0 or metadata.st_nlink < 1:
            raise ValueError("unverifiable LLVM file identity: " + tool)
        # The six-driver inventory cannot account for hard links to unselected
        # (possibly outside-installation) files. Permit the documented
        # clang/clang++ driver pair only; all other roles must be single-link.
        if tool not in ("clang", "clang++") and metadata.st_nlink != 1:
            raise ValueError("unapproved LLVM hardlink: " + tool)
        identity = (metadata.st_dev, metadata.st_ino)
        previous_role = seen_file_ids.get(identity)
        if previous_role is not None and {previous_role, tool} != {"clang", "clang++"}:
            raise ValueError("unexpected LLVM cross-role hardlink: " + previous_role + "/" + tool)
        seen_file_ids.setdefault(identity, tool)
        actual_digest = _file_sha256(binary)
        if actual_digest != expected_digest:
            raise ValueError("native executable changed after preflight: " + tool)
        results[tool] = actual_digest
    return results


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--receipt", type=Path, default=None)
    parser.add_argument("--llvm-home", type=Path, default=None)
    args = parser.parse_args()
    home = args.llvm_home
    if home is None:
        selected_home = os.environ.get("M3_LLVM_WINDOWS_HOME")
        if selected_home:
            home = Path(selected_home)
        else:
            program_files = os.environ.get("ProgramFiles")
            if not program_files:
                raise ValueError("M3_LLVM_WINDOWS_HOME or ProgramFiles is required for a Windows host")
            home = Path(program_files) / "LLVM"
    receipt = args.receipt
    if receipt is None:
        temp = os.environ.get("RUNNER_TEMP")
        if not temp:
            raise ValueError("RUNNER_TEMP unavailable: a native proof is required")
        receipt = Path(temp) / "m3-llvm-windows-stl-proof" / "host-binary-receipt.tsv"
    results = verify(receipt, home)
    print(f"PASS: Windows LLVM {VERSION} receipt, six unchanged executables and real MSVC C++20 proof")
    for tool in TOOLS:
        print(f"{tool}\t{results[tool]}")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError) as error:
        raise SystemExit("FAIL: " + str(error)) from error
