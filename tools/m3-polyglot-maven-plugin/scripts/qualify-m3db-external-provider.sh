#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
# Execute original Maven M3DB source-built contracts on an authorized JDK17/21 host.
# Never replace the real Maven, plugins, tests or inputs with a fake fixture.
set -euo pipefail
script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
repo_root="$(cd "$script_dir/../../.." && pwd -P)"
module="$repo_root/tools/m3-polyglot-maven-plugin"
test -f "$module/pom.xml" || { echo 'REFUSED: original Maven module missing' >&2; exit 2; }
command -v javac >/dev/null || { echo 'REFUSED: javac unavailable' >&2; exit 2; }
command -v java >/dev/null || { echo 'REFUSED: java unavailable' >&2; exit 2; }
command -v python3 >/dev/null || { echo 'REFUSED: python3 unavailable' >&2; exit 2; }
if [[ -n "${M3_MAVEN_BIN:-}" ]]; then
  maven="$M3_MAVEN_BIN"
elif command -v mvn >/dev/null; then
  maven="$(command -v mvn)"
elif [[ -f "$repo_root/mvnw" ]]; then
  maven="$repo_root/mvnw"
else
  echo 'REFUSED: no original Maven executable or wrapper found' >&2
  exit 2
fi

# Six exact canonical LF full-file source seals. Do not claim that an old fixture result
# qualifies a changed current product implementation; refuse and requalify.
python3 - "$module" <<'PY'
from pathlib import Path
import hashlib
import sys
root=Path(sys.argv[1])/'src/main/java/io/synexia/maven/polyglot'
expected={
 'InputStamps.java':'8e4b7e4cd72a1b523a501a2b8a28dd1ef51030300bdf2afb2994ce76615f9e5d',
 'ModuleStateDb.java':'d5df5ed73e15d6430bf0a7af631fe694761223b99f3696900f9e34e5808fac8d',
 'M3DbModuleStore.java':'6a0689922ce8a6037b4ef44cf2948dd32f1711ccad163f6a27c197a6768d8700',
 'M3ModuleJdbcStorage.java':'f3578d9939db344959054ee42c7599dc9084dc1f87b2a46975cc5230722f8dc9',
 'M3ModuleDbRunLock.java':'44a0f4ccff1547acfc0019a27bcd57337e4c218b9c0760457262108dc64b794d',
 'StateFiles.java':'5c1e8d3596c465388e73c4eb32c7747eea2f7839b8bf4d0012b3f3a02222b0ba',
}
for name, source in expected.items():
    path=root/name
    raw=path.read_bytes()
    if raw.startswith(b'\xef\xbb\xbf'):
        raise SystemExit(f'REFUSED: unexpected source BOM for {name}')
    canonical=raw.replace(b'\r\n',b'\n')
    if b'\r' in canonical:
        raise SystemExit(f'REFUSED: noncanonical source carriage return for {name}')
    actual=hashlib.sha256(canonical).hexdigest()
    if actual!=source:
        raise SystemExit(f'REFUSED: source digest drift for {name}: {actual} != {source}')
print('PASS: exact six-file source SHA256 custody before original Maven execution')
PY

output="${M3_PROOF_OUT:-$(mktemp -d)}"
mkdir -p "$output"
output="$(cd "$output" && pwd -P)"
case "$output/" in
  "$repo_root/"*) echo 'REFUSED: proof output must stay outside the checkout' >&2; exit 2 ;;
esac
log="$output/m3db-original-maven-verify.log"
printf 'UTC start: %s\nSource: %s\nMaven: %s\n' "$(date -u +%FT%TZ)" "$repo_root" "$maven" > "$output/proof-metadata.txt"
{ java -version; javac -version; "$maven" -version; } >> "$output/proof-metadata.txt" 2>&1
if command -v git >/dev/null; then
  git -C "$repo_root" rev-parse HEAD >> "$output/proof-metadata.txt" || true
fi
# Run the original plugin and all real Maven contract tests; never opt out.
"$maven" --batch-mode --no-transfer-progress -f "$module/pom.xml" verify 2>&1 | tee "$log"
for label in \
  'build-cache/module-state integration checks' \
  'M3DB module-store contract assertions' \
  'packed SHA-256 lane assertions'; do
  if ! grep -Eq "PASS: [1-9][0-9]* $label" "$log"; then
    echo "REFUSED: missing original non-skipped contract result: $label" >&2
    exit 3
  fi
done
printf 'UTC completed: %s\n' "$(date -u +%FT%TZ)" >> "$output/proof-metadata.txt"
printf 'PASS: original Maven plugin and three mandatory M3DB receipts qualified\nEvidence: %s\n' "$output"
