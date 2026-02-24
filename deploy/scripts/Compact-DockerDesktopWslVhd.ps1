param(
    [string]$VhdPath = "",
    [switch]$ShutdownWsl = $true
)

$ErrorActionPreference = "Stop"

function Resolve-VhdPath {
    param([string]$InputPath)
    if ($InputPath -and (Test-Path -LiteralPath $InputPath)) {
        return (Resolve-Path -LiteralPath $InputPath).Path
    }

    $candidates = @()
    if ($env:DOCKER_DESKTOP_WSL_VHD_PATH) {
        $candidates += $env:DOCKER_DESKTOP_WSL_VHD_PATH
    }
    $candidates += "E:\WSL\DockerDesktopWSL\disk\docker_data.vhdx"
    $candidates += "$env:LOCALAPPDATA\Docker\wsl\data\ext4.vhdx"

    foreach ($candidate in $candidates) {
        if ($candidate -and (Test-Path -LiteralPath $candidate)) {
            return (Resolve-Path -LiteralPath $candidate).Path
        }
    }
    return $null
}

function Test-IsAdmin {
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = New-Object Security.Principal.WindowsPrincipal($identity)
    return $principal.IsInRole([Security.Principal.WindowsBuiltinRole]::Administrator)
}

function Invoke-DiskPartCompact {
    param([string]$Path)
    $escaped = $Path.Replace('"', '""')
    $script = @(
        "select vdisk file=""$escaped""",
        "attach vdisk readonly",
        "compact vdisk",
        "detach vdisk"
    )
    $tmp = Join-Path $env:TEMP "docker-vhd-compact-$(Get-Date -Format 'yyyyMMddHHmmss').txt"
    $script | Set-Content -LiteralPath $tmp -Encoding ASCII
    try {
        diskpart /s $tmp
    } finally {
        Remove-Item -LiteralPath $tmp -Force -ErrorAction SilentlyContinue
    }
}

$resolvedPath = Resolve-VhdPath -InputPath $VhdPath
if (-not $resolvedPath) {
    Write-Error "Cannot find DockerDesktopWSL VHDX file. Provide -VhdPath or set DOCKER_DESKTOP_WSL_VHD_PATH."
}

if ($ShutdownWsl) {
    Write-Host "[compact] Shutting down WSL to release VHD lock ..."
    wsl --shutdown | Out-Null
    Start-Sleep -Seconds 2
}

$before = (Get-Item -LiteralPath $resolvedPath).Length
Write-Host ("[compact] VHD path: {0}" -f $resolvedPath)
Write-Host ("[compact] Size before: {0:N2} GB" -f ($before / 1GB))

if (-not (Test-IsAdmin)) {
    Write-Warning "Administrator privileges are required for VHD compact."
    Write-Warning "Run this script in an elevated PowerShell window."
    exit 1
}

$optimizeVhdCmd = Get-Command Optimize-VHD -ErrorAction SilentlyContinue
if ($optimizeVhdCmd) {
    Write-Host "[compact] Using Optimize-VHD ..."
    Optimize-VHD -Path $resolvedPath -Mode Full
} else {
    Write-Host "[compact] Optimize-VHD not found, fallback to diskpart compact ..."
    Invoke-DiskPartCompact -Path $resolvedPath
}

$after = (Get-Item -LiteralPath $resolvedPath).Length
$reclaimed = [Math]::Max(0, $before - $after)
Write-Host ("[compact] Size after : {0:N2} GB" -f ($after / 1GB))
Write-Host ("[compact] Reclaimed  : {0:N2} GB" -f ($reclaimed / 1GB))
