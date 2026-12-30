# SPDX-License-Identifier: Apache-2.0 OR EPL-2.0
# Copyright (c) 2026 Synexia, Hitesh Soliwal (hsoliwal@gmail.com) and others
"""leaf_packet.py <repo> <base-ref> <out-dir> --invariant <ID> --delta "<text>" --pattern <File.java>=<PATTERN>:<Role>...
                  [--classes <dir-or-jar>]... [--proof <Proof.java> --proof-main <class> [--proof-cp <jar>]...]

LEAF_PACKET v1.4 (2026-11-16; v1.4 the stamp and extension point checks are the gate's built-in checks and the leetcodify rule is a ratchet against the base version of each changed file; v1.3 --plan-baseline: existing classes may not get worse; v1.1 runs existing tests of the changed classes with --existing-test; v1.2 takes its
places from the environment). The recipe for "write the gate task packet of a leaf": it derives the canon gate packet
from the Java files a working tree changes against <base-ref>, so no packet is written by hand. CPU only.
  targets     the changed Java files (tests under test/ or any Maven src/test/java/ root)
  atom_pattern  atomize the tree, write ATOM_PATTERN.tsv with the given pattern per file, refuse a changed class in the
              atomization plan (method or class over the limits), run leetcodify on the changed files and on
              their base versions and refuse a file with more sites than its base version (site_ratchet.py)
  lint        javac -Xlint:all -Werror -Xdoclint on the changed sources; the packet lists the gate's built-in
              checks stamp and extension_points, which the gate runs after this command
  compile     the changed sources, then the changed tests against them
  test        every changed test class on the JUnit console
  runtime     the proof program, when one is given (compiled against the leaf's classes and --proof-cp)
--plan-baseline <ATOMIZE_PLAN.tsv> replaces the strict limit rule by a ratchet for a leaf that changes existing
classes: no changed class may be worse in the plan than in that baseline (plan_ratchet.py).
--classes adds compiled classes the leaf depends on (the rest of its module). --existing-test <path> names a test file
that the leaf does not change but that exercises a changed class: it is compiled and run too (a JUnit class, or a
program with a main method when the file has no @Test). It writes <out-dir>/packet.tsv and
<out-dir>/atom-map.tsv and prints the command that runs the gate. Places are taken from the environment when set:
LEAF_KIT (the kit's tools folder), LEAF_CANON (canon gate classes, pattern catalogue and atoms.py), LEAF_JAVA_BIN
(a JDK 21 bin folder, with the trailing slash), LEAF_JUNIT (the JUnit console jar). Exit status: 0 written, 1 refused, 2 usage."""
import os
import re
from shlex import quote
import subprocess
import sys

args = sys.argv[1:]


def options(name):
    values = []
    while name in args:
        at = args.index(name)
        values.append(args[at + 1])
        del args[at:at + 2]
    return values


invariant, delta = options("--invariant"), options("--delta")
patterns, classes = options("--pattern"), options("--classes")
proof, proof_main, proof_cp = options("--proof"), options("--proof-main"), options("--proof-cp")
existing = [e.replace(os.sep, "/") for e in options("--existing-test")]
baseline = options("--plan-baseline")
if len(args) != 3 or not invariant or not delta or not patterns:
    print(__doc__)
    sys.exit(2)
repo, base, out = (a.replace(os.sep, "/") for a in args)
NL, TAB = chr(10), chr(9)
K = quote(os.environ.get("LEAF_KIT", "C:/m3-scratch-sup/lanes/atomize"))
CANON = os.environ.get("LEAF_CANON", "C:/m3-scratch-sup/burn/canon")
J = '"' + os.environ.get("LEAF_JAVA_BIN", "/c/Program Files/Java/jdk-21/bin/")
M2 = os.path.expanduser("~").replace(os.sep, "/") + "/.m2/repository"
JUNIT = os.environ.get("LEAF_JUNIT", M2 + "/org/junit/platform/junit-platform-console-standalone/1.11.4/"
                       "junit-platform-console-standalone-1.11.4.jar")
RUN = "$CANON_RUN_DIR"
LEET = "com.synexia.rewrite.mop.leetcodify.M3LeetCodifyRecipe"
# Discovery is an immutable inspection: never use `git add -N` to make
# untracked source visible. Even intent-to-add rewrites the caller's index.
def git_paths(command):
    raw = subprocess.run(["git", "-C", repo, *command], capture_output=True, check=True).stdout
    fields = raw.split(b"\0")
    if fields[-1:] == [b""]:
        fields.pop()
    return fields


def source_path(raw):
    try:
        name = raw.decode("utf-8", errors="strict")
    except UnicodeDecodeError:
        print("refused: non-UTF-8 Git path", file=sys.stderr)
        sys.exit(1)
    if any(char in name for char in ("\t", "\r", "\n")):
        print("refused: non-tabular Git path", file=sys.stderr)
        sys.exit(1)
    return name


tracked = git_paths(["diff", "--name-status", "-z", "--no-renames", base, "--"])
if len(tracked) % 2:
    print("refused: malformed Git name-status response", file=sys.stderr)
    sys.exit(1)
added_or_modified = [source_path(path) for status, path in zip(tracked[::2], tracked[1::2])
                     if status in (b"A", b"M") and path.endswith(b".java")]
untracked = [source_path(path) for path in git_paths(["ls-files", "--others", "--exclude-standard", "-z", "--"])
             if path.endswith(b".java")]
changed = sorted(set(added_or_modified + untracked), key=lambda path: path.encode("utf-8"))


def is_test_source(path):
    """WHAT: Identify the test partition of a changed Java leaf.
    HOW: Respect the legacy tree or the first complete Maven source root.
    WHY: Package segments inside src/main/java cannot change the source role.
    IN: A repository-relative Git path with slash separators.
    OUT: True for a test source. Other files keep the product default.
    EFFECTS: None.
    COST: One path scan.
    EXAMPLES: test/X.java and lib/src/test/java/X.java are tests.
    """
    if path.startswith("test/"):
        return True
    root = re.search(r"(?:^|/)src/(main|test)/java/", path)
    return root is not None and root.group(1) == "test"


sources, tests = [], []
for path in changed:
    (tests if is_test_source(path) else sources).append(path)
tests = list(dict.fromkeys(tests + existing))
if not sources:
    print("refused: no added or modified Java source against " + base)
    sys.exit(1)
named = {p.split("=")[0] for p in patterns}
missing = sorted({os.path.basename(p) for p in changed} - named)
if missing:
    print("refused: no --pattern for " + ", ".join(missing))
    sys.exit(1)


def test_class(path):
    text = open(os.path.join(repo, path), encoding="utf-8").read()
    package = re.search(r"^package\s+([\w.]+)\s*;", text, re.M)
    return (package.group(1) + "." if package else "") + os.path.basename(path)[:-5]


def is_junit(path):
    return "@Test" in open(os.path.join(repo, path), encoding="utf-8").read()


def quoted(parts):
    """WHAT: Compose one Java path-list argument for Bash.
    HOW: Quote each literal and expand the gate run directory at execution.
    WHY: Java reads the host path separator, even when Bash launches it.
    IN: Classpath or sourcepath elements with optional gate output directories.
    OUT: One shell word, including an explicit empty classpath if necessary.
    EFFECTS: None.
    COST: Linear in the supplied text.
    EXAMPLES: A classes directory and a JAR in a directory with spaces.
    """
    items = ['"' + part + '"' if part in (RUN + "/classes", RUN + "/testclasses", RUN + "/proof")
             else quote(part) for part in parts if part]
    return quote(os.pathsep).join(items) or '""'


cp = os.pathsep.join(classes)
names = quote("(" + "|".join(re.escape(os.path.basename(p)[:-5]) for p in changed) + ")")
src = " ".join(map(quote, sources))
stages = {
    "diff": "git add -A -N && git diff --check",
    "atom_pattern": " && ".join([
        'bash %s/atomize.sh com.synexia.rewrite.M3AtomizeInventory "$CANON_ROOT" "%s/atomize"' % (K, RUN)
        + ' ; python -I %s/atoms.py "$CANON_ROOT" HEAD "%s/ATOM_PATTERN.tsv" "%s/atomize" %s/atom-map.tsv' % (quote(CANON), RUN, RUN, quote(out)),
        'python -I %s/atom_static.py "%s/atomize" "%s/static"' % (K, RUN, RUN),
        ('python -I %s/plan_ratchet.py %s "%s/static/ATOMIZE_PLAN.tsv" %s' % (
            K, quote(baseline[0]), RUN, " ".join(quote(os.path.basename(p)[:-5]) for p in sources)))
        if baseline else '! grep -E %s "%s/static/ATOMIZE_PLAN.tsv"' % (names, RUN),
        'for f in %s; do mkdir -p "%s/sites/head/$(dirname "$f")" "%s/sites/base/$(dirname "$f")" && cp "$f" "%s/sites/head/$f"'
        ' && { git show "%s:$f" > "%s/sites/base/$f" 2>/dev/null || rm -f "%s/sites/base/$f"; }; done' % (
            src, RUN, RUN, RUN, base, RUN, RUN),
        'bash %s/atomize.sh %s "%s/sites/head" "%s/leetcodify"' % (K, LEET, RUN, RUN),
        '{ [ -z "$(find "%s/sites/base" -name "*.java" | head -1)" ] || bash %s/atomize.sh %s "%s/sites/base" "%s/leetcodify-base"; }' % (
            RUN, K, LEET, RUN, RUN),
        'python -I %s/site_ratchet.py "%s/leetcodify-base" "%s/leetcodify"' % (K, RUN, RUN)]),
    "lint": J + 'javac" -encoding UTF-8 -Xlint:all -Werror -Xdoclint:all,-missing -proc:none -cp ' + quoted([cp])
            + ' -d "%s/lint" %s' % (RUN, src),
    "compile": J + 'javac" -encoding UTF-8 -nowarn -proc:none -cp ' + quoted([cp]) + ' -d "%s/classes" %s' % (RUN, src)
               + ("" if not tests else " && " + J + 'javac" -encoding UTF-8 -nowarn -proc:none -cp '
                  + quoted([RUN + "/classes", cp, JUNIT]) + " -sourcepath " + quoted(sorted({os.path.dirname(t) for t in tests}))
                  + ' -d "%s/testclasses" %s' % (RUN, " ".join(map(quote, tests)))),
    "test": " && ".join(
        (["MSYS_NO_PATHCONV=1 " + J + 'java" -jar ' + quote(JUNIT) + " execute --class-path "
          + quoted([RUN + "/classes", RUN + "/testclasses", cp]) + " "
          + " ".join("--select-class " + quote(test_class(t)) for t in tests if is_junit(t))
          + " --fail-if-no-tests --details=summary --disable-banner"] if any(is_junit(t) for t in tests) else [])
        + ["MSYS_NO_PATHCONV=1 " + J + 'java" -cp ' + quoted([RUN + "/classes", RUN + "/testclasses", cp]) + " "
           + quote(test_class(t)) for t in tests if not is_junit(t)]) or "true",
    "runtime": "true" if not proof else J + 'javac" -encoding UTF-8 -nowarn -proc:none -cp '
               + quoted([RUN + "/classes", cp] + proof_cp) + ' -d "%s/proof" %s' % (RUN, quote(proof[0]))
               + " && MSYS_NO_PATHCONV=1 " + J + 'java" -cp ' + quoted([RUN + "/classes", RUN + "/proof", cp] + proof_cp)
               + " " + quote(proof_main[0]),
}
rows = [("task_packet", "active"), ("source_doc", CANON + "/M3Scale-v3.0.txt"), ("invariant_id", invariant[0]),
        ("run.mode", "apply"), ("run.profile", "full"), ("run.workers", "1"), ("run.shard_count", "1"),
        ("run.shard_index", "0"), ("targets.files", ",".join(changed)),
        ("invariant_locks", "PUBLIC_API:LOCKED,EXTERNAL_BEHAVIOR:LOCKED,DISABLED_PATHS:FORBIDDEN,"
                            "EXCLUDED_PATHS:FORBIDDEN,BUILD_SCRIPTS:LOCKED"),
        ("allowed_delta", delta[0]), ("forbidden", "any other file; any product stamp in a name, label or path"),
        ("stop_conditions", "first failing stage"), ("pattern_catalog", CANON + "/canon-patterns.tsv"),
        ("verify_order", "diff,atom_pattern,lint,compile,test,runtime"), ("checks", "stamp,extension_points"),
        ("output_contract", "STATUS.tsv,FINAL_REPORT.md,RUN_CONTEXT.tsv,PROVENANCE.tsv,VERIFY_CONTRACT.tsv,"
                            "OUTPUT_CONTRACT.tsv,ATOM_PATTERN.tsv")]
rows += [("verify." + stage, command) for stage, command in stages.items()]
os.makedirs(out, exist_ok=True)
with open(out + "/packet.tsv", "w", encoding="utf-8", newline=NL) as w:
    w.write("".join(key + TAB + value + NL for key, value in rows))
with open(out + "/atom-map.tsv", "w", encoding="utf-8", newline=NL) as w:
    for pattern in patterns:
        name, rest = pattern.split("=")
        w.write(name + TAB + rest.replace(":", TAB) + NL)
print("packet: %d sources, %d tests -> %s/packet.tsv" % (len(sources), len(tests), out))
print('run: MSYS_NO_PATHCONV=1 %sjava" -cp %s/out/c '
      'io.synexia.maven.smart.canon.CanonGate run %s/packet.tsv %s/run %s'
      % (J, quote(CANON), quote(out), quote(out), quote(repo)))
