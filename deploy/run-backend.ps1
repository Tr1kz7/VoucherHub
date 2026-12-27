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
    & java.exe -jar $jar.FullName
    exit $LASTEXITCODE
} finally {
    Pop-Location
}
