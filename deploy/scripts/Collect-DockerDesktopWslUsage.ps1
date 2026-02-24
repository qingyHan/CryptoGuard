param(
    [string]$OutputPath = "deploy/reports/docker-storage-latest.json"
)

$ErrorActionPreference = "Stop"

function Convert-SizeToBytes {
    param([string]$SizeText)
    if ([string]::IsNullOrWhiteSpace($SizeText)) { return 0L }
    $normalized = $SizeText.Trim()
    $match = [regex]::Match($normalized, '([\d\.]+)\s*([KMGTP]?B)')
    if (-not $match.Success) { return 0L }
    $value = [double]$match.Groups[1].Value
    $unit = $match.Groups[2].Value.ToUpper()
    switch ($unit) {
        "KB" { return [long]($value * 1KB) }
        "MB" { return [long]($value * 1MB) }
        "GB" { return [long]($value * 1GB) }
        "TB" { return [long]($value * 1TB) }
        default { return [long]$value }
    }
}

function Get-DockerSystemDfSummary {
    $raw = docker system df --format '{{json .}}' 2>$null
    if (-not $raw) {
        return @{
            imagesBytes = 0
            containersBytes = 0
            volumesBytes = 0
            buildCacheBytes = 0
        }
    }
    $rows = $raw | ForEach-Object { $_ | ConvertFrom-Json }
    $imagesBytes = 0L
    $containersBytes = 0L
    $volumesBytes = 0L
    $buildCacheBytes = 0L
    foreach ($row in $rows) {
        $type = [string]$row.Type
        $sizeBytes = Convert-SizeToBytes([string]$row.Size)
        switch ($type) {
            "Images" { $imagesBytes = $sizeBytes }
            "Containers" { $containersBytes = $sizeBytes }
            "Local Volumes" { $volumesBytes = $sizeBytes }
            "Build Cache" { $buildCacheBytes = $sizeBytes }
        }
    }
    return @{
        imagesBytes = $imagesBytes
        containersBytes = $containersBytes
        volumesBytes = $volumesBytes
        buildCacheBytes = $buildCacheBytes
    }
}

function Get-DockerWslUsage {
    $result = @{
        dockerWslUsedBytes = 0L
        dockerWslTotalBytes = 0L
        dockerWslUsageRate = 0.0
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
        if ($total -le 0 -or $used -lt 0) {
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
            $dfLine = wsl.exe -d $Distro -- sh -lc "df -B1 $Path 2>/dev/null | tail -1" 2>$null
            if (-not $dfLine) {
                return $null
            }
            return Try-ParseDfLine -Line ($dfLine | Out-String)
        } catch {
            return $null
        }
    }

    try {
        $availableDistros = @()
        try {
            $availableDistros = wsl.exe -l -q 2>$null | ForEach-Object { $_.Trim() } | Where-Object { $_ }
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
                if ($usage -ne $null -and [long]$usage.used -gt 0) {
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
        if (-not [string]::IsNullOrWhiteSpace($path) -and (Test-Path $path)) {
            $size = (Get-Item $path).Length
            if ($size -gt 0) {
                $result.dockerWslUsedBytes = [long]$size
                $result.dockerWslTotalBytes = 0L
                $result.dockerWslUsageRate = 0.0
                return $result
            }
        }
    }
    return $result
}

function Get-KafkaVolumeBytes {
    $volumePath = "\\wsl$\docker-desktop-data\data\docker\volumes"
    if (-not (Test-Path $volumePath)) {
        return 0L
    }
    $targets = Get-ChildItem -Path $volumePath -Directory -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -like "*kafka*" -or $_.Name -like "*kraft*" }
    $total = 0L
    foreach ($dir in $targets) {
        try {
            $size = (Get-ChildItem -Path $dir.FullName -Recurse -File -ErrorAction SilentlyContinue |
                Measure-Object -Property Length -Sum).Sum
            if ($size) { $total += [long]$size }
        } catch {
        }
    }
    return $total
}

$outputDir = Split-Path -Path $OutputPath -Parent
if (-not [string]::IsNullOrWhiteSpace($outputDir) -and -not (Test-Path $outputDir)) {
    New-Item -ItemType Directory -Path $outputDir -Force | Out-Null
}

$dfSummary = Get-DockerSystemDfSummary
$dockerWslUsage = Get-DockerWslUsage
$dockerWslBytes = [long]$dockerWslUsage.dockerWslUsedBytes
$kafkaBytes = Get-KafkaVolumeBytes
if ([long]$dockerWslBytes -le 0) {
    $estimatedTotal = [long]$dfSummary.imagesBytes + [long]$dfSummary.containersBytes + [long]$dfSummary.volumesBytes + [long]$dfSummary.buildCacheBytes
    if ($estimatedTotal -gt 0) {
        $dockerWslBytes = $estimatedTotal
        if ([long]$dockerWslUsage.dockerWslUsedBytes -le 0) {
            $dockerWslUsage.dockerWslUsedBytes = $dockerWslBytes
        }
        if ([long]$dockerWslUsage.dockerWslTotalBytes -le 0) {
            # 总容量未知，不再伪造 100% 占用率
            $dockerWslUsage.dockerWslTotalBytes = 0L
            $dockerWslUsage.dockerWslUsageRate = 0.0
        }
    }
}

$report = [ordered]@{
    ts = (Get-Date).ToString("yyyy-MM-ddTHH:mm:ssK")
    dockerWslBytes = $dockerWslBytes
    dockerWslUsedBytes = [long]$dockerWslUsage.dockerWslUsedBytes
    dockerWslTotalBytes = [long]$dockerWslUsage.dockerWslTotalBytes
    dockerWslUsageRate = [double]$dockerWslUsage.dockerWslUsageRate
    kafkaBytes = $kafkaBytes
    imagesBytes = $dfSummary.imagesBytes
    containersBytes = $dfSummary.containersBytes
    volumesBytes = $dfSummary.volumesBytes
    buildCacheBytes = $dfSummary.buildCacheBytes
}

$report | ConvertTo-Json -Depth 5 | Set-Content -Path $OutputPath -Encoding UTF8
Write-Host "Docker storage report written to $OutputPath"
