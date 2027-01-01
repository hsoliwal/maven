#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail

if [[ "$#" != 2 && "$#" != 5 && "$#" != 6 ]]; then
  echo 'usage: select-maven-central.sh <settings.xml> <selection.tsv> [<standalone-settings.xml> <artifact> <sha256> [<after-endpoint>]]' >&2
  exit 2
fi
settings="$1"
report="$2"
standalone_settings="${3:-}"
artifact="${4:-org/apache/maven/plugins/maven-plugin-plugin/3.15.2/maven-plugin-plugin-3.15.2.pom}"
expected="${5:-d63424fa6544a00d81e901fdad39344d9a73b9b88ca7118776336ad8634da314}"
after="${6:-}"
probe="$(mktemp)"
trap 'rm -f "$probe"' EXIT
selected=
printf 'endpoint\thttp_status\tobserved_sha256\n' > "$report"
for endpoint in https://repo1.maven.org/maven2 https://repo.maven.apache.org/maven2 \
    https://maven-central.storage-download.googleapis.com/maven2; do
  if [[ -n "$after" ]]; then
    if [[ "$endpoint" == "$after" ]]; then
      after=
    fi
    continue
  fi
  status="$(curl --disable --silent --connect-timeout 5 --max-time 10 --proto '=https' \
    --max-filesize 131072 --output "$probe" --write-out '%{http_code}' "$endpoint/$artifact")" || status=000
  if [[ "$status" != 200 ]]; then
    printf '%s\t%s\t-\n' "$endpoint" "$status" >> "$report"
    continue
  fi
  observed="$(sha256sum "$probe")"
  observed="${observed%% *}"
  printf '%s\t%s\t%s\n' "$endpoint" "$status" "$observed" >> "$report"
  if [[ "$observed" != "$expected" ]]; then
    echo "Maven Central returned changed pinned bytes for $artifact at $endpoint" >&2
    exit 1
  fi
  selected="$endpoint"
  break
done
if [[ "$#" == 6 && -z "$selected" ]]; then
  echo "No remaining Maven Central endpoint served the pinned bytes for $artifact" >&2
  exit 69
fi
selected="${selected:-https://repo.maven.apache.org/maven2}"
printf 'selected\t%s\n' "$selected" | tee -a "$report"
cat > "$settings" <<SETTINGS
<settings xmlns="http://maven.apache.org/SETTINGS/1.0.0">
  <mirrors>
    <mirror>
      <id>central-official-https</id>
      <mirrorOf>central</mirrorOf>
      <url>$selected</url>
    </mirror>
  </mirrors>
</settings>
SETTINGS

if [[ -n "$standalone_settings" ]]; then
  cat > "$standalone_settings" <<SETTINGS
<settings xmlns="http://maven.apache.org/SETTINGS/2.0.0">
  <repositories>
    <repository>
      <id>central</id>
      <url>$selected</url>
      <releases><checksumPolicy>fail</checksumPolicy></releases>
      <snapshots><enabled>false</enabled></snapshots>
    </repository>
  </repositories>
</settings>
SETTINGS
fi
