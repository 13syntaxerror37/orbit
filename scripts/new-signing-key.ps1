# Makes the key every Orbit APK for phones is signed with. Run ONCE, on your own PC:
#   powershell -ExecutionPolicy Bypass -File scripts\new-signing-key.ps1
# The key stays in D:\orbit-dev\signing, outside the repository. keytool asks for the
# password itself: it is never saved, shown or passed on by this script.
param([string]$Dir = 'D:\orbit-dev\signing', [string]$Jdk = 'D:\orbit-dev\jdk17')
$ErrorActionPreference = 'Stop'
$key = Join-Path $Dir 'orbit-release.p12'
$cer = Join-Path $Dir 'orbit-release.cer'
$fingerprint = Join-Path $Dir 'orbit-release.sha256'
$keytool = Join-Path $Jdk 'bin\keytool.exe'

if (Test-Path $key) { throw "There already is a key: $key. A new one would stop every phone from updating, so nothing was changed." }
New-Item -ItemType Directory -Force $Dir | Out-Null

Write-Host 'Choose a long random password (20+ characters) and save it in your password manager first.' -ForegroundColor Cyan
Write-Host 'keytool asks for it twice now. Nothing shows while you type or paste.'
& $keytool -genkeypair -storetype PKCS12 -keystore $key -alias orbit -keyalg RSA -keysize 4096 -validity 18250 -dname 'CN=Orbit'
if ($LASTEXITCODE -ne 0 -or -not (Test-Path $key)) { throw 'No key was made.' }

Write-Host ''
Write-Host 'Once more, to check the password opens the key.' -ForegroundColor Cyan
for ($i = 1; ; $i++) {
  & $keytool -exportcert -keystore $key -storetype PKCS12 -alias orbit -file $cer
  if ($LASTEXITCODE -eq 0) { break }
  if ($i -eq 3) { throw "That password doesn't open $key. If you can't find the right one, delete that file and start again (only while no phone has an app signed with it)." }
  Write-Host 'That did not open it, try again.' -ForegroundColor Yellow
}
$sha = (Get-FileHash $cer -Algorithm SHA256).Hash.ToLower()
[IO.File]::WriteAllText($fingerprint, $sha)

Write-Host ''
Write-Host "Key:                 $key" -ForegroundColor Green
Write-Host "Certificate SHA-256: $sha" -ForegroundColor Green
Write-Host ''
Write-Host 'Now back it up, offline:' -ForegroundColor Yellow
Write-Host "  1. Copy $key to a USB stick kept somewhere safe. Never to GitHub, cloud storage or chat."
Write-Host '  2. Keep the password in your password manager, not next to the file.'
Write-Host 'Losing either one means everyone has to uninstall and reinstall Orbit.'
