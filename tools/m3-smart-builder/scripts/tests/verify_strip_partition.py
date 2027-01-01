# SPDX-License-Identifier: Apache-2.0
"""Replay the JDK-derived exact path prefix partition against real writer CLIs.
Run from a scratch directory, with no network or product checkout mutation.
"""
import ast
import hashlib
import os
from pathlib import Path
import subprocess
import sys
import tempfile

def run(*args, cwd=None):
    return subprocess.run(args, cwd=cwd, capture_output=True, text=True, check=True)

def source_set(script):
    t = ast.parse(script.read_text(encoding="utf-8"))
    for n in t.body:
        if isinstance(n, ast.Assign) and any(isinstance(x, ast.Name) and x.id == "JAVA_STRIP_WHITESPACE" for x in n.targets):
            return {ord(c) for c in ast.literal_eval(n.value)}
    raise ValueError("owner strip table missing")

def verify(script, points):
    if source_set(script) != set(points):
        raise ValueError("JDK/producer strip set mismatch")
    with tempfile.TemporaryDirectory(prefix="m3-strip-partition-") as d:
        root = Path(d); repo = root / "repo"; repo.mkdir()
        run("git", "init", "-q", cwd=repo)
        run("git", "config", "user.name", "Synthetic Fixture", cwd=repo)
        run("git", "config", "user.email", "fixture@example.invalid", cwd=repo)
        (repo/"Anchor.java").write_text("class Anchor {}\n")
        run("git","add",".",cwd=repo);run("git","commit","-qm","base",cwd=repo)
        index = (repo/".git/index").read_bytes()
        out = root/"out"; out.mkdir()
        retained = {"packet.tsv":b"old packet\n","atom-map.tsv":b"old map\n"}
        for name,data in retained.items():(out/name).write_bytes(data)
        for cp in points:
            p=repo/(chr(cp)+"extra")/"Leaf.java"
            p.parent.mkdir(); p.write_text("class Leaf {}\n")
            cmd=[sys.executable,str(script),str(repo),"HEAD",str(out),"--invariant","M3-LEAF-STRIP",
                 "--delta","synthetic JDK strip scalar","--pattern","Leaf.java=EXISTING:LEAF","--diff-mode","pinned"]
            res=subprocess.run(cmd,capture_output=True,text=True)
            diag="non-tabular Git path" if cp in (9,10,13) else "leading CanonGate whitespace"
            clean=(repo/".git/index").read_bytes()==index
            stable={f.name:f.read_bytes() for f in out.iterdir()}==retained
            print(f"TRACE U+{cp:04X} exit={res.returncode} index_same={clean} outputs_same={stable} diagnostic={diag in res.stderr}",flush=True)
            if res.returncode!=1 or diag not in res.stderr or not clean or not stable:
                raise SystemExit("scalar identity refusal failed")
            p.unlink();p.parent.rmdir()
        print("PASS",len(points),"real Git path CLI refusals",script)
if __name__=="__main__":
    points=[int(x,16) for x in Path(sys.argv[1]).read_text().splitlines()]
    for s in sys.argv[2:]:verify(Path(s).resolve(),points)
