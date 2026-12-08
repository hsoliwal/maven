# SPDX-FileCopyrightText: 2026 Contributors to the Synexia Project
# SPDX-License-Identifier: Apache-2.0
# Host-ABI qualification only. Does not substitute for the source-built LLVM fork proof.
[CmdletBinding()]
param()

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
if (-not $IsWindows) {
    throw 'The MSVC STL compatibility proof requires a Windows runner.'
}

$expectedVersion = '22.1.8'
$expectedArchiveSha256 = 'd96c2cc1736f4eb7fa43cb9bbdf56d93551a9ae0a9aadb9c99c3c3b2b712a234'
$archiveName = "clang+llvm-$expectedVersion-x86_64-pc-windows-msvc.tar.xz"
$archiveUrl = "https://github.com/llvm/llvm-project/releases/download/llvmorg-$expectedVersion/$archiveName"
$distributionRootName = "clang+llvm-$expectedVersion-x86_64-pc-windows-msvc"

# The compact LLVM-*.exe installer used by Chocolatey does not contain the
# complete native tool set required by Maven (notably llc, opt, llvm-as and
# llvm-link). Use the official full upstream distribution archive instead.
# Its immutable release digest is checked before extraction; do not accept the
# runner's preinstalled LLVM or disable the compiler/MSVC STL ABI guard.
if ([string]::IsNullOrWhiteSpace($env:RUNNER_TEMP)) {
    throw 'RUNNER_TEMP is required for the pinned LLVM distribution proof.'
}
$proofDir = Join-Path $env:RUNNER_TEMP 'm3-llvm-windows-stl-proof'
[void](New-Item -ItemType Directory -Force -Path $proofDir)
$installRoot = Join-Path $env:RUNNER_TEMP 'm3-llvm-22.1.8-full-distribution'
if (Test-Path -LiteralPath $installRoot) {
    throw "Pinned LLVM extraction root must be fresh: $installRoot"
}
[void](New-Item -ItemType Directory -Path $installRoot)
$archivePath = Join-Path $installRoot $archiveName
$extractRoot = Join-Path $installRoot 'extracted'
[void](New-Item -ItemType Directory -Path $extractRoot)

Write-Output "Downloading official LLVM $expectedVersion full Windows distribution."
Invoke-WebRequest -Uri $archiveUrl -OutFile $archivePath
$actualArchiveSha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $archivePath).Hash.ToLowerInvariant()
if ($actualArchiveSha256 -ne $expectedArchiveSha256) {
    throw "Pinned LLVM distribution archive SHA-256 mismatch: $actualArchiveSha256"
}

$tar = (Get-Command tar.exe -ErrorAction Stop).Source
& $tar -xJf $archivePath -C $extractRoot
if ($LASTEXITCODE -ne 0) {
    throw "Pinned LLVM distribution extraction failed: $LASTEXITCODE"
}
$llvmHome = Join-Path $extractRoot $distributionRootName
$llvmBin = Join-Path $llvmHome 'bin'
if (-not (Test-Path -LiteralPath $llvmBin -PathType Container)) {
    throw "Official LLVM distribution did not produce its expected bin directory: $llvmBin"
}

$tools = @('clang', 'clang++', 'llc', 'opt', 'llvm-as', 'llvm-link')
$receipt = @("host_toolchain`tLLVM $expectedVersion", "upstream_archive_sha256`t$expectedArchiveSha256")
foreach ($tool in $tools) {
    $file = Join-Path $llvmBin "$tool.exe"
    if (-not (Test-Path -LiteralPath $file -PathType Leaf)) {
        throw "Required LLVM tool is absent from the pinned full distribution: $file"
    }
    $digest = (Get-FileHash -Algorithm SHA256 -LiteralPath $file).Hash.ToLowerInvariant()
    $receipt += "$tool`t$digest`t$file"
}
# Verify both independently selected native drivers, not just the C++ frontend.
# A mixed/stale bin directory must be rejected before Maven invokes TaskRunner.
foreach ($compiler in @('clang', 'clang++')) {
    $compilerPath = Join-Path $llvmBin "$compiler.exe"
    $banner = & $compilerPath --version
    if ($LASTEXITCODE -ne 0 -or ($banner | Select-Object -First 1) -notmatch 'clang version 22[.]1[.]8') {
        throw "Installed $compiler does not match the pinned host release: $banner"
    }
    Write-Output "$compiler ($($banner | Select-Object -First 1))"
}
$clangxx = Join-Path $llvmBin 'clang++.exe'

$source = Join-Path $proofDir 'stl-compat.cpp'
$output = Join-Path $proofDir 'stl-compat.exe'
$cpp20 = @'
#include <iostream>
consteval int answer() { return 42; }
int main() { std::cout << answer() << '\n'; return 0; }
'@
[System.IO.File]::WriteAllText($source, $cpp20, [System.Text.UTF8Encoding]::new($false))
& $clangxx '-std=c++20' '-Wall' '-Wextra' '-Werror' $source '-o' $output
if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $output -PathType Leaf)) {
    throw 'LLVM/Windows MSVC STL C++20 compile/link proof failed.'
}
$actual = & $output
if ($LASTEXITCODE -ne 0 -or [System.String]::Join('', $actual).Trim() -ne '42') {
    throw "LLVM/Windows C++20 executable gave the wrong result: $actual"
}
$receipt += 'windows_msvc_stl_cpp20_compile_link_run' + "`tPASS"
[System.IO.File]::WriteAllLines((Join-Path $proofDir 'host-binary-receipt.tsv'), $receipt,
        [System.Text.UTF8Encoding]::new($false))

# Share the exact selected full-distribution home with the original Maven
# TaskRunner and with the always-run post-native receipt verifier.
Add-Content -LiteralPath $env:GITHUB_PATH -Value $llvmBin -Encoding utf8
Add-Content -LiteralPath $env:GITHUB_ENV -Value "M3_LLVM_WINDOWS_HOME=$llvmHome" -Encoding utf8
Add-Content -LiteralPath $env:GITHUB_ENV -Value "M3_POLYGLOT_LLVM_TEST_HOME=$llvmHome" -Encoding utf8
Write-Output 'PASS: pinned LLVM 22.1.8 full distribution compiles, links and runs C++20 against the real MSVC STL'
