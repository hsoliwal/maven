# SPDX-License-Identifier: Apache-2.0
"""Exact-source isolated index-custody regressions for the Maven fork's existing leaf-packet owner.

Environment M3_LEAF_PACKET_SCRIPT optionally selects the source mirror for local proof;
otherwise this file runs as a sibling of `scripts/gates` inside the fork.
Only synthetic Git repositories inside temporary directories are touched.
"""
import hashlib
import os
from pathlib import Path
import runpy
import shlex
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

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

    def java(self, path, body):
        """Write a synthetic source inside the isolated test repository."""
        file = self.repo / path
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(body + "\n", encoding="utf-8")

    def test_maven_roots_and_legacy_tests_are_selected_once(self):
        self.java("module/src/main/java/src/test/java/Thing.java", "class Thing {}")
        self.java("module/src/test/java/demo/Probe.java", "package demo;\nclass Probe {}")
        self.java("src/test/java/Root.java", "class Root {}")
        self.java("test/Legacy.java", "class Legacy {}")
        before = self.index_sha256()
        result, packet, _ = self.run_packet("Thing.java", "Probe.java", "Root.java", "Legacy.java")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("1 sources, 3 tests", result.stdout)
        self.assertIn("Thing.java", packet["verify.lint"])
        for name in ("demo.Probe", "Root", "Legacy"):
            self.assertNotIn(name.split(".")[-1] + ".java", packet["verify.lint"])
            self.assertEqual(1, packet["verify.test"].count(" " + name))
        self.assertEqual(before, self.index_sha256())

    def test_maven_test_is_not_a_product_leaf(self):
        self.java("module/src/test/java/Only.java", "class Only {}")
        result, _, folder = self.run_packet("Only.java")
        self.assertEqual(1, result.returncode)
        self.assertIn("no added or modified Java source", result.stdout)
        self.assertFalse((folder / "packet.tsv").exists())

    @unittest.skipUnless(shutil.which("bash"), "Bash is required to examine the Java arguments")
    def test_semicolon_classpath_reaches_bash_as_one_word(self):
        self.java("src/main/java/Subject.java", "class Subject {}")
        folder = self.root / "packet"
        args = [str(SCRIPT), str(self.repo), "HEAD", str(folder), "--invariant", "M3-LEAF-INDEX-1",
                "--delta", "synthetic", "--pattern", "Subject.java=EXISTING:LEAF"]
        with patch.object(sys, "argv", args), patch("builtins.print"):
            writer = runpy.run_path(str(SCRIPT))
        # Simulate Windows Python only while assembling the classpath. Use real Bash to count words.
        with patch.object(os, "pathsep", ";"):
            word = writer["quoted"](["$CANON_RUN_DIR/classes", "$CANON_RUN_DIR/testclasses",
                                     "C:/test kit/a.jar", "C:/test kit/b.jar"])
        command = "set -- " + word + "; printf '%s\\n' \"$#\" \"$1\""
        result = subprocess.run(["bash", "-ec", command], cwd=self.repo, capture_output=True,
                                env=dict(os.environ, CANON_RUN_DIR="work folder"), text=True, timeout=15)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(["1", "work folder/classes;work folder/testclasses;C:/test kit/a.jar;C:/test kit/b.jar"],
                         result.stdout.splitlines())

    def test_junit_selection_and_java_classpath(self):
        self.java("src/main/java/Subject.java", "class Subject {}")
        self.java("src/test/java/pkg/Check.java", "package pkg;\nclass Check { @Test void verify() {} }")
        result, packet, _ = self.run_packet("Subject.java", "Check.java")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("--select-class pkg.Check", packet["verify.test"])
        self.assertTrue(any("/classes" + os.pathsep in word for word in shlex.split(packet["verify.test"])))
        self.assertTrue(any("/classes" + os.pathsep in word for word in shlex.split(packet["verify.compile"])))
        self.assertIn("--fail-if-no-tests", packet["verify.test"])

    @unittest.skipUnless(shutil.which("javac") and shutil.which("java") and shutil.which("bash"),
                         "requires a JDK and Bash for packet execution")
    def test_generated_commands_run_a_failing_test_in_a_spaced_module(self):
        source = "east wing/src/main/java/demo/Door.java"
        test = "east wing/src/test/java/demo/Check.java"
        self.java(source, "package demo;\npublic class Door { public static int floor() {return 1;} }")
        self.java(test, "package demo;\npublic class Check { public static void main(String[] args) {"
                  'if (Door.floor() == 1) throw new AssertionError("disputed-floor"); } }')
        before = self.index_sha256()
        run = self.root / "gate run"
        run.mkdir()
        jdk = Path(shutil.which("javac")).resolve().parent.as_posix() + "/"
        with patch.dict(os.environ, {"LEAF_JAVA_BIN": jdk}):
            result, packet, _ = self.run_packet("Door.java", "Check.java")
        self.assertEqual(0, result.returncode, result.stderr)
        env = dict(os.environ, CANON_RUN_DIR=run.as_posix())
        for stage in ("lint", "compile", "test"):
            proc = subprocess.run(["bash", "-ec", packet["verify." + stage]], cwd=self.repo,
                                  env=env, capture_output=True, text=True, timeout=60)
            if stage != "test":
                self.assertEqual(0, proc.returncode, proc.stderr)
            else:
                self.assertNotEqual(0, proc.returncode, "a failing test must reach the caller")
                self.assertIn("disputed-floor", proc.stderr)
        self.assertEqual(before, self.index_sha256())

    def test_unicode_path_is_detected_without_mutation(self):
        (self.repo / "Résumé.java").write_text("class Résumé {}\n", encoding="utf-8")
        before = self.index_sha256()
        result, packet, _ = self.run_packet("Résumé.java")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual("Résumé.java", packet.get("targets.files"))
        self.assertEqual(before, self.index_sha256())


if __name__ == "__main__":
    unittest.main()
