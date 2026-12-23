param(
    [string]$OutDir = "$PSScriptRoot\..\app\libs"
)

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$OutFile = Join-Path $OutDir "libbox.aar"
$MavenUrl = "https://repo1.maven.org/maven2/net/clever-vpn/libbox-android/2.1.6/libbox-android-2.1.6.aar"

Write-Host "Downloading prebuilt libbox.aar from Maven Central..."
Invoke-WebRequest -Uri $MavenUrl -OutFile $OutFile
Write-Host "Saved $OutFile"
