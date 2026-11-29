<!--
SPDX-FileCopyrightText: 2026 Contributors to the Synexia Project
SPDX-License-Identifier: Apache-2.0
-->
# M3 IDE wire exact-source contract gate

The script `verify-ide-wire.sh` compiles the **actual checked-out**
`M3ExternalBuildWire`, `M3ExternalBuildService`, and native
`DefaultM3ExternalBuildService` production classes at Java 17 language level.
It also compiles and invokes the repository's real `M3ExternalBuildWireTest`
JUnit test methods, backed by the narrowly scoped local assertion interfaces
under `stubs/`; the JUnit library is **not replaced in the Maven reactor**.
This is a compile/protocol gate, not an Eclipse PDE test, a plugin injection
test, a verified Maven reactor, or an alternative source decoder.

Run from repository root with JDK 17 or newer:

```sh
bash tools/m3-ide-bridge/verification/verify-ide-wire.sh
```

The gate validates maximum row admission, malformed UTF-8, header and row
framing, duplicate/unsorted sources, canonical Unicode round trips, output
byte-bound refusal, fixed-seed randomized packets, and conservative Maven
assessment after an incomplete baseline. The heap is capped at 128 MiB.
The native Maven implementation remains the only classifier. Packet sources
stay unmodified, and stubs are not loaded into any Maven installation.

A focused GitHub Actions matrix runs on Ubuntu and Windows using JDK 17 and
21. This does **not** supersede real JUnit5, Maven CLI, Tycho/PDE, Spotless,
OpenRewrite recipe/fixed-point proof or the comprehensive history audit.
Those checks are independent prerequisites to promoting the bridge for general
build reuse. A valid IDE packet is an advisory hint, never cache permission.
