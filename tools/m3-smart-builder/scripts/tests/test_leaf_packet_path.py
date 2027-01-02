# SPDX-License-Identifier: Apache-2.0
"""Regression of changed-Java CSV identity. Run with one exact producer path and mode."""
import hashlib
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

HERE = Path(__file__).resolve().parent
CANON_SCRIPT = HERE.parent / "tools" / "leaf_packet.py"
PUBLIC_SCRIPT = HERE.parent / "gates" / "leaf_packet.py"
SCRIPT = Path(os.environ.get("M3_LEAF_PACKET_SCRIPT", CANON_SCRIPT if CANON_SCRIPT.is_file() else PUBLIC_SCRIPT)).resolve()
MODE = os.environ.get("M3_LEAF_DIFF_MODE", "pinned")
CLASSES = os.environ.get("M3_PACKET_PROBE_CLASSES")


def git(repo, *args):
    return subprocess.run(["git", "-C", str(repo), *args], capture_output=True, check=True).stdout


class PacketPath(unittest.TestCase):
    def setUp(self):
        t = tempfile.TemporaryDirectory(prefix="packet-path-")
        self.addCleanup(t.cleanup)
        self.root = Path(t.name)
        self.repo = self.root / "repo"
        self.repo.mkdir()
        self.canon = self.root / "canon"
        self.canon.mkdir()
        (self.canon / "M3Scale-v3.0.txt").write_text("synthetic source doc\n")
        (self.canon / "canon-patterns.tsv").write_text("EXISTING\tfixture\n")
        git(self.repo, "init", "-q")
        git(self.repo, "config", "user.name", "Synthetic Fixture")
        git(self.repo, "config", "user.email", "fixture@example.invalid")
        self.write("Anchor.java", "class Anchor {}\n")
        self.write("extra/Leaf.java", "class Leaf {}\n")
        self.write("src/Decoy.java", "class Decoy {}\n")
        git(self.repo, "add", ".")
        git(self.repo, "commit", "-qm", "base")

    def write(self, path, text):
        p = self.repo / path
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(text, encoding="utf-8")
        return p

    def index(self):
        return hashlib.sha256((self.repo / ".git/index").read_bytes()).hexdigest()

    def propose(self, paths, out):
        args = [sys.executable, str(SCRIPT), str(self.repo), "HEAD", str(out),
                "--invariant", "M3-LEAF-CSV", "--delta", "synthetic packet identity",
                "--diff-mode", MODE]
        for path in paths:
            args += ["--pattern", Path(path).name + "=EXISTING:LEAF"]
        return subprocess.run(args, env=dict(os.environ, LEAF_CANON=str(self.canon)),
                              capture_output=True, text=True)

    def probe(self, out, expected):
        if not CLASSES:
            return ""
        result = subprocess.run(["java", "-cp", CLASSES, "io.synexia.maven.smart.canon.PacketBoundaryProbe",
                                 str(out / "packet.tsv"), str(self.repo), expected],
                                capture_output=True, text=True, check=True)
        print(result.stdout, end="", flush=True)
        return result.stdout

    def refusal(self, path, kind, retained, diagnostic="refused: comma in Java target path"):
        if kind == "tracked":
            self.write(path, "class Leaf {}\n")
            git(self.repo, "add", ".")
            git(self.repo, "commit", "-qm", "tracked comma")
            self.write(path, "class Leaf { int n; }\n")
        else:
            self.write(path, "class Leaf {}\n")
            if kind == "staged":
                git(self.repo, "add", "--", path)
        out = self.root / "out"
        before = {}
        if retained:
            out.mkdir()
            before = {"packet.tsv": b"old packet\n", "atom-map.tsv": b"old map\n"}
            for name, data in before.items():
                (out / name).write_bytes(data)
        index = self.index()
        r = self.propose([path], out)
        after = {p.name: p.read_bytes() for p in out.iterdir()} if out.exists() else {}
        print("TRACE", MODE, kind, repr(path), "retained", retained, "exit", r.returncode,
              "index_same", index == self.index(), "outputs_same", after == before,
              "diagnostic", (r.stderr + r.stdout).strip(), flush=True)
        if r.returncode == 0 and (out / "packet.tsv").exists():
            self.probe(out, path)
        self.assertEqual(index, self.index())
        self.assertEqual(1, r.returncode)
        self.assertIn(diagnostic, r.stderr)
        self.assertEqual(before, after)
        self.assertEqual(retained, out.exists())

    def test_tracked_directory_comma(self):
        self.refusal("src,extra/Leaf.java", "tracked", False)

    def test_staged_filename_comma(self):
        self.refusal("src/Leaf,Other.java", "staged", True)

    def test_untracked_directory_comma(self):
        self.refusal("src,extra/Leaf.java", "untracked", False)

    def test_untracked_filename_comma(self):
        self.refusal("Leaf,Other.java", "untracked", True)

    def test_valid_control_and_nonjava_comma(self):
        self.write("Anchor.java", "class Anchor { int n; }\n")
        self.write("notes,extra.txt", "unrelated\n")
        before = self.index()
        out = self.root / "out"
        r = self.propose(["Anchor.java"], out)
        print("TRACE", MODE, "valid control", r.returncode, "index_same", before == self.index(), flush=True)
        self.assertEqual(0, r.returncode, r.stderr + r.stdout)
        self.assertEqual(before, self.index())
        self.assertIn("targets.files\tAnchor.java\n", (out / "packet.tsv").read_text())
        if CLASSES:
            self.assertIn("\nEXACT\n", self.probe(out, "Anchor.java"))

    def test_tracked_ascii_leading_strip(self):
        self.refusal(" extra/Leaf.java", "tracked", False, "leading CanonGate whitespace")

    def test_staged_unicode_leading_strip(self):
        self.refusal("\u2003extra/Leaf.java", "staged", True, "leading CanonGate whitespace")

    def test_untracked_unicode_leading_strip(self):
        self.refusal("\u3000extra/Leaf.java", "untracked", True, "leading CanonGate whitespace")

    def test_later_token_is_also_stripped(self):
        self.write("Anchor.java", "class Anchor { int n; }\n")
        path = "\u205fextra/Leaf.java"
        self.write(path, "class Leaf {}\n")
        out = self.root / "out"
        before = self.index()
        r = self.propose(["Anchor.java", path], out)
        print("TRACE later CSV token", repr(path), "exit", r.returncode,
              "index_same", before == self.index(), flush=True)
        if r.returncode == 0 and CLASSES:
            self.probe(out, path)
        self.assertEqual(1, r.returncode, r.stderr)
        self.assertIn("leading CanonGate whitespace", r.stderr)
        self.assertFalse(out.exists())
        self.assertEqual(before, self.index())

    def test_nonbreaking_spaces_and_interior_space_round_trip(self):
        # Java strip excludes NBSP, FIGURE SPACE, NARROW NBSP and NEXT LINE.
        # Interior whitespace is not stripped from a path token.
        for number, path in enumerate(("\u00a0extra/Leaf.java", "\u2007extra/Leaf.java",
                                       "\u202fextra/Leaf.java", "\u0085extra/Leaf.java",
                                       "interior space/Leaf.java")):
            with self.subTest(path=path):
                self.write(path, "class Leaf {}\n")
                git(self.repo, "add", "--", path)
                git(self.repo, "commit", "-qm", "identity control")
                self.write(path, "class Leaf { int n; }\n")
                out = self.root / ("control" + str(number))
                before = self.index()
                r = self.propose([path], out)
                self.assertEqual(0, r.returncode, r.stderr)
                self.assertIn("targets.files\t" + path + "\n", (out / "packet.tsv").read_text())
                self.assertEqual(before, self.index())
                if CLASSES:
                    self.assertIn("\nEXACT\n", self.probe(out, path))
                git(self.repo, "add", "--", path)
                git(self.repo, "commit", "-qm", "retain control")

    @unittest.skipIf(MODE == "legacy", "legacy scope does not pin roster membership")
    def test_pinned_replay_refuses_late_strip(self):
        self.write("Anchor.java", "class Anchor { int n; }\n")
        out = self.root / "out"
        r = self.propose(["Anchor.java"], out)
        self.assertEqual(0, r.returncode, r.stderr)
        self.write("\u2003extra/Leaf.java", "class Leaf {}\n")
        before = self.index()
        command = dict(line.split("\t", 1) for line in (out / "packet.tsv").read_text().splitlines())["verify.diff"]
        gate = subprocess.run(["bash", "-c", command], cwd=self.repo, capture_output=True, text=True)
        print("TRACE late strip", MODE, "exit", gate.returncode,
              "index_same", before == self.index(), "diagnostic", gate.stderr.strip(), flush=True)
        self.assertEqual(1, gate.returncode)
        self.assertIn("leading CanonGate whitespace", gate.stderr)
        self.assertEqual(before, self.index())

    @unittest.skipIf(MODE == "legacy", "legacy scope does not pin roster membership")
    def test_pinned_gate_refuses_late_comma(self):
        self.write("Anchor.java", "class Anchor { int n; }\n")
        out = self.root / "out"
        r = self.propose(["Anchor.java"], out)
        self.assertEqual(0, r.returncode, r.stderr + r.stdout)
        self.write("src,extra/Leaf.java", "class Leaf {}\n")
        index = self.index()
        command = dict(line.split("\t", 1) for line in (out / "packet.tsv").read_text().splitlines())["verify.diff"]
        gate = subprocess.run(["bash", "-c", command], cwd=self.repo, capture_output=True, text=True)
        print("TRACE", MODE, "late comma", gate.returncode, "index_same", index == self.index(),
              "diagnostic", (gate.stderr + gate.stdout).strip(), flush=True)
        self.assertEqual(1, gate.returncode)
        self.assertIn("refused: comma in Java target path", gate.stderr)
        self.assertEqual(index, self.index())


if __name__ == "__main__":
    unittest.main(verbosity=2)
