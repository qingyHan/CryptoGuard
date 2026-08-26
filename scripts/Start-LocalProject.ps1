[CmdletBinding()]
param(
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$Arguments
)

$ErrorActionPreference = "Stop"
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$bash = Get-Command bash -ErrorAction SilentlyContinue

if ($null -eq $bash) {
    throw "未找到 bash。Windows 请安装 Git Bash，或在 WSL 中执行 ./scripts/start-local.sh。"
}

Push-Location $repoRoot
try {
    & $bash.Source "./scripts/start-local.sh" @Arguments
    $exitCode = $LASTEXITCODE
}
finally {
    Pop-Location
}

if ($exitCode -ne 0) {
    exit $exitCode
}
