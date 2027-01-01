# SPDX-License-Identifier: Apache-2.0
"""Regression on the *emitted* diff stage, not only packet generation.
Every Git repository is a disposable synthetic fixture. Existing #449
discovery harness is reused; old shell command is the parity oracle.
"""
from pathlib import Path
import os
import shutil
import subprocess
import unittest

import test_leaf_packet_index as discovery

OLD = "git add -A -N && git diff --check"


def execute(repo, cmd, env):
    return subprocess.run(["bash", "-c", cmd], cwd=repo, env=env,
                          stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=30)


def read(path):
    return path.read_bytes() if path.is_file() else None


class DiffStageCustody(discovery.LeafPacketIndexCustody):
    def probe(self, label, *, alt=False, split=False, missing=False, locked=False,
              expected_rc=None, expected_diagnostic=None):
        # Packet materialization is separate from stage execution; tests call
        # the exact emitted command on independent copied fixture preimages.
        (self.repo / "Tracked.java").write_text("class Tracked { int value; }\n", encoding="utf-8")
        patterns = ["Tracked.java"]
        # Java name list is synthetic and intentionally scoped.
        patterns += [p.name for p in self.repo.glob("*.java") if p.name != "Tracked.java"]
        # The #452 donor suite exercises the default legacy contract.
        p, packet, _ = self.run_packet(*patterns, diff_mode=None)
        self.assertEqual(0, p.returncode, p.stdout + p.stderr)
        cmd = packet["verify.diff"]
        # Set up alternate/split/absent index *after* packet generation.
        idx = self.repo / ".git" / "index"
        selected = idx
        env = os.environ.copy()
        env.pop("GIT_INDEX_FILE", None)
        if alt:
            rel = ".git/alternate index"
            selected = self.repo / rel
            shutil.copyfile(idx, selected)
            env["GIT_INDEX_FILE"] = rel
        if split:
            discovery.git(self.repo, "update-index", "--split-index")
        if missing:
            selected.unlink()
        before = read(selected)
        default_before = read(idx)
        shared_before = {p.name: p.read_bytes() for p in (self.repo / ".git").glob("sharedindex.*")}
        twin = self.root / "oracle"
        shutil.copytree(self.repo, twin)
        if locked:
            lock = Path(str(selected) + ".lock")
            lock.write_bytes(b"synthetic-existing-lock")
        temp_path = self.root / "stage scratch with spaces"
        temp_path.mkdir()
        env["TMPDIR"] = str(temp_path)
        # For a pre-existing real lock the old oracle runs on its independent
        # unlocked copy: the intended diff diagnosis must be unchanged.
        old = execute(twin, OLD, env)
        got = execute(self.repo, cmd, env)
        after = read(selected)
        shared_after = {p.name: p.read_bytes() for p in (self.repo / ".git").glob("sharedindex.*")}
        print("TRACE", label, "old_exit", old.returncode, "new_exit", got.returncode,
              "selected_index_same", before == after,
              "default_index_same", default_before == read(idx),
              "shared_index_bytes_same", shared_before == shared_after,
              "temp_clean", not any(temp_path.iterdir()), flush=True)
        self.assertEqual((old.returncode, old.stdout, old.stderr),
                         (got.returncode, got.stdout, got.stderr), got.stderr)
        if expected_rc is not None:
            self.assertEqual(expected_rc, got.returncode)
        if expected_diagnostic is not None:
            self.assertIn(expected_diagnostic, got.stdout + got.stderr)
        self.assertEqual(before, after, "selected caller index mutated")
        self.assertEqual(default_before, read(idx), "default caller index mutated")
        self.assertEqual(shared_before, shared_after, "shared index content changed")
        self.assertEqual([], list(temp_path.iterdir()), "scratch index leaked")
        if locked:
            self.assertEqual(b"synthetic-existing-lock", lock.read_bytes())

    def test_emitted_stage_clean_untracked(self):
        (self.repo / "new file.txt").write_text("clean\n", encoding="utf-8")
        self.probe("clean-untracked", expected_rc=0)

    def test_emitted_stage_untracked_whitespace(self):
        (self.repo / "bad file.txt").write_text("bad \n", encoding="utf-8")
        self.probe("untracked-whitespace", expected_rc=2, expected_diagnostic=b"trailing whitespace")

    def test_emitted_stage_untracked_conflict(self):
        (self.repo / "conflict.txt").write_text("<<<<<<< HEAD\n", encoding="utf-8")
        self.probe("conflict-marker", expected_rc=2, expected_diagnostic=b"leftover conflict marker")

    def test_emitted_stage_staged_and_unstaged(self):
        (self.repo / "partly.txt").write_text("staged\n", encoding="utf-8")
        discovery.git(self.repo, "add", "partly.txt")
        (self.repo / "partly.txt").write_text("staged\nunstaged \n", encoding="utf-8")
        (self.repo / "extra.txt").write_text("clean\n", encoding="utf-8")
        self.probe("partly-staged", expected_rc=2, expected_diagnostic=b"trailing whitespace")

    def test_emitted_stage_staged_only_current_scope(self):
        (self.repo / "staged.txt").write_text("staged \n", encoding="utf-8")
        discovery.git(self.repo, "add", "staged.txt")
        (self.repo / "other.txt").write_text("clean\n", encoding="utf-8")
        self.probe("staged-only", expected_rc=0)

    def test_emitted_stage_ignored(self):
        (self.repo / "ignored").mkdir()
        (self.repo / "ignored/bad.txt").write_text("ignored \n", encoding="utf-8")
        (self.repo / "extra.txt").write_text("clean\n", encoding="utf-8")
        self.probe("ignored-file", expected_rc=0)

    def test_emitted_stage_alternate_index(self):
        (self.repo / "extra.txt").write_text("clean\n", encoding="utf-8")
        self.probe("alternate-relative-index-with-space", alt=True, expected_rc=0)

    def test_emitted_stage_split_index(self):
        (self.repo / "extra.txt").write_text("clean\n", encoding="utf-8")
        self.probe("split-index", split=True, expected_rc=0)

    def test_emitted_stage_missing_index(self):
        (self.repo / "new.txt").write_text("clean\n", encoding="utf-8")
        self.probe("missing-index", missing=True, expected_rc=0)

    def test_emitted_stage_other_index_lock(self):
        (self.repo / "new.txt").write_text("clean\n", encoding="utf-8")
        self.probe("existing-index-lock", locked=True, expected_rc=0)


if __name__ == "__main__":
    unittest.main()
