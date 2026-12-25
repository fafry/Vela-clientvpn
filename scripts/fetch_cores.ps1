param(
    [string]$ProjectRoot = (Resolve-Path "$PSScriptRoot\..").Path,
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

Write-Host "1/2 Downloading libbox.aar ($LibboxVersion) and stripping duplicate go/* runtime classes..."
$LibboxUrl = "https://repo1.maven.org/maven2/net/clever-vpn/libbox-android/$LibboxVersion/libbox-android-$LibboxVersion.aar"
$LibboxPath = Join-Path $LibsDir "libbox.aar"
Invoke-WebRequest -Uri $LibboxUrl -OutFile $LibboxPath
Strip-GoClasses $LibboxPath

Write-Host "2/2 Downloading geoip.dat and geosite.dat..."
Invoke-WebRequest -Uri "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat" -OutFile (Join-Path $AssetsDir "geoip.dat")
Invoke-WebRequest -Uri "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geosite.dat" -OutFile (Join-Path $AssetsDir "geosite.dat")

Write-Host "Done! libbox.aar and geo assets are ready in app/libs and app/src/main/assets."
if (-not (Test-Path (Join-Path $LibsDir "vela-tun.aar"))) {
    Write-Host "Note: app/libs/vela-tun.aar is missing. Run .\scripts\build_vela_tun.ps1 (requires Go + gomobile + Android NDK) to build the native Vela TUN engine." -ForegroundColor Yellow
}
