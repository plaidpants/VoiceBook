# Stages everything, checks nothing private is about to be committed, commits and pushes.
#   .\commit.bat                      -> prompts for a message (Enter = default)
#   .\commit.bat -Message "text"      -> uses that message
#   .\commit.bat -NoPush              -> commit only
# If .git\COMMIT_MSG.txt exists (Claude writes one describing the changes) and no -Message is
# given, it's shown and used as the commit message, then renamed to COMMIT_MSG.used.txt.
param(
    [string]$Message,
    [switch]$NoPush
)

# Exit codes are checked explicitly; "Stop" would abort on git's normal stderr output.
$ErrorActionPreference = "Continue"
Set-Location $PSScriptRoot

function Fail($text) {
    Write-Host ""
    Write-Host $text -ForegroundColor Red
    exit 1
}

if (-not (Get-Command git -ErrorAction SilentlyContinue)) { Fail "git is not installed or not on PATH." }
git rev-parse --is-inside-work-tree *> $null
if ($LASTEXITCODE -ne 0) { Fail "This folder is not a git repository yet. Run the 'git init' / 'git remote add' steps from the README first." }

git add -A
if ($LASTEXITCODE -ne 0) { Fail "git add failed." }

# --- Safety checks on exactly what is staged -------------------------------------------------
$staged = @(git diff --cached --name-only)
if ($staged.Count -eq 0) {
    Write-Host "Nothing to commit - working tree clean." -ForegroundColor Yellow
    exit 0
}

$blocked = $staged | Where-Object {
    $_ -match '(^|/)local\.properties$' -or
    $_ -match '\.(jks|keystore|p12|pem|apk|aab)$' -or
    $_ -match '(^|/)(keystore|signing)\.properties$' -or
    $_ -match '^_backup_before_claude/' -or
    $_ -match '(^|/)build/'
}
if ($blocked) {
    git reset -q
    Fail ("Refusing to commit private or generated files:`n  " + ($blocked -join "`n  ") + "`nAdd them to .gitignore (or delete them) and run again.")
}

$secretHits = @(git grep --cached -I -n -E "hf_[A-Za-z0-9]{30,}|BEGIN (RSA |EC |OPENSSH )?PRIVATE KEY|storePassword|keyPassword" 2>$null)
if ($env:ANDROID_SERIAL) {
    $secretHits += @(git grep --cached -I -n -F $env:ANDROID_SERIAL 2>$null)
}
$secretHits = $secretHits | Where-Object { $_ -and $_ -notmatch '^commit\.ps1:' }
if ($secretHits) {
    git reset -q
    Fail ("Possible secret (token / key / device serial) in staged files:`n  " + ($secretHits -join "`n  "))
}

$big = $staged | Where-Object { (Test-Path $_) -and ((Get-Item $_).Length -gt 50MB) }
if ($big) {
    git reset -q
    Fail ("Files over 50 MB (GitHub limit is 100 MB, warns at 50):`n  " + ($big -join "`n  "))
}

# --- Commit ---------------------------------------------------------------------------------
Write-Host "Files to commit:" -ForegroundColor Cyan
git status --short

$msgFile = Join-Path $PSScriptRoot ".git\COMMIT_MSG.txt"
$useFile = $false
if (-not $Message -and (Test-Path $msgFile)) {
    Write-Host ""
    Write-Host "Prepared commit message (.git\COMMIT_MSG.txt):" -ForegroundColor Cyan
    Get-Content $msgFile -Encoding UTF8 | Write-Host
    Write-Host ""
    $answer = Read-Host "Use this message? [Y/n]"
    if ($answer -eq "" -or $answer -match '^[Yy]') { $useFile = $true }
}

if ($useFile) {
    git commit -F $msgFile
    if ($LASTEXITCODE -ne 0) { Fail "git commit failed." }
    Move-Item -Force $msgFile (Join-Path $PSScriptRoot ".git\COMMIT_MSG.used.txt")
} else {
if (-not $Message) {
    $default = "Media notification, gapless playback with sentence grouping, auto-follow scrolling, pinch zoom, DOCX support, Chatterbox voice cloning, stability fixes"
    Write-Host ""
    $Message = Read-Host "Commit message [Enter = '$default']"
    if (-not $Message) { $Message = $default }
}

git commit -m $Message
if ($LASTEXITCODE -ne 0) { Fail "git commit failed." }
}

if (-not $NoPush) {
    $branch = git rev-parse --abbrev-ref HEAD
    git push -u origin $branch
    if ($LASTEXITCODE -ne 0) { Fail "Commit saved locally, but git push failed (check your login / remote)." }
    Write-Host ""
    Write-Host "Committed and pushed to '$branch'." -ForegroundColor Green
} else {
    Write-Host ""
    Write-Host "Committed locally (not pushed)." -ForegroundColor Green
}
