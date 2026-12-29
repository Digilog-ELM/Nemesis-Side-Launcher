# Standalone NEMESIS Windows PowerShell build for SideLauncher v0.9.5.1 (zero HMG-API).
param(
    [string]$AndroidHome = $env:ANDROID_HOME,
    [string]$Keystore = "",
    [string]$KeystorePass = $env:APPKS_PASS
)

$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$Version = "0.9.5.1"
$PkgId = "digilog.side-launcher"

if (-not $AndroidHome) {
    throw "Set ANDROID_HOME or pass -AndroidHome"
}
if (-not $Keystore) {
    $Keystore = Join-Path $Root "keys\digilog-elm-app.p12"
}
if (-not $KeystorePass) {
    $passFile = Join-Path $Root "keys\keystore.pass"
    if (Test-Path $passFile) { $KeystorePass = (Get-Content $passFile -Raw).Trim() }
}
if (-not (Test-Path $Keystore)) { throw "Missing APK signing keystore: $Keystore" }
if (-not $KeystorePass) { throw "Provide -KeystorePass, APPKS_PASS env var, or keys\keystore.pass" }

$BtDir = Get-ChildItem (Join-Path $AndroidHome "build-tools") | Sort-Object Name -Descending | Select-Object -First 1 -ExpandProperty FullName
$PlatDir = Get-ChildItem (Join-Path $AndroidHome "platforms") | Sort-Object Name -Descending | Select-Object -First 1 -ExpandProperty FullName
$AndroidJar = Join-Path $PlatDir "android.jar"
$Aapt = Join-Path $BtDir "aapt.exe"
$ZipAlign = Join-Path $BtDir "zipalign.exe"
$D8Jar = Join-Path $BtDir "lib\d8.jar"
$ApkSignerJar = Join-Path $BtDir "lib\apksigner.jar"

$Build = Join-Path $Root "build"
$Dist = Join-Path $Root "dist"
if (Test-Path $Build) { Remove-Item $Build -Recurse -Force }
New-Item -ItemType Directory -Force -Path $Build, $Dist | Out-Null

function Write-LfFile([string]$Src, [string]$Dst) {
    New-Item -ItemType Directory -Force -Path (Split-Path $Dst -Parent) | Out-Null
    $txt = [System.IO.File]::ReadAllText($Src, [System.Text.UTF8Encoding]::new($false))
    $txt = $txt.Replace("`r`n", "`n").Replace("`r", "`n")
    [System.IO.File]::WriteAllText($Dst, $txt, [System.Text.UTF8Encoding]::new($false))
}

function Make-FatZip([string]$SrcDir, [string]$OutZip) {
    if (Test-Path $OutZip) { Remove-Item $OutZip -Force }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    [System.IO.Compression.ZipFile]::CreateFromDirectory($SrcDir, $OutZip, [System.IO.Compression.CompressionLevel]::Optimal, $false)
}

$Shc = Join-Path $Build "shared-classes"
$Sc = Join-Path $Build "svc-classes"
New-Item -ItemType Directory -Force -Path $Shc, $Sc | Out-Null

$sharedSrc = Get-ChildItem (Join-Path $Root "shared\java") -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
& javac --release 8 -encoding UTF-8 -Xlint:-options -nowarn -cp $AndroidJar -d $Shc @sharedSrc
if ($LASTEXITCODE -ne 0) { throw "javac shared failed" }

$svcSrc = Get-ChildItem (Join-Path $Root "svc\java") -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
& javac --release 8 -encoding UTF-8 -Xlint:-options -nowarn -cp "$AndroidJar;$Shc" -d $Sc @svcSrc
if ($LASTEXITCODE -ne 0) { throw "javac svc failed" }
& jar cf (Join-Path $Build "svc-input.jar") -C $Sc . -C $Shc .

$Ns = Join-Path $Build "nemesis-pkg"
New-Item -ItemType Directory -Force -Path (Join-Path $Ns "app"), (Join-Path $Ns "svc"), (Join-Path $Ns "bin"), (Join-Path $Ns "scripts") | Out-Null
$SvcDexDir = Join-Path $Build "svc-dex"
New-Item -ItemType Directory -Force -Path $SvcDexDir | Out-Null
& java -Xmx1024M -cp $D8Jar com.android.tools.r8.D8 --release --min-api 19 --lib $AndroidJar --output $SvcDexDir (Join-Path $Build "svc-input.jar")
Make-FatZip $SvcDexDir (Join-Path $Ns "svc\side-launcher-svc.jar")

$Aw = Join-Path $Build "app"
New-Item -ItemType Directory -Force -Path (Join-Path $Aw "gen"), (Join-Path $Aw "classes"), (Join-Path $Aw "dex"), (Join-Path $Root "app\assets") | Out-Null
& $Aapt package -f -m -J (Join-Path $Aw "gen") -S (Join-Path $Root "app\res") -A (Join-Path $Root "app\assets") -M (Join-Path $Root "app\AndroidManifest.xml") -I $AndroidJar -F (Join-Path $Aw "base.apk")
$appSrc = @(Get-ChildItem (Join-Path $Root "app\java") -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }) + @(Get-ChildItem (Join-Path $Aw "gen") -Recurse -Filter "*.java" | ForEach-Object { $_.FullName })
& javac --release 8 -encoding UTF-8 -Xlint:-options -nowarn -cp "$AndroidJar;$Shc" -d (Join-Path $Aw "classes") @appSrc
& jar cf (Join-Path $Aw "app-input.jar") -C (Join-Path $Aw "classes") . -C $Shc .
& java -Xmx1024M -cp $D8Jar com.android.tools.r8.D8 --release --min-api 19 --lib $AndroidJar --output (Join-Path $Aw "dex") (Join-Path $Aw "app-input.jar")

Copy-Item (Join-Path $Aw "base.apk") (Join-Path $Aw "unsigned.apk") -Force
Add-Type -AssemblyName System.IO.Compression.FileSystem
$apkZip = [System.IO.Compression.ZipFile]::Open((Join-Path $Aw "unsigned.apk"), [System.IO.Compression.ZipArchiveMode]::Update)
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($apkZip, (Join-Path $Aw "dex\classes.dex"), "classes.dex") | Out-Null
$apkZip.Dispose()

& $ZipAlign -f 4 (Join-Path $Aw "unsigned.apk") (Join-Path $Aw "aligned.apk")
$OutApk = Join-Path $Ns "app\SideLauncher.apk"
& java -Xmx1024M -jar $ApkSignerJar sign --ks $Keystore --ks-pass "pass:$KeystorePass" --min-sdk-version 19 --v1-signing-enabled true --v2-signing-enabled false --v3-signing-enabled false --v4-signing-enabled false --out $OutApk (Join-Path $Aw "aligned.apk")

$metaText = [System.IO.File]::ReadAllText((Join-Path $Root "nemesis\NEMESIS.data.in"), [System.Text.UTF8Encoding]::new($false)).Replace("@VERSION@", $Version).Replace("`r`n", "`n")
[System.IO.File]::WriteAllText((Join-Path $Ns "NEMESIS.data"), $metaText, [System.Text.UTF8Encoding]::new($false))
Copy-Item (Join-Path $Root "nemesis\icon.png") (Join-Path $Ns "icon.png") -Force
Write-LfFile (Join-Path $Root "nemesis\settings.json") (Join-Path $Ns "settings.json")
Write-LfFile (Join-Path $Root "nemesis\bin\run-svc.sh") (Join-Path $Ns "bin\run-svc.sh")
Write-LfFile (Join-Path $Root "nemesis\bin\open.sh") (Join-Path $Ns "bin\open.sh")
foreach ($s in @("preinstall.sh", "postinstall.sh", "preuninstall.sh")) {
    Write-LfFile (Join-Path $Root "nemesis\scripts\$s") (Join-Path $Ns "scripts\$s")
}

$NPkg = Join-Path $Dist "SideLauncher-$Version-nemesis-package.zip"
Make-FatZip $Ns $NPkg

$St = Join-Path $Build "nemesis-usb"
New-Item -ItemType Directory -Force -Path (Join-Path $St "packages") | Out-Null
Copy-Item $NPkg (Join-Path $St "packages\$PkgId.zip") -Force
$usbMeta = "[nemesis]`nversion=1.0`ntype=install`npath=packages/$PkgId.zip`n"
[System.IO.File]::WriteAllText((Join-Path $St "NEMESIS.data"), $usbMeta, [System.Text.UTF8Encoding]::new($false))
Write-LfFile (Join-Path $Root "README_KO.txt") (Join-Path $St "README_KO.txt")
Write-LfFile (Join-Path $Root "README.txt") (Join-Path $St "README.txt")
$NZip = Join-Path $Dist "SideLauncher-$Version-nemesis-usb.zip"
Make-FatZip $St $NZip

$Rs = Join-Path $Build "recovery-usb"
New-Item -ItemType Directory -Force -Path $Rs | Out-Null
foreach ($f in @("NEMESIS.data", "NEMESIS.sh", "README_KO.txt")) {
    Write-LfFile (Join-Path $Root "recovery\$f") (Join-Path $Rs $f)
}
$RZip = Join-Path $Dist "SideLauncher-$Version-recovery-usb.zip"
Make-FatZip $Rs $RZip

$Ht = Join-Path $Build "host-test-classes"
New-Item -ItemType Directory -Force -Path $Ht | Out-Null
& javac --release 8 -encoding UTF-8 -Xlint:-options -nowarn -cp "$Sc;$(Join-Path $Aw 'classes');$Shc;$AndroidJar" -d $Ht (Join-Path $Root "tests\host\SideWidgetHostTest.java")
& java -cp "$Ht;$Sc;$(Join-Path $Aw 'classes');$Shc;$AndroidJar" SideWidgetHostTest

Write-Host "BUILD SUCCEEDED (v$Version standalone)"
Write-Host "  Package:  $NPkg"
Write-Host "  USB ZIP:  $NZip"
Write-Host "  Recovery: $RZip"
