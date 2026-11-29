#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 Contributors to the Synexia Project
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
root="$(cd "$(dirname "$0")/../../.." && pwd)"
source_path='api/maven-api-core/src/main/java/org/apache/maven/api/services/M3ExternalBuildWire.java'
base_commit='8a470a723af5d9d1b047173d5b9349b9f5e619da'
base_blob='aa97662f8cd6da6c929103f83f8644072d0ddf63'
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/classes"
git -C "$root" show "$base_commit:$source_path" > "$work/baseline-original.java"
observed="$(git hash-object "$work/baseline-original.java")"
if [[ "$observed" != "$base_blob" ]]; then
  echo "REFUSED_BASELINE_SOURCE_DRIFT got=$observed expected=$base_blob" >&2
  exit 1
fi
python3 - "$work/baseline-original.java" "$work/M3ExternalBuildWireBaseline.java" <<'PY'
from pathlib import Path
import sys
origin = Path(sys.argv[1]).read_text(encoding='utf-8')
assert origin.count('public final class M3ExternalBuildWire {') == 1
Path(sys.argv[2]).write_text(origin.replace('M3ExternalBuildWire', 'M3ExternalBuildWireBaseline'), encoding='utf-8')
PY
api="$root/api/maven-api-core/src/main/java/org/apache/maven/api"
verify="$root/tools/m3-ide-bridge/verification"
javac --release 17 -encoding UTF-8 -Xlint:all,-serial -Werror -d "$work/classes" \
  "$verify/stubs/org/apache/maven/api/Service.java" \
  "$verify/stubs/org/apache/maven/api/annotations/Experimental.java" \
  "$api/services/M3ExternalBuildService.java" \
  "$api/services/M3ExternalBuildWire.java" \
  "$work/M3ExternalBuildWireBaseline.java" \
  "$verify/src/OriginalWireParityMain.java"
java -Xmx128m -cp "$work/classes" OriginalWireParityMain
