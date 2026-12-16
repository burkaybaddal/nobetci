# Araçtaki Nöbetçi'yi bu bilgisayardan ADB ile günceller.
#
# Ön koşul (araçta, bir kez): TestTools > "Wireless adb debug switch" AÇIK.
# Bilgisayar aracın Wi-Fi ağına bağlı olmalı (head unit: 192.168.10.10).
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

# 1) adb var mi? Yoksa kalici olarak %LOCALAPPDATA%\Android\Sdk icine kurulur.
$adb = (Get-Command adb -ErrorAction SilentlyContinue).Source
if (-not $adb) {
    $candidate = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
    if (-not (Test-Path $candidate)) {
        Write-Host "adb bulunamadi, platform-tools indiriliyor (bir kez)..."
        $zip = Join-Path $env:TEMP "platform-tools.zip"
        if (-not (Test-Path $zip)) {
            Invoke-WebRequest -Uri "https://dl.google.com/android/repository/platform-tools-latest-windows.zip" -OutFile $zip -TimeoutSec 300
        }
        $sdkDir = Join-Path $env:LOCALAPPDATA "Android\Sdk"
        New-Item -ItemType Directory -Force -Path $sdkDir | Out-Null
        Expand-Archive -Path $zip -DestinationPath $sdkDir -Force
    }
    $adb = $candidate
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

# 3) Baglan (eski sunucu durumunu temizle, 3 deneme, dogrula)
& $adb kill-server 2>$null | Out-Null
Write-Host "Baglaniyor: $Car"
$ip = ($Car -split ':')[0]
$connected = $false
for ($i = 1; $i -le 3; $i++) {
    & $adb connect $Car
    Start-Sleep -Seconds 2
    $state = (& $adb -s $Car get-state) 2>$null
    if ("$state" -match "device") { $connected = $true; break }
    Write-Host "Deneme $i basarisiz (durum: $state), tekrar..."
}
if (-not $connected) {
    & $adb disconnect $Car 2>$null | Out-Null
    throw @"
Baglanamadi: $Car
Kontrol listesi:
 1. Arac calisiyor ve ekran acik mi?
 2. TestTools > 'Wireless adb debug switch' ACIK mi?
    (TestTools sifresi: electro.app.br/usb, IMEI son 6 hane)
 3. Bu bilgisayar aracin Wi-Fi agina bagli mi? (head unit: 192.168.10.10)
 4. Port testi: Test-NetConnection $ip -Port 5555
"@
}
& $adb -s $Car shell getprop ro.product.model

if ($Uninstall) {
    Write-Host "Eski surum kaldiriliyor (ayarlar silinir)..."
    & $adb -s $Car uninstall io.burkay.kesif
}

# 4) Kur
Write-Host "Kuruluyor..."
& $adb -s $Car install -r -t "$Apk"

# 5) Başlat + doğrula
& $adb -s $Car shell am start -n io.burkay.kesif/.MainActivity
& $adb -s $Car shell dumpsys package io.burkay.kesif | Select-String "versionCode|versionName"

Write-Host ""
Write-Host "Bitti. Uygulamada: ADB yardimci > Baglan + kur"
