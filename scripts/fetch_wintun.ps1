# Downloads the official Wintun 0.14.1 driver DLL for Vela Desktop (Windows TUN mode)
# and verifies its SHA-256 checksum before placing wintun.dll into desktop/src-tauri/binaries/.
[CmdletBinding()]
param(
    [ValidateSet("amd64", "arm64", "x86")]
    [string]$Arch = "amd64",
    [string]$OutputDir = ""
)

$ErrorActionPreference = "Stop"

$Version = "0.14.1"
$Url = "https://www.wintun.net/builds/wintun-$Version.zip"
$ExpectedSha256 = "07c256185d6ee3652e09fa55c0b673e2624b565e02c4b9091c79ca7d2f24ef51"

if ([string]::IsNullOrWhiteSpace($OutputDir)) {
    $RepoRoot = Split-Path -Parent $PSScriptRoot
    $OutputDir = Join-Path $RepoRoot "desktop\src-tauri\binaries"
}

New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null

$TmpDir = Join-Path ([System.IO.Path]::GetTempPath()) ("vela-wintun-" + [Guid]::NewGuid().ToString("N"))
$ZipPath = Join-Path $TmpDir "wintun.zip"
$ExtractDir = Join-Path $TmpDir "extracted"

try {
    New-Item -ItemType Directory -Force -Path $TmpDir | Out-Null
    Write-Host "Downloading Wintun $Version from $Url ..."
    Invoke-WebRequest -Uri $Url -OutFile $ZipPath -UseBasicParsing

    $ActualSha256 = (Get-FileHash -Path $ZipPath -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($ActualSha256 -ne $ExpectedSha256) {
        throw "SHA-256 mismatch for wintun-$Version.zip! Expected $ExpectedSha256, got $ActualSha256"
    }
    Write-Host "SHA-256 verified OK ($ActualSha256)"

    Expand-Archive -Path $ZipPath -DestinationPath $ExtractDir -Force
    $DllSource = Join-Path $ExtractDir "wintun\bin\$Arch\wintun.dll"
    if (-not (Test-Path $DllSource)) {
        throw "wintun.dll for architecture '$Arch' not found in archive"
    }

    $DllDest = Join-Path $OutputDir "wintun.dll"
    Copy-Item -Path $DllSource -Destination $DllDest -Force
    Write-Host "Installed $DllDest ($Arch)"
}
finally {
    if (Test-Path $TmpDir) {
        Remove-Item -Recurse -Force $TmpDir -ErrorAction SilentlyContinue
    }
}
