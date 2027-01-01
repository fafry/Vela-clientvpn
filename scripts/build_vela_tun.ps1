param(
    [switch]$Arm64Only,
    [switch]$AllAbis,
    [string]$ProjectRoot = (Resolve-Path "$PSScriptRoot\..").Path,
    [string]$OutputAar = ""
)

$ErrorActionPreference = "Stop"

# Pinned golang.org/x/mobile version matching vela-tun-core/go.mod for reproducible gobind/gomobile builds.
$GomobileVersion = "v0.0.0-20261202152028-1141fba19917"

$GoModDir = Join-Path $ProjectRoot "vela-tun-core"
if ([string]::IsNullOrWhiteSpace($OutputAar)) {
    $OutputAar = Join-Path $ProjectRoot "app\libs\vela-tun.aar"
}
$LibsDir = Split-Path -Parent $OutputAar
New-Item -ItemType Directory -Force -Path $LibsDir | Out-Null

# 1. Locate Go toolchain + GOPATH/bin
$goBinDir = "C:\Program Files\Go\bin"
$userGoBin = Join-Path $env:USERPROFILE "go\bin"
$env:PATH = "$userGoBin;$goBinDir;$env:PATH"

$goCmd = Get-Command go -ErrorAction SilentlyContinue
if (-not $goCmd) {
    throw "go not found in PATH. Install Go first."
}
Write-Host "[vela-tun] Go: $(& go version)" -ForegroundColor Cyan

# 2. Locate javac
$javacCmd = Get-Command javac -ErrorAction SilentlyContinue
if (-not $javacCmd) {
    $foundJavac = Get-ChildItem "C:\Program Files\Java", "C:\Program Files\Android\Android Studio\jbr" -Filter "javac.exe" -Recurse -ErrorAction SilentlyContinue |
        Select-Object -First 1 -ExpandProperty FullName
    if (-not $foundJavac) {
        throw "javac not found. Set JAVA_HOME or install JDK 17+."
    }
    $javacExe = $foundJavac
} else {
    $javacExe = $javacCmd.Source
}
Write-Host "[vela-tun] javac: $javacExe"

# 3. Locate ANDROID_HOME and ANDROID_NDK_HOME
if (-not $env:ANDROID_HOME -or -not (Test-Path $env:ANDROID_HOME)) {
    $sdkCandidates = @($env:ANDROID_SDK_ROOT, (Join-Path $env:LOCALAPPDATA "Android\Sdk")) | Where-Object { $_ -and (Test-Path $_) }
    if ($sdkCandidates) {
        $env:ANDROID_HOME = $sdkCandidates[0]
    }
}
if (-not $env:ANDROID_HOME -or -not (Test-Path $env:ANDROID_HOME)) {
    throw "ANDROID_HOME not found."
}
if (-not $env:ANDROID_NDK_HOME -or -not (Test-Path $env:ANDROID_NDK_HOME)) {
    $ndkRoot = Join-Path $env:ANDROID_HOME "ndk"
    if (Test-Path $ndkRoot) {
        $latestNdk = Get-ChildItem -Path $ndkRoot -Directory | Sort-Object Name -Descending | Select-Object -First 1
        if ($latestNdk) { $env:ANDROID_NDK_HOME = $latestNdk.FullName }
    }
}
if (-not $env:ANDROID_NDK_HOME -or -not (Test-Path $env:ANDROID_NDK_HOME)) {
    throw "ANDROID_NDK_HOME not found under $($env:ANDROID_HOME)\ndk."
}
Write-Host "[vela-tun] SDK: $($env:ANDROID_HOME)"
Write-Host "[vela-tun] NDK: $($env:ANDROID_NDK_HOME)"

$androidJar = Get-ChildItem -Path (Join-Path $env:ANDROID_HOME "platforms") -Filter "android.jar" -Recurse |
    Sort-Object FullName -Descending | Select-Object -First 1 -ExpandProperty FullName
if (-not $androidJar) {
    throw "android.jar not found under $($env:ANDROID_HOME)\platforms."
}

# 4. Ensure gomobile / gobind are installed at the pinned version
if (-not (Test-Path (Join-Path $userGoBin "gomobile.exe")) -or -not (Test-Path (Join-Path $userGoBin "gobind.exe"))) {
    Write-Host "[vela-tun] Installing gomobile & gobind@$GomobileVersion..." -ForegroundColor Yellow
    & go install "golang.org/x/mobile/cmd/gomobile@$GomobileVersion"
    if ($LASTEXITCODE -ne 0) { throw "go install gomobile failed" }
    & go install "golang.org/x/mobile/cmd/gobind@$GomobileVersion"
    if ($LASTEXITCODE -ne 0) { throw "go install gobind failed" }
}

# 5. Generate isolated JNI + Java bindings via gobind so we NEVER collide with libbox.aar's go.Seq or libbox.so
$buildWork = Join-Path $GoModDir "build\bind_work"
if (Test-Path $buildWork) {
    Remove-Item -Path $buildWork -Recurse -Force
}
New-Item -ItemType Directory -Force -Path $buildWork | Out-Null

$llvmBin = Join-Path $env:ANDROID_NDK_HOME "toolchains\llvm\prebuilt\windows-x86_64\bin"
if (-not (Test-Path $llvmBin)) {
    $llvmBin = Get-ChildItem -Path (Join-Path $env:ANDROID_NDK_HOME "toolchains\llvm\prebuilt") -Directory |
        ForEach-Object { Join-Path $_.FullName "bin" } | Where-Object { Test-Path $_ } | Select-Object -First 1
}

Push-Location $GoModDir
try {
    $xrayVerLine = (& go list -m github.com/xtls/xray-core)

    Write-Host "[vela-tun] Running gobind (-tags with_gvisor)..." -ForegroundColor Cyan
    $prevGoos = $env:GOOS
    $prevCgo = $env:CGO_ENABLED
    $env:GOOS = "android"
    $env:CGO_ENABLED = "1"
    & gobind '-lang=go,java' '-tags=with_gvisor' "-outdir=$buildWork" .
    $env:GOOS = $prevGoos
    $env:CGO_ENABLED = $prevCgo
    if ($LASTEXITCODE -ne 0) { throw "gobind failed with exit code $LASTEXITCODE" }

    # Isolate generated runtime namespace (go.* -> velatun.seq.*) & native library (gojni -> velatunjni)
    $javaRoot = Join-Path $buildWork "java"
    $seqJavaDir = Join-Path $javaRoot "velatun\seq"
    New-Item -ItemType Directory -Force -Path $seqJavaDir | Out-Null
    Get-ChildItem -Path (Join-Path $javaRoot "go") -Filter "*.java" | ForEach-Object {
        Move-Item -Path $_.FullName -Destination (Join-Path $seqJavaDir $_.Name) -Force
    }
    Remove-Item -Path (Join-Path $javaRoot "go") -Force -ErrorAction SilentlyContinue

    $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
    Get-ChildItem -Path $javaRoot -Filter "*.java" -Recurse | ForEach-Object {
        $text = [System.IO.File]::ReadAllText($_.FullName, [System.Text.Encoding]::UTF8)
        $text = $text.Replace("package go;", "package velatun.seq;")
        $text = $text.Replace("import go.Seq;", "import velatun.seq.Seq;")
        $text = $text.Replace("import go.Universe;", "import velatun.seq.Universe;")
        $text = $text.Replace('System.loadLibrary("gojni");', 'System.loadLibrary("velatunjni");')
        [System.IO.File]::WriteAllText($_.FullName, $text, $utf8NoBom)
    }

    $srcRoot = Join-Path $buildWork "src"
    $gobindDir = Join-Path $srcRoot "gobind"
    Get-ChildItem -Path $gobindDir -Include "*.c", "*.h" -Recurse | ForEach-Object {
        $text = [System.IO.File]::ReadAllText($_.FullName, [System.Text.Encoding]::UTF8)
        $text = $text.Replace("Java_go_", "Java_velatun_seq_")
        $text = $text.Replace("Lgo/", "Lvelatun/seq/")
        $text = $text.Replace('"go/Seq', '"velatun/seq/Seq')
        $text = $text.Replace('"go/Universe', '"velatun/seq/Universe')
        [System.IO.File]::WriteAllText($_.FullName, $text, $utf8NoBom)
    }

    # Write build-local go.mod referencing parent vela-tun-core module
    $goModDirPosix = $GoModDir.Replace('\', '/')
    $parentModRaw = [System.IO.File]::ReadAllText((Join-Path $GoModDir "go.mod"), [System.Text.Encoding]::UTF8)
    $parentModPatched = ($parentModRaw -replace "(?m)^module\s+\S+", "module vela_tun_bind_host") -replace "(?m)^(\s*(?:replace\s+)?\S+(?:\s+\S+)?\s*=>\s*)\./(\S+)", "`${1}`"$goModDirPosix/`${2}`""
    $parentModPatched = $parentModPatched + "`n`nrequire vela-tun-core v0.0.0`n`nreplace vela-tun-core => `"$goModDirPosix`"`n"
    [System.IO.File]::WriteAllText((Join-Path $srcRoot "go.mod"), $parentModPatched, $utf8NoBom)
    Copy-Item -Path (Join-Path $GoModDir "go.sum") -Destination (Join-Path $srcRoot "go.sum") -Force

    # Compile classes.jar
    Write-Host "[vela-tun] Compiling Java wrapper classes..." -ForegroundColor Cyan
    $classesDir = Join-Path $buildWork "classes"
    New-Item -ItemType Directory -Force -Path $classesDir | Out-Null
    $javaFiles = Get-ChildItem -Path $javaRoot -Filter "*.java" -Recurse | Select-Object -ExpandProperty FullName
    & $javacExe "-d" $classesDir "-source" "1.8" "-target" "1.8" "-bootclasspath" $androidJar $javaFiles
    if ($LASTEXITCODE -ne 0) { throw "javac failed with exit code $LASTEXITCODE" }

    # Compile native shared libraries (both release ABIs by default; use -Arm64Only for fast dev builds)
    $targets = @(
        @{ Abi = "arm64-v8a"; GoArch = "arm64"; GoArm = ""; Cc = (Join-Path $llvmBin "aarch64-linux-android24-clang.cmd") }
    )
    if ($AllAbis -or -not $Arm64Only) {
        $targets += @{ Abi = "armeabi-v7a"; GoArch = "arm"; GoArm = "7"; Cc = (Join-Path $llvmBin "armv7a-linux-androideabi24-clang.cmd") }
    }

    $jniOutRoot = Join-Path $buildWork "jni"
    $prevCgoCflags = $env:CGO_CFLAGS
    $prevCgoLdflags = $env:CGO_LDFLAGS
    Push-Location $srcRoot
    try {
        # Strip host absolute paths from generated CGO C shims (complementing go build -trimpath)
        $bwPosix = $buildWork.Replace('\', '/')
        $gmPosix = $GoModDir.Replace('\', '/')
        if (-not $bwPosix.Contains(' ') -and -not $gmPosix.Contains(' ')) {
            $prefixFlags = "-ffile-prefix-map=$bwPosix=. -ffile-prefix-map=$gmPosix=."
            $env:CGO_CFLAGS = if ([string]::IsNullOrEmpty($prevCgoCflags)) { $prefixFlags } else { "$prevCgoCflags $prefixFlags" }
        }
        # Enforce 16 KB ELF LOAD segment alignment for Android 15+/16 devices.
        $pageAlignFlags = "-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384"
        $env:CGO_LDFLAGS = if ([string]::IsNullOrEmpty($prevCgoLdflags)) { $pageAlignFlags } else { "$prevCgoLdflags $pageAlignFlags" }
        foreach ($t in $targets) {
            if (-not (Test-Path $t.Cc)) {
                throw "NDK C compiler not found: $($t.Cc)"
            }
            $soOut = Join-Path $jniOutRoot "$($t.Abi)\libvelatunjni.so"
            New-Item -ItemType Directory -Force -Path (Split-Path -Parent $soOut) | Out-Null
            Write-Host "[vela-tun] Building $($t.Abi)/libvelatunjni.so..." -ForegroundColor Cyan

            $env:GOOS = "android"
            $env:GOARCH = $t.GoArch
            $env:CGO_ENABLED = "1"
            $env:CC = $t.Cc
            if ($t.GoArm) { $env:GOARM = $t.GoArm } else { Remove-Item Env:\GOARM -ErrorAction SilentlyContinue }

            & go build -v -tags "with_gvisor" -trimpath "-ldflags=-s -w -buildid= -checklinkname=0" -buildmode=c-shared -o $soOut ./gobind
            if ($LASTEXITCODE -ne 0) {
                throw "go build failed for $($t.Abi) with exit code $LASTEXITCODE"
            }
        }
    } finally {
        Pop-Location
        if ($null -eq $prevCgoCflags) {
            Remove-Item Env:\CGO_CFLAGS -ErrorAction SilentlyContinue
        } else {
            $env:CGO_CFLAGS = $prevCgoCflags
        }
        if ($null -eq $prevCgoLdflags) {
            Remove-Item Env:\CGO_LDFLAGS -ErrorAction SilentlyContinue
        } else {
            $env:CGO_LDFLAGS = $prevCgoLdflags
        }
        Remove-Item Env:\GOOS -ErrorAction SilentlyContinue
        Remove-Item Env:\GOARCH -ErrorAction SilentlyContinue
        Remove-Item Env:\CGO_ENABLED -ErrorAction SilentlyContinue
        Remove-Item Env:\CC -ErrorAction SilentlyContinue
        Remove-Item Env:\GOARM -ErrorAction SilentlyContinue
    }

    # Package AAR
    Add-Type -AssemblyName System.IO.Compression
    Add-Type -AssemblyName System.IO.Compression.FileSystem

    $classesJarPath = Join-Path $buildWork "classes.jar"
    if (Test-Path $classesJarPath) { Remove-Item $classesJarPath -Force }
    $jarStream = [System.IO.File]::Create($classesJarPath)
    $jarZip = New-Object System.IO.Compression.ZipArchive($jarStream, [System.IO.Compression.ZipArchiveMode]::Create, $false)
    try {
        $manifestEntry = $jarZip.CreateEntry("META-INF/MANIFEST.MF")
        $ms = $manifestEntry.Open()
        $mw = New-Object System.IO.StreamWriter($ms, $utf8NoBom)
        $mw.Write("Manifest-Version: 1.0`r`nCreated-By: VelaTUN Build`r`n`r`n")
        $mw.Dispose()

        Get-ChildItem -Path $classesDir -File -Recurse | ForEach-Object {
            $rel = $_.FullName.Substring($classesDir.Length + 1).Replace('\', '/')
            $entry = $jarZip.CreateEntry($rel)
            $inS = $_.OpenRead(); $outS = $entry.Open()
            try { $inS.CopyTo($outS) } finally { $outS.Dispose(); $inS.Dispose() }
        }
    } finally {
        $jarZip.Dispose()
        $jarStream.Dispose()
    }

    $tmpAar = "$OutputAar.tmp"
    if (Test-Path $tmpAar) { Remove-Item $tmpAar -Force }
    $aarStream = [System.IO.File]::Create($tmpAar)
    $aarZip = New-Object System.IO.Compression.ZipArchive($aarStream, [System.IO.Compression.ZipArchiveMode]::Create, $false)
    try {
        $writeTextEntry = {
            param([string]$Name, [string]$Body)
            $e = $aarZip.CreateEntry($Name)
            $s = $e.Open()
            $w = New-Object System.IO.StreamWriter($s, $utf8NoBom)
            $w.Write($Body)
            $w.Dispose()
        }
        & $writeTextEntry "AndroidManifest.xml" "<manifest xmlns:android=`"http://schemas.android.com/apk/res/android`" package=`"velatun.aar`"><uses-sdk android:minSdkVersion=`"24`"/></manifest>"
        & $writeTextEntry "proguard.txt" "-keep class velatun.** { *; }`n"
        & $writeTextEntry "R.txt" ""
        $aarZip.CreateEntry("res/") | Out-Null

        $cjEntry = $aarZip.CreateEntry("classes.jar")
        $cjIn = [System.IO.File]::OpenRead($classesJarPath); $cjOut = $cjEntry.Open()
        try { $cjIn.CopyTo($cjOut) } finally { $cjOut.Dispose(); $cjIn.Dispose() }

        Get-ChildItem -Path $jniOutRoot -Filter "*.so" -Recurse | ForEach-Object {
            $rel = "jni/" + $_.FullName.Substring($jniOutRoot.Length + 1).Replace('\', '/')
            $e = $aarZip.CreateEntry($rel)
            $inS = $_.OpenRead(); $outS = $e.Open()
            try { $inS.CopyTo($outS) } finally { $outS.Dispose(); $inS.Dispose() }
        }
    } finally {
        $aarZip.Dispose()
        $aarStream.Dispose()
    }
    Move-Item -Path $tmpAar -Destination $OutputAar -Force

    $aarSize = (Get-Item $OutputAar).Length
    $aarMb = [math]::Round($aarSize / 1MB, 2)
    Write-Host "[vela-tun] Built: $OutputAar -> $aarSize bytes ($aarMb MB)" -ForegroundColor Green
    Write-Host "[vela-tun] Bundled Xray module: $xrayVerLine" -ForegroundColor Green
} finally {
    Pop-Location
}
