param([int]$Port = 8081)
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$ErrorActionPreference = 'Continue'
$base = "http://localhost:$Port/api/v1"

function Call($method, $path, $token, $bodyJson) {
  $headers = @{}
  if ($token) { $headers['Authorization'] = "Bearer $token" }
  $p = @{ Uri = "$base$path"; Method = $method; Headers = $headers; TimeoutSec = 15; UseBasicParsing = $true }
  if ($bodyJson) {
    $p['Body'] = [System.Text.Encoding]::UTF8.GetBytes($bodyJson)
    $p['ContentType'] = 'application/json'
  }
  try {
    $resp = Invoke-WebRequest @p
    $text = [System.Text.Encoding]::UTF8.GetString($resp.RawContentStream.ToArray())
    return @{ status = [int]$resp.StatusCode; data = $(if ($text) { ConvertFrom-Json $text } else { $null }) }
  } catch {
    $code = -1; $text = ''
    try { $code = [int]$_.Exception.Response.StatusCode } catch { }
    try {
      $stream = $_.Exception.Response.GetResponseStream()
      if ($stream) { $reader = New-Object System.IO.StreamReader($stream, [System.Text.Encoding]::UTF8); $text = $reader.ReadToEnd() }
    } catch { }
    return @{ status = $code; data = $(if ($text) { try { ConvertFrom-Json $text } catch { $null } } else { $null }) }
  }
}
function Say($label, $value) { "{0,-40} {1}" -f $label, $value }

$login = Call 'Post' '/auth/login' $null (@{ username = 'iso1012144045'; password = 'Isolation#2026' } | ConvertTo-Json -Compress)
$token = $login.data.accessToken
$profileId = @((Call 'Get' '/medication-profiles' $token).data)[0].id

# exactly the form in the screenshot: today, 3 times, 15 days
$today = (Get-Date).ToString('yyyy-MM-dd')
$body = @{ profileId = $profileId; medicineId = 'med-demo-1'; dosageText = 'one tablet after meal'; times = @('08:00', '12:00', '18:00'); startDate = $today; durationDays = 15; intervalDays = 1 } | ConvertTo-Json -Compress
$r = Call 'Post' '/reminders/otc' $token $body
Say "POST /reminders/otc (today/3times/15d)" "HTTP $($r.status) doses=$(@($r.data.tasks).Count)"
if ($r.status -ne 200) { Say '  code' $r.data.code; Say '  message' $r.data.message }
$list = Call 'Get' "/reminders?profileId=$profileId" $token
Say 'GET /reminders' "HTTP $($list.status) count=$(@($list.data).Count)"
$cal = Call 'Get' "/reminders/calendar?profileId=$profileId&month=$((Get-Date).ToString('yyyy-MM'))" $token
Say 'GET /reminders/calendar' "HTTP $($cal.status) days=$(@($cal.data.days).Count) expected=$($cal.data.summary.expected)"
