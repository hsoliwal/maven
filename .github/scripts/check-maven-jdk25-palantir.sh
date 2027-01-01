#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail

export MAVEN_ARGS="${MAVEN_ARGS:-} -Dversion.palantirJavaFormat=2.71.0"
bash .github/scripts/require-maven-jdk25-palantir-args.sh

# Clean's JDK 25 profile supplies the formatter version to its inherited Spotless configuration.
goal=(-f plugins/maven-clean-plugin/pom.xml com.diffplug.spotless:spotless-maven-plugin:check)
if [[ "${RUNNER_OS:-$(uname -s)}" != Linux ]]; then
  exec mvn --batch-mode --no-transfer-progress "${goal[@]}"
fi

# The core extension must resolve before Spotless starts. Probe its pinned POM.
version=0.13.0
if [[ "${MIMIR_VERSION:-}" != "$version" ]]; then
  echo 'The Java 25 formatter must pin the Maven CI Mimir version' >&2
  exit 1
fi
artifact="eu/maveniverse/maven/mimir/extension3/$version/extension3-$version.pom"
expected=6065f04cbb5bf9fd08f9988563d1366ba96df0306576697ee3bd8ab18c644da3
scratch=$(mktemp -d "${RUNNER_TEMP:?}/m3-jdk25-palantir.XXXXXXXX")
settings="$scratch/settings.xml"
report="$scratch/selection.tsv"
log="$scratch/maven.log"
trap 'rm -f -- "$settings" "$report" "$log"; rmdir -- "$scratch"' EXIT

endpoint=
maven_code=0
while :; do
  if bash tools/m3-polyglot-maven-plugin/scripts/select-maven-central.sh \
      "$settings" "$report" '' "$artifact" "$expected" "$endpoint"; then
    endpoint=$(awk -F '\t' '$1 == "selected" { print $2 }' "$report")
  else
    selector_code=$?
    if [[ "$selector_code" == 69 && "$maven_code" != 0 ]]; then
      exit "$maven_code"
    fi
    exit "$selector_code"
  fi

  # Force past a previous resolution failure only when changing endpoints.
  updates=()
  if [[ "$maven_code" != 0 ]]; then
    updates=(-U)
  fi
  if mvn --batch-mode --no-transfer-progress --strict-checksums "${updates[@]}" \
      --settings "$settings" "${goal[@]}" >"$log" 2>&1; then
    cat "$log"
    exit 0
  else
    maven_code=$?
    cat "$log"
  fi
  # An available probe does not imply every plugin dependency is available.
  if ! grep -F -- "$endpoint" "$log" | grep -E '\[ERROR\].*(could not be resolved|Could not transfer artifact).*(HTTP Status: 429|status code 429|Too Many Requests)' >/dev/null; then
    exit "$maven_code"
  fi
  echo '::warning:: Maven Central limited dependency resolution; checking the next verified endpoint' >&2
done
