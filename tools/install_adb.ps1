# Araçtaki Nöbetçi'yi bu bilgisayardan ADB ile günceller.
#
# Ön koşul (araçta, bir kez): TestTools > "Wireless adb debug switch" AÇIK.
# Bilgisayar aracın Wi-Fi ağına bağlı olmalı. Aracın IP'sini TAHMİN ETMEYİN:
# uygulamada "ADB yardimci > Tum adresleri test et" ekranındaki BAGLANDI satırına bakın.
# (Dolphin'de 192.168.10.10; Seal U/ATTO'da ölçülen: 10.113.198.103.)
#
# Kullanım:
#   .\tools\install_adb.ps1
#   .\tools\install_adb.ps1 -Car 192.168.10.10:5555 -Apk dist\nobetci-1.0.900.apk
#
# Not: Uygulamanın imzası değiştiyse ilk kurulumda -Uninstall kullanın (ayarlar silinir).

param(
    [string]$Car = "192.168.10.10:5555",
    [string]$Apk = "",
    [switch]$Uninstall
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

# 1) adb var mı?
$adb = (Get-Command adb -ErrorAction SilentlyContinue).Source
if (-not $adb) {
    $candidate = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
    if (Test-Path $candidate) {
        $adb = $candidate
    } else {
        Write-Host "adb bulunamadi, platform-tools indiriliyor..."
        $zip = Join-Path $env:TEMP "platform-tools.zip"
        $dir = Join-Path $env:TEMP "platform-tools"
        if (-not (Test-Path $zip)) {
            Invoke-WebRequest -Uri "https://dl.google.com/android/repository/platform-tools-latest-windows.zip" -OutFile $zip -TimeoutSec 300
        }
        Remove-Item -Recurse -Force $dir -ErrorAction SilentlyContinue
        Expand-Archive -Path $zip -DestinationPath $env:TEMP -Force
        $adb = Join-Path $env:TEMP "platform-tools\adb.exe"
    }
}
Write-Host "adb: $adb"

# 2) APK
if ([string]::IsNullOrWhiteSpace($Apk)) {
    $Apk = Get-ChildItem (Join-Path $root "dist\*.apk") -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1 -ExpandProperty FullName
}
if ([string]::IsNullOrWhiteSpace($Apk) -or -not (Test-Path $Apk)) {
    throw "APK bulunamadi. Once .\tools\build_apk.ps1 calistirin."
}
Write-Host "APK: $Apk"

# 3) Bağlan
Write-Host "Baglaniyor: $Car"
& $adb connect $Car
& $adb -s $Car wait-for-device
& $adb -s $Car shell getprop ro.product.model

if ($Uninstall) {
    Write-Host "Eski surum kaldiriliyor (-k: ayarlar/veri korunur)..."
    & $adb -s $Car uninstall -k io.burkay.kesif
}

# 4) Kur
Write-Host "Kuruluyor..."
& $adb -s $Car install -r -t "$Apk"

# 5) Başlat + doğrula
& $adb -s $Car shell am start -n io.burkay.kesif/.MainActivity
& $adb -s $Car shell dumpsys package io.burkay.kesif | Select-String "versionCode|versionName"

Write-Host ""
Write-Host "Bitti. Uygulamada: ADB yardimci > Baglan + kur"
