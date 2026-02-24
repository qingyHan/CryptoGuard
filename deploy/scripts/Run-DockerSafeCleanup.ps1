param(
    [switch]$PruneStoppedContainers = $true,
    [switch]$PruneDanglingImages = $true,
    [switch]$PruneBuildCache = $true,
    [switch]$PruneUnusedVolumes = $false,
    [switch]$CompactWslVhd = $false,
    [string]$VhdPath = "",
    [switch]$ConfirmAll = $false
)

$ErrorActionPreference = "Stop"

function Invoke-Step {
    param(
        [string]$Name,
        [scriptblock]$Action
    )
    Write-Host "[cleanup] $Name ..."
    & $Action
}

function Require-Confirm {
    param([string]$Message)
    if ($ConfirmAll) { return $true }
    $answer = Read-Host "$Message (y/N)"
    return ($answer -eq "y" -or $answer -eq "Y")
}

Write-Host "Before cleanup:"
docker system df

if ($PruneStoppedContainers -and (Require-Confirm "Prune stopped containers?")) {
    Invoke-Step "prune stopped containers" { docker container prune -f | Out-Host }
}

if ($PruneDanglingImages -and (Require-Confirm "Prune dangling images?")) {
    Invoke-Step "prune dangling images" { docker image prune -f | Out-Host }
}

if ($PruneBuildCache -and (Require-Confirm "Prune build cache?")) {
    Invoke-Step "prune build cache" { docker builder prune -f | Out-Host }
}

if ($PruneUnusedVolumes -and (Require-Confirm "Prune unused volumes? (Risky)")) {
    Invoke-Step "prune unused volumes" { docker volume prune -f | Out-Host }
}

if ($CompactWslVhd -and (Require-Confirm "Compact DockerDesktopWSL VHD now? (Requires Administrator)")) {
    $compactScript = Join-Path $PSScriptRoot "Compact-DockerDesktopWslVhd.ps1"
    if (Test-Path -LiteralPath $compactScript) {
        Invoke-Step "compact DockerDesktopWSL VHD" {
            if ($VhdPath) {
                powershell -ExecutionPolicy Bypass -File $compactScript -VhdPath $VhdPath
            } else {
                powershell -ExecutionPolicy Bypass -File $compactScript
            }
        }
    } else {
        Write-Warning "compact script not found: $compactScript"
    }
}

Write-Host "After cleanup:"
docker system df
