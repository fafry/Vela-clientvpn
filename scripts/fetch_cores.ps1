param(
    [string]$ProjectRoot = (Resolve-Path "$PSScriptRoot\..").Path,
    [string]$V2rayNgVersion = "2.3.15",
    [string]$AndroidLibXrayLiteVersion = "v26.12.2",
    [string]$LibboxVersion = "2.1.6"
)

$ErrorActionPreference = "Stop"

$LibsDir = Join-Path $ProjectRoot "app\libs"
$JniDir = Join-Path $ProjectRoot "app\src\main\jniLibs"
$AssetsDir = Join-Path $ProjectRoot "app\src\main\assets"

New-Item -ItemType Directory -Force -Path $LibsDir, $JniDir, $AssetsDir | Out-Null

Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
function Strip-GoClasses([string]$AarPath) {
    $tmpAar = "$AarPath.tmp"
    $inAar = [System.IO.Compression.ZipFile]::OpenRead($AarPath)
    $outFs = [System.IO.File]::Create($tmpAar)
    $outAar = New-Object System.IO.Compression.ZipArchive($outFs, [System.IO.Compression.ZipArchiveMode]::Create, $false)
    try {
        foreach ($entry in $inAar.Entries) {
            if ($entry.FullName -eq "classes.jar") {
                $msIn = New-Object System.IO.MemoryStream
                $origStream = $entry.Open()
                try { $origStream.CopyTo($msIn) } finally { $origStream.Dispose() }
                $msIn.Position = 0
                $msOut = New-Object System.IO.MemoryStream
                $jarIn = New-Object System.IO.Compression.ZipArchive($msIn, [System.IO.Compression.ZipArchiveMode]::Read)
                $jarOut = New-Object System.IO.Compression.ZipArchive($msOut, [System.IO.Compression.ZipArchiveMode]::Create, $true)
                try {
                    foreach ($je in $jarIn.Entries) {
                        if ($je.FullName.StartsWith("go/")) { continue }
                        $ne = $jarOut.CreateEntry($je.FullName)
                        $sIn = $je.Open(); $sOut = $ne.Open()
                        try { $sIn.CopyTo($sOut) } finally { $sIn.Dispose(); $sOut.Dispose() }
                    }
                } finally {
                    $jarIn.Dispose(); $jarOut.Dispose()
                }
                $newEntry = $outAar.CreateEntry("classes.jar")
                $ns = $newEntry.Open()
                try { $bytes = $msOut.ToArray(); $ns.Write($bytes, 0, $bytes.Length) } finally { $ns.Dispose() }
                $msIn.Dispose(); $msOut.Dispose()
            } else {
                $ne = $outAar.CreateEntry($entry.FullName)
                $sIn = $entry.Open(); $sOut = $ne.Open()
                try { $sIn.CopyTo($sOut) } finally { $sIn.Dispose(); $sOut.Dispose() }
            }
        }
    } finally {
        $inAar.Dispose(); $outAar.Dispose(); $outFs.Dispose()
    }
    Move-Item -Path $tmpAar -Destination $AarPath -Force
}

Write-Host "1/4 Downloading libbox.aar ($LibboxVersion) and stripping duplicate go/* runtime classes..."
$LibboxUrl = "https://repo1.maven.org/maven2/net/clever-vpn/libbox-android/$LibboxVersion/libbox-android-$LibboxVersion.aar"
$LibboxPath = Join-Path $LibsDir "libbox.aar"
Invoke-WebRequest -Uri $LibboxUrl -OutFile $LibboxPath
Strip-GoClasses $LibboxPath

Write-Host "2/4 Downloading libv2ray.aar ($AndroidLibXrayLiteVersion) and stripping duplicate go/* runtime classes..."
$Libv2rayUrl = "https://github.com/2dust/AndroidLibXrayLite/releases/download/$AndroidLibXrayLiteVersion/libv2ray.aar"
$Libv2rayPath = Join-Path $LibsDir "libv2ray.aar"
Invoke-WebRequest -Uri $Libv2rayUrl -OutFile $Libv2rayPath
Strip-GoClasses $Libv2rayPath

Write-Host "3/4 Extracting libhev-socks5-tunnel.so (arm64-v8a, armeabi-v7a) from v2rayNG $V2rayNgVersion..."
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
foreach ($abi in @("arm64-v8a", "armeabi-v7a")) {
    $apkUrl = "https://github.com/2dust/v2rayNG/releases/download/$V2rayNgVersion/v2rayNG_${V2rayNgVersion}_$abi.apk"
    $tmpApk = Join-Path $env:TEMP "v2rayNG_$abi.apk"
    Invoke-WebRequest -Uri $apkUrl -OutFile $tmpApk
    $zip = [System.IO.Compression.ZipFile]::OpenRead($tmpApk)
    try {
        $entry = $zip.GetEntry("lib/$abi/libhev-socks5-tunnel.so")
        if ($null -eq $entry) {
            throw "lib/$abi/libhev-socks5-tunnel.so not found in $apkUrl"
        }
        $outDir = Join-Path $JniDir $abi
        New-Item -ItemType Directory -Force -Path $outDir | Out-Null
        $outSo = Join-Path $outDir "libhev-socks5-tunnel.so"
        $stream = $entry.Open()
        $fileStream = [System.IO.File]::Create($outSo)
        try { $stream.CopyTo($fileStream) } finally { $fileStream.Dispose(); $stream.Dispose() }
        Write-Host "   -> $outSo"
    } finally {
        $zip.Dispose()
        Remove-Item $tmpApk -Force -ErrorAction SilentlyContinue
    }
}

Write-Host "4/4 Downloading geoip.dat and geosite.dat..."
Invoke-WebRequest -Uri "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat" -OutFile (Join-Path $AssetsDir "geoip.dat")
Invoke-WebRequest -Uri "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geosite.dat" -OutFile (Join-Path $AssetsDir "geosite.dat")

Write-Host "Done! Cores and geo assets are ready in app/libs, app/src/main/jniLibs, and app/src/main/assets."
if (-not (Test-Path (Join-Path $LibsDir "vela-tun.aar"))) {
    Write-Host "Note: app/libs/vela-tun.aar is missing. Run .\scripts\build_vela_tun.ps1 (requires Go + gomobile + Android NDK) to build the direct Vela TUN engine." -ForegroundColor Yellow
}
