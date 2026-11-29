param(
    [ValidateSet('set', 'import-env', 'status', 'test', 'clear')]
    [string]$Action = 'status',
    [string]$Model,
    [string]$BaseUrl,
    [switch]$NoTest
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
[Console]::OutputEncoding = New-Object System.Text.UTF8Encoding($false)
. (Join-Path $PSScriptRoot 'lib\ai-key-store.ps1')

function Read-PlainFromConsole {
    $secure = Read-Host -Prompt '请输入新的 AI_API_KEY（输入内容不会显示）' -AsSecureString
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try { return [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr) }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
}

try {
    switch ($Action) {
        'set' {
            $key = Read-PlainFromConsole
            if ([string]::IsNullOrWhiteSpace($key)) { throw '未输入密钥，已取消。' }
            $key = $key.Trim()
            Write-Host ('待保存的密钥：' + (Format-AiKeyHint $key))
            if (-not $NoTest) {
                Write-Host '正在验证密钥是否可用……'
                $result = Test-AiKey -Key $key -BaseUrl $BaseUrl -Model $Model
                if (-not $result.Ok) {
                    Write-Host ('验证失败：' + $result.Detail) -ForegroundColor Red
                    throw '密钥未保存。请确认 Key、模型名和服务地址后重试；确实要先保存可加 -NoTest。'
                }
                Write-Host ('验证通过：' + $result.Detail) -ForegroundColor Green
            }
            $path = Save-AiKey -Key $key
            $key = $null
            Write-Host ('已加密保存到：' + $path) -ForegroundColor Green
            Write-Host '密文只能由当前 Windows 账号解密；项目目录里不会出现明文。'
        }
        'import-env' {
            if ([string]::IsNullOrWhiteSpace($env:AI_API_KEY)) { throw '当前环境变量 AI_API_KEY 为空，无法导入。' }
            $path = Save-AiKey -Key $env:AI_API_KEY
            Write-Host ('已把环境变量中的密钥加密保存到：' + $path) -ForegroundColor Green
            Write-Host ('指纹：' + (Format-AiKeyHint $env:AI_API_KEY))
            if (-not $NoTest) {
                $result = Test-AiKey -Key $env:AI_API_KEY -BaseUrl $BaseUrl -Model $Model
                if ($result.Ok) { Write-Host ('验证通过：' + $result.Detail) -ForegroundColor Green }
                else { Write-Host ('验证未通过：' + $result.Detail) -ForegroundColor Yellow }
            }
            Write-Host '确认无误后，请把 .env.launcher 里的 AI_API_KEY 一行删除或注释掉。'
        }
        'status' {
            $key = Read-AiKey
            if ($key) {
                Write-Host ('已保存密钥：' + (Format-AiKeyHint $key)) -ForegroundColor Green
                Write-Host ('存储位置：' + (Get-AiKeyStorePath))
            } else {
                Write-Host '尚未保存密钥。运行 scripts\ai-key.ps1 -Action set 进行设置。' -ForegroundColor Yellow
            }
            if ($env:AI_API_KEY) {
                Write-Host ('当前会话环境变量 AI_API_KEY：' + (Format-AiKeyHint $env:AI_API_KEY) + '（优先于加密存储）')
            } else {
                Write-Host '当前会话没有 AI_API_KEY 环境变量。'
            }
            $settings = Get-AiApiSettings -BaseUrl $BaseUrl -Model $Model
            Write-Host ('服务地址：' + $settings.BaseUrl + '；模型：' + $settings.Model)
        }
        'test' {
            $key = Read-AiKey
            if (-not $key) { $key = $env:AI_API_KEY }
            if (-not $key) { throw '没有可用密钥：请先运行 scripts\ai-key.ps1 -Action set。' }
            Write-Host ('使用密钥：' + (Format-AiKeyHint $key))
            $result = Test-AiKey -Key $key -BaseUrl $BaseUrl -Model $Model
            if ($result.Ok) {
                Write-Host ('验证通过：' + $result.Detail) -ForegroundColor Green
                exit 0
            }
            Write-Host ('验证失败：' + $result.Detail) -ForegroundColor Red
            exit 1
        }
        'clear' {
            $path = Remove-AiKeyStore
            Write-Host ('已删除加密密钥：' + $path) -ForegroundColor Green
            Write-Host '环境变量中的密钥不受影响；如需清除，请关闭当前终端或删除用户环境变量。'
        }
    }
    exit 0
} catch {
    Write-Host ('错误：' + $_.Exception.Message) -ForegroundColor Red
    exit 1
}
