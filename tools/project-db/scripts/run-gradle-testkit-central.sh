#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail

if [[ "$#" -lt 3 ]]; then
  echo 'usage: run-gradle-testkit-central.sh <selector> <log-file> <gradle-command> [arguments...]' >&2
  exit 2
fi
selector=$1
log=$2
shift 2

artifact=org/junit/jupiter/junit-jupiter/5.11.4/junit-jupiter-5.11.4.pom
expected=a862df11ee539982efcb141d9c0ade7037bba0265d0b589d5fb84db0d212f1d9
scratch=$(mktemp -d "${RUNNER_TEMP:?}/m3-gradle-central.XXXXXXXX")
settings="$scratch/settings.xml"
init="$scratch/central.init.gradle"
trap 'rm -f -- "$settings" "$init"; rmdir -- "$scratch"' EXIT

export M3_GRADLE_QUALITY_BRIDGE_DIR
M3_GRADLE_QUALITY_BRIDGE_DIR=$(cd m3/quality-bridge && pwd -P)
cat > "$init" <<'GRADLE'
import org.gradle.api.artifacts.repositories.MavenArtifactRepository

def bridge = new File(System.getenv('M3_GRADLE_QUALITY_BRIDGE_DIR')).canonicalFile
def endpoint = URI.create(System.getenv('M3_GRADLE_CENTRAL_ENDPOINT'))
gradle.afterProject { project, state ->
    if (state.failure == null && project.projectDir.canonicalFile == bridge) {
        def central = project.repositories.withType(MavenArtifactRepository).findAll {
            it.url?.toString()?.replaceFirst('/+$', '') == 'https://repo.maven.apache.org/maven2'
        }
        if (central.size() != 1) {
            throw new GradleException('Expected one Maven Central repository in the pinned quality bridge')
        }
        central.first().setUrl(endpoint)
    }
}
GRADLE

is_junit_transport_429() {
  local endpoint=$1 report=$2 detail expected_detail
  [[ $(grep -c '^FAILURE:' "$report") == 1 ]] || return 1
  [[ $(grep -E '^> Task .* FAILED$' "$report") == '> Task :compileTestJava FAILED' ]] || return 1
  detail=$(awk '
    /^\* What went wrong:$/ { collecting = 1; next }
    collecting && /^\* / { exit }
    collecting { sub(/^[[:space:]]+/, ""); if (length($0)) print }
  ' "$report")
  expected_detail=$(cat <<DETAIL
Execution failed for task ':compileTestJava' (registered by plugin class 'org.gradle.api.plugins.JavaBasePlugin').
> Could not resolve all files for configuration ':testCompileClasspath'.
> Could not resolve org.junit.jupiter:junit-jupiter:5.11.4.
Required by:
root project 'm3-gradle-quality-bridge'
> Could not resolve org.junit.jupiter:junit-jupiter:5.11.4.
> Could not get resource '$endpoint/$artifact'.
> Could not GET '$endpoint/$artifact'.
> Received status code 429 from server: Too Many Requests
DETAIL
  )
  [[ "$detail" == "$expected_detail" ]]
}

gradle=$1
shift
status=0
for attempt in 1 2 3; do
  report="${log%.log}-central-$attempt.tsv"
  attempt_log="${log%.log}-attempt-$attempt.log"
  if bash "$selector" "$settings" "$report" '' "$artifact" "$expected"; then
    endpoint=$(awk -F '\t' '$1 == "selected" {print $2}' "$report")
    case "$endpoint" in
      https://repo1.maven.org/maven2|https://repo.maven.apache.org/maven2|https://maven-central.storage-download.googleapis.com/maven2) ;;
      *) echo 'Gradle Central selector returned an invalid endpoint' >&2; exit 1 ;;
    esac
    if ! awk -F '\t' -v endpoint="$endpoint" -v expected="$expected" '
      $1 == endpoint && $2 == "200" && $3 == expected { verified = 1 }
      END { exit !verified }
    ' "$report"; then
      echo 'Gradle Central selector did not verify the JUnit POM at the selected endpoint' >&2
      if [[ "$status" != 0 ]]; then exit "$status"; fi
      exit 1
    fi
  else
    exit "$?"
  fi

  if M3_GRADLE_CENTRAL_ENDPOINT="$endpoint" "$gradle" --init-script "$init" "$@" >"$attempt_log" 2>&1; then
    cat "$attempt_log"
    exit 0
  else
    status=$?
    cat "$attempt_log"
  fi
  if [[ "$attempt" == 3 ]] || ! is_junit_transport_429 "$endpoint" "$attempt_log"; then
    exit "$status"
  fi
  echo '::warning:: Maven Central rate-limited the JUnit POM; checking the verified endpoint again' >&2
  sleep "$((attempt * 20))"
done
