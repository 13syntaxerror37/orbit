# Local copy of the Android CI (build + emulator smoke test) for a Windows PC.
# Toolchain lives in D:\orbit-dev.
#   .\scripts\local-android-test.ps1            # build everything, boot emulator, run smoke test
#   .\scripts\local-android-test.ps1 -SkipBuild # reuse the last APK/relay/friend
#   .\scripts\local-android-test.ps1 -SkipRust  # Kotlin-only change: reuse the .so files, run gradle
#   .\scripts\local-android-test.ps1 -Port 5596 # emulator port (even); a busy one moves on to the next
# Other projects run emulators on this PC too: this only ever talks to the emulator it
# started itself (or one of ours kept with -KeepEmulator), by its serial.
#   .\scripts\local-android-test.ps1 -Avd orbit-ci-small   # 320x640 @160 dpi, like the CI emulator
param([switch]$SkipBuild, [switch]$SkipRust, [switch]$KeepEmulator, [string]$Avd = 'orbit-api34', [int]$Port = 5594)
# 'Continue': in Windows PowerShell 5.1, 'Stop' turns any stderr line of a native tool
# (cargo prints progress there) into a fatal error. Steps check $LASTEXITCODE instead.
$ErrorActionPreference = 'Continue'
$D    = 'D:\orbit-dev'
$Repo = Split-Path $PSScriptRoot -Parent
$env:JAVA_HOME        = "$D\jdk17"
$env:ANDROID_HOME     = "$D\android-sdk"
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:ANDROID_AVD_HOME = "$D\avd"
$env:GRADLE_USER_HOME = "$D\gradle-home"
$env:TEMP = "$D\tmp"; $env:TMP = $env:TEMP
$env:PYTHONUTF8 = '1'   # the smoke test's python helpers read UTF-8 screen dumps ("…" in labels)
New-Item -ItemType Directory -Force $env:TEMP | Out-Null
$env:ANDROID_NDK_HOME = (Get-ChildItem "$env:ANDROID_HOME\ndk" -Directory | Sort-Object Name | Select-Object -Last 1).FullName
$py = "$env:LOCALAPPDATA\Programs\Python\Python312"
$env:PATH = "$D\shims;$py;$env:JAVA_HOME\bin;$env:ANDROID_HOME\platform-tools;$env:ANDROID_HOME\emulator;$env:ANDROID_HOME\cmdline-tools\latest\bin;$D\gradle-8.11.1\bin;$env:USERPROFILE\.cargo\bin;$env:PATH"
$bash = 'C:\Program Files\Git\bin\bash.exe'
Set-Location $Repo
$timing = [ordered]@{}
function Step($name, [scriptblock]$b) {
  Write-Host "==> $name" -ForegroundColor Cyan
  $t = Get-Date; & $b
  if ($LASTEXITCODE -and $LASTEXITCODE -ne 0) { throw "$name failed ($LASTEXITCODE)" }
  $timing[$name] = [math]::Round(((Get-Date) - $t).TotalSeconds)
}

if (-not $SkipBuild) {
  # Same as scripts/build-android.sh, but the host library is orbit_core.dll on Windows.
  if (-not $SkipRust) { Step 'rust android libs' { cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 -P 26 -o android/app/src/main/jniLibs build --release -p orbit-core }
  Step 'kotlin bindings' {
    cargo build -p orbit-core
    cargo run -q -p uniffi-bindgen -- generate --library target/debug/orbit_core.dll --language kotlin --no-format --out-dir android/app/src/main/java
  } }
  # Two builds, like CI: the app, and a higher version number to update to.
  foreach ($v in @(@('102', 'orbit-next.apk'), @('101', 'orbit-test.apk'))) {
    $env:ORBIT_VERSION_CODE = $v[0]
    Step "gradle $($v[1])" {
      Push-Location android; try { gradle assembleDebug --stacktrace } finally { Pop-Location }
      if ($LASTEXITCODE -eq 0) { Copy-Item android\app\build\outputs\apk\debug\app-debug.apk $v[1] -Force }
    }
  }
  Step 'relay + friend' {
    cargo build -p orbit-relay
    cargo build -p orbit-core --example friend --no-default-features
  }
}

# Emulators: API 34 google_apis x86_64 like the CI runner. orbit-api34 is a
# Pixel 6 (1080x2400); orbit-ci-small matches CI's default 320x640 @160 dpi screen.
$avd = $Avd
if (-not (Test-Path "$env:ANDROID_AVD_HOME\$avd.ini")) {
  New-Item -ItemType Directory -Force $env:ANDROID_AVD_HOME | Out-Null
  $small = $avd -eq 'orbit-ci-small'
  'no' | avdmanager create avd -n $avd -k 'system-images;android-34;google_apis;x86_64' -d $(if ($small) { 'Nexus S' } else { 'pixel_6' }) --force
  if ($small) {
    $cfg = "$env:ANDROID_AVD_HOME\$avd.avd\config.ini"
    $keep = Get-Content $cfg | Where-Object { $_ -notmatch '^(hw\.lcd\.(width|height|density)|hw\.ramSize|disk\.dataPartition\.size|showDeviceFrame)=' }
    Set-Content $cfg -Encoding ascii ($keep + 'hw.lcd.width=320', 'hw.lcd.height=640', 'hw.lcd.density=160', 'hw.ramSize=2048', 'disk.dataPartition.size=6G', 'showDeviceFrame=no')
  }
}
function Get-Booted { $o = & cmd /c "adb shell getprop sys.boot_completed 2>nul"; return ("$o".Trim() -eq '1') }
$script:started = $false
Step 'boot emulator' {
  cmd /c "adb start-server >nul 2>nul"
  # Every adb call below, and in the smoke test, goes to this one emulator.
  function Test-Busy($p) { [bool](Get-NetTCPConnection -State Listen -LocalPort $p, ($p + 1) -ErrorAction SilentlyContinue) }
  $reuse = $false
  for ($p = $Port; $p -le 5680; $p += 2) {
    $env:ANDROID_SERIAL = "emulator-$p"
    if (-not (Test-Busy $p)) { break }
    $name = "$((& cmd /c "adb emu avd name 2>nul") | Select-Object -First 1)".Trim()
    if ($name -eq $avd -and (Get-Booted)) { $reuse = $true; break }
    Write-Host "port $p is in use, leaving it alone"
  }
  if ($p -gt 5680) { throw 'no free emulator port' }
  if ($reuse) { Write-Host "reusing our emulator ($avd, $env:ANDROID_SERIAL)" }
  else {
    Write-Host "starting $avd as $env:ANDROID_SERIAL"
    # Visible window so the run can be watched; emulator temp files go to D:.
    $script:emu = Start-Process emulator -PassThru -RedirectStandardOutput "$D\emulator.log" -RedirectStandardError "$D\emulator.err.log" `
      -ArgumentList "-avd $avd -port $p -no-snapshot -no-boot-anim -no-audio -gpu swiftshader_indirect -camera-back none"
    $script:started = $true
    $deadline = (Get-Date).AddMinutes(5)
    while (-not (Get-Booted)) {
      if ($script:emu.HasExited) { throw "emulator exited ($($script:emu.ExitCode)); see $D\emulator.log" }
      if ((Get-Date) -gt $deadline) { throw 'emulator did not boot in 5 min' }
      Start-Sleep 3
    }
  }
  foreach ($k in 'window_animation_scale','transition_animation_scale','animator_duration_scale') { adb shell settings put global $k 0 }
  $global:LASTEXITCODE = 0
}

Step 'smoke test' {
  Remove-Item -Recurse -Force smoke -ErrorAction SilentlyContinue
  # CI starts from a fresh emulator; a reused one still has the last run's app data.
  adb uninstall app.orbit *> $null; $global:LASTEXITCODE = 0
  $env:MSYS_NO_PATHCONV = '1'   # keep /sdcard/... paths as they are
  & $bash -lc "cd '$($Repo -replace '\\','/')' && scripts/android-smoke-test.sh orbit-test.apk orbit-next.apk 2>&1 | tee smoke-run.log; exit `${PIPESTATUS[0]}"
}

if ($script:started -and -not $KeepEmulator) { adb emu kill | Out-Null }
$timing.GetEnumerator() | ForEach-Object { '{0,-22} {1,5}s' -f $_.Key, $_.Value }
Get-ChildItem smoke\*.png | Select-Object -ExpandProperty FullName
