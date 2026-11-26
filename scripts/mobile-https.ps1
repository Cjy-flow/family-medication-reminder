param([string]$LanIp,[switch]$PrepareOnly)
$ErrorActionPreference='Stop'
$ProgressPreference='SilentlyContinue'
[Console]::OutputEncoding=New-Object System.Text.UTF8Encoding($false)
$project=Split-Path -Parent $PSScriptRoot
$certDir=Join-Path $project '.run/mobile-https'
if(-not $LanIp){
    $net=@(Get-NetIPConfiguration | Where-Object {$_.IPv4DefaultGateway -and $_.NetAdapter.Status -eq 'Up'})
    if($net.Count -ne 1){throw '无法唯一确定局域网地址，请使用 -LanIp 指定电脑的 IPv4 地址。'}
    $LanIp=$net[0].IPv4Address.IPAddress
}
$parsed=$null
if(-not [Net.IPAddress]::TryParse($LanIp,[ref]$parsed) -or $parsed.AddressFamily -ne [Net.Sockets.AddressFamily]::InterNetwork){throw '请提供有效 IPv4 地址。'}
$null=Get-Command keytool.exe -ErrorAction Stop
New-Item -ItemType Directory -Path $certDir -Force | Out-Null
$passwordFile=Join-Path $certDir 'password.txt'
if(-not (Test-Path -LiteralPath $passwordFile)){[IO.File]::WriteAllText($passwordFile,([Guid]::NewGuid().ToString('N')+[Guid]::NewGuid().ToString('N')))}
$env:MEDREMIND_CERT_PASSWORD=[IO.File]::ReadAllText($passwordFile).Trim()
function Invoke-Keytool([string[]]$Options){
    $ErrorActionPreference='Continue'
    $output=& keytool.exe '-J-Duser.language=en' '-J-Dfile.encoding=UTF-8' @Options 2>&1
    if($LASTEXITCODE -ne 0){throw "证书生成失败：$($output -join [Environment]::NewLine)"}
}
try{
    $root=Join-Path $certDir 'root-ca.p12'
    $public=Join-Path $certDir 'phone-ca.cer'
    if(-not (Test-Path -LiteralPath $root)){
        Invoke-Keytool @('-genkeypair','-alias','medremind-root','-keyalg','RSA','-keysize','2048','-dname','CN=MedRemind Local Test CA','-validity','365','-ext','bc:c','-ext','ku=keyCertSign,cRLSign','-keystore',$root,'-storetype','PKCS12','-storepass:env','MEDREMIND_CERT_PASSWORD','-noprompt')
    }
    Invoke-Keytool @('-exportcert','-alias','medremind-root','-keystore',$root,'-storepass:env','MEDREMIND_CERT_PASSWORD','-file',$public)
    $leaf=Join-Path $certDir "server-$LanIp.p12"
    if(-not (Test-Path -LiteralPath $leaf)){
        $san="SAN=ip:$LanIp,ip:127.0.0.1,dns:localhost"
        Invoke-Keytool @('-genkeypair','-alias','server','-keyalg','RSA','-keysize','2048','-dname',"CN=$LanIp",'-validity','90','-keystore',$leaf,'-storetype','PKCS12','-storepass:env','MEDREMIND_CERT_PASSWORD','-noprompt')
        $csr=Join-Path $certDir "server-$LanIp.csr"
        $signed=Join-Path $certDir "server-$LanIp.cer"
        Invoke-Keytool @('-certreq','-alias','server','-keystore',$leaf,'-storepass:env','MEDREMIND_CERT_PASSWORD','-file',$csr)
        Invoke-Keytool @('-gencert','-alias','medremind-root','-keystore',$root,'-storepass:env','MEDREMIND_CERT_PASSWORD','-infile',$csr,'-outfile',$signed,'-validity','90','-ext',$san,'-ext','bc=ca:false','-ext','ku=digitalSignature,keyEncipherment','-ext','eku=serverAuth')
        Invoke-Keytool @('-importcert','-alias','medremind-root','-keystore',$leaf,'-storepass:env','MEDREMIND_CERT_PASSWORD','-file',$public,'-noprompt')
        Invoke-Keytool @('-importcert','-alias','server','-keystore',$leaf,'-storepass:env','MEDREMIND_CERT_PASSWORD','-file',$signed,'-noprompt')
    }
    # Reject incomplete/expired certificates instead of serving an untrusted leaf.
    $leafCert=New-Object System.Security.Cryptography.X509Certificates.X509Certificate2
    $leafCert.Import($leaf,$env:MEDREMIND_CERT_PASSWORD,[System.Security.Cryptography.X509Certificates.X509KeyStorageFlags]::EphemeralKeySet)
    if($leafCert.Issuer -ne 'CN=MedRemind Local Test CA' -or $leafCert.NotAfter -lt (Get-Date).AddDays(1)){throw 'HTTPS 证书尚未签发完成或已过期，请重新准备该 IP 的证书。'}
    $leafCert.Dispose()
    $shareDir=Join-Path $project 'outputs/mobile-https'
    New-Item -ItemType Directory -Path $shareDir -Force | Out-Null
    Copy-Item -LiteralPath $public -Destination (Join-Path $shareDir 'phone-ca.cer') -Force
    $env:MEDREMIND_HTTPS_PFX=$leaf
    $env:MEDREMIND_HTTPS_PASSWORD_FILE=$passwordFile
    $env:MEDREMIND_PHONE_CA=$public
    Write-Host "手机 HTTPS 地址：https://${LanIp}:5175"
    Write-Host "手机需手动安装并信任公开证书：$public"
    Write-Host '仅传送 phone-ca.cer，勿传送 p12、password.txt 等私钥文件。'
    $fingerprint=(Get-FileHash -LiteralPath $public -Algorithm SHA256).Hash
    Write-Host "证书 SHA256：$fingerprint"
    if($PrepareOnly){exit 0}
    try{$health=Invoke-RestMethod 'http://127.0.0.1:8080/actuator/health' -TimeoutSec 3;if($health.status -ne 'UP'){throw 'not ready'}}catch{throw '请先运行启动系统.cmd，保证后端正常运行。'}
    Set-Location -LiteralPath (Join-Path $project 'frontend')
    Write-Host '在手机先导入并信任证书，再打开 HTTPS 地址，允许麦克风。此窗口需保持运行。'
    & npm.cmd run dev -- --host 0.0.0.0 --port 5175 --strictPort
    exit $LASTEXITCODE
}finally{Remove-Item Env:MEDREMIND_CERT_PASSWORD -ErrorAction SilentlyContinue}
