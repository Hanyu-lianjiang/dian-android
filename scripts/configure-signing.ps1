# One-time setup on the original signing computer. Requires JDK 21 and GitHub CLI.
$ErrorActionPreference = 'Stop'
if ($env:GH_HOST -and $env:GH_HOST -ne 'github.com') { throw 'Use GitHub.com for the production signing environment' }
$repo = 'Hanyu-lianjiang/dian-android'
$environment = 'android-release'
$keystore = $env:DORM_RELEASE_KEYSTORE
$alias = $env:DORM_RELEASE_KEY_ALIAS
$names = @('DORM_RELEASE_KEY_ALIAS', 'DORM_RELEASE_STORE_PASSWORD', 'DORM_RELEASE_KEY_PASSWORD')
foreach ($name in @('JAVA_HOME', 'DORM_RELEASE_KEYSTORE') + $names) {
    if (![Environment]::GetEnvironmentVariable($name)) { throw "Missing local variable $name" }
}
$path = (Get-Item -LiteralPath $keystore -ErrorAction Stop).FullName
if ((Get-Item -LiteralPath $path).Length -gt 36864) { throw 'The encoded keystore exceeds the GitHub secret size limit' }

# Authenticate the local certificate before sending any value to the fixed private environment.
$cert = [IO.Path]::GetTempFileName()
try {
    $keytool = Join-Path $env:JAVA_HOME 'bin/keytool'
    & $keytool -exportcert -keystore $path -alias $alias -storepass:env DORM_RELEASE_STORE_PASSWORD -file $cert
    if ($LASTEXITCODE -ne 0) { throw 'Could not export the local public certificate' }
    $expected = (Get-Content -LiteralPath (Join-Path $PSScriptRoot 'production-cert.sha256') -Raw).Trim()
    if ((Get-FileHash -LiteralPath $cert -Algorithm SHA256).Hash -ne $expected) {
        throw 'Wrong release certificate. No secrets were uploaded.'
    }
} finally { [IO.File]::Delete($cert) }

$gh = (Get-Command gh -CommandType Application | Select-Object -First 1).Source
& $gh api "repos/$repo/environments/$environment" --silent
if ($LASTEXITCODE -ne 0) { throw "Create the $environment environment and check GitHub CLI permissions first" }

function Set-DianSigningSecret {
    param([string]$Name, [string]$Value)
    # Write UTF-8 directly to stdin. No arguments, clipboard or intermediate files contain the value.
    $start = [Diagnostics.ProcessStartInfo]::new()
    $start.FileName = $gh
    $start.Arguments = "secret set $Name --repo $repo --env $environment"
    $start.UseShellExecute = $false
    $start.RedirectStandardInput = $true
    $proc = [Diagnostics.Process]::Start($start)
    try {
        $bytes = [Text.Encoding]::UTF8.GetBytes($Value)
        $proc.StandardInput.BaseStream.Write($bytes, 0, $bytes.Length)
        $proc.StandardInput.Close()
        $proc.WaitForExit()
        if ($proc.ExitCode -ne 0) { throw "Failed to set $Name. Correct the error and rerun the script." }
    } finally { $proc.Dispose() }
}

foreach ($name in $names) { Set-DianSigningSecret $name ([Environment]::GetEnvironmentVariable($name)) }
Set-DianSigningSecret 'DORM_RELEASE_KEYSTORE_BASE64' ([Convert]::ToBase64String([IO.File]::ReadAllBytes($path)))
Write-Output 'Configured android-release. Test sign mode before publishing.'
