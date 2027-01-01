# SPDX-License-Identifier: Apache-2.0
"""Writer/consumer grammar and refusal-custody regression; synthetic Git repos only."""
import csv
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

HERE = Path(__file__).resolve().parent
CANON = HERE.parent / "tools" / "leaf_packet.py"
PUBLIC = HERE.parent / "gates" / "leaf_packet.py"
SCRIPT = Path(os.environ.get("M3_LEAF_PACKET_SCRIPT", CANON if CANON.is_file() else PUBLIC)).resolve()
MODE = os.environ.get("M3_LEAF_DIFF_MODE", "pinned")
ATOMS = os.environ.get("M3_ATOMS_SCRIPT")
BASELINE = os.environ.get("M3_LEAF_BASELINE_SCRIPT")
VALID = "Packet.java=GUARD:RootRole"
INVALID = (
    ("missing-equals", ["Packet.java"]),
    ("extra-equals", ["Packet.java=GUARD:Root=Role"]),
    ("missing-colon", ["Packet.java=GUARD"]),
    ("extra-colon", ["Packet.java=GUARD:Root:Role"]),
    ("empty-pattern", ["Packet.java=:RootRole"]),
    ("empty-role", ["Packet.java=GUARD:"]),
    ("blank-pattern", ["Packet.java=   :RootRole"]),
    ("blank-role", ["Packet.java=GUARD:  "]),
    ("duplicate", [VALID, "Packet.java=GUARD:OtherRole"]),
    ("empty-name", [VALID, "=GUARD:Role"]),
    ("dot-name", [VALID, ".=GUARD:Role"]),
    ("dotdot-name", [VALID, "..=GUARD:Role"]),
    ("directory-name", [VALID, "dir/Other.java=GUARD:Role"]),
    ("backslash-name", [VALID, "dir\\Other.java=GUARD:Role"]),
    ("tab-field", ["Packet.java=GUARD:Root\tRole"]),
    ("cr-field", ["Packet.java=GUARD:Root\rRole"]),
    ("lf-field", ["Packet.java=GUARD:Root\nRole"]),
)


def git(repo, *args):
    return subprocess.run(["git", "-C", str(repo), *args], capture_output=True, check=True)


class PatternAdmission(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(prefix="pattern-admission-")
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.repo = self.root / "repo"; self.repo.mkdir()
        self.canon = self.root / "canon"; self.canon.mkdir()
        git(self.repo, "init", "-q")
        git(self.repo, "config", "user.name", "Synthetic Fixture")
        git(self.repo, "config", "user.email", "fixture@example.invalid")
        (self.repo / "Packet.java").write_text("class Packet {}\n")
        (self.repo / "notes.txt").write_text("old\n")
        git(self.repo, "add", "."); git(self.repo, "commit", "-qm", "base")
        (self.repo / "Packet.java").write_text("class Packet { int n; }\n")
        self.index = (self.repo / ".git/index").read_bytes()

    def propose(self, patterns, out, script=SCRIPT):
        args = [sys.executable, str(script), str(self.repo), "HEAD", str(out),
                "--invariant", "M3-PATTERN-ADMISSION", "--delta", "synthetic map custody",
                "--diff-mode", MODE, "--leaf-mode", "product", "--atom-mode", "tree"]
        for p in patterns:
            args += ["--pattern", p]
        return subprocess.run(args, env=dict(os.environ, LEAF_CANON=str(self.canon)),
                              capture_output=True, text=True, errors="replace")

    def inventory(self):
        """Synthetic atom rows; adapter and Git are real, inventory engine is not exercised."""
        atom = self.root / "atomized"; atom.mkdir(exist_ok=True)
        prefix = atom / "com.synexia.rewrite.M3AtomStructureInventoryRecipe."
        Path(str(prefix)+"StructureTable.tsv").write_text("atomId\tstructureSha256\n" + "a"*64 + "\t" + "d"*64 + "\n")
        header = "sourcePath\tatomId\tatomKind\tsymbol\tatomSha256\tlogicSha256\tcompositionSha256\tsimHash64\n"
        h = ["e"*64, "f"*64, "1"*64, "7"]
        rows = ["\t".join(["Packet.java","a"*64,"METHOD","parse",*h]),
                "\t".join(["Packet.java","b"*64,"TYPE","Packet",*h])]
        Path(str(prefix)+"AtomTable.tsv").write_text(header+"\n".join(rows)+"\n")
        return atom

    def consumer(self, out):
        return subprocess.run([sys.executable,str(ATOMS),str(self.repo),"HEAD",str(self.root/"ATOM_PATTERN.tsv"),
                               str(self.inventory()),str(out/"atom-map.tsv")],capture_output=True,text=True,errors="replace")

    def refusal(self, label, patterns, retained):
        out = self.root / (label + ("-retained" if retained else "-absent"))
        old = {"packet.tsv": b"retained packet\n", "atom-map.tsv": b"retained map\n"} if retained else {}
        if retained:
            out.mkdir()
            for name, data in old.items(): (out/name).write_bytes(data)
        r = self.propose(patterns,out)
        after = {p.name:p.read_bytes() for p in out.iterdir()} if out.exists() else {}
        stable = after == old and out.exists() == retained
        index_same = (self.repo/".git/index").read_bytes() == self.index
        consumer = "not-run"
        if ATOMS and (out/"atom-map.tsv").exists() and not stable:
            c = self.consumer(out)
            consumer = f"exit={c.returncode} {c.stderr.strip()!r}"
        print(f"TRACE {label} retained={retained} exit={r.returncode} stable={stable} index_same={index_same} consumer={consumer}",flush=True)
        self.assertEqual(1,r.returncode)
        self.assertIn("invalid --pattern",r.stderr)
        self.assertNotIn("Traceback",r.stderr)
        self.assertTrue(stable,"invalid metadata changed output custody")
        self.assertTrue(index_same)

    def test_refusal_before_creation_or_replacement(self):
        for label,pats in INVALID:
            for retained in (False,True):
                with self.subTest(label=label,retained=retained):
                    self.refusal(label,pats,retained)

    @unittest.skipIf(os.name == "nt", "POSIX argv surrogateescape fixture")
    def test_non_utf8_pattern_refused(self):
        self.refusal("non-utf8",["Packet.java=GUARD:Root"+os.fsdecode(b"\xff")],True)

    def test_valid_map_exact_bytes_and_consumer(self):
        (self.repo/"notes.txt").write_text("new\n")
        patterns = [VALID,"notes.txt=SPECIFICATION:Doc Role","unused.txt=GUARD:  Retained Role  "]
        out=self.root/"valid"
        r=self.propose(patterns,out)
        self.assertEqual(0,r.returncode,r.stderr)
        expected=b"Packet.java\tGUARD\tRootRole\nnotes.txt\tSPECIFICATION\tDoc Role\nunused.txt\tGUARD\t  Retained Role  \n"
        self.assertEqual(expected,(out/"atom-map.tsv").read_bytes())
        self.assertEqual(self.index,(self.repo/".git/index").read_bytes())
        if BASELINE:
            prior={p.name:p.read_bytes() for p in out.iterdir()}
            old=self.propose(patterns,out,Path(BASELINE).resolve())
            self.assertEqual(0,old.returncode,old.stderr)
            actual={p.name:p.read_bytes() for p in out.iterdir()}
            # The executable pinned verify.diff embeds the absolute writer path.
            a=prior["packet.tsv"].replace(str(SCRIPT).encode(),b"<writer>")
            b=actual["packet.tsv"].replace(str(Path(BASELINE).resolve()).encode(),b"<writer>")
            self.assertEqual(a,b)
            self.assertEqual(prior["atom-map.tsv"],actual["atom-map.tsv"])
        if ATOMS:
            res=self.consumer(out)
            self.assertEqual(0,res.returncode,res.stderr)
            with (self.root/"ATOM_PATTERN.tsv").open(newline="") as f:
                rows=list(csv.DictReader(f,delimiter="\t"))
            actual={(row["path"],row["atom"].split("@")[0],row["pattern"],row["role"]) for row in rows}
            self.assertEqual({("Packet.java","parse","EXTRACTOR","PacketParser"),
                              ("Packet.java","Packet","GUARD","RootRole"),
                              ("notes.txt","notes.txt","SPECIFICATION","Doc Role")},actual)
            print("TRACE valid adapter rows=3 existing method override preserved",flush=True)

if __name__ == "__main__":
    unittest.main(verbosity=2)
