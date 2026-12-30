# SPDX-License-Identifier: Apache-2.0
"""Exact-source isolated index-custody regressions for the Maven fork's existing leaf-packet owner.

Environment M3_LEAF_PACKET_SCRIPT optionally selects the source mirror for local proof;
otherwise this file runs as a sibling of `scripts/gates` inside the fork.
Only synthetic Git repositories inside temporary directories are touched.
"""
import hashlib
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

SCRIPT = Path(os.environ.get("M3_LEAF_PACKET_SCRIPT", Path(__file__).resolve().parents[1] / "gates" / "leaf_packet.py"))


def git(repo, *args):
    p = subprocess.run(["git", "-C", str(repo), *args], capture_output=True, check=True)
    return p.stdout


class LeafPacketIndexCustody(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="leaf-packet-readonly-")
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.repo = self.root / "repo"
        self.repo.mkdir()
        git(self.repo, "init", "-q")
        git(self.repo, "config", "user.email", "fixture@example.invalid")
        git(self.repo, "config", "user.name", "Synthetic Fixture")
        (self.repo / "Tracked.java").write_text("class Tracked {}\n", encoding="utf-8")
        (self.repo / ".gitignore").write_text("ignored/\n", encoding="utf-8")
        git(self.repo, "add", "Tracked.java", ".gitignore")
        git(self.repo, "commit", "-qm", "baseline")
        self.first_index = (self.repo / ".git" / "index").read_bytes()

    def index_sha256(self):
        return hashlib.sha256((self.repo / ".git" / "index").read_bytes()).hexdigest()

    def run_packet(self, *patterns):
        folder = self.root / ("out" + str(len(list(self.root.glob("out*")))))
        cmd = [sys.executable, str(SCRIPT), str(self.repo), "HEAD", str(folder),
               "--invariant", "M3-LEAF-INDEX-1", "--delta", "synthetic read-only scan"]
        for name in patterns:
            cmd += ["--pattern", name + "=EXISTING:LEAF"]
        p = subprocess.run(cmd, capture_output=True, text=True)
        packets = {}
        if (folder / "packet.tsv").is_file():
            for line in (folder / "packet.tsv").read_text(encoding="utf-8").splitlines():
                k, v = line.split("\t", 1)
                packets[k] = v
        return p, packets, folder

    def test_untracked_source_and_unrelated_file_preserve_index(self):
        (self.repo / "Tracked.java").write_text("class Tracked { int value; }\n", encoding="utf-8")
        (self.repo / "New.java").write_text("class New {}\n", encoding="utf-8")
        (self.repo / "unrelated.txt").write_text("unrelated\n", encoding="utf-8")
        before = self.index_sha256()
        result, packet, _ = self.run_packet("Tracked.java", "New.java")
        self.assertEqual(0, result.returncode, result.stderr + result.stdout)
        self.assertEqual(before, self.index_sha256(), "Proposal cannot mutate any Git index entry")
        self.assertEqual("New.java,Tracked.java", packet.get("targets.files"))
        self.assertNotIn("unrelated.txt", packet.get("targets.files"))

    def test_no_java_refusal_preserves_index(self):
        (self.repo / "only.txt").write_text("not Java\n", encoding="utf-8")
        before = self.index_sha256()
        result, _, folder = self.run_packet("Tracked.java")
        self.assertEqual(1, result.returncode)
        self.assertIn("refused: no added or modified Java source", result.stdout)
        self.assertEqual(before, self.index_sha256(), "Refused proposal must not stage arbitrary files")
        self.assertFalse((folder / "packet.tsv").exists())

    def test_ignored_and_nested_untracked_respect_git_exclusions(self):
        (self.repo / "ignored").mkdir()
        (self.repo / "ignored/Hidden.java").write_text("class Hidden {}\n", encoding="utf-8")
        (self.repo / "src").mkdir()
        (self.repo / "src/Visible.java").write_text("class Visible {}\n", encoding="utf-8")
        before = self.index_sha256()
        result, packet, _ = self.run_packet("Visible.java")
        self.assertEqual(0, result.returncode, result.stderr + result.stdout)
        self.assertEqual("src/Visible.java", packet.get("targets.files"))
        self.assertEqual(before, self.index_sha256())

    def test_preexisting_staged_index_is_not_rewritten(self):
        (self.repo / "Tracked.java").write_text("class Tracked { int value; }\n", encoding="utf-8")
        git(self.repo, "add", "Tracked.java")
        (self.repo / "New.java").write_text("class New {}\n", encoding="utf-8")
        before = self.index_sha256()
        result, packet, _ = self.run_packet("New.java", "Tracked.java")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(before, self.index_sha256())
        self.assertEqual("New.java,Tracked.java", packet.get("targets.files"))

    def test_preexisting_intent_to_add_kept(self):
        (self.repo / "Staged.java").write_text("class Staged {}\n", encoding="utf-8")
        git(self.repo, "add", "-N", "Staged.java")
        before = self.index_sha256()
        result, packet, _ = self.run_packet("Staged.java")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual("Staged.java", packet.get("targets.files"))
        self.assertEqual(before, self.index_sha256())

    def test_repeated_packets_are_byte_identical_for_same_out_dir(self):
        (self.repo / "New.java").write_text("class New {}\n", encoding="utf-8")
        before = self.index_sha256()
        result, packet, folder = self.run_packet("New.java")
        self.assertEqual(0, result.returncode, result.stderr)
        prior = hashlib.sha256((folder / "packet.tsv").read_bytes()).hexdigest()
        result2 = subprocess.run([sys.executable, str(SCRIPT), str(self.repo), "HEAD", str(folder),
                "--invariant", "M3-LEAF-INDEX-1", "--delta", "synthetic read-only scan",
                "--pattern", "New.java=EXISTING:LEAF"], capture_output=True, text=True)
        self.assertEqual(0, result2.returncode, result2.stderr)
        self.assertEqual(prior, hashlib.sha256((folder / "packet.tsv").read_bytes()).hexdigest())
        self.assertEqual(before, self.index_sha256())

    def test_control_character_path_refused_without_index_change(self):
        (self.repo / "Bad\nName.java").write_text("class Bad {}\n", encoding="utf-8")
        before = self.index_sha256()
        result, _, folder = self.run_packet("Bad\nName.java")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("refused: non-tabular Git path", result.stderr + result.stdout)
        self.assertEqual(before, self.index_sha256())
        self.assertFalse((folder / "packet.tsv").exists())

    def test_changed_tracked_and_untracked_same_basename_refused(self):
        (self.repo / "Tracked.java").write_text("class Tracked { int value; }\n", encoding="utf-8")
        (self.repo / "other").mkdir()
        (self.repo / "other/Tracked.java").write_text("package other; class Tracked {}\n", encoding="utf-8")
        before = self.index_sha256()
        result, _, folder = self.run_packet("Tracked.java")
        print("TRACE basename-boundary", "tracked=Tracked.java", "untracked=other/Tracked.java",
              "exit", result.returncode, "index_same", before == self.index_sha256(),
              "packet_exists", (folder / "packet.tsv").exists(), flush=True)
        self.assertEqual(1, result.returncode, result.stdout + result.stderr)
        diagnostic = result.stdout + result.stderr
        self.assertIn("refused: ambiguous changed Java basename", diagnostic)
        self.assertIn("Tracked.java", diagnostic)
        self.assertIn("other/Tracked.java", diagnostic)
        self.assertEqual(before, self.index_sha256())
        self.assertFalse(folder.exists(), "Refusal must precede output creation")

    def test_source_and_test_same_basename_refusal_preserves_existing_packets(self):
        for directory in ("src/example", "test/example"):
            (self.repo / directory).mkdir(parents=True)
            (self.repo / directory / "Shared.java").write_text("class Shared {}\n", encoding="utf-8")
        folder = self.root / "existing-packet"
        folder.mkdir()
        prior = {"packet.tsv": b"retained packet\n", "atom-map.tsv": b"retained map\n"}
        for name, payload in prior.items():
            (folder / name).write_bytes(payload)
        before = self.index_sha256()
        result = subprocess.run([sys.executable, str(SCRIPT), str(self.repo), "HEAD", str(folder),
                   "--invariant", "M3-LEAF-INDEX-1", "--delta", "synthetic identity collision",
                   "--pattern", "Shared.java=EXISTING:LEAF"], capture_output=True, text=True)
        print("TRACE basename-boundary", "source=src/example/Shared.java", "test=test/example/Shared.java",
              "exit", result.returncode, "index_same", before == self.index_sha256(),
              "outputs_same", all((folder / name).read_bytes() == value for name, value in prior.items()),
              flush=True)
        self.assertEqual(1, result.returncode, result.stdout + result.stderr)
        diagnostic = result.stderr + result.stdout
        self.assertIn("refused: ambiguous changed Java basename", diagnostic)
        self.assertIn("src/example/Shared.java", diagnostic)
        self.assertIn("test/example/Shared.java", diagnostic)
        self.assertEqual(before, self.index_sha256())
        self.assertEqual(prior, {path.name: path.read_bytes() for path in folder.iterdir()})

    def test_only_changed_basename_is_admitted_even_if_unchanged_file_shares_name(self):
        (self.repo / "other").mkdir()
        (self.repo / "other/Tracked.java").write_text("package other; class Tracked {}\n", encoding="utf-8")
        before = self.index_sha256()
        result, packet, folder = self.run_packet("Tracked.java")
        self.assertEqual(0, result.returncode, result.stderr + result.stdout)
        self.assertEqual("other/Tracked.java", packet.get("targets.files"))
        self.assertEqual(before, self.index_sha256())
        self.assertEqual("Tracked.java\tEXISTING\tLEAF\n", (folder / "atom-map.tsv").read_text(encoding="utf-8"))

    def test_unicode_path_is_detected_without_mutation(self):
        (self.repo / "Résumé.java").write_text("class Résumé {}\n", encoding="utf-8")
        before = self.index_sha256()
        result, packet, _ = self.run_packet("Résumé.java")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual("Résumé.java", packet.get("targets.files"))
        self.assertEqual(before, self.index_sha256())


if __name__ == "__main__":
    unittest.main()
