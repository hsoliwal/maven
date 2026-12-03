#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Compile *original method bodies* from pinned Maven Java sources at --release 17.

Usage: python3 tools/m3-polyglot-maven-plugin/scripts/verify_original_m3db_provider_source_java17.py

Reads production Java source directly from the checkout, verifies exact full-file
SHA-256 custody, extracts original methods into a standalone Java class with
minimal *test-only* type/constant declarations, compiles and executes it.
This does NOT replace the complete Maven plugin's tests or establish a durable
filesystem journal. If source has changed, stop for fresh qualification.
"""
import hashlib
import os
from pathlib import Path
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1] / 'src' / 'main' / 'java' / 'io' / 'synexia' / 'maven' / 'polyglot'
PIN = {
    'InputStamps.java': '8fb567eee72a2fbbc8f750fd5d9e49732c29548f9e1eb95540b67eb6a6ceacad',
    'ModuleStateDb.java': 'd5df5ed73e15d6430bf0a7af631fe694761223b99f3696900f9e34e5808fac8d',
    'M3DbModuleStore.java': '6a0689922ce8a6037b4ef44cf2948dd32f1711ccad163f6a27c197a6768d8700',
    'M3ModuleJdbcStorage.java': 'f3578d9939db344959054ee42c7599dc9084dc1f87b2a46975cc5230722f8dc9',
    'M3ModuleDbRunLock.java': '44a0f4ccff1547acfc0019a27bcd57337e4c218b9c0760457262108dc64b794d',
    'StateFiles.java': '5c1e8d3596c465388e73c4eb32c7747eea2f7839b8bf4d0012b3f3a02222b0ba',
}


def read_sources(root: Path, pinned: bool = True) -> dict[str, str]:
    sources = {}
    for name, expected in PIN.items():
        path = root / name
        content = path.read_bytes()
        # Git marks Java sources as text; Windows may check out identical LF
        # Git blobs using CRLF. Permit ONLY that byte-for-byte newline mapping.
        if content.startswith(b'\xef\xbb\xbf'):
            raise ValueError(f'REFUSED: unexpected source UTF-8 BOM in {name}')
        canonical = content.replace(b'\r\n', b'\n')
        if b'\r' in canonical:
            raise ValueError(f'REFUSED: noncanonical lone carriage return in {name}')
        digest = hashlib.sha256(canonical).hexdigest()
        if pinned and digest != expected:
            raise ValueError(f'REFUSED: {name} source drift: {digest} != {expected}')
        sources[name] = canonical.decode('utf-8', errors='strict')
    return sources


def method(source: str, signature: str) -> str:
    """Extract one complete Java method, counting its real nested code blocks."""
    count = source.count(signature)
    if count != 1:
        raise ValueError(f'REFUSED: expected one {signature!r}, found {count}')
    start = source.index(signature)
    body = source.index('{', start + len(signature))
    depth = 0
    quote = None
    comment = None
    i = body
    while i < len(source):
        c = source[i]
        following = source[i:i + 2]
        if comment == 'line':
            if c == '\n':
                comment = None
        elif comment == 'block':
            if following == '*/':
                comment = None
                i += 1
        elif quote:
            if c == '\\':
                i += 1
            elif c == quote:
                quote = None
        elif following == '//':
            comment = 'line'
            i += 1
        elif following == '/*':
            comment = 'block'
            i += 1
        elif c in ('"', "'"):
            quote = c
        elif c == '{':
            depth += 1
        elif c == '}':
            depth -= 1
            if depth == 0:
                return source[start:i + 1]
        i += 1
    raise ValueError(f'REFUSED: unbalanced method {signature}')


def original_methods(sources: dict[str, str]) -> dict[str, str]:
    stamps = sources['InputStamps.java']
    module = sources['ModuleStateDb.java']
    store = sources['M3DbModuleStore.java']
    jdbc = sources['M3ModuleJdbcStorage.java']
    parts = {
        'input_reserved': method(stamps, 'static boolean containsReservedState(Path root, Path input)'),
        'input_state': method(stamps, 'static boolean statePath(String path)'),
        'input_provider': method(stamps, 'static String providerIdentity(M3ToolReuseInputs inputs, Path root)'),
        'input_paths': method(stamps, 'private static String paths(List<String> declarations, Path root, Budget budget)'),
        'input_checked': method(stamps, 'static Path checked(Path root, String relative)'),
        'input_file': method(stamps, 'private static void file(MessageDigest digest, Path path, Budget budget)'),
        'input_content': method(stamps, 'private static String content(InputStream input, Budget budget)'),
        'input_strings': method(stamps, 'private static void strings(MessageDigest digest, String role, List<String> values)'),
        'input_update': method(stamps, 'private static void update(MessageDigest digest, String value)'),
        'input_relative': method(stamps, 'private static String relative(Path root, Path entry)'),
        'input_hex': method(stamps, 'private static String hex(MessageDigest digest)'),
        'input_sha': method(stamps, 'private static MessageDigest sha256()'),
        'module_reserved': method(module, 'public static boolean reservedStatePath(String path)'),
        'module_state': method(module, 'public static boolean statePath(String relative)'),
        'module_analysis': method(module, 'private static boolean analysisStatePath(String nested)'),
        'store_state': method(store, 'static boolean statePath(String relative)'),
        'jdbc_state': method(jdbc, 'static boolean statePath(String relative)'),
    }
    # Protect the test-only constant mirror against unexpected behavior drift.
    must_contain = {
        'InputStamps.java': ['private static final String DOMAIN = "m3.maven.module-task.v3";',
                             'private static final int MAX_PATHS = 262_144;',
                             'private static final long MAX_CONTENT_BYTES = 16L * 1024 * 1024 * 1024;'],
        'ModuleStateDb.java': ['private static final String ANALYSIS_PARENT = ".m3/maven";',
                               'private static final String ANALYSIS_STORE = ANALYSIS_PARENT + "/mindexdb";',
                               'private static final String ANALYSIS_LOCK = ANALYSIS_STORE + ".lock";'],
        'M3DbModuleStore.java': ['static final String FILE = ".m3/module.m3db";',
                                 'static final String FILE_BACKEND = ".m3/module-state-v1.bin";',
                                 'static final String NATIVE_DIRECTORY = ".m3/maven-build-db";'],
        'M3ModuleDbRunLock.java': ['static final String FILE = ".m3/module-state.run.lock";'],
        'StateFiles.java': ['static final String IGNORE = ".m3/.gitignore";'],
        'M3ModuleJdbcStorage.java': ['static final String SQLITE_FILE = ".m3/module-state.sqlite";',
                                     'static final String H2_FILE = ".m3/module-state.mv.db";',
                                     'static final String HSQLDB_FILE = ".m3/module-state-hsqldb.properties";'],
    }
    for filename, expected in must_contain.items():
        for line in expected:
            if line not in sources[filename]:
                raise ValueError(f'REFUSED: source-owned constant changed in {filename}: {line}')
    return parts


MAIN = r'''
import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.*;
import java.util.*;
import java.util.stream.*;

public class OriginalM3DbProviderSourceProof {
    private static int checks;
    private static void check(boolean valid, String reason) {
        if (!valid) throw new AssertionError(reason);
        checks++;
    }
    private static void delete(Path root) throws IOException {
        try (var walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }
    private static void expectState(Path module, Path candidate, boolean expected, String why) {
        check(InputStamps.containsReservedState(module, candidate) == expected, why);
    }
    private static void expectDifferent(String first, String second, String why) {
        check(!first.equals(second), why);
    }
    private static void expectSame(String first, String second, String why) {
        check(first.equals(second), why);
    }
    private static final class M3ToolReuseInputs {
        private final String contractId;
        private final List<Path> additionalInputs;
        private final List<String> cleanOutputs;
        private final boolean relocatable;
        M3ToolReuseInputs(String id, List<Path> inputs) {
            contractId = id;
            additionalInputs = List.copyOf(inputs);
            cleanOutputs = List.of();
            relocatable = false;
        }
        String contractId() { return contractId; }
        List<Path> additionalInputs() { return additionalInputs; }
        List<String> cleanOutputs() { return cleanOutputs; }
        boolean relocatable() { return relocatable; }
    }
    private static final class M3ModuleJdbcStorage {
        static final String SQLITE_FILE = ".m3/module-state.sqlite";
        static final String H2_FILE = ".m3/module-state.mv.db";
        static final String HSQLDB_FILE = ".m3/module-state-hsqldb.properties";
        /*M3_JDBC_STATE*/
    }
    private static final class StateFiles { static final String IGNORE = ".m3/.gitignore"; }
    private static final class M3ModuleDbRunLock { static final String FILE = ".m3/module-state.run.lock"; }
    private static final class M3DbModuleStore {
        static final String FILE = ".m3/module.m3db";
        static final String FILE_BACKEND = ".m3/module-state-v1.bin";
        static final String NATIVE_DIRECTORY = ".m3/maven-build-db";
        static final String LOCK = M3ModuleDbRunLock.FILE;
        static final String MARKER = ".m3/module.m3db.state";
        /*M3_STORE_STATE*/
    }
    private static final class ModuleStateDb {
        private static final String ANALYSIS_PARENT = ".m3/maven";
        private static final String ANALYSIS_STORE = ANALYSIS_PARENT + "/mindexdb";
        private static final String ANALYSIS_LOCK = ANALYSIS_STORE + ".lock";
        /*M3_MODULE_STATE*/
        /*M3_MODULE_ANALYSIS*/
        /*M3_MODULE_RESERVED*/
    }
    private static final class InputStamps {
        private static final String DOMAIN = "m3.maven.module-task.v3";
        private static final int MAX_PATHS = 262_144;
        private static final long MAX_CONTENT_BYTES = 16L * 1024 * 1024 * 1024;
        private static final class Budget { private int paths; private long bytes; }
        /*M3_INPUT_RESERVED*/
        /*M3_INPUT_STATE*/
        /*M3_INPUT_PROVIDER*/
        /*M3_INPUT_PATHS*/
        /*M3_INPUT_CHECKED*/
        /*M3_INPUT_FILE*/
        /*M3_INPUT_CONTENT*/
        /*M3_INPUT_STRINGS*/
        /*M3_INPUT_UPDATE*/
        /*M3_INPUT_RELATIVE*/
        /*M3_INPUT_HEX*/
        /*M3_INPUT_SHA*/
    }
    public static void main(String[] args) throws Exception {
        Path base = Files.createTempDirectory("m3-original-owner-17-").toRealPath();
        try {
            Path module = Files.createDirectories(base.resolve("module"));
            Path external = Files.createDirectories(base.resolve("external/compiler"));
            Path file = Files.writeString(external.resolve("tool.txt"), "original");
            expectState(module, external, false, "ordinary external toolchain");
            M3ToolReuseInputs tool = new M3ToolReuseInputs("m3.original-proof.v1", List.of(external));
            String digest1 = InputStamps.providerIdentity(tool, module);
            var timestamp = Files.getLastModifiedTime(file);
            Files.writeString(file, "modified");  // same byte length
            Files.setLastModifiedTime(file, timestamp);
            String digest2 = InputStamps.providerIdentity(tool, module);
            expectDifferent(digest1, digest2, "same-size restored-mtime content edit");
            Files.writeString(file, "original");
            Files.setLastModifiedTime(file, timestamp);
            expectSame(digest1, InputStamps.providerIdentity(tool, module), "byte-for-byte restoration");
            Path added = Files.writeString(external.resolve("new-file.txt"), "extra");
            expectDifferent(digest1, InputStamps.providerIdentity(tool, module), "new file changes directory identity");
            Files.delete(added);
            expectSame(digest1, InputStamps.providerIdentity(tool, module), "deleted new file restores identity");
            Path stateParent = Files.createDirectories(base.resolve("outside/child/.m3"));
            Path db = Files.writeString(stateParent.resolve("module.m3db"), "state");
            expectState(module, db, true, "external direct module DB receipt");
            expectState(module, stateParent.getParent().getParent(), true, "external broad module DB receipt");
            Files.delete(db);
            Path user = Files.writeString(stateParent.resolve("user-config.json"), "ordinary");
            expectState(module, user, false, "external direct user config remains eligible");
            expectState(module, stateParent.getParent().getParent(), true, "external broad .m3 stays refused");
            M3ToolReuseInputs directUser = new M3ToolReuseInputs("m3.direct-user.v1", List.of(user));
            String user1 = InputStamps.providerIdentity(directUser, module);
            var userTime = Files.getLastModifiedTime(user);
            Files.writeString(user, "modified");
            Files.setLastModifiedTime(user, userTime);
            expectDifferent(user1, InputStamps.providerIdentity(directUser, module), "direct user config content edit");
            Files.writeString(user, "ordinary");
            Files.setLastModifiedTime(user, userTime);
            expectSame(user1, InputStamps.providerIdentity(directUser, module), "direct user config restored bytes");
            expectState(module, Files.writeString(stateParent.resolve("module-state.sqlite-wal"), "wal"), true, "SQLite WAL");
            expectState(module, Files.writeString(stateParent.resolve("module-state.mv.db"), "H2"), true, "H2 DB");
            expectState(module, Files.writeString(stateParent.resolve("module-state-hsqldb.properties"), "HSQL"), true, "HSQLDB DB");
            expectState(module, Files.writeString(stateParent.resolve("module-state.run.lock"), "run"), true, "M3 run lock");
            Path watcher = Files.createDirectories(base.resolve("watch/child/.M3-WATCH"));
            Path checkpoint = Files.writeString(watcher.resolve("state.bin"), "checkpoint");
            expectState(module, checkpoint, true, "casefold external watcher checkpoint");
            expectState(module, watcher.getParent().getParent(), true, "external watcher parent");
            Path analysis = Files.createDirectories(base.resolve("analysis/child/.m3/maven/mindexdb"));
            expectState(module, Files.writeString(analysis.resolve("root.miart"), "analysis"), true, "analysis-store receipt");
            Path sibling = Files.writeString(base.resolve("analysis/child/.m3/maven/notes.txt"), "notes");
            expectState(module, sibling, false, "direct ordinary user note beside analysis store");
            Path link = base.resolve("alias");
            try {
                Files.createSymbolicLink(link, external);
                expectState(module, link, false, "ordinary external symlink is not reserved state");
                try {
                    InputStamps.providerIdentity(
                            new M3ToolReuseInputs("m3.symlink-refusal.v1", List.of(link)), module);
                    throw new AssertionError("external symlink unexpectedly hashable");
                } catch (IOException expectedRejection) {
                    check(true, "external symlink cannot authorize provider reuse");
                }
            } catch (UnsupportedOperationException | java.nio.file.FileSystemException unsupported) {
                System.out.println("NOTE: symlink creation unsupported; remaining tests still completed");
            }
            check(!InputStamps.containsReservedState(module, file), "ordinary external direct file");
            System.out.println("PASS: " + checks + " exact-original-source Java17 provider boundary and SHA checks");
        } finally {
            delete(base);
        }
    }
}
'''

MAPPING = {
    'M3_JDBC_STATE': 'jdbc_state',
    'M3_STORE_STATE': 'store_state',
    'M3_MODULE_STATE': 'module_state',
    'M3_MODULE_ANALYSIS': 'module_analysis',
    'M3_MODULE_RESERVED': 'module_reserved',
    'M3_INPUT_RESERVED': 'input_reserved',
    'M3_INPUT_STATE': 'input_state',
    'M3_INPUT_PROVIDER': 'input_provider',
    'M3_INPUT_PATHS': 'input_paths',
    'M3_INPUT_CHECKED': 'input_checked',
    'M3_INPUT_FILE': 'input_file',
    'M3_INPUT_CONTENT': 'input_content',
    'M3_INPUT_STRINGS': 'input_strings',
    'M3_INPUT_UPDATE': 'input_update',
    'M3_INPUT_RELATIVE': 'input_relative',
    'M3_INPUT_HEX': 'input_hex',
    'M3_INPUT_SHA': 'input_sha',
}


def run(sources: dict[str, str]) -> str:
    parts = original_methods(sources)
    rendered = MAIN
    for marker, name in MAPPING.items():
        token = f'/*{marker}*/'
        if rendered.count(token) != 1:
            raise ValueError(f'REFUSED: bad template marker {token}')
        rendered = rendered.replace(token, parts[name])
    with tempfile.TemporaryDirectory(prefix='m3-original-provider-sha-') as directory:
        path = Path(directory)
        java = path / 'OriginalM3DbProviderSourceProof.java'
        java.write_text(rendered, encoding='utf-8')
        compile = subprocess.run([os.environ.get('M3_JAVAC_BIN', 'javac'), '--release', '17', '-proc:none', str(java)], capture_output=True, text=True)
        if compile.returncode:
            raise RuntimeError(f'Original method Java17 compile failed:\n{compile.stdout}\n{compile.stderr}')
        test = subprocess.run([os.environ.get('M3_JAVA_BIN', 'java'), '-cp', directory, 'OriginalM3DbProviderSourceProof'], capture_output=True, text=True)
        if test.returncode:
            raise RuntimeError(f'Original method behavioral check failed:\n{test.stdout}\n{test.stderr}')
        print(test.stdout.strip())
        print('PASS: original method bodies parsed from six hash-pinned source files, not a hand-copied implementation')
        return test.stdout.strip()


def self_test() -> None:
    # Exercise source lexer against comments and string literals containing
    # misleading braces; duplicate and incomplete declarations must refuse.
    source = 'static int sample() { String text = "}"; /* { */ if (text.length() == 1) { return 3; } return 4; }'
    extracted = method(source, 'static int sample()')
    if extracted != source:
        raise ValueError('method extraction lost the original source bytes')
    for invalid, reason in ((source + '\n' + source, 'duplicate'),
                            (source[:-1], 'unbalanced')):
        try:
            method(invalid, 'static int sample()')
        except ValueError:
            pass
        else:
            raise ValueError(f'{reason} method unexpectedly accepted')
    print('PASS: method extraction retains braces/quotes and refuses duplicate/incomplete sources')


def main() -> None:
    sources = read_sources(ROOT)
    run(sources)


if __name__ == '__main__':
    try:
        if len(sys.argv) == 2 and sys.argv[1] == '--self-test':
            self_test()
        elif len(sys.argv) == 1:
            main()
        else:
            raise ValueError('unexpected verification arguments')
    except (OSError, ValueError, RuntimeError) as failure:
        print(f'FAIL CLOSED: {failure}', file=sys.stderr)
        raise SystemExit(1) from failure
