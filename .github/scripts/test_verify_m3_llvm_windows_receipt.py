#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Contributors to the Synexia Project
# SPDX-License-Identifier: Apache-2.0
"""Synthetic negative controls for Windows binary custody (no compiler needed)."""

from __future__ import annotations

import hashlib
import subprocess
import sys
import importlib.util
import os
from unittest import mock
from pathlib import Path
import tempfile
import unittest

HERE = Path(__file__).resolve().parent
SOURCE = HERE / "verify-m3-llvm-windows-receipt.py"
SPEC = importlib.util.spec_from_file_location("m3_llvm_windows_receipt", SOURCE)
assert SPEC is not None and SPEC.loader is not None
GATE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(GATE)


class WindowsReceiptTests(unittest.TestCase):
    def setUp(self) -> None:
        self.temporary = tempfile.TemporaryDirectory(prefix="m3 llvm windows receipt ")
        self.addCleanup(self.temporary.cleanup)
        root = Path(self.temporary.name)
        self.home = root / "Program Files" / "LLVM"
        (self.home / "bin").mkdir(parents=True)
        self.receipt = root / "host-binary-receipt.tsv"
        self.binary = {}
        for tool in GATE.TOOLS:
            path = self.home / "bin" / (tool + ".exe")
            path.write_bytes(("M3 synthetic " + tool).encode("ascii"))
            self.binary[tool] = path
        self._write()

    def _lines(self) -> list[str]:
        return ["host_toolchain\tLLVM " + GATE.VERSION,
                "upstream_archive_sha256\t" + GATE.ARCHIVE_SHA256,
                *("\t".join((tool, hashlib.sha256(self.binary[tool].read_bytes()).hexdigest(),
                              str(self.binary[tool]))) for tool in GATE.TOOLS),
                "windows_msvc_stl_cpp20_compile_link_run\tPASS"]

    def _write(self, lines: list[str] | None = None, *, newline: str = "\n") -> None:
        if lines is None:
            lines = self._lines()
        self.receipt.write_bytes((newline.join(lines) + newline).encode("utf-8"))

    def _replace(self, index: int, value: str) -> None:
        lines = self._lines()
        lines[index] = value
        self._write(lines)

    def test_valid_receipt_and_crlf(self) -> None:
        result = GATE.verify(self.receipt, self.home)
        self.assertEqual(set(result), set(GATE.TOOLS))
        self._write(newline="\r\n")
        self.assertEqual(result, GATE.verify(self.receipt, self.home))

    def test_legacy_installer_receipt_refused(self) -> None:
        lines = self._lines()
        lines[1] = "upstream_installer_sha256\t" + GATE.ARCHIVE_SHA256
        self._write(lines)
        with self.assertRaisesRegex(ValueError, "native receipt records"):
            GATE.verify(self.receipt, self.home)

    def test_wrong_distribution_archive_digest_refused(self) -> None:
        self._replace(1, "upstream_archive_sha256\t" + "0" * 64)
        with self.assertRaisesRegex(ValueError, "archive SHA-256 is not pinned"):
            GATE.verify(self.receipt, self.home)

    def test_read_only_and_replay_fixed_point(self) -> None:
        before = {p: (p.read_bytes(), p.stat().st_mtime_ns)
                  for p in (self.receipt, *self.binary.values())}
        for _ in range(3):
            GATE.verify(self.receipt, self.home)
        after = {p: (p.read_bytes(), p.stat().st_mtime_ns) for p in before}
        self.assertEqual(before, after)

    def test_changed_tool_refused_even_when_others_match(self) -> None:
        for tool in GATE.TOOLS:
            with self.subTest(tool=tool):
                original = self.binary[tool].read_bytes()
                self.binary[tool].write_bytes(original + b"-changed")
                with self.assertRaisesRegex(ValueError, "changed after preflight"):
                    GATE.verify(self.receipt, self.home)
                self.binary[tool].write_bytes(original)

    def test_missing_tool_refused(self) -> None:
        path = self.binary["llc"]
        path.unlink()
        with self.assertRaisesRegex(ValueError, "executable missing"):
            GATE.verify(self.receipt, self.home)

    def test_removed_duplicate_and_extra_records_refused(self) -> None:
        lines = self._lines()
        for candidate in (lines[:-1], lines + [lines[2]], lines[:2] + [lines[2]] + lines[2:]):
            with self.subTest(count=len(candidate)):
                self._write(candidate)
                with self.assertRaises(ValueError):
                    GATE.verify(self.receipt, self.home)

    def test_reordered_records_refused(self) -> None:
        lines = self._lines()
        lines[2], lines[3] = lines[3], lines[2]
        self._write(lines)
        with self.assertRaisesRegex(ValueError, "reordered"):
            GATE.verify(self.receipt, self.home)

    def test_wrong_version_and_installer_refused(self) -> None:
        for index, value in ((0, "host_toolchain\tLLVM 22.1.9"),
                             (1, "upstream_archive_sha256\t" + "f" * 64)):
            with self.subTest(index=index):
                self._replace(index, value)
                with self.assertRaisesRegex(ValueError, "not pinned"):
                    GATE.verify(self.receipt, self.home)

    def test_smoke_absent_or_fake_refused(self) -> None:
        for value in ("windows_msvc_stl_cpp20_compile_link_run\tNOT_RUN",
                      "windows_msvc_stl_cpp20_compile_link_run\tSKIPPED"):
            with self.subTest(value=value):
                self._replace(-1, value)
                with self.assertRaisesRegex(ValueError, "smoke proof"):
                    GATE.verify(self.receipt, self.home)

    def test_malformed_or_uppercase_digests_refused(self) -> None:
        for value in ("0" * 63, "g" * 64, "F" * 64, "  "):
            with self.subTest(value=value[:10]):
                row = self._lines()[2].split("\t")
                row[1] = value
                self._replace(2, "\t".join(row))
                with self.assertRaisesRegex(ValueError, "malformed"):
                    GATE.verify(self.receipt, self.home)

    def test_untrusted_path_and_traversal_refused(self) -> None:
        expected = self._lines()
        cases = (str(self.home / "bin" / ".." / "clang.exe"),
                 str(self.home / "foreign-clang.exe"),
                 str(self.home / "bin" / "clangxx.exe"),
                 "clang.exe", str(self.home / "bin" / "clang.exe") + "\tother")
        for bad in cases:
            with self.subTest(bad=bad):
                row = expected[2].split("\t")
                row[2] = bad
                self._replace(2, "\t".join(row))
                with self.assertRaises(ValueError):
                    GATE.verify(self.receipt, self.home)

    def test_symlink_escape_refused(self) -> None:
        path = self.binary["clang++"]
        external = Path(self.temporary.name) / "foreign-tool.exe"
        external.write_bytes(path.read_bytes())
        path.unlink()
        try:
            path.symlink_to(external)
        except (OSError, NotImplementedError):
            self.skipTest("platform refuses test symlink creation")
        with self.assertRaisesRegex(ValueError, "outside selected toolchain"):
            GATE.verify(self.receipt, self.home)

    def test_symlink_within_home_is_admitted(self) -> None:
        # Clang++ may be a symlink to Clang inside the selected installation.
        target = self.binary["clang"]
        source = self.binary["clang++"]
        source.unlink()
        try:
            source.symlink_to(target)
        except (OSError, NotImplementedError):
            self.skipTest("platform refuses test symlink creation")
        self._write()
        self.assertEqual(len(GATE.verify(self.receipt, self.home)), 6)

    def test_receipt_format_controls(self) -> None:
        normal = self.receipt.read_bytes()
        for bad in (b"\xef\xbb\xbf" + normal, normal.rstrip(b"\n"),
                    normal.replace(b"\n", b"\r", 1), normal + b"\x00",
                    normal + b"X" * (GATE.MAX_RECEIPT_BYTES + 1)):
            with self.subTest(bad=bad[:15]):
                self.receipt.write_bytes(bad)
                with self.assertRaises(ValueError):
                    GATE.verify(self.receipt, self.home)

    def test_missing_and_alias_receipt_refused(self) -> None:
        target = Path(self.temporary.name) / "alias-source.tsv"
        target.write_bytes(self.receipt.read_bytes())
        self.receipt.unlink()
        try:
            self.receipt.symlink_to(target)
        except (OSError, NotImplementedError):
            self.skipTest("platform refuses test symlink creation")
        with self.assertRaisesRegex(ValueError, "aliased"):
            GATE.verify(self.receipt, self.home)

    def test_cli_prints_ordered_six_binary_receipts(self) -> None:
        process = subprocess.run(
            [sys.executable, str(SOURCE), "--receipt", str(self.receipt),
             "--llvm-home", str(self.home)], capture_output=True, text=True, check=True
        )
        self.assertEqual(process.stderr, "")
        lines = process.stdout.splitlines()
        self.assertEqual(len(lines), len(GATE.TOOLS) + 1)
        self.assertEqual(lines[0],
                         f"PASS: Windows LLVM {GATE.VERSION} receipt, six unchanged executables and real MSVC C++20 proof")
        expected = [f"{tool}\t{hashlib.sha256(self.binary[tool].read_bytes()).hexdigest()}"
                    for tool in GATE.TOOLS]
        self.assertEqual(lines[1:], expected)

    def test_cli_refuses_a_changed_tool_without_a_success_log(self) -> None:
        self.binary["llvm-link"].write_bytes(b"changed LLVM tool bytes")
        process = subprocess.run(
            [sys.executable, str(SOURCE), "--receipt", str(self.receipt),
             "--llvm-home", str(self.home)], capture_output=True, text=True
        )
        self.assertNotEqual(process.returncode, 0)
        self.assertNotIn("PASS:", process.stdout)
        self.assertIn("llvm-link", process.stderr)

    def test_symlinked_receipt_directory_refused(self) -> None:
        alias = Path(self.temporary.name) / "aliased evidence directory"
        try:
            alias.symlink_to(self.receipt.parent, target_is_directory=True)
        except (OSError, NotImplementedError):
            self.skipTest("platform refuses directory symlink creation")
        with self.assertRaisesRegex(ValueError, "aliased"):
            GATE.verify(alias / self.receipt.name, self.home)

    def test_symlinked_llvm_home_parent_refused(self) -> None:
        alias = Path(self.temporary.name) / "aliased Program Files directory"
        try:
            alias.symlink_to(self.home.parent, target_is_directory=True)
        except (OSError, NotImplementedError):
            self.skipTest("platform refuses directory symlink creation")
        aliased_home = alias / self.home.name
        original = self._lines()
        for index, tool in enumerate(GATE.TOOLS, start=2):
            cols = original[index].split("\t")
            cols[2] = str(aliased_home / "bin" / (tool + ".exe"))
            original[index] = "\t".join(cols)
        self._write(original)
        with self.assertRaisesRegex(ValueError, "aliased"):
            GATE.verify(self.receipt, aliased_home)

    def test_relative_receipt_path_refused(self) -> None:
        # Different Windows drives make os.path.relpath(receipt, cwd) fail
        # before the verifier can reject a genuinely relative path.
        # Every drive-independent relative spelling must be refused as
        # relative, including one with '..' (checked before traversal).
        spellings = (
            Path(self.receipt.name),
            Path("relative") / self.receipt.name,
            Path("..") / self.receipt.name,
        )
        for relative in spellings:
            with self.subTest(relative=relative.as_posix()):
                self.assertFalse(relative.is_absolute())
                with self.assertRaisesRegex(ValueError, "^relative "):
                    GATE.verify(relative, self.home)

    def test_windows_junction_ancestor_refused_simulated(self) -> None:
        if not hasattr(Path, "is_junction"):
            self.skipTest("Python runtime has no junction detection API")
        original = Path.is_junction
        def junction_at_parent(path: Path) -> bool:
            return path == self.home.parent or original(path)
        with mock.patch.object(Path, "is_junction", junction_at_parent):
            with self.assertRaisesRegex(ValueError, "aliased"):
                GATE.verify(self.receipt, self.home)

    def test_windows_reparse_attribute_ancestor_refused_simulated(self) -> None:
        # Python 3.11 lacks Path.is_junction; reject the Windows lstat flag too.
        original_lstat = Path.lstat
        def reparse_parent(path: Path):
            result = original_lstat(path)
            if path == self.home.parent:
                class ReparseStat:
                    st_mode = result.st_mode
                    st_file_attributes = 0x400
                return ReparseStat()
            return result
        with mock.patch.object(Path, "is_junction", lambda _path: False, create=True):
            with mock.patch.object(Path, "lstat", reparse_parent):
                with self.assertRaisesRegex(ValueError, "aliased"):
                    GATE.verify(self.receipt, self.home)

    def test_large_receipt_refused_without_unbounded_read(self) -> None:
        with self.receipt.open("r+b") as stream:
            stream.truncate(GATE.MAX_RECEIPT_BYTES + 8 * 1024 * 1024)
        # Do not allow accidental Path.read_bytes() to load this untrusted
        # file into memory before the 32 KiB admission bound is checked.
        with mock.patch.object(Path, "read_bytes",
                               side_effect=AssertionError("unbounded read attempted")):
            with self.assertRaisesRegex(ValueError, "size"):
                GATE.verify(self.receipt, self.home)

    def test_bin_directory_symlink_within_home_refused(self) -> None:
        # A bin junction can point at a different in-home tool inventory while
        # retaining all six original hashes and otherwise valid TSV paths.
        original_bin = self.home / "bin"
        moved_bin = self.home / "other-tool-directory"
        original_bin.rename(moved_bin)
        try:
            original_bin.symlink_to(moved_bin, target_is_directory=True)
        except (OSError, NotImplementedError):
            self.skipTest("platform refuses directory symlink creation")
        self._write()
        with self.assertRaisesRegex(ValueError, "aliased"):
            GATE.verify(self.receipt, self.home)

    def test_opt_symlink_to_clang_refused_even_when_hash_matches(self) -> None:
        # opt must not be silently served by another driver under matching
        # byte hashes. The clang++ -> clang dispatch alias is a distinct case.
        optimizer = self.binary["opt"]
        optimizer.unlink()
        try:
            optimizer.symlink_to(self.binary["clang"])
        except (OSError, NotImplementedError):
            self.skipTest("platform refuses tool file symlink creation")
        self._write()
        with self.assertRaisesRegex(ValueError, "unapproved.*symlink"):
            GATE.verify(self.receipt, self.home)

    def test_clangxx_symlink_to_unrelated_tool_refused(self) -> None:
        cpp = self.binary["clang++"]
        cpp.unlink()
        try:
            cpp.symlink_to(self.binary["opt"])
        except (OSError, NotImplementedError):
            self.skipTest("platform refuses tool file symlink creation")
        self._write()
        with self.assertRaisesRegex(ValueError, "unapproved.*symlink"):
            GATE.verify(self.receipt, self.home)

    def test_windows_file_reparse_point_refused_simulated(self) -> None:
        original_lstat = Path.lstat
        optimizer = self.binary["opt"]
        def reparse_opt(path: Path):
            result = original_lstat(path)
            if path == optimizer:
                class ReparseStat:
                    st_mode = result.st_mode
                    st_file_attributes = 0x400
                return ReparseStat()
            return result
        with mock.patch.object(Path, "is_junction", lambda _path: False, create=True):
            with mock.patch.object(Path, "lstat", reparse_opt):
                with self.assertRaisesRegex(ValueError, "aliased.*tool"):
                    GATE.verify(self.receipt, self.home)

    def test_windows_bin_junction_flag_refused_simulated(self) -> None:
        original_lstat = Path.lstat
        bin_directory = self.home / "bin"
        def reparse_bin(path: Path):
            result = original_lstat(path)
            if path == bin_directory:
                class ReparseStat:
                    st_mode = result.st_mode
                    st_file_attributes = 0x400
                return ReparseStat()
            return result
        with mock.patch.object(Path, "is_junction", lambda _path: False, create=True):
            with mock.patch.object(Path, "lstat", reparse_bin):
                with self.assertRaisesRegex(ValueError, "aliased.*bin"):
                    GATE.verify(self.receipt, self.home)

    def test_cli_rejects_optimizer_alias_without_success_transcript(self) -> None:
        path = self.binary["opt"]
        path.unlink()
        try:
            path.symlink_to(self.binary["clang"])
        except (OSError, NotImplementedError):
            self.skipTest("platform refuses tool file symlink creation")
        self._write()
        process = subprocess.run(
            [sys.executable, str(SOURCE), "--receipt", str(self.receipt),
             "--llvm-home", str(self.home)], capture_output=True, text=True
        )
        self.assertNotEqual(process.returncode, 0)
        self.assertNotIn("PASS:", process.stdout)
        self.assertIn("opt", process.stderr)

    def test_hardlink_opt_to_clang_refused(self) -> None:
        # File hardlinks are not symlinks/reparse points. A forged optimizer
        # receipt could otherwise bind Clang's bytes to the opt role.
        optimizer = self.binary["opt"]
        optimizer.unlink()
        os.link(self.binary["clang"], optimizer)
        self._write()
        with self.assertRaisesRegex(ValueError, "hardlink|role alias"):
            GATE.verify(self.receipt, self.home)

    def test_hardlink_llvm_as_to_llvm_link_refused(self) -> None:
        assembler = self.binary["llvm-as"]
        assembler.unlink()
        os.link(self.binary["llvm-link"], assembler)
        self._write()
        with self.assertRaisesRegex(ValueError, "hardlink|role alias"):
            GATE.verify(self.receipt, self.home)

    def test_legitimate_clang_clangxx_hardlink_accepted(self) -> None:
        # Both names intentionally select a different clang driver mode via
        # argv[0]. Preserve this explicitly permitted file-sharing case.
        cpp = self.binary["clang++"]
        cpp.unlink()
        os.link(self.binary["clang"], cpp)
        self._write()
        self.assertEqual(len(GATE.verify(self.receipt, self.home)), len(GATE.TOOLS))

    def test_noncanonical_dotdot_receipt_path_refused(self) -> None:
        # A path spelling containing '..' must not evade original ancestor
        # checks even when the temporary intermediate folder exists.
        root = self.receipt.parent
        (root / "intermediate directory").mkdir()
        altered = root / "intermediate directory" / ".." / self.receipt.name
        self.assertTrue(altered.is_absolute())
        self.assertTrue(altered.is_file())
        self.assertIn("..", altered.parts)
        with self.assertRaisesRegex(ValueError, "noncanonical|traversal"):
            GATE.verify(altered, self.home)

    def test_noncanonical_dotdot_home_path_refused(self) -> None:
        parent = self.home.parent
        (parent / "intermediate directory").mkdir()
        alias = parent / "intermediate directory" / ".." / self.home.name
        self.assertTrue(alias.is_dir())
        self.assertIn("..", alias.parts)
        rows = self._lines()
        for index, role in enumerate(GATE.TOOLS, start=2):
            row = rows[index].split("\t")
            row[2] = str(alias / "bin" / (role + ".exe"))
            rows[index] = "\t".join(row)
        self._write(rows)
        with self.assertRaisesRegex(ValueError, "noncanonical|traversal"):
            GATE.verify(self.receipt, alias)

    def test_external_hardlink_to_unselected_file_refused(self) -> None:
        # All six selected tools can remain distinct while an optimizer is
        # hard-linked to an unselected file outside the trusted installation.
        outside = Path(self.temporary.name) / "unselected-opt.exe"
        os.link(self.binary["opt"], outside)
        self.assertEqual(self.binary["opt"].stat().st_nlink, 2)
        self._write()
        with self.assertRaisesRegex(ValueError, "unapproved.*hardlink"):
            GATE.verify(self.receipt, self.home)

    def test_zero_inode_identity_refused_even_with_single_link(self) -> None:
        optimizer = self.binary["opt"]
        original_stat = Path.stat
        class UnknownIdentity:
            def __init__(self, stat):
                self.stat = stat
            def __getattr__(self, name):
                return 0 if name == "st_ino" else getattr(self.stat, name)
        def no_identity(path: Path, *args, **kwargs):
            state = original_stat(path, *args, **kwargs)
            return UnknownIdentity(state) if path == optimizer else state
        with mock.patch.object(Path, "stat", no_identity):
            with self.assertRaisesRegex(ValueError, "unverifiable.*identity"):
                GATE.verify(self.receipt, self.home)

    def test_zero_file_link_count_refused(self) -> None:
        optimizer = self.binary["opt"]
        original_stat = Path.stat
        class ZeroLinks:
            def __init__(self, stat):
                self.stat = stat
            def __getattr__(self, name):
                return 0 if name == "st_nlink" else getattr(self.stat, name)
        def no_links(path: Path, *args, **kwargs):
            state = original_stat(path, *args, **kwargs)
            return ZeroLinks(state) if path == optimizer else state
        with mock.patch.object(Path, "stat", no_links):
            with self.assertRaisesRegex(ValueError, "unverifiable.*identity"):
                GATE.verify(self.receipt, self.home)

    def test_relative_home_refused(self) -> None:
        with self.assertRaisesRegex(ValueError, "relative"):
            GATE.verify(self.receipt, Path("LLVM"))


if __name__ == "__main__":
    unittest.main(verbosity=2)
