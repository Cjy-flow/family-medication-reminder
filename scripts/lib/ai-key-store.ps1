# 本机 AI 密钥存储：用 Windows DPAPI（当前用户）加密，密文放在项目之外。
# 依赖：Windows PowerShell 5.1 自带的 System.Security。
# 约定：本文件只提供函数，不直接执行任何操作。

$script:MedRemindKeyEntropy = [Text.Encoding]::UTF8.GetBytes('MedRemind.AiKey.v1')

function Get-AiKeyStorePath {
    if ($env:MEDREMIND_AI_KEY_FILE) { return [IO.Path]::GetFullPath($env:MEDREMIND_AI_KEY_FILE) }
    if ($env:LOCALAPPDATA) { return (Join-Path $env:LOCALAPPDATA 'MedRemind\ai-key.dpapi') }
    return (Join-Path $env:USERPROFILE '.medremind\ai-key.dpapi')
}

function Test-AiKeyStore {
    return [IO.File]::Exists((Get-AiKeyStorePath))
}

function Save-AiKey {
    param([Parameter(Mandatory = $true)][string]$Key)
    $trimmed = $Key.Trim()
    if ([string]::IsNullOrWhiteSpace($trimmed)) { throw '密钥为空，未保存。' }
    Add-Type -AssemblyName System.Security
    $path = Get-AiKeyStorePath
    $dir = Split-Path -Parent $path
    if (-not (Test-Path -LiteralPath $dir)) { New-Item -ItemType Directory -Path $dir -Force | Out-Null }
    $bytes = [Text.Encoding]::UTF8.GetBytes($trimmed)
    try {
        $cipher = [Security.Cryptography.ProtectedData]::Protect(
            $bytes,
            $script:MedRemindKeyEntropy,
            [Security.Cryptography.DataProtectionScope]::CurrentUser)
    } finally {
        [Array]::Clear($bytes, 0, $bytes.Length)
    }
    [IO.File]::WriteAllBytes($path, $cipher)
    [Array]::Clear($cipher, 0, $cipher.Length)
    return $path
}

function Read-AiKey {
    if (-not (Test-AiKeyStore)) { return $null }
    Add-Type -AssemblyName System.Security
    $cipher = [IO.File]::ReadAllBytes((Get-AiKeyStorePath))
    try {
        $bytes = [Security.Cryptography.ProtectedData]::Unprotect(
            $cipher,
            $script:MedRemindKeyEntropy,
            [Security.Cryptography.DataProtectionScope]::CurrentUser)
        $plain = [Text.Encoding]::UTF8.GetString($bytes)
        [Array]::Clear($bytes, 0, $bytes.Length)
        return $plain
    } catch {
        throw '无法解密已保存的 AI 密钥。密文只对保存它的 Windows 账号有效；换了账号或电脑时，请重新运行 scripts\ai-key.ps1 -Action set。'
    } finally {
        [Array]::Clear($cipher, 0, $cipher.Length)
    }
}

function Remove-AiKeyStore {
    $path = Get-AiKeyStorePath
    if ([IO.File]::Exists($path)) { Remove-Item -LiteralPath $path -Force }
    return $path
}

function Format-AiKeyHint {
    param([string]$Key)
    if ([string]::IsNullOrEmpty($Key)) { return '(未配置)' }
    if ($Key.Length -le 10) { return '****' }
    return $Key.Substring(0, 3) + '****' + $Key.Substring($Key.Length - 4)
}

# 把加密存储里的密钥注入当前进程；已有环境变量时以环境变量为准。
function Restore-AiKey {
    if (-not [string]::IsNullOrWhiteSpace($env:AI_API_KEY)) { return $false }
    $key = Read-AiKey
    if ([string]::IsNullOrWhiteSpace($key)) { return $false }
    $env:AI_API_KEY = $key
    return $true
}

function Get-AiApiSettings {
    param([string]$BaseUrl, [string]$Model)
    if (-not $BaseUrl) {
        $BaseUrl = if ($env:AI_API_BASE_URL) { $env:AI_API_BASE_URL } else { 'https://dashscope.aliyuncs.com/compatible-mode/v1' }
    }
    if (-not $Model) {
        $Model = if ($env:AI_API_MODEL) { $env:AI_API_MODEL } else { 'qwen-plus' }
    }
    return @{ BaseUrl = $BaseUrl.TrimEnd('/'); Model = $Model }
}

# 用最小请求验证密钥是否可用；只返回结论，不回显密钥。
function Test-AiKey {
    param([Parameter(Mandatory = $true)][string]$Key, [string]$BaseUrl, [string]$Model)
    $settings = Get-AiApiSettings -BaseUrl $BaseUrl -Model $Model
    $body = @{
        model      = $settings.Model
        messages   = @(@{ role = 'user'; content = '回复 OK' })
        max_tokens = 8
    } | ConvertTo-Json -Depth 5
    try {
        $response = Invoke-RestMethod -Uri ($settings.BaseUrl + '/chat/completions') -Method Post `
            -Headers @{ Authorization = "Bearer $Key" } -ContentType 'application/json' `
            -Body $body -TimeoutSec 40
        $content = $response.choices[0].message.content
        return @{ Ok = $true; Model = $settings.Model; Detail = "模型 $($settings.Model) 返回：$content" }
    } catch {
        $detail = $_.Exception.Message
        if ($_.ErrorDetails -and $_.ErrorDetails.Message) {
            $detail = $_.ErrorDetails.Message
        }
        if ($detail.Length -gt 300) { $detail = $detail.Substring(0, 300) + '…' }
        return @{ Ok = $false; Model = $settings.Model; Detail = $detail }
    }
}
