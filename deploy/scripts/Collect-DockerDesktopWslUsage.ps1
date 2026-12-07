param(
    [string]$OutputPath = "deploy/reports/docker-storage-latest.json"
)

$ErrorActionPreference = "Stop"

function Convert-SizeToBytes {
    param([string]$SizeText)
    $match = [regex]::Match($SizeText.Trim(), '^([0-9]+(?:\.[0-9]+)?)\s*([KMGTP]?B)$', 'IgnoreCase')
    if (-not $match.Success) { return $null }
    try {
        $value = [decimal]::Parse($match.Groups[1].Value, [Globalization.CultureInfo]::InvariantCulture)
        switch ($match.Groups[2].Value.ToUpperInvariant()) {
            "KB" { return [long]($value * 1KB) }
            "MB" { return [long]($value * 1MB) }
            "GB" { return [long]($value * 1GB) }
            "TB" { return [long]($value * 1TB) }
            "PB" { return [long]($value * 1PB) }
            default { return [long]$value }
        }
    } catch {
        return $null
    }
}

function Get-DockerSystemDfSummary {
    $summary = @{
        imagesBytes = $null
        containersBytes = $null
        volumesBytes = $null
        buildCacheBytes = $null
        estimatedUsedBytes = $null
    }
    $fields = @{
        "Images" = "imagesBytes"
        "Containers" = "containersBytes"
        "Local Volumes" = "volumesBytes"
        "Build Cache" = "buildCacheBytes"
    }
    try {
        $raw = docker system df --format '{{json .}}' 2>$null
        if ($LASTEXITCODE -ne 0 -or -not $raw) { return $summary }
        $rows = $raw | ForEach-Object { $_ | ConvertFrom-Json }
        $seen = @{}
        foreach ($row in $rows) {
            $field = $fields[[string]$row.Type]
            if ($null -eq $field) { continue }
            if ($seen.ContainsKey($field)) {
                $summary[$field] = $null
                continue
            }
            $seen[$field] = $true
            $summary[$field] = Convert-SizeToBytes ([string]$row.Size)
        }
        if (@($rows).Count -eq $fields.Count -and
            $null -ne $summary.imagesBytes -and $null -ne $summary.containersBytes -and
            $null -ne $summary.volumesBytes -and $null -ne $summary.buildCacheBytes) {
            $summary.estimatedUsedBytes = [long]([decimal]$summary.imagesBytes + $summary.containersBytes +
                $summary.volumesBytes + $summary.buildCacheBytes)
        }
    } catch {
        return $summary
    }
    return $summary
}

function Get-DockerWslUsage {
    $result = @{
        dockerWslUsedBytes = $null
        dockerWslTotalBytes = $null
        dockerWslUsageRate = $null
    }

    function Try-ParseDfLine {
        param([string]$Line)
        if ([string]::IsNullOrWhiteSpace($Line)) {
            return $null
        }
        $sanitized = ($Line -replace '[^\x20-\x7E]', ' ').Trim()
        $match = [regex]::Match($sanitized, '^\S+\s+(\d+)\s+(\d+)\s+\d+\s+(\d+)%\s+')
        if (-not $match.Success) {
            return $null
        }
        $total = [long]$match.Groups[1].Value
        $used = [long]$match.Groups[2].Value
        $usePercent = [long]$match.Groups[3].Value
        if ($total -le 0 -or $used -gt $total -or $usePercent -gt 100) {
            return $null
        }
        return @{
            total = $total
            used = $used
            usageRate = [double]$usePercent / 100.0
        }
    }

    function Try-GetDistroUsage {
        param(
            [string]$Distro,
            [string]$Path
        )
        try {
            $dfOutput = wsl.exe -d $Distro -- df -P -B1 $Path 2>$null
            if ($LASTEXITCODE -ne 0 -or -not $dfOutput) {
                return $null
            }
            return Try-ParseDfLine -Line ($dfOutput | Select-Object -Last 1)
        } catch {
            return $null
        }
    }

    try {
        $availableDistros = @()
        try {
            $listedDistros = wsl.exe -l -q 2>$null
            if ($LASTEXITCODE -eq 0) {
                $availableDistros = @($listedDistros | ForEach-Object { ($_ -replace '\x00', '').Trim() } | Where-Object { $_ })
            }
        } catch {
            $availableDistros = @()
        }
        $distroCandidates = @("DockerDesktopWSL", "docker-desktop-data", "docker-desktop")
        foreach ($distro in $distroCandidates) {
            if ($availableDistros.Count -gt 0 -and -not ($availableDistros -contains $distro)) {
                continue
            }
            foreach ($path in @("/var/lib/docker", "/mnt/wsl/docker-desktop-data/data/docker")) {
                $usage = Try-GetDistroUsage -Distro $distro -Path $path
                if ($null -ne $usage) {
                    $result.dockerWslUsedBytes = [long]$usage.used
                    $result.dockerWslTotalBytes = [long]$usage.total
                    $result.dockerWslUsageRate = [double]$usage.usageRate
                    return $result
                }
            }
        }
    } catch {
    }

    $candidatePaths = @(
        "$env:DOCKER_DESKTOP_WSL_VHD",
        "E:\WSL\DockerDesktopWSL\disk\docker_data.vhdx",
        "$env:LOCALAPPDATA\Docker\wsl\disk\docker_data.vhdx",
        "$env:LOCALAPPDATA\Docker\wsl\data\ext4.vhdx",
        "$env:APPDATA\Docker\wsl\disk\docker_data.vhdx",
        "C:\ProgramData\DockerDesktop\vm-data\DockerDesktop.vhdx"
    )
    try {
        $driveCandidates = Get-PSDrive -PSProvider FileSystem | Select-Object -ExpandProperty Root
        foreach ($root in $driveCandidates) {
            if ([string]::IsNullOrWhiteSpace($root)) {
                continue
            }
            $candidatePaths += (Join-Path $root "WSL\DockerDesktopWSL\disk\docker_data.vhdx")
        }
    } catch {
    }
    foreach ($path in $candidatePaths) {
        if ([string]::IsNullOrWhiteSpace($path)) { continue }
        try {
            if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { continue }
            $file = Get-Item -LiteralPath $path
            if ($file.Length -gt 0) {
                $result.dockerWslUsedBytes = [long]$file.Length
                return $result
            }
        } catch {
        }
    }
    return $result
}

function Get-KafkaVolumeBytes {
    $volumePath = "\\wsl$\docker-desktop-data\data\docker\volumes"
    try {
        $targets = Get-ChildItem -LiteralPath $volumePath -Directory -Force |
            Where-Object { $_.Name -like "*kafka*" -or $_.Name -like "*kraft*" }
        if (-not $targets) { return $null }
        $total = 0L
        foreach ($dir in $targets) {
            Get-ChildItem -LiteralPath $dir.FullName -Recurse -File -Force | ForEach-Object {
                $total = [long]($total + $_.Length)
            }
        }
        return $total
    } catch {
        return $null
    }
}

$outputDir = Split-Path -Path $OutputPath -Parent
if (-not [string]::IsNullOrWhiteSpace($outputDir) -and -not (Test-Path $outputDir)) {
    New-Item -ItemType Directory -Path $outputDir -Force | Out-Null
}

$dfSummary = Get-DockerSystemDfSummary
$dockerWslUsage = Get-DockerWslUsage
$dockerWslBytes = $dockerWslUsage.dockerWslUsedBytes
$kafkaBytes = Get-KafkaVolumeBytes
if ($null -eq $dockerWslBytes) {
    $dockerWslBytes = $dfSummary.estimatedUsedBytes
}

$report = [ordered]@{
    schemaVersion = 2
    ts = (Get-Date).ToString("yyyy-MM-ddTHH:mm:ssK")
    dockerWslBytes = $dockerWslBytes
    dockerWslUsedBytes = $dockerWslBytes
    dockerWslTotalBytes = $dockerWslUsage.dockerWslTotalBytes
    dockerWslUsageRate = $dockerWslUsage.dockerWslUsageRate
    kafkaBytes = $kafkaBytes
    imagesBytes = $dfSummary.imagesBytes
    containersBytes = $dfSummary.containersBytes
    volumesBytes = $dfSummary.volumesBytes
    buildCacheBytes = $dfSummary.buildCacheBytes
}

$report | ConvertTo-Json -Depth 5 | Set-Content -Path $OutputPath -Encoding UTF8
Write-Host "Docker storage report written to $OutputPath"
