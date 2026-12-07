[CmdletBinding(DefaultParameterSetName = 'Build')]
param(
    [Parameter(Mandatory, ParameterSetName = 'PrepareSigning')]
    [switch] $PrepareSigning,
    [Parameter(Mandatory, ParameterSetName = 'SignOnly')]
    [switch] $SignOnly,
    [Parameter(ParameterSetName = 'Build')]
    [switch] $Offline,
    [string] $ToolchainRoot = (Join-Path (Split-Path -Parent $PSScriptRoot) 'tmp/android-build-tools')
)

$ErrorActionPreference = 'Stop'
$toolchain = (Resolve-Path -LiteralPath $ToolchainRoot).Path
$env:JAVA_HOME = Join-Path $toolchain 'jdk-17.0.21.1+2'
$env:ANDROID_HOME = Join-Path $toolchain 'sdk'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:ANDROID_USER_HOME = Join-Path $toolchain 'sdk-user'
$env:GRADLE_USER_HOME = Join-Path $toolchain 'gradle-user'

$keytool = Join-Path $env:JAVA_HOME 'bin/keytool.exe'
$gradle = Join-Path $toolchain 'gradle-8.13/bin/gradle.bat'
$buildTools = Join-Path $env:ANDROID_HOME 'build-tools/35.0.0'
$apksigner = Join-Path $buildTools 'apksigner.bat'
$aapt2 = Join-Path $buildTools 'aapt2.exe'
$signingDirectory = Join-Path $PSScriptRoot '.signing'
$keyAlias = 'bms-monitor-eu'
$keyStore = Join-Path $signingDirectory 'bms-monitor-eu.p12'
$passwordFile = Join-Path $signingDirectory 'password.txt'

function Invoke-BuildTool {
    param([string] $Executable, [string[]] $Arguments)

    & $Executable @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "$(Split-Path -Leaf $Executable) failed with exit code $LASTEXITCODE."
    }
}

function Initialize-SigningKey {
    New-Item -ItemType Directory -Force -Path $signingDirectory | Out-Null
    $lockFile = Join-Path $signingDirectory 'key.lock'
    $lock = [IO.File]::Open($lockFile, 'OpenOrCreate', 'ReadWrite', 'None')
    try {
        if (Test-Path -LiteralPath $keyStore) {
            if (!(Test-Path -LiteralPath $passwordFile)) {
                throw 'The signing password file is missing. Restore it before using the existing key.'
            }
            Invoke-BuildTool $keytool @('-list', '-storetype', 'PKCS12', '-keystore', $keyStore,
                '-alias', $keyAlias, '-storepass:file', $passwordFile) | Out-Null
            return
        }

        if (!(Test-Path -LiteralPath $passwordFile)) {
            $random = [Security.Cryptography.RandomNumberGenerator]::Create()
            $passwordBytes = New-Object byte[] 32
            try {
                $random.GetBytes($passwordBytes)
                [IO.File]::WriteAllText($passwordFile, [Convert]::ToBase64String($passwordBytes), [Text.Encoding]::ASCII)
            } finally {
                [Array]::Clear($passwordBytes, 0, $passwordBytes.Length)
                $random.Dispose()
            }
        }

        $pendingKeyStore = Join-Path $signingDirectory ([Guid]::NewGuid().ToString() + '.p12')
        try {
            Invoke-BuildTool $keytool @('-genkeypair', '-storetype', 'PKCS12', '-keystore', $pendingKeyStore,
                '-alias', $keyAlias, '-keyalg', 'RSA', '-keysize', '3072', '-validity', '10000',
                '-dname', 'CN=BMS Monitor EU Local', '-storepass:file', $passwordFile, '-noprompt')
            [IO.File]::Move($pendingKeyStore, $keyStore)
        } finally {
            if (Test-Path -LiteralPath $pendingKeyStore) { Remove-Item -LiteralPath $pendingKeyStore }
        }
    } finally {
        $lock.Dispose()
    }
}

if ($PrepareSigning) {
    Initialize-SigningKey
    Write-Host 'Local APK signing key is ready.'
    return
}

if (!$SignOnly) {
    $tasks = @('-p', $PSScriptRoot, '--no-daemon', 'testDebugUnitTest', 'lintDebug', 'assembleRelease')
    if ($Offline) { $tasks += '--offline' }
    Invoke-BuildTool $gradle $tasks
}

$unsignedApk = Join-Path $PSScriptRoot 'app/build/outputs/apk/release/app-release-unsigned.apk'
if (!(Test-Path -LiteralPath $unsignedApk -PathType Leaf)) {
    throw "Unsigned APK missing at $unsignedApk"
}
Initialize-SigningKey

$dist = Join-Path $PSScriptRoot 'dist'
New-Item -ItemType Directory -Force -Path $dist | Out-Null
$apkName = 'BMS-Monitor-EU-1.6.apk'
$signedApk = Join-Path $dist $apkName
$manifest = Join-Path $dist 'build-manifest.json'
$staging = Join-Path $dist ([Guid]::NewGuid().ToString())
New-Item -ItemType Directory -Path $staging | Out-Null
$pendingApk = Join-Path $staging $apkName
$pendingManifest = Join-Path $staging 'build-manifest.json'

try {
    Invoke-BuildTool $apksigner @('sign', '--ks', $keyStore, '--ks-type', 'PKCS12', '--ks-key-alias', $keyAlias,
        '--ks-pass', "file:$passwordFile", '--v1-signing-enabled', 'true', '--v2-signing-enabled', 'true',
        '--v3-signing-enabled', 'true', '--v4-signing-enabled', 'false', '--out', $pendingApk, $unsignedApk)

    $verification = (Invoke-BuildTool $apksigner @('verify', '--min-sdk-version', '28', '--print-certs',
        '--verbose', $pendingApk)) -join "`n"
    $certificate = [regex]::Match($verification, '(?m)^Signer #1 certificate SHA-256 digest: ([0-9a-fA-F]{64})$')
    if (!$certificate.Success) { throw 'APK verification did not report a signer certificate.' }

    foreach ($scheme in @(@('1', '23'), @('2', '24'), @('3', '28'))) {
        $api = $scheme[1]
        $verification = (Invoke-BuildTool $apksigner @('verify', '--min-sdk-version', $api,
            '--max-sdk-version', $api, '--verbose', $pendingApk)) -join "`n"
        if ($verification -notmatch "(?m)^Verified using v$($scheme[0]) scheme .*: true$") {
            throw "APK signature scheme v$($scheme[0]) did not verify at API $api."
        }
    }

    $badging = (Invoke-BuildTool $aapt2 @('dump', 'badging', $pendingApk)) -join "`n"
    $packageInfo = [regex]::Match($badging, "(?m)^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'")
    if ($packageInfo.Groups[1].Value -ne 'com.bms.monitor.eu' -or
        $badging -notmatch "(?m)^minSdkVersion:'24'$" -or $badging -notmatch "(?m)^targetSdkVersion:'35'$") {
        throw 'APK package name or Android SDK versions differ from the expected values.'
    }

    $metadata = [ordered]@{
        apk = $apkName
        sha256 = (Get-FileHash -LiteralPath $pendingApk -Algorithm SHA256).Hash.ToLowerInvariant()
        sizeBytes = (Get-Item -LiteralPath $pendingApk).Length
        applicationId = $packageInfo.Groups[1].Value
        versionCode = [int] $packageInfo.Groups[2].Value
        versionName = $packageInfo.Groups[3].Value
        minSdk = 24
        targetSdk = 35
        signatureSchemes = @('v1', 'v2', 'v3')
        signatureVerifiedAtApi = 28
        signerCertificateSha256 = $certificate.Groups[1].Value.ToLowerInvariant()
    }
    [IO.File]::WriteAllText($pendingManifest, ($metadata | ConvertTo-Json) + "`n")
    Move-Item -LiteralPath $pendingApk -Destination $signedApk -Force
    Move-Item -LiteralPath $pendingManifest -Destination $manifest -Force
    Write-Host "Signed APK verified at API 28 and saved to $signedApk"
} finally {
    if (Test-Path -LiteralPath $pendingApk) { Remove-Item -LiteralPath $pendingApk }
    if (Test-Path -LiteralPath $pendingManifest) { Remove-Item -LiteralPath $pendingManifest }
    Remove-Item -LiteralPath $staging
}
