# SPDX-License-Identifier: Apache-2.0 OR EPL-2.0
# Copyright (c) 2026 Synexia, Hitesh Soliwal (hsoliwal@gmail.com) and others
"""leaf_packet.py <repo> <base-ref> <out-dir> --invariant <ID> --delta "<text>" --pattern <File.java>=<PATTERN>:<Role>...
                  [--diff-mode legacy|pinned|pinned-all] [--leaf-mode product|test-capable] [--atom-mode tree|changed] [--classes <dir-or-jar>]... [--proof <Proof.java> --proof-main <class> [--proof-cp <jar>]...]

LEAF_PACKET v1.7 (v1.5/v1.6 canonical and Maven sibling union); v1.4 (2026-11-16; v1.4 the stamp and extension point checks are the gate's built-in checks and the leetcodify rule is a ratchet against the base version of each changed file; v1.3 --plan-baseline: existing classes may not get worse; v1.1 runs existing tests of the changed classes with --existing-test; v1.2 takes its
places from the environment). The recipe for "write the gate task packet of a leaf": it derives the canon gate packet
from the Java files a working tree changes against <base-ref>, so no packet is written by hand. CPU only.
  diff        legacy (default): exact private-index all-file unstaged diagnostics; pinned: base/staged/Java scope; pinned-all: base/staged/all untracked
  targets     the changed Java files (tests under test/ or any Maven src/test/java/ root)
  leaf-mode   product (requires a source, executes all non-JUnit tests), or test-capable (allows test-only leaves; compile helpers, execute main programs)
  atom-mode   tree (whole repository), or changed (only changed paths, copied into a fresh run directory)
              installed defaults are explicit constants below; override either mode at packet generation
  atom_pattern  atomize the selected scope, write ATOM_PATTERN.tsv with the given pattern per file, refuse a changed class in the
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
import tempfile

args = sys.argv[1:]

# Installation policy only: both receivers expose both modes with a shared implementation.
DEFAULT_LEAF_MODE = "product"
DEFAULT_ATOM_MODE = "tree"


def refuse(message):
    print("refused: " + message, file=sys.stderr)
    sys.exit(1)


def git_run(repo, command, *, capture=False, check=True):
    # Optional index stat refresh is a Git write, even during a read command.
    environment = dict(os.environ, GIT_OPTIONAL_LOCKS="0", GIT_LITERAL_PATHSPECS="1")
    return subprocess.run(["git", "-C", repo, *command], capture_output=capture,
                          check=check, env=environment)


def base_commit(repo, base):
    """Resolve once to an immutable commit; never interpolate a user ref into Bash."""
    result = git_run(repo, ["rev-parse", "--verify", "--end-of-options", base + "^{commit}"],
                     capture=True, check=False)
    if result.returncode:
        refuse("base is not a commit")
    value = result.stdout.decode("ascii").strip()
    if not re.fullmatch(r"(?:[0-9a-f]{40}|[0-9a-f]{64})", value):
        refuse("invalid resolved base commit")
    return value


def git_paths(repo, command):
    raw = git_run(repo, command, capture=True).stdout
    fields = raw.split(b"\0")
    if fields[-1:] == [b""]:
        fields.pop()
    return fields


# The CanonGate JDK 21 String.strip grammar; not Python str.isspace.
# Verified over every Unicode scalar with JavaStripProbe.java.
JAVA_STRIP_WHITESPACE = "\u0009\u000a\u000b\u000c\u000d\u001c\u001d\u001e\u001f\u0020\u1680\u2000\u2001\u2002\u2003\u2004\u2005\u2006\u2008\u2009\u200a\u2028\u2029\u205f\u3000"


def source_path(raw):
    try:
        name = raw.decode("utf-8", errors="strict")
    except UnicodeDecodeError:
        refuse("non-UTF-8 Git path")
    if any(char in name for char in ("\t", "\r", "\n")):
        refuse("non-tabular Git path")
    # Packet.paths delegates to Packet.list, which splits targets.files on
    # commas. A comma in any path component cannot round-trip as one target.
    # Refuse before emitting (or replacing) packet evidence, also at pinned replay.
    if "," in name:
        refuse("comma in Java target path: " + name)
    # The field and each CSV token are stripped by Packet.java.
    # Changed Java targets end with .java, so only the leading edge can be lost.
    if name and name[0] in JAVA_STRIP_WHITESPACE:
        refuse("leading CanonGate whitespace in Java target path: " + repr(name))
    return name


def discover_java(repo, commit, all_untracked=False):
    """Reuse the owner discovery at proposal AND gate execution."""
    tracked = git_paths(repo, ["diff", "--name-status", "-z", "--no-renames", commit, "--"])
    if len(tracked) % 2:
        refuse("malformed Git name-status response")
    added_or_modified = [source_path(path) for status, path in zip(tracked[::2], tracked[1::2])
                         if status in (b"A", b"M") and path.endswith(b".java")]
    raw_untracked = git_paths(repo, ["ls-files", "--others", "--exclude-standard", "-z", "--"])
    untracked_java = [source_path(path) for path in raw_untracked if path.endswith(b".java")]
    # The Java roster is independent of the optional diagnostic scope.
    untracked = [os.fsdecode(path) for path in raw_untracked] if all_untracked else untracked_java
    return sorted(set(added_or_modified + untracked_java), key=lambda path: path.encode("utf-8")), untracked


def verify_diff(commit, expected, all_untracked=False):
    """WHAT: Check the generated leaf diff without staging or refreshing any index.
    HOW: Pin the base, re-discover Java targets, check tracked staged/worktree
         changes and use Git no-index whitespace checking for the selected untracked scope.
    WHY: An otherwise read-only proposal must remain read-only when its gate runs.
    IN: Resolved commit, exact ordered Java targets and explicit untracked scope.
    OUT: Zero on clean, unchanged scope; nonzero on drift, Git or whitespace error.
    EFFECTS: One disposable empty file outside the repository; no Git index writes.
    COST: Two tracked diffs plus one no-index diff per selected untracked file.
    """
    if not expected or commit != base_commit(".", commit):
        refuse("diff stage requires a resolved commit and nonempty Java targets")
    changed, untracked = discover_java(".", commit, all_untracked)
    if changed != expected:
        refuse("Java targets changed since packet generation; regenerate the packet")
    # Keep the original conservative tracked-tree check and include staged-only
    # changes relative to the proposal's base, not just unstaged changes.
    for prefix in ([], ["--cached"]):
        result = git_run(".", ["diff", *prefix, "--check", "--no-ext-diff", "--no-textconv", commit, "--"],
                         check=False)
        if result.returncode:
            return result.returncode
    # Git no-index returns 1 for a clean difference and 3 for a difference
    # with whitespace errors. Empty files return 0. All other codes refuse.
    with tempfile.TemporaryDirectory(prefix="m3-leaf-diff-") as directory:
        empty = os.path.join(directory, "empty")
        with open(empty, "wb"):
            pass
        for path in untracked:
            if os.path.isdir(path) and not os.path.islink(path):
                refuse("untracked directory cannot be checked as one file")
            result = git_run(".", ["diff", "--no-index", "--check", "--no-ext-diff", "--no-textconv",
                                   "--", empty, path], capture=True, check=False)
            # Exit 1 alone is ambiguous: a missing file also returns 1, with stderr.
            if result.stdout:
                sys.stdout.buffer.write(result.stdout)
            if result.stderr:
                sys.stderr.buffer.write(result.stderr)
            if result.returncode not in (0, 1) or result.stdout or result.stderr:
                return result.returncode if result.returncode not in (0, 1) else 1
    final_changed, final_untracked = discover_java(".", commit, all_untracked)
    if final_changed != expected or set(final_untracked) != set(untracked):
        refuse("Java targets changed during diff gate; regenerate the packet" if final_changed != expected or not all_untracked
               else "untracked diagnostic scope changed during diff gate; regenerate the packet")
    print("verified leaf diff against " + commit + ": " + str(len(changed)) + " Java targets")
    return 0


if args[:1] in (["--verify-diff"], ["--verify-diff-all"]):
    if len(args) < 3:
        refuse("diff stage requires base commit and Java targets")
    sys.exit(verify_diff(args[1], args[2:], args[0] == "--verify-diff-all"))


def options(name):
    values = []
    while name in args:
        at = args.index(name)
        if at + 1 >= len(args):
            refuse("missing value for " + name)
        values.append(args[at + 1])
        del args[at:at + 2]
    return values


invariant, delta = options("--invariant"), options("--delta")
patterns, classes = options("--pattern"), options("--classes")
proof, proof_main, proof_cp = options("--proof"), options("--proof-main"), options("--proof-cp")
existing = [e.replace(os.sep, "/") for e in options("--existing-test")]
baseline = options("--plan-baseline")
diff_modes = options("--diff-mode")
if len(diff_modes) > 1 or diff_modes and diff_modes[0] not in ("legacy", "pinned", "pinned-all"):
    refuse("--diff-mode must be legacy, pinned or pinned-all, at most once")
diff_mode = diff_modes[0] if diff_modes else "legacy"
leaf_modes = options("--leaf-mode")
if len(leaf_modes) > 1 or leaf_modes and leaf_modes[0] not in ("product", "test-capable"):
    refuse("--leaf-mode must be product or test-capable, at most once")
leaf_mode = leaf_modes[0] if leaf_modes else DEFAULT_LEAF_MODE
atom_modes = options("--atom-mode")
if len(atom_modes) > 1 or atom_modes and atom_modes[0] not in ("tree", "changed"):
    refuse("--atom-mode must be tree or changed, at most once")
atom_mode = atom_modes[0] if atom_modes else DEFAULT_ATOM_MODE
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
# Discovery and the emitted executable gate use the same read-only owner.
commit = base_commit(repo, base)
changed, untracked = discover_java(repo, commit, True)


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
if not sources and leaf_mode == "product":
    print("refused: no added or modified Java source against " + base)
    sys.exit(1)
if not changed:
    print("refused: no added or modified Java file against " + base)
    sys.exit(1)
# The pattern CLI and atom-map schema identify files by basename.
# Refuse a non-injective changed-path projection before materializing evidence.
paths_by_name = {}
for path in changed:
    paths_by_name.setdefault(os.path.basename(path), []).append(path)
ambiguous = [name + ": " + ", ".join(paths)
             for name, paths in paths_by_name.items() if len(paths) > 1]
if ambiguous:
    print("refused: ambiguous changed Java basename: " + "; ".join(ambiguous), file=sys.stderr)
    sys.exit(1)
def parse_pattern_rows(values):
    """Admit the CLI grammar and the existing atoms.py file_patterns row contract.

    Return ordered (basename, pattern, role) rows, preserving field bytes.
    Refuse malformed declarations before packet or map output is created.
    Catalogue admission and existing method overrides remain receiver-owned.
    """
    rows, names = [], set()
    for number, value in enumerate(values, 1):
        prefix = f"invalid --pattern row {number}: "
        try:
            value.encode("utf-8", errors="strict")
        except UnicodeEncodeError:
            refuse(prefix + "non-UTF-8 value")
        if any(ch in value for ch in ("\t", "\r", "\n")) or value.count("=") != 1:
            refuse(prefix + "expected basename=pattern:role without TSV separators")
        name, rest = value.split("=")
        if rest.count(":") != 1:
            refuse(prefix + "expected exactly one pattern:role delimiter")
        pattern, role = rest.split(":")
        if any(not field.strip() for field in (name, pattern, role)):
            refuse(prefix + "basename, pattern and role must be nonblank")
        if name in (".", "..") or "/" in name or "\\" in name or name in names:
            refuse(prefix + "invalid or duplicate basename: " + repr(name))
        names.add(name)
        rows.append((name, pattern, role))
    return rows


pattern_rows = parse_pattern_rows(patterns)
named = {name for name, _, _ in pattern_rows}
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


def is_program(path):
    """A test file without @Test that has a main method; a helper class of other tests has neither and is not run."""
    text = open(os.path.join(repo, path), encoding="utf-8").read()
    return "@Test" not in text and re.search(r"static\s+void\s+main\s*\(", text) is not None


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


def legacy_diff_command():
    """WHAT: Preserve the pre-existing all-file unstaged diff diagnostics.
    HOW: Use the existing private-index Git command from the custody donor.
    WHY: Existing gate clients must keep their diagnostic and exit contract.
    IN: Current Git worktree and caller-selected index.
    OUT: One Bash command; exact legacy Git diagnostics, exit and exclusions.
    EFFECTS: Temporary private index only; never stage into the caller's index.
    COST: One copy of the selected index and a Git add/diff scan.
    """
    return (
        '(m3_idx_dir=$(mktemp -d "${TMPDIR:-/tmp}/m3-leaf-diff.XXXXXXXX") || exit $?; '
        'trap \'rm -rf -- "$m3_idx_dir"\' EXIT; '
        'm3_idx=$(git rev-parse --path-format=absolute --git-path index) || exit $?; '
        'if [ -e "$m3_idx" ]; then cp -- "$m3_idx" "$m3_idx_dir/index" || exit $?; fi; '
        'export GIT_INDEX_FILE="$m3_idx_dir/index"; '
        'git -c core.splitIndex=false -c core.fsmonitor=false -c core.untrackedCache=false '
        '-c core.hooksPath="$m3_idx_dir" add -A -N && '
        'git -c core.splitIndex=false -c core.fsmonitor=false -c core.untrackedCache=false '
        '-c core.hooksPath="$m3_idx_dir" diff --check)'
    )


cp = os.pathsep.join(classes)
names = quote("(" + "|".join(re.escape(os.path.basename(p)[:-5]) for p in changed) + ")")
src = " ".join(map(quote, sources))
stages = {
    "diff": legacy_diff_command() if diff_mode == "legacy" else (
            "python -I " + quote(os.path.abspath(__file__))
            + (" --verify-diff-all " if diff_mode == "pinned-all" else " --verify-diff ")
            + quote(commit) + " " + " ".join(map(quote, changed))),
    "atom_pattern": " && ".join(
        ([] if atom_mode == "tree" else [
            'mkdir "%s/changed"' % RUN,
            'for f in %s; do mkdir -p "%s/changed/$(dirname -- "$f")" && cp -- "$f" "%s/changed/$f" || exit $?; done'
            % (" ".join(map(quote, changed)), RUN, RUN)])
        + [
        'bash %s/atomize.sh com.synexia.rewrite.M3AtomizeInventory %s "%s/atomize"' %
            (K, '"$CANON_ROOT"' if atom_mode == "tree" else '"%s/changed"' % RUN, RUN),
        'python -I %s/atoms.py "$CANON_ROOT" HEAD "%s/ATOM_PATTERN.tsv" "%s/atomize" %s/atom-map.tsv' %
            (quote(CANON), RUN, RUN, quote(out)),
        'python -I %s/atom_static.py "%s/atomize" "%s/static"' % (K, RUN, RUN),
        ('python -I %s/plan_ratchet.py %s "%s/static/ATOMIZE_PLAN.tsv" %s' % (
            K, quote(baseline[0]), RUN, " ".join(quote(os.path.basename(p)[:-5]) for p in (sources or changed))))
        if baseline else '! grep -E %s "%s/static/ATOMIZE_PLAN.tsv"' % (names, RUN),
        ] + ([] if not sources else [
        'for f in %s; do mkdir -p "%s/sites/head/$(dirname "$f")" "%s/sites/base/$(dirname "$f")" && cp "$f" "%s/sites/head/$f"'
        ' && { git show "%s:$f" > "%s/sites/base/$f" 2>/dev/null || rm -f "%s/sites/base/$f"; }; done' % (
            src, RUN, RUN, RUN, commit, RUN, RUN),
        'bash %s/atomize.sh %s "%s/sites/head" "%s/leetcodify"' % (K, LEET, RUN, RUN),
        '{ [ -z "$(find "%s/sites/base" -name "*.java" | head -1)" ] || bash %s/atomize.sh %s "%s/sites/base" "%s/leetcodify-base"; }' % (
            RUN, K, LEET, RUN, RUN),
        'python -I %s/site_ratchet.py "%s/leetcodify-base" "%s/leetcodify"' % (K, RUN, RUN)])),
    "lint": J + 'javac" -encoding UTF-8 -Xlint:all -Werror -Xdoclint:all,-missing -proc:none -cp '
            + quoted([cp] if sources else [cp, JUNIT]) + ' -d "%s/lint" %s' %
            (RUN, src if sources else " ".join(map(quote, tests))),
    "compile": ('mkdir -p "%s/classes"' % RUN if not sources else
                J + 'javac" -encoding UTF-8 -nowarn -proc:none -cp ' + quoted([cp]) + ' -d "%s/classes" %s' % (RUN, src))
               + ("" if not tests else " && " + J + 'javac" -encoding UTF-8 -nowarn -proc:none -cp '
                  + quoted([RUN + "/classes", cp, JUNIT]) + " -sourcepath " + quoted(sorted({os.path.dirname(t) for t in tests}))
                  + ' -d "%s/testclasses" %s' % (RUN, " ".join(map(quote, tests)))),
    "test": " && ".join(
        (["MSYS_NO_PATHCONV=1 " + J + 'java" -jar ' + quote(JUNIT) + " execute --class-path "
          + quoted([RUN + "/classes", RUN + "/testclasses", cp]) + " "
          + " ".join("--select-class " + quote(test_class(t)) for t in tests if is_junit(t))
          + " --fail-if-no-tests --details=summary --disable-banner"] if any(is_junit(t) for t in tests) else [])
        + ["MSYS_NO_PATHCONV=1 " + J + 'java" -cp ' + quoted([RUN + "/classes", RUN + "/testclasses", cp]) + " "
           + quote(test_class(t)) for t in tests if (not is_junit(t) if leaf_mode == "product" else is_program(t))]) or "true",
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
# Materialize validated rows once, before any output-directory effects.
packet_text = "".join(key + TAB + value + NL for key, value in rows)
map_text = "".join(TAB.join(row) + NL for row in pattern_rows)
os.makedirs(out, exist_ok=True)
with open(out + "/packet.tsv", "w", encoding="utf-8", newline=NL) as w:
    w.write(packet_text)
with open(out + "/atom-map.tsv", "w", encoding="utf-8", newline=NL) as w:
    w.write(map_text)
print("packet: %d sources, %d tests -> %s/packet.tsv" % (len(sources), len(tests), out))
print('run: MSYS_NO_PATHCONV=1 %sjava" -cp %s/out/c '
      'io.synexia.maven.smart.canon.CanonGate run %s/packet.tsv %s/run %s'
      % (J, quote(CANON), quote(out), quote(out), quote(repo)))
