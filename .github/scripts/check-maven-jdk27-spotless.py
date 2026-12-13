#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Contributors to the Synexia Project
# SPDX-License-Identifier: Apache-2.0
"""Run the existing Maven reactor's Spotless executions on a supported JDK."""

from __future__ import annotations

from collections import defaultdict
from pathlib import Path
import os
import re
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
import xml.etree.ElementTree as ET

NAMESPACE = {"m": "http://maven.apache.org/POM/4.0.0"}
SPOTLESS = "com.diffplug.spotless:spotless-maven-plugin"


def maven(*args: str, capture: bool = False) -> subprocess.CompletedProcess[str]:
    if sys.platform == "win32":
        maven_home = os.environ.get("MAVEN_HOME")
        # A bare bash lookup can select the WSL launcher on a Windows runner.
        if maven_home:
            windows_launcher = str(Path(maven_home) / "bin" / "mvn.cmd")
        else:
            windows_launcher = shutil.which("mvn.cmd")
        if not windows_launcher:
            raise SystemExit("Set MAVEN_HOME to the unpacked Maven distribution or put mvn.cmd on PATH")
        launcher = [windows_launcher]
    else:
        launcher = ["bash", "-c", 'exec mvn "$@"', "mvn"]
    return subprocess.run(
        [*launcher, "-B", "-ntp", "--color", "never", *args],
        check=True,
        text=True,
        stdout=subprocess.PIPE if capture else None,
    )


def formatting_groups(model: Path) -> dict[tuple[str, str], list[str]]:
    groups = defaultdict(list)
    document = ET.parse(model)
    for project in document.findall("m:project", NAMESPACE):
        group = project.findtext("m:groupId", namespaces=NAMESPACE)
        artifact = project.findtext("m:artifactId", namespaces=NAMESPACE)
        owner = f"{group}:{artifact}"
        for plugin in project.findall("m:build/m:plugins/m:plugin", NAMESPACE):
            group = plugin.findtext("m:groupId", namespaces=NAMESPACE)
            artifact = plugin.findtext("m:artifactId", namespaces=NAMESPACE)
            name = f"{group}:{artifact}"
            if name != SPOTLESS:
                continue
            version = plugin.findtext("m:version", namespaces=NAMESPACE)
            if not version:
                raise ValueError(f"Spotless has no resolved version for {owner}")
            for execution in plugin.findall("m:executions/m:execution", NAMESPACE):
                goals = {goal.text for goal in execution.findall("m:goals/m:goal", NAMESPACE)}
                if goals & {"apply", "check"}:
                    execution_id = execution.findtext("m:id", default="default", namespaces=NAMESPACE)
                    groups[version, execution_id].append(owner)
    return groups


def main(profiles: str) -> None:
    version = maven("--version", capture=True).stdout
    print(version, end="", flush=True)
    if not re.search(r"^Java version: 21(?:[.,\s]|$)", version, re.MULTILINE):
        raise ValueError("Expected Maven to use Java 21 for the original formatter")

    checks = ("-Dspotless.action=check", "-Dspotless.skip=false", "-Dspotless.check.skip=false")
    optional_profiles = ",".join(f"?{profile}" for profile in profiles.split(","))
    with TemporaryDirectory(prefix="maven-jdk27-format-") as directory:
        model = Path(directory) / "effective-pom.xml"
        maven(f"-P{profiles}", *checks, "help:effective-pom", f"-Doutput={model}")
        groups = formatting_groups(model)
    owners = {owner for scoped in groups.values() for owner in scoped}
    if "org.apache.maven:maven" not in owners or (
        "plugins" in profiles.split(",") and "org.apache.maven.plugins:maven-clean-plugin" not in owners
    ):
        raise ValueError("Effective POM did not contain the expected Spotless executions")

    for (version, execution), scoped in sorted(groups.items()):
        print(f"Spotless {version} ({execution}) checking {len(scoped)} Maven projects", flush=True)
        # In Maven 4, -N keeps an aggregator selector from re-adding unselected children.
        # Root-only profiles were validated in the full model above, and can be absent in a selected project.
        maven(f"-P{optional_profiles}", *checks, "-N", "-pl", ",".join(scoped), f"{SPOTLESS}:{version}:check@{execution}")
    print(f"Original Spotless formatting verified on Java 21 for {len(owners)} Maven projects", flush=True)


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("Supply the Maven profile list used by this Java 27 build")
    try:
        main(sys.argv[1])
    except subprocess.CalledProcessError as error:
        if error.stdout:
            print(error.stdout, end="", file=sys.stderr)
        raise SystemExit(error.returncode) from error
