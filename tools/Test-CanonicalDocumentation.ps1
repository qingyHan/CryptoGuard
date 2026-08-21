[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'

$repoRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$documentRoot = Join-Path $repoRoot 'document'
$expectedDirectories = @(
    '00-阅读指南',
    '01-项目总览',
    '02-系统架构',
    '03-数据体系',
    '04-模块源码',
    '05-核心链路',
    '06-AI与模型工程',
    '07-工程与运维',
    '08-质量保障',
    '09-学习路径',
    '10-面试指南',
    '11-附录'
)

$errors = [System.Collections.Generic.List[string]]::new()
$warnings = [System.Collections.Generic.List[string]]::new()
$documents = [System.Collections.Generic.List[System.IO.FileInfo]]::new()

function Get-RepoRelativePath {
    param([string]$Path)

    # System.IO.Path.GetRelativePath is unavailable in Windows PowerShell 5.1's
    # .NET Framework. All audited paths are inside the repository, so a
    # normalized prefix removal is sufficient and remains compatible with pwsh
    # on macOS/Linux.
    $normalizedRoot = [System.IO.Path]::GetFullPath($repoRoot).TrimEnd([char[]]@('/', '\'))
    $normalizedPath = [System.IO.Path]::GetFullPath($Path)
    $rootWithSeparator = $normalizedRoot + [System.IO.Path]::DirectorySeparatorChar
    if ($normalizedPath.StartsWith($rootWithSeparator, [System.StringComparison]::OrdinalIgnoreCase)) {
        return $normalizedPath.Substring($rootWithSeparator.Length)
    }
    return $normalizedPath
}

function Add-DocError {
    param([string]$Path, [string]$Message)
    $relative = Get-RepoRelativePath $Path
    $errors.Add("${relative}: $Message")
}

if (-not (Test-Path -LiteralPath (Join-Path $documentRoot 'README.md') -PathType Leaf)) {
    $errors.Add('document/README.md: missing root documentation index')
} else {
    $documents.Add((Get-Item -LiteralPath (Join-Path $documentRoot 'README.md')))
}

# Deliberately enumerate only the canonical allowlist. document/其他 and legacy
# directories are neither read nor traversed by this verifier.
foreach ($directoryName in $expectedDirectories) {
    $directoryPath = Join-Path $documentRoot $directoryName
    if (-not (Test-Path -LiteralPath $directoryPath -PathType Container)) {
        $errors.Add("document/${directoryName}: missing canonical directory")
        continue
    }
    $readmePath = Join-Path $directoryPath 'README.md'
    if (-not (Test-Path -LiteralPath $readmePath -PathType Leaf)) {
        $errors.Add("document/${directoryName}/README.md: missing directory index")
    }
    foreach ($file in Get-ChildItem -LiteralPath $directoryPath -File -Filter '*.md' | Sort-Object Name) {
        $documents.Add($file)
    }
}

foreach ($file in $documents) {
    $content = Get-Content -LiteralPath $file.FullName -Raw
    $lines = @(Get-Content -LiteralPath $file.FullName)

    if ([string]::IsNullOrWhiteSpace($content)) {
        Add-DocError $file.FullName 'empty Markdown file'
        continue
    }
    if (-not ($lines | Where-Object { $_ -match '^#\s+\S' })) {
        Add-DocError $file.FullName 'missing level-1 heading'
    }

    $fenceCount = @($lines | Where-Object { $_ -match '^\s*(```|~~~)' }).Count
    if (($fenceCount % 2) -ne 0) {
        Add-DocError $file.FullName "unbalanced fenced code blocks ($fenceCount fence lines)"
    }

    if ($content -match '\|\s*planned\s*\|' -or $content -match '计划文档') {
        Add-DocError $file.FullName 'stale planned marker remains in canonical navigation'
    }

    foreach ($pattern in @(
        '-----BEGIN (RSA |EC |OPENSSH )?PRIVATE KEY-----',
        '\bsk-[A-Za-z0-9]{20,}\b',
        '\bBearer\s+eyJ[A-Za-z0-9_-]{20,}'
    )) {
        if ($content -match $pattern) {
            Add-DocError $file.FullName "possible secret material matched pattern: $pattern"
        }
    }

    if ($file.Name -ne 'README.md') {
        if ($lines.Count -lt 7 -or $lines[0] -ne '---') {
            Add-DocError $file.FullName 'missing YAML front matter'
        } else {
            $frontMatterEnd = -1
            for ($index = 1; $index -lt $lines.Count; $index++) {
                if ($lines[$index] -eq '---') {
                    $frontMatterEnd = $index
                    break
                }
            }
            if ($frontMatterEnd -lt 1) {
                Add-DocError $file.FullName 'front matter is not terminated'
            } else {
                $frontMatter = @($lines[1..($frontMatterEnd - 1)])
                $statusLine = $frontMatter | Where-Object { $_ -match '^status:\s*(\S+)\s*$' } | Select-Object -First 1
                if (-not $statusLine) {
                    Add-DocError $file.FullName 'front matter has no status'
                } elseif ($statusLine -notmatch '^status:\s*(canonical|runtime-pending|draft|legacy-review)\s*$') {
                    Add-DocError $file.FullName "unsupported status: $statusLine"
                }
                if (-not ($frontMatter | Where-Object { $_ -match '^verified_at:\s*\d{4}-\d{2}-\d{2}\s*$' })) {
                    Add-DocError $file.FullName 'front matter has no valid verified_at date'
                }
                if (-not ($frontMatter | Where-Object { $_ -match '^scope:\s*\S' })) {
                    Add-DocError $file.FullName 'front matter has no scope'
                }

                $sourceIndex = [Array]::IndexOf($frontMatter, 'source_refs:')
                $sourceRefs = [System.Collections.Generic.List[string]]::new()
                if ($sourceIndex -ge 0) {
                    for ($sourceLineIndex = $sourceIndex + 1; $sourceLineIndex -lt $frontMatter.Count; $sourceLineIndex++) {
                        $sourceLine = $frontMatter[$sourceLineIndex]
                        if ($sourceLine -match '^\s{2}-\s+(.+?)\s*$') {
                            $sourceRefs.Add($Matches[1].Trim('"', "'"))
                            continue
                        }
                        if ($sourceLine -match '^\S') { break }
                    }
                }
                if ($sourceRefs.Count -eq 0) {
                    Add-DocError $file.FullName 'front matter has no source_refs'
                }
                foreach ($sourceRef in $sourceRefs) {
                    $normalizedSource = $sourceRef.Replace('\', '/')
                    if ($normalizedSource -match '(^|/)document/其他(/|$)' -or $normalizedSource -match '^document/其他(/|$)') {
                        Add-DocError $file.FullName 'source_refs must not reference document/其他'
                        continue
                    }
                    if ([System.IO.Path]::IsPathRooted($sourceRef)) {
                        Add-DocError $file.FullName "source_ref must be repository-relative: $sourceRef"
                        continue
                    }
                    $sourcePath = Join-Path $repoRoot $sourceRef
                    if (-not (Test-Path -LiteralPath $sourcePath)) {
                        Add-DocError $file.FullName "source_ref does not exist: $sourceRef"
                    }
                }
            }
        }
    }

    $linkMatches = [regex]::Matches($content, '!?(?<!\\)\[[^\]]*\]\((?<target>[^)]+)\)')
    foreach ($linkMatch in $linkMatches) {
        $target = $linkMatch.Groups['target'].Value.Trim().Trim('<', '>')
        if ($target -match '^(https?://|mailto:|#|data:)' -or [string]::IsNullOrWhiteSpace($target)) { continue }
        $target = ($target -split '#', 2)[0]
        if ([string]::IsNullOrWhiteSpace($target)) { continue }
        try { $target = [System.Uri]::UnescapeDataString($target) } catch {}
        $normalizedTarget = $target.Replace('\', '/')
        if ($normalizedTarget -match '(^|/)其他(/|$)') {
            Add-DocError $file.FullName "link must not target excluded directory: $target"
            continue
        }
        if ([System.IO.Path]::IsPathRooted($target)) {
            $resolvedTarget = Join-Path $repoRoot $target.TrimStart('/', '\')
        } else {
            $resolvedTarget = Join-Path $file.DirectoryName $target
        }
        if (-not (Test-Path -LiteralPath $resolvedTarget)) {
            Add-DocError $file.FullName "broken relative link: $target"
        }
    }
}

Write-Output ("Canonical documentation audit: directories={0}, markdown={1}, errors={2}, warnings={3}" -f $expectedDirectories.Count, $documents.Count, $errors.Count, $warnings.Count)
foreach ($warning in $warnings) { Write-Warning $warning }
if ($errors.Count -gt 0) {
    foreach ($item in $errors) { Write-Output "[FAIL] $item" }
    exit 1
}

Write-Output '[PASS] canonical documentation structure, metadata, sources, links, fences, status markers and secret patterns'
