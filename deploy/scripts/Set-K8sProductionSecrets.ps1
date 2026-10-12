#requires -Version 7.2

param(
    [string]$Context = "",
    [string]$ExpectedClusterServer = "",
    [string]$ExpectedNamespaceUid = "",
    [switch]$ClearWebhookCredentials,
    [switch]$ClearEmailCredentials,
    [switch]$ClearTelegramCredentials,
    [switch]$TakeOverExistingSecrets,
    [switch]$PrepareTokenRotation,
    [switch]$ActivateTokenRotation,
    [switch]$FinalizeTokenRotation,
    [switch]$RestartWorkloads,
    [switch]$Apply
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"
$Namespace = "crypto"
$RotationPhaseAnnotation = "crypto.guard/token-rotation-phase"
$RotationActivatedAtAnnotation = "crypto.guard/token-rotation-activated-at-epoch-ms"
$RotationFinalizedAtAnnotation = "crypto.guard/token-rotation-finalized-at-epoch-ms"
$JwtRefreshLifetimeMs = 604800000L

function Resolve-EnvironmentValue {
    param(
        [string]$Name,
        [string]$Default = ""
    )
    $value = [Environment]::GetEnvironmentVariable($Name)
    if ([string]::IsNullOrWhiteSpace($value)) {
        return $Default
    }
    return $value
}

function Clear-ApplicationSecretEnvironment {
    $secretNames = @(
        "JWT_SECRET",
        "JWT_SECRET_ROTATION",
        "MYSQL_ROOT_PASSWORD",
        "MYSQL_APP_PASSWORD",
        "MYSQL_MIGRATION_USER",
        "MYSQL_MIGRATION_PASSWORD",
        "CLICKHOUSE_PASSWORD",
        "REDIS_PASSWORD",
        "POSTGRES_PASSWORD",
        "COGNITION_PY_INTERNAL_TOKEN",
        "COGNITION_PY_INTERNAL_TOKEN_ROTATION",
        "COGNITION_PRINCIPAL_SIGNING_SECRET",
        "COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION",
        "PY_SIDECAR_INTERNAL_TOKEN",
        "PY_SIDECAR_INTERNAL_TOKEN_ROTATION",
        "JAVA_API_INTERNAL_TOKEN",
        "JAVA_API_INTERNAL_TOKEN_ROTATION",
        "APP_CONFIG_BOOTSTRAP_ADMIN_PASSWORD",
        "LLM_PRIMARY_BASE_URL",
        "LLM_PRIMARY_MODEL",
        "LLM_PRIMARY_API_KEY",
        "COGNITION_LLM_PRIMARY_KEY",
        "OPENAI_API_KEY",
        "LLM_SECONDARY_BASE_URL",
        "LLM_SECONDARY_MODEL",
        "LLM_SECONDARY_API_KEY",
        "COGNITION_LLM_SECONDARY_KEY",
        "ALERT_WEBHOOK_URL",
        "ALERT_WEBHOOK_SECRET",
        "ALERT_EMAIL_PROVIDER_URL",
        "ALERT_EMAIL_PROVIDER_SECRET",
        "ALERT_TELEGRAM_BOT_TOKEN",
        "ALERT_TELEGRAM_CHAT_ID",
        "GRAFANA_PASSWORD",
        "DRUID_MONITOR_PASSWORD"
    )
    foreach ($name in $secretNames) {
        [Environment]::SetEnvironmentVariable($name, $null, [EnvironmentVariableTarget]::Process)
    }
}

function Assert-SecretValue {
    param(
        [string]$Name,
        [string]$Value,
        [int]$MinLength
    )
    if ([string]::IsNullOrWhiteSpace($Value)) {
        throw "$Name is required"
    }
    if ($Value.Length -lt $MinLength) {
        throw "$Name must contain at least $MinLength characters"
    }
    if ($Value -match "(?i)example|changeme|replace[_-]?with|todo|\$\{") {
        throw "$Name contains a placeholder-like value"
    }
}

function Assert-RandomToken {
    param(
        [string]$Name,
        [string]$Value
    )
    Assert-SecretValue -Name $Name -Value $Value -MinLength 43
    if ($Value -notmatch "^[A-Za-z0-9_-]{43,128}$") {
        throw "$Name must contain 43 to 128 unpadded base64url characters"
    }
    $loweredValue = $Value.ToLowerInvariant()
    $knownWeakPatterns = @(
        "admin123456",
        "changeme",
        "replace_with",
        "local-dev",
        "local_dev",
        "local-placeholder",
        "default",
        "test-secret",
        "test_secret",
        "test-token",
        "test_token",
        "example"
    )
    foreach ($pattern in $knownWeakPatterns) {
        if ($loweredValue.Contains($pattern)) {
            throw "$Name contains a known weak development pattern"
        }
    }
    $uniqueCharacters = @($Value.ToCharArray() | Sort-Object -Unique).Count
    if ($uniqueCharacters -lt 12) {
        throw "$Name does not meet the minimum token diversity gate"
    }
}

function Assert-BooleanValue {
    param(
        [string]$Name,
        [string]$Value
    )
    if ($Value -notin @("true", "false")) {
        throw "$Name must be true or false"
    }
}

function Assert-HttpsUrl {
    param(
        [string]$Name,
        [string]$Value
    )
    $uri = $null
    if ($Value -match "[\x00-\x1F\x7F]" -or
        -not [uri]::TryCreate($Value, [System.UriKind]::Absolute, [ref]$uri) -or
        -not $uri.IsWellFormedOriginalString() -or
        $uri.Scheme -ne "https" -or
        [string]::IsNullOrWhiteSpace($uri.Host) -or
        $uri.HostNameType -eq [System.UriHostNameType]::Unknown -or
        -not [string]::IsNullOrEmpty($uri.UserInfo)) {
        throw "$Name must be a single-line https URL with a valid host and without userinfo"
    }
}

function Invoke-KubectlJson {
    param(
        [string[]]$Arguments,
        [System.Collections.IDictionary]$Payload
    )
    $json = $Payload | ConvertTo-Json -Depth 8 -Compress
    $json | & kubectl --context $Context @Arguments | Out-Host
    if ($LASTEXITCODE -ne 0) {
        throw "kubectl command failed: $($Arguments -join ' ')"
    }
}

function Get-ClusterEpochMs {
    $probe = [ordered]@{
        apiVersion = "v1"
        kind = "Secret"
        metadata = [ordered]@{
            generateName = "crypto-time-probe-"
            namespace = $Namespace
        }
        type = "Opaque"
    }
    $json = $probe | ConvertTo-Json -Depth 6 -Compress
    $createdJson = $json | & kubectl --context $Context create `
        --dry-run=server --validate=true -f - -o json 2>$null
    if ($LASTEXITCODE -ne 0) {
        throw "kubectl failed to obtain trusted API-server time"
    }
    $createdText = ($createdJson -join [Environment]::NewLine).Trim()
    if ([string]::IsNullOrWhiteSpace($createdText)) {
        throw "Kubernetes API-server time probe returned an empty response"
    }
    $created = $createdText | ConvertFrom-Json
    $timestamp = [string]$created.metadata.creationTimestamp
    $serverTime = [DateTimeOffset]::MinValue
    if (-not [DateTimeOffset]::TryParse($timestamp, [ref]$serverTime)) {
        throw "Kubernetes API-server time probe omitted metadata.creationTimestamp"
    }
    return $serverTime.ToUnixTimeMilliseconds()
}

function Assert-LiveConfigDisabled {
    param([string]$Name)
    $liveValue = & kubectl --context $Context get configmap crypto-config --namespace $Namespace `
        -o "jsonpath={.data.$Name}" 2>$null
    if ($LASTEXITCODE -ne 0 -or ($liveValue -join "").Trim() -cne "false") {
        throw "$Name must be false in the live crypto-config before credentials can be retired"
    }
}

function Assert-LiveConfigMatches {
    param(
        [string]$Name,
        [string]$ExpectedValue,
        [bool]$RequirePresent = $false
    )
    $configJson = & kubectl --context $Context get configmap crypto-config --namespace $Namespace `
        --ignore-not-found -o json 2>$null
    if ($LASTEXITCODE -ne 0) {
        throw "kubectl failed to inspect live crypto-config"
    }
    $configText = ($configJson -join [Environment]::NewLine).Trim()
    if ([string]::IsNullOrWhiteSpace($configText)) {
        if ($RequirePresent) {
            throw "live crypto-config is required to verify $Name"
        }
        return
    }
    $config = $configText | ConvertFrom-Json
    $data = $config.PSObject.Properties["data"]
    $actual = if ($null -eq $data) { $null } else { $data.Value.PSObject.Properties[$Name] }
    if ($null -eq $actual -or [string]$actual.Value -cne $ExpectedValue) {
        throw "$Name does not match the live crypto-config value"
    }
}

function Get-ExistingWorkloads {
    param([AllowEmptyCollection()][string[]]$Workloads = @())
    $existing = New-Object System.Collections.Generic.List[string]
    foreach ($workload in $Workloads) {
        $result = & kubectl --context $Context get $workload --namespace $Namespace `
            --ignore-not-found -o name 2>$null
        if ($LASTEXITCODE -ne 0) {
            throw "kubectl failed to inspect Secret-consuming workload $workload"
        }
        if (-not [string]::IsNullOrWhiteSpace(($result -join "").Trim())) {
            [void]$existing.Add($workload)
        }
    }
    return $existing.ToArray()
}

function Assert-SecretContract {
    param(
        [string]$Name,
        [System.Collections.IDictionary]$ExpectedValues = ([ordered]@{}),
        [string[]]$RequiredKeys = @(),
        [string[]]$AllowedKeys = @(),
        [string[]]$AbsentKeys = @(),
        [System.Collections.IDictionary]$ExpectedAnnotations = ([ordered]@{}),
        [string[]]$AbsentAnnotations = @(),
        [bool]$AllowMissing = $false
    )
    $verifiedJson = & kubectl --context $Context get secret $Name --namespace $Namespace `
        --ignore-not-found -o json 2>$null
    if ($LASTEXITCODE -ne 0) {
        throw "kubectl failed to verify Secret $Name"
    }
    $verifiedText = ($verifiedJson -join [Environment]::NewLine).Trim()
    if ([string]::IsNullOrWhiteSpace($verifiedText)) {
        if ($AllowMissing) {
            return
        }
        throw "Secret $Name is missing after reconciliation"
    }
    $verified = $verifiedText | ConvertFrom-Json
    $annotations = $verified.metadata.PSObject.Properties["annotations"]
    $labels = $verified.metadata.PSObject.Properties["labels"]
    if ($null -eq $annotations -or
        $null -eq $annotations.Value.PSObject.Properties["argocd.argoproj.io/sync-options"] -or
        $annotations.Value.'argocd.argoproj.io/sync-options' -cne "Prune=false") {
        throw "Secret $Name is missing the Argo Prune=false transition guard"
    }
    if ($null -eq $labels -or
        $null -eq $labels.Value.PSObject.Properties["app.kubernetes.io/managed-by"] -or
        $labels.Value.'app.kubernetes.io/managed-by' -cne "crypto-secret-materializer") {
        throw "Secret $Name is missing the materializer ownership label"
    }
    foreach ($entry in $ExpectedAnnotations.GetEnumerator()) {
        $actualAnnotation = $annotations.Value.PSObject.Properties[$entry.Key]
        if ($null -eq $actualAnnotation -or
            [string]$actualAnnotation.Value -cne [string]$entry.Value) {
            throw "Secret $Name annotation verification failed for $($entry.Key)"
        }
    }
    foreach ($annotationName in $AbsentAnnotations) {
        if ($null -ne $annotations.Value.PSObject.Properties[$annotationName]) {
            throw "Secret $Name still contains retired annotation $annotationName"
        }
    }
    $actualKeys = @()
    $dataProperty = $verified.PSObject.Properties["data"]
    if ($null -ne $dataProperty) {
        $actualKeys = @($dataProperty.Value.PSObject.Properties.Name)
    }
    foreach ($key in $RequiredKeys) {
        if ($actualKeys -cnotcontains $key) {
            throw "Secret $Name is missing required key $key"
        }
    }
    foreach ($entry in $ExpectedValues.GetEnumerator()) {
        $actualValue = $dataProperty.Value.PSObject.Properties[$entry.Key]
        $expectedBytes = [System.Text.Encoding]::UTF8.GetBytes([string]$entry.Value)
        $expectedBase64 = [Convert]::ToBase64String($expectedBytes)
        if ($null -eq $actualValue -or $actualValue.Value -cne $expectedBase64) {
            throw "Secret $Name value verification failed for key $($entry.Key)"
        }
    }
    foreach ($key in $AbsentKeys) {
        if ($actualKeys -ccontains $key) {
            throw "Secret $Name still contains explicitly retired key $key"
        }
    }
    if ($AllowedKeys.Count -gt 0) {
        foreach ($key in $actualKeys) {
            if ($AllowedKeys -cnotcontains $key) {
                throw "Secret $Name contains unmanaged key $key"
            }
        }
    }
}

function Get-SecretSnapshot {
    param([string]$Name)
    $currentJson = & kubectl --context $Context get secret $Name --namespace $Namespace `
        --ignore-not-found -o json 2>$null
    if ($LASTEXITCODE -ne 0) {
        throw "kubectl failed to inspect Secret $Name; absence was not assumed"
    }
    $currentText = ($currentJson -join [Environment]::NewLine).Trim()
    if ([string]::IsNullOrWhiteSpace($currentText)) {
        return [pscustomobject]@{
            Name = $Name
            Exists = $false
            Secret = $null
            Values = [ordered]@{}
            ResourceVersion = ""
        }
    }
    $secret = $currentText | ConvertFrom-Json
    $decoded = [ordered]@{}
    $data = $secret.PSObject.Properties["data"]
    if ($null -ne $data) {
        foreach ($property in $data.Value.PSObject.Properties) {
            try {
                $bytes = [Convert]::FromBase64String([string]$property.Value)
                $decoded[$property.Name] = [System.Text.Encoding]::UTF8.GetString($bytes)
            } catch {
                throw "Secret $Name contains invalid base64 data for key $($property.Name)"
            }
        }
    }
    $resourceVersionProperty = $secret.metadata.PSObject.Properties["resourceVersion"]
    if ($null -eq $resourceVersionProperty -or
        [string]::IsNullOrWhiteSpace([string]$resourceVersionProperty.Value)) {
        throw "Secret $Name is missing metadata.resourceVersion"
    }
    return [pscustomobject]@{
        Name = $Name
        Exists = $true
        Secret = $secret
        Values = $decoded
        ResourceVersion = [string]$resourceVersionProperty.Value
    }
}

function Assert-SecretOwnership {
    param([pscustomobject]$Snapshot)
    if (-not $Snapshot.Exists) {
        return
    }
    $Name = $Snapshot.Name
    $secret = $Snapshot.Secret
    $ownerReferencesProperty = $secret.metadata.PSObject.Properties["ownerReferences"]
    if ($null -ne $ownerReferencesProperty -and @($ownerReferencesProperty.Value).Count -gt 0) {
        throw "Secret $Name is controlled through ownerReferences and cannot be managed by this fallback"
    }
    $labelsProperty = $secret.metadata.PSObject.Properties["labels"]
    $annotationsProperty = $secret.metadata.PSObject.Properties["annotations"]
    $existingManager = ""
    if ($null -ne $labelsProperty -and
        $null -ne $labelsProperty.Value.PSObject.Properties["app.kubernetes.io/managed-by"]) {
        $existingManager = "$($labelsProperty.Value.'app.kubernetes.io/managed-by')"
    }
    if ($existingManager -ceq "crypto-secret-materializer") {
        return
    }
    if (-not $TakeOverExistingSecrets) {
        throw "not owned by crypto-secret-materializer: Secret $Name; use the explicit handoff procedure before -TakeOverExistingSecrets"
    }
    $trackingId = ""
    if ($null -ne $annotationsProperty -and
        $null -ne $annotationsProperty.Value.PSObject.Properties["argocd.argoproj.io/tracking-id"]) {
        $trackingId = "$($annotationsProperty.Value.'argocd.argoproj.io/tracking-id')"
    }
    $expectedTrackingId = "crypto-prod:/Secret:$Namespace/$Name"
    if ($trackingId -cne $expectedTrackingId) {
        throw "Secret $Name is not tracked by the exact Argo identity $expectedTrackingId and cannot be taken over"
    }
}

function Set-SecretValues {
    param(
        [pscustomobject]$Snapshot,
        [System.Collections.IDictionary]$StringData,
        [string[]]$RemoveKeys = @(),
        [string[]]$RetainKeys = @(),
        [System.Collections.IDictionary]$Annotations = ([ordered]@{}),
        [string[]]$RemoveAnnotations = @(),
        [bool]$Authoritative = $false,
        [bool]$CreateIfMissing = $true
    )
    $Name = $Snapshot.Name
    if (-not $Snapshot.Exists) {
        if (-not $CreateIfMissing) {
            return $false
        }
        $newSecret = [ordered]@{
            apiVersion = "v1"
            kind = "Secret"
            metadata = [ordered]@{
                name = $Name
                namespace = $Namespace
                annotations = [ordered]@{
                    "argocd.argoproj.io/sync-options" = "Prune=false"
                    "argocd.argoproj.io/compare-options" = "IgnoreExtraneous"
                }
                labels = [ordered]@{
                    "app.kubernetes.io/managed-by" = "crypto-secret-materializer"
                }
            }
            type = "Opaque"
            stringData = $StringData
        }
        foreach ($entry in $Annotations.GetEnumerator()) {
            $newSecret.metadata.annotations[$entry.Key] = [string]$entry.Value
        }
        Invoke-KubectlJson -Arguments @(
            "create", "--field-manager=crypto-secret-materializer", "-f", "-"
        ) -Payload $newSecret
        return $true
    }

    $secret = $Snapshot.Secret
    if ([string]$secret.metadata.resourceVersion -cne [string]$Snapshot.ResourceVersion) {
        throw "Secret $Name snapshot resourceVersion changed in memory before compare-and-swap"
    }
    $secret.PSObject.Properties.Remove("status")
    $secret.metadata.PSObject.Properties.Remove("managedFields")
    if ($null -eq $secret.metadata.PSObject.Properties["annotations"]) {
        $secret.metadata | Add-Member -NotePropertyName annotations -NotePropertyValue ([ordered]@{}) -Force
    }
    $secret.metadata.annotations | Add-Member `
        -NotePropertyName "argocd.argoproj.io/sync-options" `
        -NotePropertyValue "Prune=false" `
        -Force
    if ($null -eq $secret.metadata.PSObject.Properties["labels"]) {
        $secret.metadata | Add-Member -NotePropertyName labels -NotePropertyValue ([ordered]@{}) -Force
    }
    if ($TakeOverExistingSecrets) {
        $secret.metadata.annotations.PSObject.Properties.Remove("argocd.argoproj.io/tracking-id")
        $secret.metadata.labels.PSObject.Properties.Remove("argocd.argoproj.io/instance")
        $secret.metadata.labels.PSObject.Properties.Remove("app.kubernetes.io/instance")
    }
    foreach ($key in $RemoveAnnotations) {
        $secret.metadata.annotations.PSObject.Properties.Remove($key)
    }
    foreach ($entry in $Annotations.GetEnumerator()) {
        $secret.metadata.annotations | Add-Member `
            -NotePropertyName $entry.Key `
            -NotePropertyValue ([string]$entry.Value) `
            -Force
    }
    $secret.metadata.annotations | Add-Member `
        -NotePropertyName "argocd.argoproj.io/compare-options" `
        -NotePropertyValue "IgnoreExtraneous" `
        -Force
    $secret.metadata.labels | Add-Member `
        -NotePropertyName "app.kubernetes.io/managed-by" `
        -NotePropertyValue "crypto-secret-materializer" `
        -Force
    $dataProperty = $secret.PSObject.Properties["data"]
    if ($Authoritative) {
        $retainedData = [ordered]@{}
        if ($null -ne $dataProperty) {
            foreach ($key in $RetainKeys) {
                if ($RemoveKeys -contains $key) {
                    continue
                }
                $existingValue = $dataProperty.Value.PSObject.Properties[$key]
                if ($null -ne $existingValue) {
                    $retainedData[$key] = $existingValue.Value
                }
            }
        }
        $secret | Add-Member -NotePropertyName data -NotePropertyValue $retainedData -Force
    } else {
        foreach ($key in $RemoveKeys) {
            if ($null -ne $dataProperty) {
                $dataProperty.Value.PSObject.Properties.Remove($key)
            }
        }
    }
    $secret | Add-Member -NotePropertyName stringData -NotePropertyValue $StringData -Force
    $replacement = $secret | ConvertTo-Json -Depth 20 -Compress
    $replacement | & kubectl --context $Context replace -f - | Out-Host
    if ($LASTEXITCODE -ne 0) {
        throw "kubectl compare-and-swap failed to update Secret $Name; no retry was attempted"
    }
    return $true
}

function Test-HasNonBlankSecretValue {
    param(
        [System.Collections.IDictionary]$Values,
        [string]$Key
    )
    return $Values.Contains($Key) -and
        -not [string]::IsNullOrWhiteSpace([string]$Values[$Key])
}

function Test-SecretTokenState {
    param(
        [System.Collections.IDictionary]$Values,
        [System.Collections.IDictionary]$ExpectedValues,
        [string[]]$AbsentKeys = @()
    )
    foreach ($entry in $ExpectedValues.GetEnumerator()) {
        if ([string]$Values[$entry.Key] -cne [string]$entry.Value) {
            return $false
        }
    }
    foreach ($key in $AbsentKeys) {
        if (Test-HasNonBlankSecretValue -Values $Values -Key $key) {
            return $false
        }
    }
    return $true
}

function Get-SecretAnnotation {
    param(
        [pscustomobject]$Snapshot,
        [string]$Name
    )
    if (-not $Snapshot.Exists) {
        return ""
    }
    $annotations = $Snapshot.Secret.metadata.PSObject.Properties["annotations"]
    if ($null -eq $annotations) {
        return ""
    }
    $property = $annotations.Value.PSObject.Properties[$Name]
    if ($null -eq $property) {
        return ""
    }
    return [string]$property.Value
}

if ([string]::IsNullOrWhiteSpace($Context)) {
    $Context = Resolve-EnvironmentValue -Name "CRYPTO_KUBE_CONTEXT"
}
$Context = $Context.Trim()
if ([string]::IsNullOrWhiteSpace($Context) -or $Context -match "[\x00-\x1F\x7F]") {
    throw "CRYPTO_KUBE_CONTEXT (or -Context) is required"
}

$clearOnly = [bool]($ClearWebhookCredentials -or $ClearEmailCredentials -or $ClearTelegramCredentials)
$tokenRotationModeCount = (
    [int][bool]$PrepareTokenRotation +
    [int][bool]$ActivateTokenRotation +
    [int][bool]$FinalizeTokenRotation
)
if ($tokenRotationModeCount -gt 1) {
    throw "only one token rotation phase can be selected"
}
if ($clearOnly -and $tokenRotationModeCount -gt 0) {
    throw "credential retirement cannot be combined with token rotation"
}
if ($TakeOverExistingSecrets -and $tokenRotationModeCount -gt 0) {
    throw "Secret ownership takeover and token rotation must be separate operations"
}

$values = [ordered]@{}
if ($tokenRotationModeCount -gt 0) {
    # 轮换只读取鉴权与主体签名凭据，避免把数据库、LLM 与通知凭据带入当前进程。
    $values["JWT_SECRET"] = Resolve-EnvironmentValue -Name "JWT_SECRET"
    $values["JWT_SECRET_ROTATION"] = Resolve-EnvironmentValue -Name "JWT_SECRET_ROTATION"
    $values["COGNITION_PY_INTERNAL_TOKEN"] = Resolve-EnvironmentValue -Name "COGNITION_PY_INTERNAL_TOKEN"
    $values["COGNITION_PY_INTERNAL_TOKEN_ROTATION"] = Resolve-EnvironmentValue -Name "COGNITION_PY_INTERNAL_TOKEN_ROTATION"
    $values["COGNITION_PRINCIPAL_SIGNING_SECRET"] = Resolve-EnvironmentValue -Name "COGNITION_PRINCIPAL_SIGNING_SECRET"
    $values["COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION"] = Resolve-EnvironmentValue -Name "COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION"
    $values["JAVA_API_INTERNAL_TOKEN"] = Resolve-EnvironmentValue -Name "JAVA_API_INTERNAL_TOKEN"
    $values["JAVA_API_INTERNAL_TOKEN_ROTATION"] = Resolve-EnvironmentValue -Name "JAVA_API_INTERNAL_TOKEN_ROTATION"
} elseif ($clearOnly) {
    # 凭据退役只读取可选通知凭据，用于拒绝同一操作中的替换输入。
    foreach ($name in @(
        "ALERT_WEBHOOK_URL",
        "ALERT_WEBHOOK_SECRET",
        "ALERT_EMAIL_PROVIDER_URL",
        "ALERT_EMAIL_PROVIDER_SECRET",
        "ALERT_TELEGRAM_BOT_TOKEN",
        "ALERT_TELEGRAM_CHAT_ID"
    )) {
        $values[$name] = Resolve-EnvironmentValue -Name $name
    }
} else {
    $values = [ordered]@{
        JWT_SECRET = Resolve-EnvironmentValue -Name "JWT_SECRET"
        JWT_SECRET_ROTATION = Resolve-EnvironmentValue -Name "JWT_SECRET_ROTATION"
        MYSQL_PASSWORD = Resolve-EnvironmentValue -Name "MYSQL_APP_PASSWORD"
        CLICKHOUSE_PASSWORD = Resolve-EnvironmentValue -Name "CLICKHOUSE_PASSWORD"
        REDIS_PASSWORD = Resolve-EnvironmentValue -Name "REDIS_PASSWORD"
        POSTGRES_PASSWORD = Resolve-EnvironmentValue -Name "POSTGRES_PASSWORD"
        COGNITION_PY_INTERNAL_TOKEN = Resolve-EnvironmentValue -Name "COGNITION_PY_INTERNAL_TOKEN"
        COGNITION_PY_INTERNAL_TOKEN_ROTATION = Resolve-EnvironmentValue -Name "COGNITION_PY_INTERNAL_TOKEN_ROTATION"
        COGNITION_PRINCIPAL_SIGNING_SECRET = Resolve-EnvironmentValue -Name "COGNITION_PRINCIPAL_SIGNING_SECRET"
        COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION = Resolve-EnvironmentValue -Name "COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION"
        JAVA_API_INTERNAL_TOKEN = Resolve-EnvironmentValue -Name "JAVA_API_INTERNAL_TOKEN"
        JAVA_API_INTERNAL_TOKEN_ROTATION = Resolve-EnvironmentValue -Name "JAVA_API_INTERNAL_TOKEN_ROTATION"
        APP_CONFIG_BOOTSTRAP_ADMIN_PASSWORD = Resolve-EnvironmentValue -Name "APP_CONFIG_BOOTSTRAP_ADMIN_PASSWORD"
        LLM_PRIMARY_BASE_URL = Resolve-EnvironmentValue -Name "LLM_PRIMARY_BASE_URL"
        LLM_PRIMARY_MODEL = Resolve-EnvironmentValue -Name "LLM_PRIMARY_MODEL"
        LLM_PRIMARY_API_KEY = Resolve-EnvironmentValue -Name "LLM_PRIMARY_API_KEY"
        LLM_SECONDARY_BASE_URL = Resolve-EnvironmentValue -Name "LLM_SECONDARY_BASE_URL"
        LLM_SECONDARY_MODEL = Resolve-EnvironmentValue -Name "LLM_SECONDARY_MODEL"
        LLM_SECONDARY_API_KEY = Resolve-EnvironmentValue -Name "LLM_SECONDARY_API_KEY"
        MYSQL_MIGRATION_USER = Resolve-EnvironmentValue -Name "MYSQL_MIGRATION_USER"
        MYSQL_MIGRATION_PASSWORD = Resolve-EnvironmentValue -Name "MYSQL_MIGRATION_PASSWORD"
        ALERT_WEBHOOK_URL = Resolve-EnvironmentValue -Name "ALERT_WEBHOOK_URL"
        ALERT_WEBHOOK_SECRET = Resolve-EnvironmentValue -Name "ALERT_WEBHOOK_SECRET"
        ALERT_EMAIL_PROVIDER_URL = Resolve-EnvironmentValue -Name "ALERT_EMAIL_PROVIDER_URL"
        ALERT_EMAIL_PROVIDER_SECRET = Resolve-EnvironmentValue -Name "ALERT_EMAIL_PROVIDER_SECRET"
        ALERT_TELEGRAM_BOT_TOKEN = Resolve-EnvironmentValue -Name "ALERT_TELEGRAM_BOT_TOKEN"
        ALERT_TELEGRAM_CHAT_ID = Resolve-EnvironmentValue -Name "ALERT_TELEGRAM_CHAT_ID"
    }
}

$alertFlagInputs = [ordered]@{
    ALERT_WEBHOOK_ENABLED = ""
    ALERT_EMAIL_ENABLED = ""
    ALERT_TELEGRAM_ENABLED = ""
}
$alertFlags = [ordered]@{
    ALERT_WEBHOOK_ENABLED = "false"
    ALERT_EMAIL_ENABLED = "false"
    ALERT_TELEGRAM_ENABLED = "false"
}
if ($tokenRotationModeCount -eq 0) {
    foreach ($name in @(
        "ALERT_WEBHOOK_ENABLED",
        "ALERT_EMAIL_ENABLED",
        "ALERT_TELEGRAM_ENABLED"
    )) {
        $alertFlagInputs[$name] = [Environment]::GetEnvironmentVariable($name)
        $alertFlags[$name] = Resolve-EnvironmentValue -Name $name -Default "false"
    }
}
if (-not $clearOnly) {
    Assert-RandomToken -Name "JWT_SECRET" -Value $values.JWT_SECRET
    Assert-RandomToken -Name "COGNITION_PY_INTERNAL_TOKEN" -Value $values.COGNITION_PY_INTERNAL_TOKEN
    Assert-RandomToken -Name "COGNITION_PRINCIPAL_SIGNING_SECRET" -Value $values.COGNITION_PRINCIPAL_SIGNING_SECRET
    Assert-RandomToken -Name "JAVA_API_INTERNAL_TOKEN" -Value $values.JAVA_API_INTERNAL_TOKEN
    $currentTokens = @(
        $values.JWT_SECRET,
        $values.COGNITION_PY_INTERNAL_TOKEN,
        $values.COGNITION_PRINCIPAL_SIGNING_SECRET,
        $values.JAVA_API_INTERNAL_TOKEN
    )
    if (@($currentTokens | Sort-Object -Unique).Count -ne $currentTokens.Count) {
        throw "JWT and directional internal tokens must all be distinct"
    }
    $rotationTokens = @(
        $values.JWT_SECRET_ROTATION,
        $values.COGNITION_PY_INTERNAL_TOKEN_ROTATION,
        $values.COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION,
        $values.JAVA_API_INTERNAL_TOKEN_ROTATION
    )
    if ($tokenRotationModeCount -gt 0) {
        Assert-RandomToken -Name "JWT_SECRET_ROTATION" -Value $values.JWT_SECRET_ROTATION
        Assert-RandomToken -Name "COGNITION_PY_INTERNAL_TOKEN_ROTATION" -Value $values.COGNITION_PY_INTERNAL_TOKEN_ROTATION
        Assert-RandomToken -Name "COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION" -Value $values.COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION
        Assert-RandomToken -Name "JAVA_API_INTERNAL_TOKEN_ROTATION" -Value $values.JAVA_API_INTERNAL_TOKEN_ROTATION
        $allTokens = $currentTokens + $rotationTokens
        if (@($allTokens | Sort-Object -Unique).Count -ne $allTokens.Count) {
            throw "current and rotation tokens must all be distinct"
        }
    } elseif (@($rotationTokens | Where-Object { -not [string]::IsNullOrWhiteSpace($_) }).Count -gt 0) {
        throw "rotation token inputs require an explicit token rotation phase"
    }

    if ($tokenRotationModeCount -eq 0) {
        Assert-SecretValue -Name "MYSQL_PASSWORD" -Value $values.MYSQL_PASSWORD -MinLength 12
        Assert-SecretValue -Name "CLICKHOUSE_PASSWORD" -Value $values.CLICKHOUSE_PASSWORD -MinLength 12
        Assert-SecretValue -Name "REDIS_PASSWORD" -Value $values.REDIS_PASSWORD -MinLength 8
        Assert-SecretValue -Name "POSTGRES_PASSWORD" -Value $values.POSTGRES_PASSWORD -MinLength 12
        Assert-SecretValue -Name "APP_CONFIG_BOOTSTRAP_ADMIN_PASSWORD" -Value $values.APP_CONFIG_BOOTSTRAP_ADMIN_PASSWORD -MinLength 16
        Assert-SecretValue -Name "LLM_PRIMARY_BASE_URL" -Value $values.LLM_PRIMARY_BASE_URL -MinLength 8
        Assert-HttpsUrl -Name "LLM_PRIMARY_BASE_URL" -Value $values.LLM_PRIMARY_BASE_URL
        Assert-SecretValue -Name "LLM_PRIMARY_MODEL" -Value $values.LLM_PRIMARY_MODEL -MinLength 2
        Assert-SecretValue -Name "LLM_PRIMARY_API_KEY" -Value $values.LLM_PRIMARY_API_KEY -MinLength 12
        $secondaryValues = @(
            $values.LLM_SECONDARY_BASE_URL,
            $values.LLM_SECONDARY_MODEL,
            $values.LLM_SECONDARY_API_KEY
        )
        $secondaryProvided = @($secondaryValues | Where-Object { -not [string]::IsNullOrWhiteSpace($_) }).Count
        if ($secondaryProvided -ne 0 -and $secondaryProvided -ne 3) {
            throw "LLM secondary configuration must provide base URL, model, and API key together"
        }
        if ($secondaryProvided -eq 3) {
            Assert-HttpsUrl -Name "LLM_SECONDARY_BASE_URL" -Value $values.LLM_SECONDARY_BASE_URL
            Assert-SecretValue -Name "LLM_SECONDARY_MODEL" -Value $values.LLM_SECONDARY_MODEL -MinLength 2
            Assert-SecretValue -Name "LLM_SECONDARY_API_KEY" -Value $values.LLM_SECONDARY_API_KEY -MinLength 12
        }
        Assert-SecretValue -Name "MYSQL_MIGRATION_USER" -Value $values.MYSQL_MIGRATION_USER -MinLength 4
        Assert-SecretValue -Name "MYSQL_MIGRATION_PASSWORD" -Value $values.MYSQL_MIGRATION_PASSWORD -MinLength 16
        if ($values.MYSQL_MIGRATION_USER -eq "crypto_app") {
            throw "MYSQL_MIGRATION_USER must not reuse the application principal"
        }

        foreach ($flag in $alertFlags.GetEnumerator()) {
            if ([string]::IsNullOrWhiteSpace([string]$alertFlagInputs[$flag.Key])) {
                throw "$($flag.Key) must be supplied explicitly for full Secret reconciliation"
            }
            Assert-BooleanValue -Name $flag.Key -Value $flag.Value
        }
    }
}

$optionalApplicationValues = [ordered]@{}
$optionalCredentialKeys = @(
    "ALERT_WEBHOOK_URL",
    "ALERT_WEBHOOK_SECRET",
    "ALERT_EMAIL_PROVIDER_URL",
    "ALERT_EMAIL_PROVIDER_SECRET",
    "ALERT_TELEGRAM_BOT_TOKEN",
    "ALERT_TELEGRAM_CHAT_ID"
)
$optionalKeysToRemove = New-Object System.Collections.Generic.List[string]
if ($clearOnly) {
    foreach ($key in $optionalCredentialKeys) {
        if (-not [string]::IsNullOrWhiteSpace([string]$values[$key])) {
            throw "credential retirement cannot be combined with any optional replacement credential ($key)"
        }
    }
}
if ($ClearWebhookCredentials) {
    if ($alertFlagInputs.ALERT_WEBHOOK_ENABLED -cne "false") {
        throw "ClearWebhookCredentials requires ALERT_WEBHOOK_ENABLED=false to be supplied explicitly"
    }
    if (-not [string]::IsNullOrWhiteSpace($values.ALERT_WEBHOOK_URL) -or
        -not [string]::IsNullOrWhiteSpace($values.ALERT_WEBHOOK_SECRET)) {
        throw "ClearWebhookCredentials conflicts with supplied webhook credentials"
    }
    [void]$optionalKeysToRemove.Add("ALERT_WEBHOOK_URL")
    [void]$optionalKeysToRemove.Add("ALERT_WEBHOOK_SECRET")
} elseif (-not $clearOnly -and $tokenRotationModeCount -eq 0 -and
    ($alertFlags.ALERT_WEBHOOK_ENABLED -eq "true" -or
    -not [string]::IsNullOrWhiteSpace($values.ALERT_WEBHOOK_URL) -or
    -not [string]::IsNullOrWhiteSpace($values.ALERT_WEBHOOK_SECRET))) {
    Assert-SecretValue -Name "ALERT_WEBHOOK_URL" -Value $values.ALERT_WEBHOOK_URL -MinLength 8
    Assert-HttpsUrl -Name "ALERT_WEBHOOK_URL" -Value $values.ALERT_WEBHOOK_URL
    Assert-SecretValue -Name "ALERT_WEBHOOK_SECRET" -Value $values.ALERT_WEBHOOK_SECRET -MinLength 16
    $optionalApplicationValues.ALERT_WEBHOOK_URL = $values.ALERT_WEBHOOK_URL
    $optionalApplicationValues.ALERT_WEBHOOK_SECRET = $values.ALERT_WEBHOOK_SECRET
}

if ($ClearEmailCredentials) {
    if ($alertFlagInputs.ALERT_EMAIL_ENABLED -cne "false") {
        throw "ClearEmailCredentials requires ALERT_EMAIL_ENABLED=false to be supplied explicitly"
    }
    if (-not [string]::IsNullOrWhiteSpace($values.ALERT_EMAIL_PROVIDER_URL) -or
        -not [string]::IsNullOrWhiteSpace($values.ALERT_EMAIL_PROVIDER_SECRET)) {
        throw "ClearEmailCredentials conflicts with supplied email credentials"
    }
    [void]$optionalKeysToRemove.Add("ALERT_EMAIL_PROVIDER_URL")
    [void]$optionalKeysToRemove.Add("ALERT_EMAIL_PROVIDER_SECRET")
} elseif (-not $clearOnly -and $tokenRotationModeCount -eq 0 -and
    ($alertFlags.ALERT_EMAIL_ENABLED -eq "true" -or
    -not [string]::IsNullOrWhiteSpace($values.ALERT_EMAIL_PROVIDER_URL) -or
    -not [string]::IsNullOrWhiteSpace($values.ALERT_EMAIL_PROVIDER_SECRET))) {
    Assert-SecretValue -Name "ALERT_EMAIL_PROVIDER_URL" -Value $values.ALERT_EMAIL_PROVIDER_URL -MinLength 8
    Assert-HttpsUrl -Name "ALERT_EMAIL_PROVIDER_URL" -Value $values.ALERT_EMAIL_PROVIDER_URL
    Assert-SecretValue -Name "ALERT_EMAIL_PROVIDER_SECRET" -Value $values.ALERT_EMAIL_PROVIDER_SECRET -MinLength 16
    $optionalApplicationValues.ALERT_EMAIL_PROVIDER_URL = $values.ALERT_EMAIL_PROVIDER_URL
    $optionalApplicationValues.ALERT_EMAIL_PROVIDER_SECRET = $values.ALERT_EMAIL_PROVIDER_SECRET
}

if ($ClearTelegramCredentials) {
    if ($alertFlagInputs.ALERT_TELEGRAM_ENABLED -cne "false") {
        throw "ClearTelegramCredentials requires ALERT_TELEGRAM_ENABLED=false to be supplied explicitly"
    }
    if (-not [string]::IsNullOrWhiteSpace($values.ALERT_TELEGRAM_BOT_TOKEN) -or
        -not [string]::IsNullOrWhiteSpace($values.ALERT_TELEGRAM_CHAT_ID)) {
        throw "ClearTelegramCredentials conflicts with supplied Telegram credentials"
    }
    [void]$optionalKeysToRemove.Add("ALERT_TELEGRAM_BOT_TOKEN")
    [void]$optionalKeysToRemove.Add("ALERT_TELEGRAM_CHAT_ID")
} elseif (-not $clearOnly -and $tokenRotationModeCount -eq 0 -and
    ($alertFlags.ALERT_TELEGRAM_ENABLED -eq "true" -or
    -not [string]::IsNullOrWhiteSpace($values.ALERT_TELEGRAM_BOT_TOKEN) -or
    -not [string]::IsNullOrWhiteSpace($values.ALERT_TELEGRAM_CHAT_ID))) {
    Assert-SecretValue -Name "ALERT_TELEGRAM_BOT_TOKEN" -Value $values.ALERT_TELEGRAM_BOT_TOKEN -MinLength 16
    Assert-SecretValue -Name "ALERT_TELEGRAM_CHAT_ID" -Value $values.ALERT_TELEGRAM_CHAT_ID -MinLength 1
    $optionalApplicationValues.ALERT_TELEGRAM_BOT_TOKEN = $values.ALERT_TELEGRAM_BOT_TOKEN
    $optionalApplicationValues.ALERT_TELEGRAM_CHAT_ID = $values.ALERT_TELEGRAM_CHAT_ID
}

$rotationTokenKeys = @(
    "JWT_SECRET_ROTATION",
    "COGNITION_PY_INTERNAL_TOKEN_ROTATION",
    "COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION",
    "JAVA_API_INTERNAL_TOKEN_ROTATION"
)
$applicationValues = $null
$migrationValues = $null
if (-not $clearOnly -and $tokenRotationModeCount -eq 0) {
    $applicationValues = [ordered]@{
        JWT_SECRET = $values.JWT_SECRET
        MYSQL_PASSWORD = $values.MYSQL_PASSWORD
        CLICKHOUSE_PASSWORD = $values.CLICKHOUSE_PASSWORD
        REDIS_PASSWORD = $values.REDIS_PASSWORD
        POSTGRES_PASSWORD = $values.POSTGRES_PASSWORD
        COGNITION_PY_INTERNAL_TOKEN = $values.COGNITION_PY_INTERNAL_TOKEN
        COGNITION_PRINCIPAL_SIGNING_SECRET = $values.COGNITION_PRINCIPAL_SIGNING_SECRET
        JAVA_API_INTERNAL_TOKEN = $values.JAVA_API_INTERNAL_TOKEN
        APP_CONFIG_BOOTSTRAP_ADMIN_PASSWORD = $values.APP_CONFIG_BOOTSTRAP_ADMIN_PASSWORD
        COGNITION_LLM_PRIMARY_BASE_URL = $values.LLM_PRIMARY_BASE_URL
        COGNITION_LLM_PRIMARY_MODEL = $values.LLM_PRIMARY_MODEL
        COGNITION_LLM_PRIMARY_KEY = $values.LLM_PRIMARY_API_KEY
        COGNITION_LLM_SECONDARY_BASE_URL = $values.LLM_SECONDARY_BASE_URL
        COGNITION_LLM_SECONDARY_MODEL = $values.LLM_SECONDARY_MODEL
        COGNITION_LLM_SECONDARY_KEY = $values.LLM_SECONDARY_API_KEY
    }
    foreach ($entry in $optionalApplicationValues.GetEnumerator()) {
        $applicationValues[$entry.Key] = $entry.Value
    }
    $migrationValues = [ordered]@{
        MYSQL_MIGRATION_USER = $values.MYSQL_MIGRATION_USER
        MYSQL_MIGRATION_PASSWORD = $values.MYSQL_MIGRATION_PASSWORD
    }
}

if (-not $Apply) {
    Write-Host "[production-secrets] environment values and explicit context validated; no cluster write performed"
    Write-Host "[production-secrets] pass -Apply only in the authorized production context"
    return
}
if (-not $RestartWorkloads) {
    throw "-RestartWorkloads is required with -Apply so pods cannot retain stale Secret values"
}

if ([string]::IsNullOrWhiteSpace($ExpectedClusterServer)) {
    $ExpectedClusterServer = Resolve-EnvironmentValue -Name "CRYPTO_EXPECTED_CLUSTER_SERVER"
}
if ([string]::IsNullOrWhiteSpace($ExpectedNamespaceUid)) {
    $ExpectedNamespaceUid = Resolve-EnvironmentValue -Name "CRYPTO_EXPECTED_NAMESPACE_UID"
}
$ExpectedClusterServer = $ExpectedClusterServer.Trim()
$ExpectedNamespaceUid = $ExpectedNamespaceUid.Trim()
Assert-HttpsUrl -Name "CRYPTO_EXPECTED_CLUSTER_SERVER" -Value $ExpectedClusterServer
if ($ExpectedNamespaceUid -notmatch "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$") {
    throw "CRYPTO_EXPECTED_NAMESPACE_UID must be the exact lowercase UID of namespace crypto"
}

# kubectl may invoke kubeconfig exec credential plugins. Keep application credentials in
# PowerShell memory only and remove them from the environment inherited by every child process.
Clear-ApplicationSecretEnvironment

$actualClusterServer = & kubectl --context $Context config view --minify `
    -o 'jsonpath={.clusters[0].cluster.server}' 2>$null
if ($LASTEXITCODE -ne 0 -or ($actualClusterServer -join "").Trim() -cne $ExpectedClusterServer) {
    throw "kube context does not resolve to CRYPTO_EXPECTED_CLUSTER_SERVER"
}
$actualNamespaceUid = & kubectl --context $Context get namespace $Namespace `
    -o 'jsonpath={.metadata.uid}' 2>$null
if ($LASTEXITCODE -ne 0 -or ($actualNamespaceUid -join "").Trim() -cne $ExpectedNamespaceUid) {
    throw "namespace crypto does not match CRYPTO_EXPECTED_NAMESPACE_UID"
}

if (-not $clearOnly -and $tokenRotationModeCount -eq 0) {
    foreach ($flag in $alertFlags.GetEnumerator()) {
        Assert-LiveConfigMatches -Name $flag.Key -ExpectedValue $flag.Value
    }
}
if ($FinalizeTokenRotation) {
    Assert-LiveConfigMatches `
        -Name "JWT_REFRESH_EXPIRATION" `
        -ExpectedValue $JwtRefreshLifetimeMs.ToString() `
        -RequirePresent $true
}

if ($TakeOverExistingSecrets) {
    if ([Environment]::GetEnvironmentVariable("CRYPTO_CONFIRM_SECRET_HANDOFF") -cne
        "I_HAVE_PAUSED_ARGO_SECRET_MANAGEMENT") {
        throw "TakeOverExistingSecrets requires the explicit Argo handoff confirmation"
    }
    $applicationJson = & kubectl --context $Context get applications.argoproj.io crypto-prod `
        --namespace argocd --ignore-not-found -o json 2>$null
    if ($LASTEXITCODE -ne 0) {
        throw "Argo Application state could not be verified for Secret ownership handoff"
    }
    $applicationText = ($applicationJson -join [Environment]::NewLine).Trim()
    if ([string]::IsNullOrWhiteSpace($applicationText)) {
        throw "Argo Application crypto-prod must exist so its paused state can be verified for handoff"
    }
    $application = $applicationText | ConvertFrom-Json
    $syncPolicy = $application.spec.PSObject.Properties["syncPolicy"]
    if ($null -ne $syncPolicy) {
        $automated = $syncPolicy.Value.PSObject.Properties["automated"]
        if ($null -ne $automated) {
            $enabled = $automated.Value.PSObject.Properties["enabled"]
            if ($null -eq $enabled -or $enabled.Value -cne $false) {
                throw "Argo automated sync must be removed or set to enabled=false before taking over existing Secret objects"
            }
        }
    }
}

$applicationSnapshot = Get-SecretSnapshot -Name "crypto-secrets"
Assert-SecretOwnership -Snapshot $applicationSnapshot

if ($clearOnly) {
    if ($ClearWebhookCredentials) {
        Assert-LiveConfigDisabled -Name "ALERT_WEBHOOK_ENABLED"
    }
    if ($ClearEmailCredentials) {
        Assert-LiveConfigDisabled -Name "ALERT_EMAIL_ENABLED"
    }
    if ($ClearTelegramCredentials) {
        Assert-LiveConfigDisabled -Name "ALERT_TELEGRAM_ENABLED"
    }
    $emptyValues = [ordered]@{}
    $secretExists = Set-SecretValues `
        -Snapshot $applicationSnapshot `
        -StringData $emptyValues `
        -RemoveKeys $optionalKeysToRemove.ToArray() `
        -CreateIfMissing $false
    Assert-SecretContract `
        -Name "crypto-secrets" `
        -AbsentKeys $optionalKeysToRemove.ToArray() `
        -AllowMissing (-not $secretExists)
    $workloads = if ($secretExists) { @("deployment/crypto-api") } else { @() }
} elseif ($tokenRotationModeCount -gt 0) {
    if (-not $applicationSnapshot.Exists) {
        throw "token rotation requires an existing crypto-secrets Secret"
    }
    $liveValues = $applicationSnapshot.Values
    $currentTokenValues = [ordered]@{
        JWT_SECRET = $values.JWT_SECRET
        COGNITION_PY_INTERNAL_TOKEN = $values.COGNITION_PY_INTERNAL_TOKEN
        JAVA_API_INTERNAL_TOKEN = $values.JAVA_API_INTERNAL_TOKEN
        COGNITION_PRINCIPAL_SIGNING_SECRET = $values.COGNITION_PRINCIPAL_SIGNING_SECRET
    }
    $rotationTokenValues = [ordered]@{
        JWT_SECRET_ROTATION = $values.JWT_SECRET_ROTATION
        COGNITION_PY_INTERNAL_TOKEN_ROTATION = $values.COGNITION_PY_INTERNAL_TOKEN_ROTATION
        JAVA_API_INTERNAL_TOKEN_ROTATION = $values.JAVA_API_INTERNAL_TOKEN_ROTATION
        COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION = $values.COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION
    }
    $allTokenValues = [ordered]@{}
    foreach ($entry in $currentTokenValues.GetEnumerator()) {
        $allTokenValues[$entry.Key] = $entry.Value
    }
    foreach ($entry in $rotationTokenValues.GetEnumerator()) {
        $allTokenValues[$entry.Key] = $entry.Value
    }
    $phase = Get-SecretAnnotation -Snapshot $applicationSnapshot -Name $RotationPhaseAnnotation
    $phaseAnnotations = [ordered]@{}
    $annotationsToRemove = @()
    $keysToRemove = @()
    $shouldWriteSecret = $true
    $expectedPhaseAnnotations = [ordered]@{}
    $absentPhaseAnnotations = @()
    $activationTimestampPending = $false

    if ($PrepareTokenRotation) {
        $expectedPhaseAnnotations[$RotationPhaseAnnotation] = "prepared"
        $absentPhaseAnnotations = @(
            $RotationActivatedAtAnnotation,
            $RotationFinalizedAtAnnotation
        )
        $isPredecessor = (Test-SecretTokenState `
            -Values $liveValues `
            -ExpectedValues $currentTokenValues `
            -AbsentKeys $rotationTokenKeys) -and $phase -in @("", "finalized")
        $isDesired = (Test-SecretTokenState `
            -Values $liveValues `
            -ExpectedValues $allTokenValues) -and $phase -ceq "prepared"
        if (-not $isPredecessor -and -not $isDesired) {
            throw "prepare token rotation requires the exact predecessor or prepared target state"
        }
        if ($isDesired) {
            $shouldWriteSecret = $false
        } else {
            $phaseAnnotations[$RotationPhaseAnnotation] = "prepared"
            $annotationsToRemove = @($RotationActivatedAtAnnotation, $RotationFinalizedAtAnnotation)
        }
    } elseif ($ActivateTokenRotation) {
        $preparedValues = [ordered]@{
            JWT_SECRET = $values.JWT_SECRET_ROTATION
            COGNITION_PY_INTERNAL_TOKEN = $values.COGNITION_PY_INTERNAL_TOKEN_ROTATION
            JAVA_API_INTERNAL_TOKEN = $values.JAVA_API_INTERNAL_TOKEN_ROTATION
            COGNITION_PRINCIPAL_SIGNING_SECRET = $values.COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION
            JWT_SECRET_ROTATION = $values.JWT_SECRET
            COGNITION_PY_INTERNAL_TOKEN_ROTATION = $values.COGNITION_PY_INTERNAL_TOKEN
            JAVA_API_INTERNAL_TOKEN_ROTATION = $values.JAVA_API_INTERNAL_TOKEN
            COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION = $values.COGNITION_PRINCIPAL_SIGNING_SECRET
        }
        $isPredecessor = (Test-SecretTokenState `
            -Values $liveValues `
            -ExpectedValues $preparedValues) -and $phase -ceq "prepared"
        $isDesired = (Test-SecretTokenState `
            -Values $liveValues `
            -ExpectedValues $allTokenValues) -and $phase -ceq "activated"
        if (-not $isPredecessor -and -not $isDesired) {
            throw "activate token rotation requires the exact prepared predecessor or activated target state"
        }
        $expectedPhaseAnnotations[$RotationPhaseAnnotation] = "activated"
        $existingActivatedAt = Get-SecretAnnotation `
            -Snapshot $applicationSnapshot `
            -Name $RotationActivatedAtAnnotation
        $parsedActivatedAt = 0L
        $hasValidActivatedAt = $isDesired -and
            [long]::TryParse($existingActivatedAt, [ref]$parsedActivatedAt) -and
            $parsedActivatedAt -gt 0
        if ($hasValidActivatedAt) {
            $shouldWriteSecret = $false
            $expectedPhaseAnnotations[$RotationActivatedAtAnnotation] = $existingActivatedAt
            $absentPhaseAnnotations = @($RotationFinalizedAtAnnotation)
        } else {
            # 只有所有旧签名 Pod 完成刷新后，才会用可信集群时间开始退役窗口。
            $activationTimestampPending = $true
            $phaseAnnotations[$RotationPhaseAnnotation] = "activated"
            $annotationsToRemove = @(
                $RotationActivatedAtAnnotation,
                $RotationFinalizedAtAnnotation
            )
            $absentPhaseAnnotations = @(
                $RotationActivatedAtAnnotation,
                $RotationFinalizedAtAnnotation
            )
        }
    } else {
        if ([Environment]::GetEnvironmentVariable("CRYPTO_CONFIRM_TOKEN_RETIREMENT") -cne
            "I_HAVE_WAITED_FOR_OLD_JWT_TOKENS_TO_EXPIRE") {
            throw "FinalizeTokenRotation requires explicit confirmation that old-token traffic has drained"
        }
        $isPredecessor = (Test-SecretTokenState `
            -Values $liveValues `
            -ExpectedValues $allTokenValues) -and $phase -ceq "activated"
        $isDesired = (Test-SecretTokenState `
            -Values $liveValues `
            -ExpectedValues $currentTokenValues `
            -AbsentKeys $rotationTokenKeys) -and $phase -ceq "finalized"
        if (-not $isPredecessor -and -not $isDesired) {
            throw "finalize token rotation requires the exact activated predecessor or finalized target state"
        }
        $activatedAtText = Get-SecretAnnotation `
            -Snapshot $applicationSnapshot `
            -Name $RotationActivatedAtAnnotation
        $activatedAt = 0L
        if (-not [long]::TryParse($activatedAtText, [ref]$activatedAt) -or $activatedAt -le 0) {
            throw "FinalizeTokenRotation requires the persisted activation timestamp"
        }
        $now = Get-ClusterEpochMs
        if ($now -lt ($activatedAt + $JwtRefreshLifetimeMs)) {
            throw "FinalizeTokenRotation cannot retire the old JWT before the configured maximum refresh-token lifetime has elapsed"
        }
        $expectedPhaseAnnotations[$RotationPhaseAnnotation] = "finalized"
        $expectedPhaseAnnotations[$RotationActivatedAtAnnotation] = $activatedAtText
        if ($isDesired) {
            $finalizedAtText = Get-SecretAnnotation `
                -Snapshot $applicationSnapshot `
                -Name $RotationFinalizedAtAnnotation
            $finalizedAt = 0L
            if (-not [long]::TryParse($finalizedAtText, [ref]$finalizedAt) -or
                $finalizedAt -lt $activatedAt -or $finalizedAt -gt $now) {
                throw "finalized token rotation metadata is invalid"
            }
            $expectedPhaseAnnotations[$RotationFinalizedAtAnnotation] = $finalizedAtText
            $shouldWriteSecret = $false
        } else {
            $phaseAnnotations[$RotationPhaseAnnotation] = "finalized"
            $phaseAnnotations[$RotationFinalizedAtAnnotation] = $now.ToString()
            $expectedPhaseAnnotations[$RotationFinalizedAtAnnotation] = $now.ToString()
            $keysToRemove = $rotationTokenKeys
        }
    }

    if ($shouldWriteSecret) {
        $writeTokenValues = if ($FinalizeTokenRotation) { $currentTokenValues } else { $allTokenValues }
        [void](Set-SecretValues `
            -Snapshot $applicationSnapshot `
            -StringData $writeTokenValues `
            -RemoveKeys $keysToRemove `
            -Annotations $phaseAnnotations `
            -RemoveAnnotations $annotationsToRemove)
    }
    $expectedTokenValues = if ($FinalizeTokenRotation) { $currentTokenValues } else { $allTokenValues }
    $absentTokenKeys = if ($FinalizeTokenRotation) { $rotationTokenKeys } else { @() }
    Assert-SecretContract `
        -Name "crypto-secrets" `
        -ExpectedValues $expectedTokenValues `
        -RequiredKeys @($expectedTokenValues.Keys) `
        -AbsentKeys $absentTokenKeys `
        -ExpectedAnnotations $expectedPhaseAnnotations `
        -AbsentAnnotations $absentPhaseAnnotations
    $workloads = @("deployment/crypto-api", "deployment/crypto-cognition-py")
} else {
    if ($applicationSnapshot.Exists) {
        foreach ($key in $rotationTokenKeys) {
            if (Test-HasNonBlankSecretValue -Values $applicationSnapshot.Values -Key $key) {
                throw "unfinished token rotation detected; select ActivateTokenRotation or FinalizeTokenRotation"
            }
        }
        foreach ($key in @("JWT_SECRET", "COGNITION_PY_INTERNAL_TOKEN", "COGNITION_PRINCIPAL_SIGNING_SECRET", "JAVA_API_INTERNAL_TOKEN")) {
            if ([string]$applicationSnapshot.Values[$key] -cne [string]$applicationValues[$key]) {
                throw "cannot change during ordinary Secret reconciliation: active token $key is immutable outside an explicit ownership takeover or token rotation"
            }
        }
        $phase = Get-SecretAnnotation -Snapshot $applicationSnapshot -Name $RotationPhaseAnnotation
        if ($phase -notin @("", "finalized")) {
            throw "unfinished token rotation metadata requires an explicit rotation phase"
        }
    }
    $migrationSnapshot = Get-SecretSnapshot -Name "crypto-migration-secrets"
    Assert-SecretOwnership -Snapshot $migrationSnapshot

    # 先更新不参与运行时鉴权的迁移凭据，最后再提交应用 Secret。
    [void](Set-SecretValues `
        -Snapshot $migrationSnapshot `
        -StringData $migrationValues `
        -Authoritative $true)
    [void](Set-SecretValues `
        -Snapshot $applicationSnapshot `
        -StringData $applicationValues `
        -RetainKeys $optionalCredentialKeys `
        -Authoritative $true)
    $requiredApplicationKeys = @($applicationValues.Keys)
    $allowedApplicationKeys = @($applicationValues.Keys) + $optionalCredentialKeys
    Assert-SecretContract `
        -Name "crypto-secrets" `
        -ExpectedValues $applicationValues `
        -RequiredKeys $requiredApplicationKeys `
        -AllowedKeys $allowedApplicationKeys
    Assert-SecretContract `
        -Name "crypto-migration-secrets" `
        -ExpectedValues $migrationValues `
        -RequiredKeys @($migrationValues.Keys) `
        -AllowedKeys @($migrationValues.Keys)
    $workloads = @(
        "deployment/crypto-api",
        "deployment/crypto-cognition-py",
        "deployment/crypto-collector"
    )
}

$existingWorkloads = @(Get-ExistingWorkloads -Workloads $workloads)
foreach ($workload in $existingWorkloads) {
    & kubectl --context $Context rollout restart $workload --namespace $Namespace | Out-Host
    if ($LASTEXITCODE -ne 0) {
        throw "kubectl failed to restart Secret-consuming workload $workload"
    }
}
foreach ($workload in $existingWorkloads) {
    & kubectl --context $Context rollout status $workload --namespace $Namespace --timeout=5m | Out-Host
    if ($LASTEXITCODE -ne 0) {
        throw "did not complete its Secret refresh rollout: workload $workload"
    }
}
if ($existingWorkloads.Count -eq 0) {
    Write-Host "[production-secrets] no Secret-consuming Deployments exist yet; verified values will be used when GitOps creates them"
}

if ($ActivateTokenRotation -and $activationTimestampPending) {
    # 重新读取同一对象并使用 resourceVersion CAS，防止 rollout 期间的并发 Secret 修改被覆盖。
    $postRolloutSnapshot = Get-SecretSnapshot -Name "crypto-secrets"
    Assert-SecretOwnership -Snapshot $postRolloutSnapshot
    $postRolloutPhase = Get-SecretAnnotation `
        -Snapshot $postRolloutSnapshot `
        -Name $RotationPhaseAnnotation
    if (-not (Test-SecretTokenState `
            -Values $postRolloutSnapshot.Values `
            -ExpectedValues $allTokenValues) -or
        $postRolloutPhase -cne "activated" -or
        -not [string]::IsNullOrEmpty((Get-SecretAnnotation `
            -Snapshot $postRolloutSnapshot `
            -Name $RotationActivatedAtAnnotation)) -or
        -not [string]::IsNullOrEmpty((Get-SecretAnnotation `
            -Snapshot $postRolloutSnapshot `
            -Name $RotationFinalizedAtAnnotation))) {
        throw "activated token state changed before the post-rollout retirement timestamp was persisted"
    }
    $activatedAt = (Get-ClusterEpochMs).ToString()
    $activationAnnotations = [ordered]@{}
    $activationAnnotations[$RotationActivatedAtAnnotation] = $activatedAt
    [void](Set-SecretValues `
        -Snapshot $postRolloutSnapshot `
        -StringData ([ordered]@{}) `
        -Annotations $activationAnnotations)
    $expectedActivationAnnotations = [ordered]@{}
    $expectedActivationAnnotations[$RotationPhaseAnnotation] = "activated"
    $expectedActivationAnnotations[$RotationActivatedAtAnnotation] = $activatedAt
    Assert-SecretContract `
        -Name "crypto-secrets" `
        -ExpectedValues $allTokenValues `
        -RequiredKeys @($allTokenValues.Keys) `
        -ExpectedAnnotations $expectedActivationAnnotations `
        -AbsentAnnotations @($RotationFinalizedAtAnnotation)
}

Write-Host "[production-secrets] production Secret state and existing workload refresh verified in context $Context, namespace $Namespace"
