#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 Contributors to the Synexia Project
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
root="$(cd "$(dirname "$0")/../../.." && pwd)"
# Proofs are built in a temporary directory; the tracked source tree stays untouched.
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/classes"
base="$root/api/maven-api-core/src/main/java/org/apache/maven/api"
impl="$root/impl/maven-impl/src/main/java/org/apache/maven/impl"
unit="$root/api/maven-api-core/src/test/java/org/apache/maven/api/services"
javac --release 17 -encoding UTF-8 -Xlint:all,-serial -Werror \
  -d "$work/classes" \
  "$root/tools/m3-ide-bridge/verification/stubs/org/apache/maven/api/Service.java" \
  "$root/tools/m3-ide-bridge/verification/stubs/org/apache/maven/api/annotations/Experimental.java" \
  "$root/tools/m3-ide-bridge/verification/stubs/org/apache/maven/api/di/Named.java" \
  "$root/tools/m3-ide-bridge/verification/stubs/org/apache/maven/api/di/Singleton.java" \
  "$root/tools/m3-ide-bridge/verification/stubs/org/junit/jupiter/api/Test.java" \
  "$root/tools/m3-ide-bridge/verification/stubs/org/junit/jupiter/api/function/Executable.java" \
  "$root/tools/m3-ide-bridge/verification/stubs/org/junit/jupiter/api/Assertions.java" \
  "$base/services/M3ExternalBuildService.java" \
  "$base/services/M3ExternalBuildWire.java" \
  "$impl/DefaultM3ExternalBuildService.java" \
  "$unit/M3ExternalBuildWireTest.java" \
  "$root/tools/m3-ide-bridge/verification/src/IdeWireContractMain.java"
java -Xmx128m -cp "$work/classes" IdeWireContractMain
