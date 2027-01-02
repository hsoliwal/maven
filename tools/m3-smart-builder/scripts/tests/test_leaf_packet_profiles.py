# SPDX-License-Identifier: Apache-2.0
"""Exact-source profile, emitted-command and donor ratchet regressions; synthetic Git repositories only."""
from pathlib import Path
import os
import json
import shutil
import subprocess
import sys
import tempfile
import unittest

HERE = Path(__file__).resolve().parent
CANON_SCRIPT = HERE.parent / "tools" / "leaf_packet.py"
PUBLIC_SCRIPT = HERE.parent / "gates" / "leaf_packet.py"
SCRIPT = Path(os.environ.get("M3_LEAF_PACKET_SCRIPT",
                            CANON_SCRIPT if CANON_SCRIPT.is_file() else PUBLIC_SCRIPT)).resolve()
PROFILE = os.environ.get("M3_LEAF_PACKET_PROFILE", "canonical" if CANON_SCRIPT.is_file() else "public")
DONOR_TOOLS = Path(os.environ.get("M3_LEAF_DONOR_TOOLS", HERE.parent / "tools"))


class Profiles(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(prefix="leaf-profile-")
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.repo = self.root / "repo"
        self.repo.mkdir()
        self.git("init", "-q")
        self.git("config", "user.name", "Synthetic")
        self.git("config", "user.email", "fixture@example.invalid")
        self.write("Original.java", "class Original {}")
        self.git("add", "Original.java")
        self.git("commit", "-qm", "baseline")
        self.before = self.index()
        self.count = 0

    def git(self, *args):
        return subprocess.run(["git", "-C", str(self.repo), *args], capture_output=True, check=True).stdout

    def index(self):
        return (self.repo / ".git" / "index").read_bytes()

    def write(self, path, content):
        p = self.repo / path
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(content + "\n", encoding="utf-8")

    def packet(self, *names, opts=(), env=None):
        out = self.root / f"packet{self.count}"
        self.count += 1
        args = [sys.executable, "-I", str(SCRIPT), str(self.repo), "HEAD", str(out),
                "--invariant", "M3-LEAF-PROFILE", "--delta", "synthetic", *opts]
        for name in names:
            args += ["--pattern", name + "=EXISTING:LEAF"]
        p = subprocess.run(args, capture_output=True, text=True, env=env, timeout=30)
        rows = dict(line.split("\t", 1) for line in (out / "packet.tsv").read_text().splitlines()) if (out / "packet.tsv").is_file() else {}
        return p, rows, out

    def execute(self, cmd, env):
        return subprocess.run(["bash", "-c", cmd], cwd=self.repo, env=env,
                              capture_output=True, text=True, timeout=60)

    def trace(self, name, p, **kwargs):
        print("TRACE", name, "exit", p.returncode, "index_same", self.index() == self.before,
              *[f"{k}={v}" for k,v in kwargs.items()], flush=True)

    def test_receiver_default_scope_and_index_custody(self):
        self.write("test/Unit.java", "class Unit {}")
        p, rows, _ = self.packet("Unit.java")
        self.trace("receiver-default", p, receiver=PROFILE)
        if PROFILE == "public":
            self.assertNotEqual(0, p.returncode)
            self.assertIn("no added or modified Java source", p.stdout)
            self.assertFalse(rows)
        else:
            self.assertEqual(0, p.returncode, p.stdout + p.stderr)
            self.assertIn('"/changed"', rows["verify.atom_pattern"].replace("$CANON_RUN_DIR", ""))
            self.assertEqual("true", rows["verify.test"])
            self.assertNotIn("site_ratchet.py", rows["verify.atom_pattern"])
        self.assertEqual(self.before, self.index())

    def test_three_diff_policies_preserve_distinct_contracts(self):
        self.write("Source.java", "class Source {}")
        self.write("bad note.txt", "untracked dirty  ")
        for mode in ("legacy", "pinned", "pinned-all"):
            p, rows, _ = self.packet("Source.java", opts=("--diff-mode", mode))
            self.assertEqual(0, p.returncode, p.stdout + p.stderr)
            gate = self.execute(rows["verify.diff"], os.environ.copy())
            self.trace("three-scope-untracked", gate, mode=mode)
            if mode == "pinned":
                self.assertEqual(0, gate.returncode, gate.stdout + gate.stderr)
            else:
                self.assertNotEqual(0, gate.returncode)
                self.assertIn("trailing whitespace", gate.stdout + gate.stderr)
            self.assertEqual(self.before, self.index())
        (self.repo/"bad note.txt").unlink()
        self.write("staged.txt", "staged-only dirty  ")
        self.git("add","staged.txt")
        self.before=self.index()
        for mode in ("legacy", "pinned", "pinned-all"):
            p, rows, _ = self.packet("Source.java", opts=("--diff-mode", mode))
            self.assertEqual(0, p.returncode, p.stdout + p.stderr)
            gate = self.execute(rows["verify.diff"], os.environ.copy())
            self.trace("three-scope-staged", gate, mode=mode)
            self.assertEqual(mode == "legacy", gate.returncode == 0, gate.stdout + gate.stderr)
            self.assertEqual(self.before,self.index())

    def test_explicit_product_and_test_only_modes(self):
        self.write("east wing/src/test/java/Probe.java", "class Probe {}")
        p, rows, _ = self.packet("Probe.java", opts=("--leaf-mode", "product"))
        self.assertNotEqual(0, p.returncode)
        self.assertIn("no added or modified Java source", p.stdout)
        self.assertFalse(rows)
        p, rows, _ = self.packet("Probe.java", opts=("--leaf-mode", "test-capable", "--atom-mode", "changed",
                                                      "--diff-mode", "pinned"))
        self.trace("explicit-tests", p)
        self.assertEqual(0, p.returncode, p.stdout + p.stderr)
        self.assertEqual("true", rows["verify.test"])
        self.assertIn("Probe.java", rows["verify.lint"])
        self.assertIn('mkdir -p "$CANON_RUN_DIR/classes"', rows["verify.compile"])
        self.assertNotIn("site_ratchet", rows["verify.atom_pattern"])
        self.assertIn("--verify-diff", rows["verify.diff"])
        self.assertEqual(self.before, self.index())

    def test_mixed_leaf_preserves_explicit_program_policy(self):
        self.write("Source.java", "class Source {}")
        self.write("test/Helper.java", "class Helper {}")
        self.write("test/Check.java", "class Check { public static void main(String... args) {} }")
        for mode in ("product", "test-capable"):
            p, rows, _ = self.packet("Source.java", "Helper.java", "Check.java", opts=("--leaf-mode", mode))
            self.assertEqual(0, p.returncode, p.stdout + p.stderr)
            self.assertIn("Helper.java", rows["verify.compile"])
            self.assertIn(" Check", rows["verify.test"])
            self.assertEqual(mode == "product", " Helper" in rows["verify.test"])
            self.assertIn("site_ratchet.py", rows["verify.atom_pattern"])
        self.assertEqual(self.before, self.index())

    def test_junit_selection_without_executing_helpers(self):
        self.write("test/Check.java", "class Check { @Test void run() {} }")
        self.write("test/Helper.java", "class Helper {}")
        p, rows, _ = self.packet("Check.java", "Helper.java", opts=("--leaf-mode", "test-capable", "--diff-mode", "legacy"))
        self.assertEqual(0, p.returncode, p.stdout + p.stderr)
        self.assertIn("--select-class Check", rows["verify.test"])
        self.assertIn("--fail-if-no-tests", rows["verify.test"])
        self.assertNotIn(" Helper", rows["verify.test"])
        self.assertIn("Helper.java", rows["verify.compile"])
        self.assertIn("GIT_INDEX_FILE", rows["verify.diff"])
        self.assertEqual(self.before, self.index())

    def test_test_only_baseline_includes_changed_names(self):
        self.write("test/Probe.java", "class Probe {}")
        baseline = self.root / "old plan.tsv"
        baseline.write_text("", encoding="utf-8")
        p, rows, _ = self.packet("Probe.java", opts=("--plan-baseline", str(baseline), "--leaf-mode", "test-capable"))
        self.trace("test-baseline", p)
        self.assertEqual(0, p.returncode, p.stdout + p.stderr)
        self.assertIn('ATOMIZE_PLAN.tsv" Probe', rows["verify.atom_pattern"])
        self.assertNotIn("site_ratchet.py", rows["verify.atom_pattern"])
        self.assertEqual(self.before, self.index())

    def test_receiver_test_only_baseline_no_empty_invocation(self):
        self.write("test/Probe.java", "class Probe {}")
        baseline = self.root / "old plan.tsv"
        baseline.write_text("", encoding="utf-8")
        opts = ("--plan-baseline", str(baseline))
        if PROFILE == "public":
            opts += ("--leaf-mode", "test-capable")
        p, rows, _ = self.packet("Probe.java", opts=opts)
        self.trace("receiver-baseline", p, receiver=PROFILE)
        self.assertEqual(0, p.returncode, p.stdout + p.stderr)
        self.assertIn('ATOMIZE_PLAN.tsv" Probe', rows["verify.atom_pattern"])
        self.assertEqual(self.before, self.index())

    def test_existing_test_only_does_not_admit_empty_leaf(self):
        outside = self.root / "Existing.java"
        outside.write_text("class Existing {}\n", encoding="utf-8")
        p, rows, _ = self.packet("Existing.java", opts=("--leaf-mode", "test-capable", "--existing-test", str(outside)))
        self.assertNotEqual(0, p.returncode)
        self.assertFalse(rows)
        self.assertEqual(self.before, self.index())

    def test_invalid_duplicate_or_missing_new_options_refuse(self):
        self.write("Source.java", "class Source {}")
        for opts in (("--leaf-mode", "bad"), ("--atom-mode", "bad"),
                     ("--leaf-mode", "product", "--leaf-mode", "test-capable"),
                     ("--atom-mode", "tree", "--atom-mode", "changed"),
                     ("--atom-mode",)):
            # Missing-value option must be physically final.
            if opts == ("--atom-mode",):
                p = subprocess.run([sys.executable, str(SCRIPT), str(self.repo), "HEAD", str(self.root/"invalid"),
                                    "--invariant", "x", "--delta", "x", "--pattern", "Source.java=EXISTING:LEAF", *opts],
                                   capture_output=True, text=True)
                rows = {}
            else:
                p, rows, _ = self.packet("Source.java", opts=opts)
            self.assertNotEqual(0, p.returncode)
            self.assertIn(opts[0], p.stderr + p.stdout)
            self.assertFalse(rows)
            self.assertEqual(self.before, self.index())

    @unittest.skipUnless(shutil.which("javac") and shutil.which("java") and shutil.which("bash"),
                         "actual Java 21 compiler and runtime plus Bash required")
    def test_generated_test_only_lint_compile_and_runtime(self):
        self.write("east wing/src/test/java/demo/Helper.java", "package demo; public class Helper { static int n() {return 7;} }")
        self.write("east wing/src/test/java/demo/Probe.java", """package demo;
public class Probe { public static void main(String[] args) {
    if (Helper.n() != 7) throw new AssertionError("incorrect helper");
    System.out.println("fixture main actual");
} }""")
        # No @Test in this fixture: the existing classpath directory makes lint's path check real.
        dep = self.root / "existing test dependencies"
        dep.mkdir()
        run = self.root / "run directory"
        run.mkdir()
        jdk = Path(shutil.which("javac")).resolve().parent.as_posix() + "/"
        env = dict(os.environ, CANON_ROOT=str(self.repo), CANON_RUN_DIR=str(run),
                   LEAF_JAVA_BIN=jdk, LEAF_JUNIT=str(dep))
        p, rows, _ = self.packet("Helper.java", "Probe.java",
                                 opts=("--leaf-mode", "test-capable", "--atom-mode", "changed", "--diff-mode", "pinned"),
                                 env=env)
        self.assertEqual(0, p.returncode, p.stdout + p.stderr)
        for stage in ("diff", "lint", "compile", "test"):
            proc = self.execute(rows["verify." + stage], env)
            self.trace(stage, proc)
            self.assertEqual(0, proc.returncode, proc.stdout + proc.stderr)
        self.assertIn("fixture main actual", proc.stdout)
        self.assertTrue((run/"testclasses/demo/Helper.class").is_file())
        self.assertEqual(self.before, self.index())

    @unittest.skipUnless(shutil.which("javac") and shutil.which("java") and shutil.which("bash"),
                         "actual Java compiler/runtime and Bash required")
    def test_generated_junit_test_only_success_and_failure(self):
        junit = Path(os.environ.get("M3_LEAF_TEST_JUNIT", "unavailable"))
        if not junit.is_file():
            self.skipTest("actual JUnit console standalone jar not provided")
        self.write("east wing/src/test/java/demo/Helper.java", "package demo; class Helper { static int n() {return 7;} }")
        jdk = Path(shutil.which("javac")).resolve().parent.as_posix() + "/"
        for wanted in (7, 9):
            self.write("east wing/src/test/java/demo/Check.java", """package demo;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
class Check { @Test void check() { assertEquals(%d, Helper.n()); } }""" % wanted)
            run = self.root / ("run junit " + str(wanted))
            run.mkdir()
            env = dict(os.environ, CANON_ROOT=str(self.repo), CANON_RUN_DIR=str(run),
                       LEAF_JAVA_BIN=jdk, LEAF_JUNIT=str(junit))
            p, rows, _ = self.packet("Helper.java", "Check.java", opts=("--leaf-mode", "test-capable"), env=env)
            self.assertEqual(0, p.returncode, p.stdout + p.stderr)
            for stage in ("diff", "lint", "compile", "test"):
                proc = self.execute(rows["verify." + stage], env)
                self.trace("junit-" + stage, proc, expected=wanted)
                if stage != "test" or wanted == 7:
                    self.assertEqual(0, proc.returncode, proc.stdout + proc.stderr)
                else:
                    self.assertNotEqual(0, proc.returncode)
                    self.assertIn("expected: <9> but was: <7>", proc.stdout + proc.stderr)
            self.assertTrue((run/"testclasses/demo/Helper.class").is_file())
        self.assertEqual(self.before, self.index())

    def witnesses(self):
        """Boundary witnesses, not fake atomizer output: actual donor ratchets run on empty synthetic tables."""
        if not all((DONOR_TOOLS/name).is_file() for name in ("atom_static.py","plan_ratchet.py","site_ratchet.py")):
            self.skipTest("exact donor ratchet source unavailable; set M3_LEAF_DONOR_TOOLS")
        kit = self.root / "fixture kit"
        canon = self.root / "fixture canon"
        kit.mkdir(); canon.mkdir()
        for name in ("atom_static.py", "plan_ratchet.py", "site_ratchet.py"):
            shutil.copyfile(DONOR_TOOLS / name, kit/name)
        log = self.root/"boundary.txt"
        (kit/"atomize.sh").write_text(
            '#!/bin/bash\nset -eu\nprintf "ATOM %s %s\\n" "$1" "$2" >> "$BOUNDARY_LOG"\n'
            'find "$2" -type f -name "*.java" -printf "%P\\n" | sort >> "$BOUNDARY_LOG"\n'
            'if [ "${ATOM_FAIL:-0}" = 1 ]; then exit 7; fi\nmkdir -p "$3"\n',
            encoding="utf-8")
        (canon/"atoms.py").write_text(
            'import os,sys,pathlib\n'
            'with open(os.environ["BOUNDARY_LOG"],"a") as f: f.write("ATOMS materialized\\n")\n'
            'pathlib.Path(sys.argv[3]).write_text("fixture only\\n")\n', encoding="utf-8")
        env = dict(os.environ, LEAF_KIT=str(kit), LEAF_CANON=str(canon), CANON_ROOT=str(self.repo),
                   BOUNDARY_LOG=str(log))
        return env, log

    def test_changed_and_tree_atomization_at_actual_shell_boundary(self):
        env, log = self.witnesses()
        self.write("Original.java", "class Original { int retained; }")
        self.write("east wing/src/test/java/Quote's $Probe.java", "class Probe {}")
        # Unchanged tracked file is absent in changed scope (actual copies, no mock of filesystem).
        self.write("Unchanged.java", "class Unchanged {}")
        self.git("add", "Unchanged.java")
        self.git("commit", "-qm", "unchanged control")
        self.before = self.index()
        for mode in ("tree", "changed"):
            run = self.root / ("run " + mode)
            run.mkdir()
            env["CANON_RUN_DIR"] = str(run)
            p, rows, _ = self.packet("Original.java", "Quote's $Probe.java", opts=("--atom-mode", mode), env=env)
            self.assertEqual(0, p.returncode, p.stdout + p.stderr)
            if log.exists(): log.unlink()
            proc = self.execute(rows["verify.atom_pattern"], env)
            self.trace("atom-boundary", proc, mode=mode)
            self.assertEqual(0, proc.returncode, proc.stdout + proc.stderr)
            lines = log.read_text().splitlines()
            inventory = lines[:lines.index("ATOMS materialized")]
            self.assertEqual(mode == "tree", "Unchanged.java" in inventory)
            self.assertIn("Original.java", inventory)
            self.assertIn("east wing/src/test/java/Quote's $Probe.java", inventory)
            if mode == "changed":
                self.assertEqual((self.repo/"east wing/src/test/java/Quote's $Probe.java").read_bytes(),
                                 (run/"changed/east wing/src/test/java/Quote's $Probe.java").read_bytes())
                self.assertFalse((run/"changed/Unchanged.java").exists())
            self.assertIn("site_ratchet", rows["verify.atom_pattern"])
            self.assertEqual(self.before, self.index())

    def test_test_only_actual_donor_ratchets_and_fresh_stage(self):
        env, log = self.witnesses()
        self.write("test/Probe.java", "class Probe {}")
        baseline = self.root/"before plan.tsv"
        baseline.write_text("", encoding="utf-8")
        run = self.root/"run"; run.mkdir()
        env["CANON_RUN_DIR"] = str(run)
        p, rows, _ = self.packet("Probe.java", opts=("--leaf-mode","test-capable","--atom-mode", "changed",
                                                     "--plan-baseline", str(baseline)), env=env)
        self.assertEqual(0, p.returncode, p.stdout + p.stderr)
        proc = self.execute(rows["verify.atom_pattern"], env)
        self.trace("actual-test-only-plan", proc)
        self.assertEqual(0, proc.returncode, proc.stdout + proc.stderr)
        self.assertIn("Probe\tSAME", proc.stdout)
        self.assertNotIn("LeetCodify", log.read_text())
        # Retain previous evidence and fail on rerun into stale changed folder.
        before = log.read_bytes()
        proc = self.execute(rows["verify.atom_pattern"], env)
        self.assertNotEqual(0, proc.returncode)
        self.assertEqual(before, log.read_bytes())

    def test_atomizer_failure_stops_materializer_for_both_scopes(self):
        env, log = self.witnesses()
        self.write("Source.java", "class Source {}")
        env["ATOM_FAIL"] = "1"
        for mode in ("tree", "changed"):
            run = self.root/("fail-"+mode); run.mkdir()
            env["CANON_RUN_DIR"] = str(run)
            p, rows, _ = self.packet("Source.java", opts=("--atom-mode", mode), env=env)
            self.assertEqual(0, p.returncode, p.stdout + p.stderr)
            if log.exists(): log.unlink()
            proc = self.execute(rows["verify.atom_pattern"], env)
            self.trace("atomizer-failure", proc, mode=mode)
            self.assertEqual(7, proc.returncode, proc.stdout + proc.stderr)
            self.assertNotIn("ATOMS materialized", log.read_text())
        self.assertEqual(self.before, self.index())


if __name__ == "__main__":
    unittest.main()
