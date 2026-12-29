param(
    [ValidateSet('Start', 'Stop', 'Check', 'Backend', 'Frontend')]
    [string]$Action = 'Start',
    [switch]$NoBrowser
)

$ErrorActionPreference = 'Stop'
# Windows PowerShell web requests draw progress over existing console text.
# Keep startup diagnostics as plain lines, including in the legacy CMD host.
$ProgressPreference = 'SilentlyContinue'
$ProjectRoot = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'lib\ai-key-store.ps1')
$ScriptFile = $PSCommandPath
$RuntimeDir = Join-Path $ProjectRoot '.run'
$PowerShellExe = Join-Path $PSHOME 'powershell.exe'
if (-not (Test-Path -LiteralPath $PowerShellExe)) { $PowerShellExe = (Get-Command powershell.exe).Source }
[Console]::OutputEncoding = New-Object System.Text.UTF8Encoding($false)

function Import-LocalEnvironment {
    $file = Join-Path $ProjectRoot '.env.launcher'
    if (-not (Test-Path -LiteralPath $file)) { return }
    $number = 0
    foreach ($line in [IO.File]::ReadAllLines($file, [Text.Encoding]::UTF8)) {
        $number++
        if ($line -match '^\s*(#.*)?$') { continue }
        if ($line -notmatch '^\s*([A-Z][A-Z0-9_]*)\s*=(.*)$') { throw ".env.launcher 第 $number 行格式有误，应为 NAME=value。" }
        $name = $Matches[1]; $value = $Matches[2].Trim()
        if ($name -notmatch '^(DB_URL|DB_USERNAME|DB_PASSWORD|AI_[A-Z0-9_]+|SMS_GATEWAY_URL|SMS_GATEWAY_TOKEN|SMS_PROVIDER|SMS_EXPOSE_DEMO_CODE|SMS_CODE_TTL_SECONDS|SMS_COOLDOWN_SECONDS|SMS_MAX_PER_HOUR|WECHAT_APP_ID|WECHAT_APP_SECRET|WECHAT_MOCK_ENABLED|WECHAT_TIMEOUT_SECONDS|REALNAME_PROVIDER|REALNAME_PENDING_SECONDS|REALNAME_MAX_ATTEMPTS|REALNAME_GATEWAY_URL|REALNAME_GATEWAY_TOKEN|REALNAME_TIMEOUT_SECONDS|APP_ENV|APP_CRYPTO_KEY|APP_CRYPTO_LEGACY_DEV_READ|CACHE_TYPE|REDIS_HOST|REDIS_PORT|REDIS_PASSWORD|REDIS_HEALTH_ENABLED|WECHAT_REMINDER_TEMPLATE|WECHAT_REMINDER_TITLE_FIELD|WECHAT_REMINDER_TIME_FIELD|JWT_EXPIRATION_SECONDS|QUARTZ_ENABLED|REMINDER_DELIVERY_ENABLED|OLLAMA_[A-Z0-9_]+|JWT_SECRET|AVATAR_UPLOAD_DIR|MYSQL_SERVICE_NAME)$') {
            throw ".env.launcher 第 $number 行包含不支持的配置项。"
        }
        if ($value.Length -ge 2 -and (($value.StartsWith('"') -and $value.EndsWith('"')) -or ($value.StartsWith("'") -and $value.EndsWith("'")))) {
            $value = $value.Substring(1, $value.Length - 2)
        }
        [Environment]::SetEnvironmentVariable($name, $value, 'Process')
    }
}

function Test-Tcp([string]$ComputerName, [int]$Port) {
    $client = New-Object Net.Sockets.TcpClient
    try {
        $task = $client.ConnectAsync($ComputerName, $Port)
        if (-not $task.Wait(1500)) { return $false }
        return $client.Connected
    } catch { return $false } finally { $client.Dispose() }
}

function Test-Backend {
    try {
        $health = Invoke-RestMethod 'http://127.0.0.1:8080/actuator/health' -TimeoutSec 3
        return $health.status -eq 'UP'
    } catch { return $false }
}

function Test-Frontend {
    try {
        $page = Invoke-WebRequest 'http://127.0.0.1:5173/' -UseBasicParsing -TimeoutSec 3
        return $page.StatusCode -eq 200 -and $page.Content -match '/src/main\.(js|ts)'
    } catch { return $false }
}

function Read-OwnedWorker([string]$Component) {
    $path = Join-Path $RuntimeDir "$Component.json"
    if (-not (Test-Path -LiteralPath $path)) { return $null }
    $record = Get-Content -LiteralPath $path -Raw -Encoding UTF8 | ConvertFrom-Json
    $process = Get-Process -Id $record.processId -ErrorAction SilentlyContinue
    if ($null -eq $process) { return $null }
    if ($process.StartTime.ToUniversalTime().Ticks.ToString() -ne $record.startTicks) { return $null }
    if ($record.script -ne $ScriptFile) { return $null }
    return $process
}

function Start-Worker([string]$Component) {
    $old = Read-OwnedWorker $Component
    if ($null -ne $old) { Write-Host "$Component 已在启动中，继续等待。"; return $old }
    $log = Join-Path $RuntimeDir "$Component.log"
    $errLog = Join-Path $RuntimeDir "$Component.error.log"
    $arguments = '-NoLogo -NoProfile -ExecutionPolicy Bypass -File "{0}" -Action {1}' -f $ScriptFile, $Component
    $process = Start-Process -FilePath $PowerShellExe -ArgumentList $arguments -WorkingDirectory $ProjectRoot -WindowStyle Hidden -RedirectStandardOutput $log -RedirectStandardError $errLog -PassThru
    @{ processId = $process.Id; startTicks = $process.StartTime.ToUniversalTime().Ticks.ToString(); script = $ScriptFile } |
        ConvertTo-Json | Set-Content -LiteralPath (Join-Path $RuntimeDir "$Component.json") -Encoding UTF8
    return $process
}

function Wait-Ready([string]$Component, [int]$Seconds) {
    $watch = [Diagnostics.Stopwatch]::StartNew()
    $nextNotice = 20
    while ($watch.Elapsed.TotalSeconds -lt $Seconds) {
        $ready = if ($Component -eq 'Backend') { Test-Backend } else { Test-Frontend }
        if ($ready) { Write-Host "$Component 已就绪。"; return }
        if ($null -eq (Read-OwnedWorker $Component)) { throw "$Component 启动失败，请查看 .run\$Component.log 和 .run\$Component.error.log。" }
        if ($watch.Elapsed.TotalSeconds -ge $nextNotice) { Write-Host "仍在等待 $Component，首次下载依赖可能需要较长时间……"; $nextNotice += 20 }
        Start-Sleep -Seconds 2
    }
    throw "$Component 尚未就绪，请查看 .run 日志；后台进程继续运行，稍后可以再次双击启动。"
}

function Check-Tools {
    foreach ($tool in @('java.exe', 'javac.exe', 'mvn.cmd', 'node.exe', 'npm.cmd')) {
        if (-not (Get-Command $tool -ErrorAction SilentlyContinue)) { throw "找不到 $tool。请安装 JDK 17、Maven、Node.js 并加入 PATH，然后重新打开脚本。" }
    }
    $javaVersion = (& java.exe --version | Out-String)
    if ($javaVersion -notmatch '(?:openjdk|java)\s+(\d+)') { throw '无法识别 Java 版本，请使用 JDK 17 或以上。' }
    if ([int]$Matches[1] -lt 17) { throw '后端需要 JDK 17 或更高版本。' }
    $nodeVersion = (& node.exe --version | Out-String).Trim()
    if ($nodeVersion -notmatch '^v(\d+)' -or [int]$Matches[1] -lt 18) { throw '前端需要 Node.js 18 或更高版本，建议使用 Node.js 22。' }
    Write-Host "Java、Maven、Node.js 环境检查通过（Node $nodeVersion）。"
}

try {
    if ($Action -eq 'Stop') {
        foreach ($component in @('Frontend', 'Backend')) {
            $worker = Read-OwnedWorker $component
            if ($null -ne $worker) {
                & taskkill.exe /PID $worker.Id /T /F | Out-Null
                if ($LASTEXITCODE -ne 0) { throw "未能停止 $component，请查看任务管理器。" }
                Write-Host "已停止 $component。"
            } else { Write-Host "$component 没有由本脚本启动的运行进程。" }
        }
        Write-Host 'MySQL 服务保持运行；手动从 IDEA 等工具启动的服务不受影响。'
        exit 0
    }
    Import-LocalEnvironment
    # 密钥优先取环境变量；没有时从本机 DPAPI 加密存储解密，项目目录里不留明文。
    try {
        if (Restore-AiKey) { Write-Host '已从本机加密存储加载 AI 密钥。' }
    } catch {
        Write-Host "警告：$($_.Exception.Message)" -ForegroundColor Yellow
    }
    if ($Action -in @('Backend', 'Frontend')) {
        if ($Action -eq 'Backend') {
            Set-Location -LiteralPath (Join-Path $ProjectRoot 'backend')
            $env:JAVA_TOOL_OPTIONS = "$env:JAVA_TOOL_OPTIONS -Dfile.encoding=UTF-8 -Dsun.jnu.encoding=UTF-8".Trim()
            $repo = Join-Path $ProjectRoot 'work/m2'
            & mvn.cmd -s .mvn/settings.xml "-Dmaven.repo.local=$repo" '-DskipTests' spring-boot:run '-Dspring-boot.run.arguments=--server.port=8080'
        } else {
            Set-Location -LiteralPath (Join-Path $ProjectRoot 'frontend')
            if (-not (Test-Path -LiteralPath 'node_modules/vite/bin/vite.js')) {
                if (Test-Path -LiteralPath 'package-lock.json') { & npm.cmd ci } else { & npm.cmd install }
                if ($LASTEXITCODE -ne 0) { throw '前端依赖安装失败。' }
            }
            & npm.cmd run dev -- --host 127.0.0.1 --port 5173 --strictPort
        }
        exit $LASTEXITCODE
    }
    Check-Tools
    $dbServer = 'localhost'; $dbPort = 3306
    if ($env:DB_URL) {
        if ($env:DB_URL -notmatch '^jdbc:mysql://(\[[^\]]+\]|[^:/?]+)(?::(\d+))?[/?:]') { throw 'DB_URL 应为 jdbc:mysql://主机:端口/数据库 格式。' }
        $dbServer = $Matches[1].Trim('[', ']')
        if ($Matches[2]) { $dbPort = [int]$Matches[2] }
    }
    $mysqlReady = Test-Tcp $dbServer $dbPort
    if ($Action -eq 'Check') {
        Write-Host "MySQL 可连接：$mysqlReady；后端就绪：$(Test-Backend)；前端就绪：$(Test-Frontend)"
        Write-Host '配置检查不会启动服务，也不会修改数据库。'
        exit 0
    }
    New-Item -ItemType Directory -Path $RuntimeDir -Force | Out-Null
    # The lock prevents two double-clicks from starting duplicate workers.
    $lock = $null
    try { $lock = [IO.File]::Open((Join-Path $RuntimeDir 'startup.lock'), 'OpenOrCreate', 'ReadWrite', 'None') }
    catch { throw '另一个启动脚本正在运行，请等待它完成。' }
    try {
        if (-not $mysqlReady -and $dbServer -in @('localhost', '127.0.0.1', '::1')) {
            $services = @(Get-Service -ErrorAction SilentlyContinue | Where-Object { $_.Name -match '^(MySQL|MariaDB)' })
            if ($env:MYSQL_SERVICE_NAME) { $services = @(Get-Service -Name $env:MYSQL_SERVICE_NAME -ErrorAction Stop) }
            if ($services.Count -ne 1) { throw '无法唯一确定本机 MySQL 服务。请手动启动 MySQL，或在 .env.launcher 设置 MYSQL_SERVICE_NAME。' }
            try { Start-Service -Name $services[0].Name -ErrorAction Stop }
            catch { throw '无法启动 MySQL 服务。请右键启动脚本，选择“以管理员身份运行”，或在 Windows 服务中启动 MySQL。' }
            for ($i=0; $i -lt 15; $i++) {
                if (Test-Tcp $dbServer $dbPort) { $mysqlReady = $true; break }
                Start-Sleep -Seconds 1
            }
        }
        if (-not $mysqlReady) { throw "无法连接 MySQL（${dbServer}:$dbPort）。请检查服务、DB_URL 和端口。" }
        Write-Host 'MySQL 可连接，后端启动时将进一步检查账号、密码和数据结构。'
        if (Test-Backend) { Write-Host '后端 8080 已就绪，复用现有服务。' }
        else {
            if ((Test-Tcp '127.0.0.1' 8080) -and $null -eq (Read-OwnedWorker 'Backend')) { throw '8080 已被占用，但后端未通过健康检查。请先检查或停止占用它的程序。' }
            $null = Start-Worker 'Backend'; Wait-Ready 'Backend' 240
        }
        if (Test-Frontend) { Write-Host '前端 5173 已就绪，复用现有服务。' }
        else {
            if ((Test-Tcp '127.0.0.1' 5173) -and $null -eq (Read-OwnedWorker 'Frontend')) { throw '5173 已被其他程序占用，请先检查该程序。' }
            $null = Start-Worker 'Frontend'; Wait-Ready 'Frontend' 180
        }
        Write-Host '启动成功：http://localhost:5173'
        Write-Host '运行日志位于项目 .run 文件夹。关闭此窗口不会停止系统；停止请双击“停止系统.cmd”。'
        if (-not $env:AI_API_KEY -and $env:AI_PROVIDER -ne 'ollama') { Write-Host '未检测到 AI_API_KEY：运行 scripts\ai-key.ps1 -Action set 加密保存密钥，或设置系统环境变量后重启。' }
        if (-not $NoBrowser) { Start-Process 'http://localhost:5173' }
    } finally { if ($null -ne $lock) { $lock.Dispose() } }
    exit 0
} catch {
    Write-Host "错误：$($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
