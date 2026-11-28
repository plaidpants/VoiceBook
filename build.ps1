param(
    [switch]$Test,
    [switch]$Install,
    # adb serial of the device to install to. Defaults to the ANDROID_SERIAL environment
    # variable (which adb also reads); leave both unset when only one device is connected.
    [string]$Device = $env:ANDROID_SERIAL
)

$ErrorActionPreference = "Stop"

$ProjectDir = $PSScriptRoot
# Android Studio's bundled JDK. Override with the ANDROID_STUDIO_JBR environment variable.
$JbrPath = if ($env:ANDROID_STUDIO_JBR) { $env:ANDROID_STUDIO_JBR } else { "C:\Program Files\Android\Android Studio1\jbr" }
if (Test-Path $JbrPath) {
    $env:JAVA_HOME = $JbrPath
} elseif (-not $env:JAVA_HOME) {
    throw "Could not find Android Studio JBR at '$JbrPath' and JAVA_HOME is not set."
}

# Prefer the project's Gradle wrapper; fall back to an already-downloaded Gradle 8.13.
$GradleBat = Join-Path $ProjectDir "gradlew.bat"
if (-not (Test-Path $GradleBat)) {
    $GradleBat = Get-ChildItem -Path "$env:USERPROFILE\.gradle\wrapper\dists\gradle-8.13-bin" -Filter "gradle.bat" -Recurse -ErrorAction SilentlyContinue |
        Select-Object -First 1 -ExpandProperty FullName
}

if (-not $GradleBat) {
    throw "Could not find gradle.bat under '$env:USERPROFILE\.gradle\wrapper\dists\gradle-8.13-bin'."
}

$Tasks = @()
if ($Test) {
    $Tasks += "testDebugUnitTest"
}
$Tasks += "assembleDebug"

Write-Host "Using JAVA_HOME: $env:JAVA_HOME"
Write-Host "Using Gradle:    $GradleBat"
Write-Host "Running tasks:   $($Tasks -join ', ')"

& $GradleBat -p $ProjectDir @Tasks --no-daemon
if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
}

$ApkPath = Join-Path $ProjectDir "app\build\outputs\apk\debug\app-debug.apk"
Write-Host ""
Write-Host "APK built successfully: $ApkPath" -ForegroundColor Green

if ($Install) {
    $Adb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
    if (-not (Test-Path $Adb)) {
        throw "adb.exe not found at '$Adb'."
    }
    Write-Host "Installing APK via ADB..."
    $AdbArgs = @()
    if ($Device) { $AdbArgs += @("-s", $Device) }
    & $Adb @AdbArgs install -r $ApkPath
    if ($LASTEXITCODE -ne 0) {
        exit $LASTEXITCODE
    }
}
