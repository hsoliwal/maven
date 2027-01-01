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

    def run_packet(self, *patterns, diff_mode="pinned"):
        folder = self.root / ("out" + str(len(list(self.root.glob("out*")))))
        cmd = [sys.executable, str(SCRIPT), str(self.repo), "HEAD", str(folder),
               "--invariant", "M3-LEAF-INDEX-1", "--delta", "synthetic read-only scan"]
        # The #450 donor suite selects its original pinned contract.
        if diff_mode is not None:
            cmd += ["--diff-mode", diff_mode]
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
                "--diff-mode", "pinned", "--pattern", "New.java=EXISTING:LEAF"], capture_output=True, text=True)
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

    def test_diff_mode_defaults_to_exact_legacy_and_explicit_modes_diverge(self):
        self.java("New.java", "class New {}")
        (self.repo / "unrelated.txt").write_text("unrelated whitespace  \n", encoding="utf-8")
        before = self.index_sha256()
        for mode in (None, "legacy", "pinned"):
            result, packet, _ = self.run_packet("New.java", diff_mode=mode)
            self.assertEqual(0, result.returncode, result.stderr + result.stdout)
            gate = self.verify_diff(packet)
            print("TRACE diff-policy", mode or "default", "exit", gate.returncode,
                  "index_same", before == self.index_sha256(), flush=True)
            if mode is None:
                default = packet["verify.diff"]
            if mode == "legacy":
                self.assertEqual(default, packet["verify.diff"])
            if mode == "pinned":
                self.assertEqual(0, gate.returncode, gate.stderr + gate.stdout)
                self.assertIn("verified leaf diff", gate.stdout)
            else:
                self.assertEqual(2, gate.returncode, gate.stderr + gate.stdout)
                self.assertIn("trailing whitespace", gate.stdout + gate.stderr)
            self.assertEqual(before, self.index_sha256())

    def test_invalid_or_duplicate_diff_mode_refused_before_materialization(self):
        self.java("New.java", "class New {}")
        before = self.index_sha256()
        for mode in (["--diff-mode", "unknown"], ["--diff-mode", "legacy", "--diff-mode", "pinned"],
                     ["--diff-mode"]):
            folder = self.root / "invalid-mode"
            result = subprocess.run([sys.executable, str(SCRIPT), str(self.repo), "HEAD", str(folder),
                       "--invariant", "M3-LEAF-INDEX-1", "--delta", "synthetic",
                       "--pattern", "New.java=EXISTING:LEAF", *mode], capture_output=True, text=True)
            self.assertNotEqual(0, result.returncode)
            self.assertIn("--diff-mode", result.stderr + result.stdout)
            self.assertFalse(folder.exists())
            self.assertEqual(before, self.index_sha256())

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
        for stage in ("diff", "lint", "compile", "test"):
            proc = subprocess.run(["bash", "-ec", packet["verify." + stage]], cwd=self.repo,
                                  env=env, capture_output=True, text=True, timeout=60)
            if stage != "test":
                self.assertEqual(0, proc.returncode, proc.stderr)
            else:
                self.assertNotEqual(0, proc.returncode, "a failing test must reach the caller")
                self.assertIn("disputed-floor", proc.stderr)
        self.assertEqual(before, self.index_sha256())

    def verify_diff(self, packet):
        return subprocess.run(["bash", "-ec", packet["verify.diff"]], cwd=self.repo,
                              capture_output=True, text=True, timeout=30)

    @unittest.skipUnless(shutil.which("bash"), "Bash required for generated gate")
    def test_diff_stage_clean_untracked_leaf_does_not_touch_index_or_unrelated(self):
        self.java("New.java", "class New {}")
        (self.repo / "unrelated.txt").write_text("unrelated whitespace  \n", encoding="utf-8")
        before = self.index_sha256()
        result, packet, _ = self.run_packet("New.java")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(before, self.index_sha256())
        gate = self.verify_diff(packet)
        self.assertEqual(0, gate.returncode, gate.stderr + gate.stdout)
        self.assertEqual(before, self.index_sha256(), "executed gate cannot stage any file")
        self.assertIn("verified leaf diff", gate.stdout)

    @unittest.skipUnless(shutil.which("bash"), "Bash required for generated gate")
    def test_diff_stage_untracked_whitespace_failure_keeps_index_exact(self):
        self.java("New.java", "class New {}  ")
        before = self.index_sha256()
        result, packet, _ = self.run_packet("New.java")
        self.assertEqual(0, result.returncode, result.stderr)
        gate = self.verify_diff(packet)
        self.assertNotEqual(0, gate.returncode, "untracked Java whitespace must be caught")
        self.assertIn("trailing whitespace", gate.stdout + gate.stderr)
        self.assertEqual(before, self.index_sha256(), "failed diff cannot stage a file")

    @unittest.skipUnless(shutil.which("bash"), "Bash required for generated gate")
    def test_diff_stage_staged_only_whitespace_is_checked(self):
        self.java("Tracked.java", "class Tracked { int value; }  ")
        git(self.repo, "add", "Tracked.java")
        before = self.index_sha256()
        result, packet, _ = self.run_packet("Tracked.java")
        self.assertEqual(0, result.returncode, result.stderr)
        gate = self.verify_diff(packet)
        self.assertNotEqual(0, gate.returncode, "staged-only dirty bytes cannot pass")
        self.assertIn("trailing whitespace", gate.stdout + gate.stderr)
        self.assertEqual(before, self.index_sha256())

    @unittest.skipUnless(shutil.which("bash"), "Bash required for generated gate")
    def test_diff_stage_staged_dirty_bytes_even_when_worktree_is_fixed(self):
        self.java("Tracked.java", "class Tracked { int value; }  ")
        git(self.repo, "add", "Tracked.java")
        self.java("Tracked.java", "class Tracked { int value; }")
        before = self.index_sha256()
        result, packet, _ = self.run_packet("Tracked.java")
        self.assertEqual(0, result.returncode, result.stderr)
        gate = self.verify_diff(packet)
        self.assertNotEqual(0, gate.returncode, "staged and working bytes must both be checked")
        self.assertIn("trailing whitespace", gate.stdout + gate.stderr)
        self.assertEqual(before, self.index_sha256())

    @unittest.skipUnless(shutil.which("bash"), "Bash required for generated gate")
    def test_diff_stage_clean_preserves_preexisting_intent_to_add(self):
        self.java("Intent.java", "class Intent {}")
        git(self.repo, "add", "-N", "Intent.java")
        self.java("New.java", "class New {}")
        before = self.index_sha256()
        result, packet, _ = self.run_packet("Intent.java", "New.java")
        self.assertEqual(0, result.returncode, result.stderr)
        gate = self.verify_diff(packet)
        self.assertEqual(0, gate.returncode, gate.stderr + gate.stdout)
        self.assertEqual(before, self.index_sha256())

    @unittest.skipUnless(shutil.which("bash"), "Bash required for generated gate")
    def test_diff_stage_requires_regeneration_when_target_membership_drifts(self):
        self.java("New.java", "class New {}")
        result, packet, _ = self.run_packet("New.java")
        self.assertEqual(0, result.returncode, result.stderr)
        self.java("Later.java", "class Later {}")
        before = self.index_sha256()
        gate = self.verify_diff(packet)
        self.assertNotEqual(0, gate.returncode, "late Java source cannot evade packet scope")
        self.assertIn("Java targets changed", gate.stderr + gate.stdout)
        self.assertEqual(before, self.index_sha256())

    @unittest.skipUnless(shutil.which("bash"), "Bash required for generated gate")
    def test_diff_stage_keeps_resolved_base_after_head_moves(self):
        base = git(self.repo, "rev-parse", "HEAD").decode("ascii").strip()
        self.java("Tracked.java", "class Tracked { int value; }")
        result, packet, _ = self.run_packet("Tracked.java")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn(base, packet["verify.diff"])
        self.assertIn(base + ":$f", packet["verify.atom_pattern"])
        git(self.repo, "add", "Tracked.java")
        git(self.repo, "commit", "-qm", "head moved")
        before = self.index_sha256()
        gate = self.verify_diff(packet)
        self.assertEqual(0, gate.returncode, gate.stderr + gate.stdout)
        self.assertIn(base, gate.stdout)
        self.assertEqual(before, self.index_sha256())

    @unittest.skipUnless(shutil.which("bash"), "Bash required for generated gate")
    def test_diff_stage_quoted_literal_path_is_one_target(self):
        self.java("east wing/Quote's $Note.java", "class Note {}")
        before = self.index_sha256()
        result, packet, _ = self.run_packet("Quote's $Note.java")
        self.assertEqual(0, result.returncode, result.stderr)
        gate = self.verify_diff(packet)
        self.assertEqual(0, gate.returncode, gate.stderr + gate.stdout)
        self.assertEqual(before, self.index_sha256())

    def git_race(self, packet, action):
        real_git = shutil.which("git")
        helper_dir = self.root / "git-race-bin"
        helper_dir.mkdir()
        wrapper = helper_dir / "git"
        wrapper.write_text("#!/bin/sh\n"
                           "for arg in \"$@\"; do\n"
                           "  if [ \"$arg\" = --no-index ]; then\n"
                           "    " + action + "\n"
                           "    break\n  fi\ndone\n"
                           "exec " + shlex.quote(real_git) + " \"$@\"\n",
                           encoding="utf-8")
        wrapper.chmod(0o755)
        with patch.dict(os.environ, {"PATH": str(helper_dir) + os.pathsep + os.environ["PATH"]}):
            return self.verify_diff(packet)

    @unittest.skipUnless(shutil.which("bash") and os.name != "nt", "POSIX Git race wrapper")
    def test_diff_stage_noindex_missing_file_race_is_not_a_clean_difference(self):
        self.java("New.java", "class New {}")
        result, packet, _ = self.run_packet("New.java")
        self.assertEqual(0, result.returncode, result.stderr)
        before = self.index_sha256()
        gate = self.git_race(packet, "rm -f -- " + shlex.quote(str(self.repo / "New.java")))
        self.assertNotEqual(0, gate.returncode, "failed no-index lookup is not clean diff")
        self.assertIn("Could not access", gate.stdout + gate.stderr)
        self.assertEqual(before, self.index_sha256())

    @unittest.skipUnless(shutil.which("bash") and os.name != "nt", "POSIX Git race wrapper")
    def test_diff_stage_late_java_during_check_requires_regeneration(self):
        self.java("New.java", "class New {}")
        result, packet, _ = self.run_packet("New.java")
        self.assertEqual(0, result.returncode, result.stderr)
        before = self.index_sha256()
        gate = self.git_race(packet, "echo 'class Later {}' > " + shlex.quote(str(self.repo / "Later.java")))
        self.assertNotEqual(0, gate.returncode, "new Java during diff check must not pass")
        self.assertIn("Java targets changed during", gate.stdout + gate.stderr)
        self.assertEqual(before, self.index_sha256())

    def test_invalid_base_refuses_without_packet_or_index_change(self):
        self.java("New.java", "class New {}")
        before = self.index_sha256()
        folder = self.root / "invalid"
        result = subprocess.run([sys.executable, str(SCRIPT), str(self.repo), "--not-a-commit",
                     str(folder), "--invariant", "M3-LEAF-INDEX-1", "--delta", "synthetic",
                     "--pattern", "New.java=EXISTING:LEAF"], capture_output=True, text=True)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("base is not a commit", result.stderr + result.stdout)
        self.assertFalse((folder / "packet.tsv").exists())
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
