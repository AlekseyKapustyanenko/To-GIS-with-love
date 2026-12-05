<#
  Запуск эмуляторов из <проект>\.tools-win и adb-сервера, к которому подключается sandbox
  (sandbox ходит на host.docker.internal:5037).

    tools\windows\start-emulators.cmd            — часы
    tools\windows\start-emulators.cmd -Phone     — часы + телефон
    tools\windows\start-emulators.cmd -NoWear -Phone — только телефон
    tools\windows\start-emulators.cmd -ColdBoot  — холодный старт: без снимка, данные и сопряжение сохраняются
    tools\windows\start-emulators.cmd -Wipe      — сбросить данные AVD (с нуля)

  Сопряжение часов с телефоном см. в конце вывода.
#>
param([switch]$Phone, [switch]$NoWear, [switch]$Wipe, [switch]$ColdBoot)
$ErrorActionPreference = 'Stop'

$Project = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$Real = Join-Path $Project '.tools-win'
$Root = $Real
if ($Real -match ' ') { $Root = Join-Path ([IO.Path]::GetPathRoot($Project)) 'bc-android-tools' }
if (-not (Test-Path (Join-Path $Root 'android-sdk\emulator\emulator.exe'))) {
  throw 'Эмулятор не установлен. Сначала запустите tools\windows\setup-emulators.cmd'
}
$Sdk = Join-Path $Root 'android-sdk'
$env:ANDROID_HOME      = $Sdk
$env:ANDROID_SDK_ROOT  = $Sdk
$env:ANDROID_AVD_HOME  = Join-Path $Root 'avd'
$env:ANDROID_USER_HOME = Join-Path $Root 'user'
$adb = Join-Path $Sdk 'platform-tools\adb.exe'
$emu = Join-Path $Sdk 'emulator\emulator.exe'

# adb-сервер: обычный, на 127.0.0.1:5037 — sandbox достаёт его через host.docker.internal.
# Если у вас установлен другой adb (Android Studio и т.п.) — его сервер будет остановлен, версии должны совпадать.
& $adb start-server | Out-Null

function Start-Avd($name, $port) {
  if (-not (Test-Path (Join-Path $env:ANDROID_AVD_HOME "$name.ini"))) {
    Write-Warning "AVD $name не создан (setup-emulators.cmd$(if ($name -eq 'bc_phone') {' -Phone'}))"; return $null
  }
  $a = @('-avd', $name, '-port', $port, '-no-boot-anim')
  if ($Wipe) { $a += '-wipe-data' }
  if ($ColdBoot) { $a += '-no-snapshot-load' }
  Start-Process -FilePath $emu -ArgumentList $a -WindowStyle Minimized | Out-Null
  Write-Host "Запущен $name (emulator-$port)"
  return "emulator-$port"
}

$serials = @()
if ($Phone)      { $s = Start-Avd 'bc_phone' 5554; if ($s) { $serials += $s } }
if (-not $NoWear){ $s = Start-Avd 'bc_wear'  5556; if ($s) { $serials += $s } }

# PS 5.1: stderr внешних команд при Stop превращается в исключение ("device offline" во время загрузки)
$ErrorActionPreference = 'Continue'
foreach ($s in $serials) {
  Write-Host "Жду загрузки $s ..."
  & $adb -s $s wait-for-device
  for ($i = 0; $i -lt 180; $i++) {
    $b = (& $adb -s $s shell getprop sys.boot_completed 2>$null)
    if ("$b".Trim() -eq '1') { break }
    Start-Sleep -Seconds 2
  }
  Write-Host "  $s загружен"
}

# Канал сопряжения часы<->телефон: часы ходят на СВОЙ 127.0.0.1:5601 →
# reverse (часы → хост:5601) → forward (хост:5601 → телефон:5601).
if ($Phone -and -not $NoWear) {
  & $adb -s emulator-5554 forward tcp:5601 tcp:5601 | Out-Null
  & $adb -s emulator-5556 reverse tcp:5601 tcp:5601 | Out-Null
  Write-Host 'Проброс 5601 для связи часов с телефоном настроен (forward на телефоне + reverse на часах).'
}

Write-Host ''
& $adb devices -l
Write-Host @'

Sandbox подключается к этому adb-серверу через host.docker.internal:5037.
Если из sandbox не видно устройств, разрешите порт в политике sandbox (на хосте):
  sbx policy allow network --sandbox better-companierro localhost:5037

Сопряжение часов (эмулятор) с телефоном:
  * эмулятор телефона (-Phone): на телефоне войдите в Google-аккаунт, поставьте из Play "Wear OS by Google"
    (или Pixel Watch), затем:
        adb -s emulator-5554 forward tcp:5601 tcp:5601
    и в приложении на телефоне добавьте новые часы.
  * реальный Moto G85 по USB: то же самое, но вместо emulator-5554 — серийник телефона из "adb devices".
'@
