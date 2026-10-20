param(
    [switch] $LiveOnly,
    [switch] $Assemble
)

$ErrorActionPreference = "Stop"
$projectRoot = Split-Path -Parent $PSScriptRoot
$driveLetter = @("Y", "X", "W", "V") |
    Where-Object { -not (Test-Path -LiteralPath "${_}:\") } |
    Select-Object -First 1
if (-not $driveLetter) {
    throw "没有可用于 Gradle 测试的临时盘符"
}

if (-not $env:JAVA_HOME) {
    $jdk = Get-ChildItem -LiteralPath "C:\Program Files\Microsoft" -Directory -Filter "jdk-17*" -ErrorAction SilentlyContinue |
        Sort-Object Name -Descending |
        Select-Object -First 1
    if ($jdk) {
        $env:JAVA_HOME = $jdk.FullName
    }
}
if (-not $env:JAVA_HOME -or -not (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME "bin\java.exe"))) {
    throw "需要 JDK 17；请先设置 JAVA_HOME"
}

$env:Path = (Join-Path $env:JAVA_HOME "bin") + ";" + $env:Path

& subst "${driveLetter}:" $projectRoot
if ($LASTEXITCODE -ne 0) {
    throw "无法创建临时盘符 ${driveLetter}:"
}

Push-Location "${driveLetter}:\"
try {
    # The mapped project path stays ASCII-safe; reuse the shared Gradle cache.
    $env:GRADLE_USER_HOME = Join-Path ([Environment]::GetFolderPath("UserProfile")) ".gradle"
    $env:ANDROID_USER_HOME = "${driveLetter}:\.android-build"
    $env:TEMP = "${driveLetter}:\.gradle-tmp"
    $env:TMP = $env:TEMP
    New-Item -ItemType Directory -Force -Path $env:TEMP,$env:ANDROID_USER_HOME | Out-Null

    if (-not $env:ANDROID_HOME) {
        $sdk = Join-Path ([Environment]::GetFolderPath("LocalApplicationData")) "Android\Sdk"
        if (Test-Path -LiteralPath $sdk) { $env:ANDROID_HOME = $sdk }
    }

    # Reuse the developer's established debug signing identity so an APK built
    # through this ASCII-path helper can update the version already on-device.
    $systemDebugKey = Join-Path ([Environment]::GetFolderPath("UserProfile")) ".android\debug.keystore"
    if (Test-Path -LiteralPath $systemDebugKey) {
        Copy-Item -LiteralPath $systemDebugKey -Destination (Join-Path $env:ANDROID_USER_HOME "debug.keystore") -Force
    }

    $arguments = @("testDebugUnitTest", "--no-daemon")
    if ($LiveOnly) {
        if ($env:YIDONG_LIVE_TEST -ne "1") {
            throw "-LiveOnly 需要先设置 YIDONG_LIVE_TEST=1"
        }
        $arguments += @("--tests", "*LiveMarketSmokeTest*", "--rerun-tasks")
    }
    if ($Assemble) {
        $arguments += "assembleDebug"
    }
    & .\gradlew.bat @arguments
    if ($LASTEXITCODE -ne 0) {
        throw "Gradle 测试失败，退出码 $LASTEXITCODE"
    }
} finally {
    Pop-Location
    & subst "${driveLetter}:" /D
}
