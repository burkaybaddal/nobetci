# Nöbetçi APK üretimi (Gradle/Android Studio olmadan).
#
# Gereksinim: JDK 17+ ve Android SDK içinde:
#   - build-tools (35.x önerilir; 34'ün d8'i Java 17 sınıflarında NPE verir)
#   - platforms/android-33 veya android-34 (android.jar)
#
# Kullanım:
#   $env:ANDROID_SDK = "C:\Android\Sdk"
#   .\tools\build_apk.ps1                      # sürüm kodu = 2020'den beri geçen dakika
#   .\tools\build_apk.ps1 -VersionCode 4000000
#
# Çıktı: dist/nobetci-<sürüm>.apk  (keystore/nobetci.jks ile imzalı)

param(
    [int]$VersionCode = 0,
    [string]$VersionName = "",
    [string]$AndroidSdk = $env:ANDROID_SDK
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

if ($VersionCode -le 0) {
    # 2020-01-01'den beri gecen dakika: her derlemede artar (gradle ile ayni formul).
    $VersionCode = [int]([math]::Floor(([DateTime]::UtcNow - [DateTime]::new(2020, 1, 1)).TotalMinutes))
}
if ([string]::IsNullOrWhiteSpace($VersionName)) { $VersionName = "1.0.$VersionCode" }

if ([string]::IsNullOrWhiteSpace($AndroidSdk)) {
    throw "ANDROID_SDK tanimli degil. Ornek: `$env:ANDROID_SDK='C:\Android\Sdk'"
}

$bt = Get-ChildItem (Join-Path $AndroidSdk "build-tools") -Directory -ErrorAction SilentlyContinue |
    Sort-Object Name -Descending | Select-Object -First 1
if ($null -eq $bt) { throw "build-tools bulunamadi: $AndroidSdk\build-tools" }
$aapt2 = Join-Path $bt.FullName "aapt2.exe"
$d8 = Join-Path $bt.FullName "d8.bat"
$zipalign = Join-Path $bt.FullName "zipalign.exe"
$apksigner = Join-Path $bt.FullName "apksigner.bat"

$platform = Get-ChildItem (Join-Path $AndroidSdk "platforms") -Directory -ErrorAction SilentlyContinue |
    Where-Object { Test-Path (Join-Path $_.FullName "android.jar") } |
    Sort-Object Name -Descending | Select-Object -First 1
if ($null -eq $platform) { throw "platforms/*/android.jar bulunamadi: $AndroidSdk\platforms" }
$androidJar = Join-Path $platform.FullName "android.jar"

$work = Join-Path $env:TEMP "nobetci_build"
Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path (Join-Path $work "gen"), (Join-Path $work "classes"), (Join-Path $work "dex") | Out-Null

# Manifest'te package yok (Gradle namespace kullanıyor); aapt2 için geçici kopya.
$manifest = Join-Path $work "AndroidManifest.xml"
$m = Get-Content (Join-Path $root "app\src\main\AndroidManifest.xml") -Raw
$m = $m.Replace(
    '<manifest xmlns:android="http://schemas.android.com/apk/res/android">',
    '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="io.burkay.kesif">')
Set-Content -Path $manifest -Value $m -Encoding UTF8

Write-Host "1/6 kaynaklar derleniyor..."
& $aapt2 compile --dir (Join-Path $root "app\src\main\res") -o (Join-Path $work "res.zip")
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile basarisiz" }

Write-Host "2/6 APK iskeleti baglaniyor..."
& $aapt2 link -o (Join-Path $work "base.apk") -I $androidJar --manifest $manifest `
    -R (Join-Path $work "res.zip") --java (Join-Path $work "gen") `
    --min-sdk-version 26 --target-sdk-version 28 `
    --version-code $VersionCode --version-name $VersionName --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw "aapt2 link basarisiz" }

Write-Host "3/6 Java derleniyor..."
$srcs = Get-ChildItem -Recurse -File (Join-Path $root "app\src\main\java\*.java") | ForEach-Object { $_.FullName }
$rjava = Get-ChildItem -Recurse -File (Join-Path $work "gen\*.java") | ForEach-Object { $_.FullName }
& javac -nowarn -encoding UTF-8 -source 17 -target 17 -cp $androidJar `
    -d (Join-Path $work "classes") @($srcs + $rjava)
if ($LASTEXITCODE -ne 0) { throw "javac basarisiz" }

Write-Host "4/6 dex uretiliyor..."
& jar cf (Join-Path $work "classes.jar") -C (Join-Path $work "classes") .
& $d8 --lib $androidJar --release --min-api 26 --output (Join-Path $work "dex") (Join-Path $work "classes.jar")
if ($LASTEXITCODE -ne 0) { throw "d8 basarisiz" }

Write-Host "5/6 paketleniyor + hizalaniyor..."
Copy-Item (Join-Path $work "base.apk") (Join-Path $work "unaligned.apk") -Force
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::Open((Join-Path $work "unaligned.apk"), 'Update')
$entry = $zip.CreateEntry("classes.dex", [IO.Compression.CompressionLevel]::Optimal)
$es = $entry.Open()
$ds = [IO.File]::OpenRead((Join-Path $work "dex\classes.dex"))
$ds.CopyTo($es); $ds.Close(); $es.Close(); $zip.Dispose()
& $zipalign -p -f 4 (Join-Path $work "unaligned.apk") (Join-Path $work "aligned.apk")
if ($LASTEXITCODE -ne 0) { throw "zipalign basarisiz" }

Write-Host "6/6 imzalaniyor..."
$dist = Join-Path $root "dist"
New-Item -ItemType Directory -Force -Path $dist | Out-Null
$out = Join-Path $dist "nobetci-$VersionName.apk"
& $apksigner sign --ks (Join-Path $root "keystore\nobetci.jks") --ks-pass pass:nobetci123 `
    --key-pass pass:nobetci123 --ks-key-alias nobetci --min-sdk-version 26 `
    --out $out (Join-Path $work "aligned.apk")
if ($LASTEXITCODE -ne 0) { throw "apksigner basarisiz" }

Write-Host ""
Write-Host "HAZIR: $out"
& $apksigner verify --print-certs $out | Select-Object -First 2
exit 0
