# Signs the build GitHub tested with the key on this PC, and publishes it to phones:
#   powershell -ExecutionPolicy Bypass -File scripts\sign-release.ps1
# GitHub (the "Android test APK" workflow with "publish" ticked) leaves an unsigned candidate
# on the test-build-candidate release. Phones only accept what is signed here.
# apksigner asks for the password itself: it is never saved, shown or passed on by this script.
# Uploading uses the GitHub sign-in git already has on this PC.
param([string]$Dir = 'D:\orbit-dev\signing', [string]$Jdk = 'D:\orbit-dev\jdk17', [string]$Sdk = 'D:\orbit-dev\android-sdk')
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'   # the progress bar makes PowerShell 5.1 downloads crawl
[Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
$Repo = '13syntaxerror37/orbit'
$Api = "https://api.github.com/repos/$Repo"
$Download = "https://github.com/$Repo/releases/download"
$Headers = @{ 'User-Agent' = 'orbit-release'; Accept = 'application/vnd.github+json' }

# $null when it doesn't exist; any other trouble stops the script.
function Get-Json($url, $with = $Headers) {
  try { $r = Invoke-WebRequest -UseBasicParsing -Uri $url -Headers $with }
  catch { if ($_.Exception.Response -and [int]$_.Exception.Response.StatusCode -eq 404) { return $null }; throw }
  $text = if ($r.Content -is [byte[]]) { [Text.Encoding]::UTF8.GetString($r.Content) } else { $r.Content }
  return $text | ConvertFrom-Json
}

# Package name and build number, read from the APK itself.
function Get-ApkInfo($aapt, $apk) {
  $line = & $aapt dump badging $apk | Select-Object -First 1
  if ($line -notmatch "^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'") { throw "Can't read $apk" }
  return [pscustomobject]@{ Package = $Matches[1]; Code = [long]$Matches[2]; Name = $Matches[3] }
}

function Get-SignerSha256($apksigner, $apk) {
  $out = & $apksigner verify --print-certs $apk
  if ($LASTEXITCODE -ne 0) { throw "The signature on $apk doesn't check out." }
  $certs = @($out | ForEach-Object { if ($_ -match 'certificate SHA-256 digest: ([0-9a-f]{64})') { $Matches[1] } } | Select-Object -Unique)
  if ($certs.Count -ne 1) { throw "Expected one signer on $apk, found $($certs.Count)." }
  return $certs[0]
}

# The sign-in git uses for github.com. Kept in memory only.
function Get-GitHubAuth {
  $cred = "protocol=https`nhost=github.com`n" | git credential fill
  $token = $cred | ForEach-Object { if ($_ -match '^password=(.+)$') { $Matches[1] } }
  if (-not $token) { throw 'git has no GitHub sign-in on this PC. Run "git push" once and sign in, then try again.' }
  return $Headers + @{ Authorization = "Bearer $token" }
}

# Everything is uploaded to a draft first, so phones go from the old build to the new one in one step.
function Publish-Release($auth, $commit, $title, $body, $files) {
  $json = 'application/json; charset=utf-8'
  $new = @{ tag_name = 'test-build'; target_commitish = $commit; name = $title; body = $body; draft = $true; prerelease = $true } | ConvertTo-Json
  $draft = Invoke-RestMethod -Method Post -Uri "$Api/releases" -Headers $auth -ContentType $json -Body ([Text.Encoding]::UTF8.GetBytes($new))
  try {
    foreach ($f in $files) {
      $up = "https://uploads.github.com/repos/$Repo/releases/$($draft.id)/assets?name=$(Split-Path $f -Leaf)"
      Invoke-RestMethod -Method Post -Uri $up -Headers $auth -ContentType 'application/octet-stream' -InFile $f | Out-Null
    }
  } catch {
    Invoke-RestMethod -Method Delete -Uri "$Api/releases/$($draft.id)" -Headers $auth | Out-Null
    throw
  }
  $old = Get-Json "$Api/releases/tags/test-build" $auth
  if ($old) { Invoke-RestMethod -Method Delete -Uri "$Api/releases/$($old.id)" -Headers $auth | Out-Null }
  if (Get-Json "$Api/git/ref/tags/test-build" $auth) { Invoke-RestMethod -Method Delete -Uri "$Api/git/refs/tags/test-build" -Headers $auth | Out-Null }
  try { Invoke-RestMethod -Method Patch -Uri "$Api/releases/$($draft.id)" -Headers $auth -ContentType $json -Body '{"draft":false}' | Out-Null }
  catch { Write-Warning "The old build is gone but the new one is still a draft. Open https://github.com/$Repo/releases and press Publish on it."; throw }
}

# --- Tools and key
$key = Join-Path $Dir 'orbit-release.p12'
$fingerprint = Join-Path $Dir 'orbit-release.sha256'
$lastFile = Join-Path $Dir 'last-signed.txt'
if (-not (Test-Path $key) -or -not (Test-Path $fingerprint)) { throw "No signing key in $Dir. Run scripts\new-signing-key.ps1 once (or put your backup there)." }
$env:JAVA_HOME = $Jdk
$env:PATH = "$Jdk\bin;$env:PATH"
$tools = (Get-ChildItem "$Sdk\build-tools" -Directory | Sort-Object { [version]($_.Name -replace '-.*') } | Select-Object -Last 1).FullName
$apksigner = "$tools\apksigner.bat"

# --- The candidate
$rel = Get-Json "$Api/releases/tags/test-build-candidate"
if (-not $rel) { throw 'Nothing to sign. Run the "Android test APK" workflow on GitHub with "publish" ticked first.' }
$commit = $rel.target_commitish
if ($commit -notmatch '^[0-9a-f]{40}$') { throw "The candidate doesn't say which commit it was built from." }
$info = Get-Json "$Download/test-build-candidate/version.json"
$work = Join-Path ([IO.Path]::GetTempPath()) "orbit-sign-$PID"
New-Item -ItemType Directory -Force $work | Out-Null
try {
  $in = Join-Path $work 'candidate.apk'
  Write-Host "Downloading build $($info.version_code)..."
  Invoke-WebRequest -UseBasicParsing -Uri "$Download/test-build-candidate/orbit-test.apk" -Headers $Headers -OutFile $in
  if ((Get-FileHash $in -Algorithm SHA256).Hash -ne $info.sha256) { throw "The download doesn't match its checksum. Try again." }
  $apkInfo = Get-ApkInfo "$tools\aapt2.exe" $in
  if ($apkInfo.Package -ne 'app.orbit' -or $apkInfo.Code -ne $info.version_code) { throw "This isn't the Orbit build it says it is ($($apkInfo.Package) $($apkInfo.Code))." }
  $live = Get-Json "$Download/test-build/version.json"
  if ($live -and $live.version_code -ge $apkInfo.Code) { throw "Build $($live.version_code) is already published, so phones would ignore build $($apkInfo.Code)." }

  # --- What are you about to vouch for?
  Write-Host ''
  Write-Host "Build $($apkInfo.Code), made $($rel.published_at) from commit $commit" -ForegroundColor Cyan
  $last = if (Test-Path $lastFile) { (Get-Content $lastFile -TotalCount 1).Trim() }
  if ($last) {
    $cmp = Get-Json "$Api/compare/$last...$commit"
    if ($cmp) {
      Write-Host "$($cmp.total_commits) change(s) since the last build you signed ($($cmp.status)):"
      $cmp.commits | ForEach-Object { Write-Host "  $($_.sha.Substring(0,7)) $($_.commit.author.name): $(($_.commit.message -split "`n")[0])" }
    } else { Write-Warning "The last build you signed ($last) is no longer on GitHub. Don't sign unless you know why." }
    Write-Host "  https://github.com/$Repo/compare/$last...$commit"
  } else { Write-Host "  https://github.com/$Repo/commits/$commit" }
  Write-Host ''
  Write-Host "Phones will trust this build because you sign it. If you didn't ask for it, or a change looks unfamiliar, stop here." -ForegroundColor Yellow
  if ((Read-Host "Type the build number ($($apkInfo.Code)) to sign it") -ne "$($apkInfo.Code)") { Write-Host 'Nothing was signed or published.'; return }

  # --- Sign and check
  $apk = Join-Path $work 'orbit-test.apk'
  Write-Host 'apksigner now asks for the password of your signing key. Nothing shows while you type or paste.'
  & $apksigner sign --ks $key --ks-type PKCS12 --ks-key-alias orbit --v4-signing-enabled false --out $apk $in
  if ($LASTEXITCODE -ne 0 -or -not (Test-Path $apk)) { throw 'Signing failed. Nothing was published.' }
  if ((Get-SignerSha256 $apksigner $apk) -ne (Get-Content $fingerprint -TotalCount 1).Trim()) { throw 'Signed with a different key than orbit-release.sha256 says. Nothing was published.' }
  $sha = (Get-FileHash $apk -Algorithm SHA256).Hash.ToLower()
  $json = '{{"version_code":{0},"version_name":"{1}","apk":"orbit-test.apk","size":{2},"sha256":"{3}"}}' -f $apkInfo.Code, $apkInfo.Name, (Get-Item $apk).Length, $sha
  $manifest = Join-Path $work 'version.json'
  [IO.File]::WriteAllText($manifest, "$json`n")   # no byte-order mark: the app couldn't read it

  # --- Publish
  Write-Host 'Signed. Uploading to the test-build release...'
  $body = "Built from $commit, which passed the emulator smoke test, and signed offline with Orbit's permanent key.`n" +
    "Already have Orbit? Open it and tap Update.`n" +
    "Install on Android 8+ (allow `"Install unknown apps`"). On first launch enter your name and your relay's onion address; see scripts/run-relay-onion.md."
  Publish-Release (Get-GitHubAuth) $commit 'Orbit test build' $body @($apk, $manifest)
  [IO.File]::WriteAllText($lastFile, $commit)
  Write-Host "Published build $($apkInfo.Code): $Download/test-build/orbit-test.apk" -ForegroundColor Green
} finally { Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue }
