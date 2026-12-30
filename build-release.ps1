param([switch]$IncludeDeviceChecks)
$ErrorActionPreference = 'Stop'

function Test-DianReleaseCertificate {
    param([string]$Report)
    $expected = (Get-Content -LiteralPath (Join-Path $PSScriptRoot 'scripts/production-cert.sha256') -Raw).Trim()
    $signers = [regex]::Matches($Report, '(?i)certificate SHA-256 digest:\s*([0-9a-f]{64})\b')
    if ($expected -notmatch '^[0-9a-f]{64}$' -or $signers.Count -eq 0 -or
        $Report -notmatch '(?m)^Number of signers: 1\s*$' -or
        -not $Report.Contains('v2 scheme (APK Signature Scheme v2): true')) {
        throw 'Expected one release signer with an APK v2 signature'
    }
    foreach ($signer in $signers) {
        if ($signer.Groups[1].Value -ne $expected) { throw 'APK certificate differs from build 18' }
    }
}

# Keep the existing local APK name and prepare the three matching GitHub
# assets from the very same verified build. Nothing is uploaded here.
function Write-DianReleaseAssets {
    param([string]$Apk, $Metadata)
    $element = $Metadata.elements[0]
    $versionName = [string]$element.versionName
    $versionCode = [long]$element.versionCode
    if ($Metadata.variantName -ne 'release' -or $Metadata.applicationId -ne 'fr.kdns.weiyun.dormmonitor' -or
        $Metadata.elements.Count -ne 1 -or $versionCode -le 0 -or $versionName -notmatch '^[0-9]+(\.[0-9]+){1,3}$') {
        throw 'Invalid release metadata'
    }
    $directory = Join-Path (Split-Path -Parent $Apk) "publish/v$versionName.$versionCode"
    New-Item -ItemType Directory -Force -Path $directory | Out-Null
    $name = "dian-$versionName.apk"
    $asset = Join-Path $directory $name
    Copy-Item -LiteralPath $Apk -Destination $asset -Force
    $digest = (Get-FileHash -LiteralPath $asset -Algorithm SHA256).Hash.ToLowerInvariant()
    $update = [ordered]@{
        packageName = $Metadata.applicationId
        versionName = $versionName
        versionCode = $versionCode
        apkName = $name
        sha256 = $digest
    }
    $encoding = [Text.UTF8Encoding]::new($false)
    [IO.File]::WriteAllText((Join-Path $directory 'update.json'), ($update | ConvertTo-Json) + "`n", $encoding)
    [IO.File]::WriteAllText((Join-Path $directory 'SHA256SUMS.txt'), "$digest  $name`n", $encoding)
    Write-Output "Release assets: $directory"
}

$required = @('JAVA_HOME', 'ANDROID_HOME', 'DORM_RELEASE_KEYSTORE', 'DORM_RELEASE_STORE_PASSWORD', 'DORM_RELEASE_KEY_ALIAS', 'DORM_RELEASE_KEY_PASSWORD')
foreach ($name in $required) {
    if (-not [Environment]::GetEnvironmentVariable($name)) { throw "Missing environment variable: $name" }
}
$source = $PSScriptRoot
$staging = Join-Path ([IO.Path]::GetTempPath()) ('dorm-release-' + [Guid]::NewGuid().ToString('N'))
$staging = [IO.Path]::GetFullPath($staging)
$tempRoot = [IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\') + '\'
if (-not $staging.StartsWith($tempRoot, [StringComparison]::OrdinalIgnoreCase)) { throw 'Invalid build staging directory' }
New-Item -ItemType Directory -Path $staging | Out-Null
& {
    robocopy $source $staging /E /XD .git .gradle .idea .kotlin build dist __pycache__ /XF local.properties *.keystore *.jks *.p12 *.pfx *.pem *.key .env* /NFL /NDL /NJH /NJS /NP | Out-Null
    if ($LASTEXITCODE -ge 8) { throw 'Failed to stage Android project' }
    Push-Location $staging
    try {
        $tasks = @(':app:assembleRelease', ':app:testReleaseUnitTest', ':app:lintRelease')
        if ($IncludeDeviceChecks) { $tasks += ':app:assembleReleaseAndroidTest' }
        & ./gradlew.bat @tasks --quiet
        if ($LASTEXITCODE -ne 0) { throw 'Android build or checks failed' }
    } finally { Pop-Location }
    $apkDir = Join-Path $staging 'app/build/outputs/apk/release'
    $metadata = Get-Content -LiteralPath (Join-Path $apkDir 'output-metadata.json') -Raw | ConvertFrom-Json
    $version = $metadata.elements[0].versionName -replace '[^A-Za-z0-9._-]', '_'
    $output = Join-Path $source 'app/build/outputs/apk/release'
    New-Item -ItemType Directory -Force -Path $output | Out-Null
    $apk = Join-Path $output "dorm-electric-$version.apk"
    $builtApk = Join-Path $apkDir $metadata.elements[0].outputFile
    $tools = Get-ChildItem -LiteralPath (Join-Path $env:ANDROID_HOME 'build-tools') -Directory | Sort-Object Name -Descending
    $signer = Join-Path $tools[0].FullName 'apksigner.bat'
    $report = & $signer verify --verbose --print-certs $builtApk
    if ($LASTEXITCODE -ne 0) { throw 'APK signature verification failed' }
    Test-DianReleaseCertificate -Report ($report -join "`n")
    Copy-Item -LiteralPath $builtApk -Destination $apk -Force
    Write-DianReleaseAssets -Apk $apk -Metadata $metadata
    $reports = Join-Path $source 'app/build/verification'
    New-Item -ItemType Directory -Force -Path $reports | Out-Null
    Copy-Item -LiteralPath (Join-Path $staging 'app/build/test-results/testReleaseUnitTest') -Destination $reports -Recurse -Force
    Get-ChildItem -LiteralPath (Join-Path $staging 'app/build/reports') -Filter 'lint-results-release*' | Copy-Item -Destination $reports
    if ($IncludeDeviceChecks) {
        Copy-Item -LiteralPath (Join-Path $staging 'app/build/outputs/apk/androidTest/release/app-release-androidTest.apk') -Destination (Join-Path $reports 'visual-verification.apk')
    }
    Write-Output "Release APK: $apk"
    Get-FileHash -LiteralPath $apk -Algorithm SHA256
}
Write-Output "Build workspace and diagnostic reports: $staging"
