[CmdletBinding()]
param(
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$Arguments
)

$ErrorActionPreference = "Stop"
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$bashPath = $null

# 系统自带的 bash.exe 只是 WSL 启动器，无法看到 Windows npm/node。
# 优先使用与 Git 一起安装的 Bash；找不到时再回退到 PATH 中的 bash。
$git = Get-Command git.exe -ErrorAction SilentlyContinue
if ($null -ne $git) {
    $gitRoot = Split-Path (Split-Path $git.Source -Parent) -Parent
    $gitBash = Join-Path $gitRoot "bin\bash.exe"
    if (Test-Path -LiteralPath $gitBash) {
        $bashPath = $gitBash
    }
}
if ($null -eq $bashPath) {
    $bashCommand = Get-Command bash -ErrorAction SilentlyContinue
    if ($null -ne $bashCommand) {
        $bashPath = $bashCommand.Source
    }
}

if ($null -eq $bashPath) {
    throw "未找到可用的 Bash。Windows 请安装 Git Bash，或在 WSL 中执行 bash scripts/start-local.sh。"
}

Push-Location $repoRoot
try {
    & $bashPath "./scripts/start-local.sh" @Arguments
    $exitCode = $LASTEXITCODE
}
finally {
    Pop-Location
}

if ($exitCode -ne 0) {
    exit $exitCode
}
