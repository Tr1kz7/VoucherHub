param([switch]$Build)

$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot
$envFile = Join-Path $PSScriptRoot '.env'
$values = @{}
foreach ($line in Get-Content -LiteralPath $envFile) {
    if ($line -match '^([A-Z_]+)=(.*)$') {
        $values[$Matches[1]] = $Matches[2]
    }
}
foreach ($key in 'MYSQL_PASSWORD', 'REDIS_PASSWORD') {
    if (-not $values[$key]) {
        throw "Missing $key in $envFile"
    }
}

$env:MYSQL_URL = 'jdbc:mysql://127.0.0.1:3307/hmdp?serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false&characterEncoding=UTF-8'
$env:MYSQL_USERNAME = 'hmdp'
$env:MYSQL_PASSWORD = $values['MYSQL_PASSWORD']
$env:REDIS_HOST = '127.0.0.1'
$env:REDIS_PORT = '6379'
$env:REDIS_PASSWORD = $values['REDIS_PASSWORD']
$env:ROCKETMQ_NAME_SERVER = '127.0.0.1:9876'
$env:SERVER_PORT = '8081'
$env:HMDP_UPLOAD_DIR = Join-Path $PSScriptRoot 'data/images'

foreach ($key in 'SMTP_ENABLED', 'SMTP_HOST', 'SMTP_PORT', 'SMTP_SSL', 'SMTP_USERNAME', 'SMTP_PASSWORD',
                 'SMTP_TEST_RECIPIENT', 'VOUCHER_PUBLISH_TOKEN') {
    if ($values.ContainsKey($key)) {
        [Environment]::SetEnvironmentVariable($key, $values[$key], 'Process')
    }
}

Push-Location -LiteralPath $repo
try {
    if ($Build) {
        & mvn.cmd -DskipTests package
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }
    $jar = Get-ChildItem -LiteralPath 'target' -Filter 'hm-dianping-*.jar' |
        Where-Object Name -NotMatch '(sources|javadoc|tests)\.jar$' |
        Sort-Object LastWriteTime -Descending |
        Select-Object -First 1
    if (-not $jar) {
        throw 'Backend jar is missing. Run this script with -Build.'
    }
    $health = 'http://127.0.0.1:8092/health'
    function Get-MockSmsHealth {
        try { return Invoke-RestMethod -Uri $health -TimeoutSec 1 }
        catch { return $null }
    }
    $mockHealth = Get-MockSmsHealth
    if ($mockHealth.service -eq 'hmdp-mock-sms' -and $mockHealth.statusLookup -ne $true) {
        throw 'An older Mock SMS instance is listening on port 8092. Stop it and rerun this script.'
    }
    if ($mockHealth.service -ne 'hmdp-mock-sms') {
        $mock = Start-Process -FilePath node.exe -ArgumentList 'mock-sms/server.mjs' -WorkingDirectory $repo -WindowStyle Hidden -PassThru
        for ($i = 0; $i -lt 12 -and !$mock.HasExited; $i++) {
            Start-Sleep -Milliseconds 250
            $mockHealth = Get-MockSmsHealth
            if ($mockHealth.service -eq 'hmdp-mock-sms' -and $mockHealth.statusLookup -eq $true) { break }
        }
        if ($mockHealth.service -ne 'hmdp-mock-sms' -or $mockHealth.statusLookup -ne $true) {
            throw 'Mock SMS unavailable. Check Node.js and port 8092.'
        }
    }
    Write-Host 'Mock SMS inbox: http://127.0.0.1:8092/'
    & java.exe -jar $jar.FullName
    exit $LASTEXITCODE
} finally {
    Pop-Location
}
