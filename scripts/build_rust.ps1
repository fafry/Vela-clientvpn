param(
    [switch]$Arm64Only,
    [switch]$AllAbis,
    [string[]]$Abis = @("arm64-v8a", "armeabi-v7a")
)

$ErrorActionPreference = "Stop"

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$rustDir = Join-Path $repoRoot "rust-core"
$jniLibsDir = Join-Path $repoRoot "app\src\main\jniLibs"

# Ensure Cargo bin is on PATH
$cargoBin = if ($env:CARGO_HOME) { Join-Path $env:CARGO_HOME "bin" } else { Join-Path $env:USERPROFILE ".cargo\bin" }
if (Test-Path $cargoBin) {
    $env:PATH = "$cargoBin;$env:PATH"
}

Write-Host "[build_rust] Checking prerequisites..." -ForegroundColor Cyan

# 1. cargo
$cargoCmd = Get-Command cargo -ErrorAction SilentlyContinue
if (-not $cargoCmd) {
    throw "cargo not found in PATH. Install Rust via rustup first."
}
Write-Host "  cargo: $((& cargo --version))"

# 2. cargo-ndk
$ndkPlugin = & cargo ndk --version 2>$null
if ($LASTEXITCODE -ne 0) {
    throw "cargo-ndk is not installed. Run: cargo install cargo-ndk"
}
Write-Host "  cargo-ndk: $ndkPlugin"

# 3. Rust targets
if ($AllAbis) {
    $Abis = @("arm64-v8a", "armeabi-v7a")
} elseif ($Arm64Only) {
    $Abis = @("arm64-v8a")
}

$installedTargets = (& rustup target list --installed)
$abiToTarget = @{
    "arm64-v8a"   = "aarch64-linux-android"
    "armeabi-v7a" = "armv7-linux-androideabi"
    "x86_64"      = "x86_64-linux-android"
    "x86"         = "i686-linux-android"
}

foreach ($abi in $Abis) {
    $target = $abiToTarget[$abi]
    if (-not $target) {
        throw "Unsupported ABI '$abi'."
    }
    if ($installedTargets -notcontains $target) {
        throw "Rust target '$target' is not installed. Run: rustup target add $target"
    }
    Write-Host "  target OK: $abi -> $target"
}

# 4. ANDROID_NDK_HOME discovery
if (-not $env:ANDROID_NDK_HOME -or -not (Test-Path $env:ANDROID_NDK_HOME)) {
    $sdkNdkRoot = Join-Path $env:LOCALAPPDATA "Android\Sdk\ndk"
    if (Test-Path $sdkNdkRoot) {
        $latestNdk = Get-ChildItem -Path $sdkNdkRoot -Directory | Sort-Object Name -Descending | Select-Object -First 1
        if ($latestNdk) {
            $env:ANDROID_NDK_HOME = $latestNdk.FullName
        }
    }
}
if (-not $env:ANDROID_NDK_HOME -or -not (Test-Path $env:ANDROID_NDK_HOME)) {
    throw "ANDROID_NDK_HOME not found. Install Android NDK in %LOCALAPPDATA%\Android\Sdk\ndk\."
}
Write-Host "  ANDROID_NDK_HOME: $env:ANDROID_NDK_HOME"

if (-not (Test-Path $jniLibsDir)) {
    New-Item -ItemType Directory -Path $jniLibsDir -Force | Out-Null
}

Push-Location $rustDir
try {
    $ndkArgs = @()
    foreach ($abi in $Abis) {
        $ndkArgs += "-t"
        $ndkArgs += $abi
    }
    Write-Host "[build_rust] Building release libhapp_core.so for: $($Abis -join ', ')..." -ForegroundColor Cyan
    & cargo ndk @ndkArgs -P 26 -o $jniLibsDir build --release
    if ($LASTEXITCODE -ne 0) {
        throw "cargo ndk build failed with exit code $LASTEXITCODE"
    }
} finally {
    Pop-Location
}

Write-Host "[build_rust] Built shared libraries:" -ForegroundColor Green
foreach ($abi in $Abis) {
    $soPath = Join-Path $jniLibsDir "$abi\libhapp_core.so"
    if (Test-Path $soPath) {
        $len = (Get-Item $soPath).Length
        $kb = [math]::Round($len / 1KB, 1)
        $mb = [math]::Round($len / 1MB, 2)
        Write-Host "  $soPath -> $len bytes ($kb KB / $mb MB)"
    } else {
        throw "Expected output not found: $soPath"
    }
}
