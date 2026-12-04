<#
  Минимальная установка Android-эмуляторов на Windows в папку проекта.

  Ставит в <проект>\.tools-win :
    jdk\            — Temurin JDK 21 (нужен только sdkmanager/avdmanager)
    android-sdk\    — cmdline-tools, platform-tools (adb), emulator, system image(s)
    avd\            — AVD (виртуальные устройства)
  Ничего не пишет в реестр, PATH и профиль пользователя.

  Запуск (из любой папки):
    tools\windows\setup-emulators.cmd              — только часы (Wear OS 5, круглые 450x450)
    tools\windows\setup-emulators.cmd -Phone       — + телефон Android 14 с Google Play (для сопряжения с часами)

  Потом: tools\windows\start-emulators.cmd
#>
param(
  [switch]$Phone,
  [string]$WearImage  = 'system-images;android-34;android-wear;x86_64',          # Wear OS 5
  [string]$PhoneImage = 'system-images;android-34;google_apis_playstore;x86_64'  # Android 14 + Play
)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

$Project = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$Real    = Join-Path $Project '.tools-win'
New-Item -ItemType Directory -Force -Path $Real | Out-Null

# Эмулятор/QEMU на Windows капризны к пробелам в путях ("better companerro"),
# поэтому работаем через junction без пробелов. Сами файлы лежат в папке проекта.
$Root = $Real
if ($Real -match ' ') {
  $Root = Join-Path ([IO.Path]::GetPathRoot($Project)) 'bc-android-tools'
  if (-not (Test-Path $Root)) {
    New-Item -ItemType Junction -Path $Root -Target $Real | Out-Null
    Write-Host "Создан junction $Root -> $Real"
  }
}

$Jdk = Join-Path $Root 'jdk'
$Sdk = Join-Path $Root 'android-sdk'
$Avd = Join-Path $Root 'avd'
$Dl  = Join-Path $Root '.dl'
New-Item -ItemType Directory -Force -Path $Sdk, $Avd, $Dl, (Join-Path $Root 'user') | Out-Null

function Download($url, $out) {
  Write-Host "  скачиваю $url"
  & curl.exe -L --fail --retry 3 -o $out $url
  if ($LASTEXITCODE -ne 0) { throw "Не удалось скачать $url" }
}
# .bat-обёртки sdkmanager/avdmanager режут аргументы по ';' ("system-images;android-34;...").
# Поэтому собираем командную строку сами, каждый аргумент в кавычках, и запускаем через cmd /s /c.
function Invoke-Bat($bat, [string[]]$argv, $stdin = $null) {
  $line = '"' + $bat + '"'
  foreach ($a in $argv) { $line += ' "' + $a + '"' }
  if ($null -ne $stdin) { $stdin | & cmd.exe /s /c ('"' + $line + '"') }
  else { & cmd.exe /s /c ('"' + $line + '"') }
}
function Unzip($zip, $dest) {
  New-Item -ItemType Directory -Force -Path $dest | Out-Null
  & tar.exe -xf $zip -C $dest
  if ($LASTEXITCODE -ne 0) { throw "Не удалось распаковать $zip" }
}

# --- 1. JDK ---
if (-not (Test-Path (Join-Path $Jdk 'bin\java.exe'))) {
  Write-Host '[1/4] JDK 21'
  $z = Join-Path $Dl 'jdk.zip'
  Download 'https://api.adoptium.net/v3/binary/latest/21/ga/windows/x64/jdk/hotspot/normal/eclipse' $z
  $tmp = Join-Path $Dl 'jdk-x'; if (Test-Path $tmp) { Remove-Item -Recurse -Force $tmp }
  Unzip $z $tmp
  $inner = Get-ChildItem $tmp -Directory | Select-Object -First 1
  Move-Item $inner.FullName $Jdk
} else { Write-Host '[1/4] JDK уже есть' }

# --- 2. cmdline-tools ---
$CtBin = Join-Path $Sdk 'cmdline-tools\latest\bin'
if (-not (Test-Path (Join-Path $CtBin 'sdkmanager.bat'))) {
  Write-Host '[2/4] Android cmdline-tools'
  $xml = (& curl.exe -s https://dl.google.com/android/repository/repository2-1.xml) -join "`n"
  $name = [regex]::Match($xml, 'commandlinetools-win-\d+_latest\.zip').Value
  if (-not $name) { throw 'Не нашёл commandlinetools-win в репозитории Google' }
  $z = Join-Path $Dl 'ct.zip'
  Download "https://dl.google.com/android/repository/$name" $z
  $tmp = Join-Path $Dl 'ct-x'; if (Test-Path $tmp) { Remove-Item -Recurse -Force $tmp }
  Unzip $z $tmp
  New-Item -ItemType Directory -Force -Path (Join-Path $Sdk 'cmdline-tools') | Out-Null
  Move-Item (Join-Path $tmp 'cmdline-tools') (Join-Path $Sdk 'cmdline-tools\latest')
} else { Write-Host '[2/4] cmdline-tools уже есть' }

# окружение только для этого процесса
$env:JAVA_HOME         = $Jdk
$env:ANDROID_HOME      = $Sdk
$env:ANDROID_SDK_ROOT  = $Sdk
$env:ANDROID_AVD_HOME  = $Avd
$env:ANDROID_USER_HOME = Join-Path $Root 'user'
$env:Path = "$Jdk\bin;$CtBin;$Sdk\platform-tools;$Sdk\emulator;$env:Path"
$sdkm = Join-Path $CtBin 'sdkmanager.bat'
$avdm = Join-Path $CtBin 'avdmanager.bat'

# --- 3. пакеты SDK ---
Write-Host '[3/4] platform-tools, emulator, system images (это самая долгая часть: ~1.5 ГБ, с телефоном ~3 ГБ)'
$pkgs = @('platform-tools', 'emulator', $WearImage)
if ($Phone) { $pkgs += $PhoneImage }
Invoke-Bat $sdkm @("--sdk_root=$Sdk", '--licenses') ("y`n" * 40) | Out-Null
Invoke-Bat $sdkm (@("--sdk_root=$Sdk") + $pkgs)
if ($LASTEXITCODE -ne 0) { throw 'sdkmanager завершился с ошибкой' }

# --- 4. AVD ---
function New-Avd($name, $image, $device, $ram) {
  if (Test-Path (Join-Path $Avd "$name.ini")) { Write-Host "  AVD $name уже есть"; return }
  Invoke-Bat $avdm @('create', 'avd', '-n', $name, '-k', $image, '-d', $device, '-f') 'no' | Out-Null
  if ($LASTEXITCODE -ne 0) { throw "avdmanager не смог создать $name" }
  $cfg = Join-Path $Avd "$name.avd\config.ini"
  $lines = Get-Content $cfg | Where-Object { $_ -notmatch '^(hw\.ramSize|hw\.keyboard|hw\.gpu\.enabled|hw\.gpu\.mode)=' }
  $lines += "hw.ramSize=$ram", 'hw.keyboard=yes', 'hw.gpu.enabled=yes', 'hw.gpu.mode=auto'
  Set-Content -Path $cfg -Value $lines -Encoding ASCII
  Write-Host "  создан AVD $name"
}
Write-Host '[4/4] AVD'
New-Avd 'bc_wear' $WearImage 'wearos_large_round' 2048
if ($Phone) { New-Avd 'bc_phone' $PhoneImage 'pixel_7' 4096 }

# --- проверка аппаратного ускорения ---
Write-Host ''
& (Join-Path $Sdk 'emulator\emulator.exe') -accel-check
if ($LASTEXITCODE -ne 0) {
  Write-Host ''
  Write-Warning @'
Аппаратное ускорение недоступно — эмулятор не запустится (или будет очень медленным).
Включите "Платформа низкоуровневой оболочки Windows" (Windows Hypervisor Platform):
  PowerShell от администратора:
    Enable-WindowsOptionalFeature -Online -FeatureName HypervisorPlatform -All
  и перезагрузите компьютер. Также проверьте, что виртуализация (VT-x) включена в BIOS.
'@
}

Remove-Item -Recurse -Force $Dl -ErrorAction SilentlyContinue
Write-Host ''
Write-Host "Готово. Всё лежит в $Real"
Write-Host 'Запуск: tools\windows\start-emulators.cmd   (с телефоном: start-emulators.cmd -Phone)'
