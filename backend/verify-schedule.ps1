param([int]$Port = 8081)
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$ErrorActionPreference = 'Continue'
$base = "http://localhost:$Port/api/v1"

function Call($method, $path, $token, $bodyJson) {
  $headers = @{}
  if ($token) { $headers['Authorization'] = "Bearer $token" }
  $p = @{ Uri = "$base$path"; Method = $method; Headers = $headers; TimeoutSec = 15; UseBasicParsing = $true }
  if ($bodyJson) { $p['Body'] = $bodyJson; $p['ContentType'] = 'application/json; charset=utf-8' }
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
function Say($label, $value) { "{0,-34} {1}" -f $label, $value }
function CountOf($token, $profileId) { return @((Call 'Get' "/reminders?profileId=$profileId" $token).data).Count }

$login = Call 'Post' '/auth/login' $null (@{ username = 'iso1012144045'; password = 'Isolation#2026' } | ConvertTo-Json -Compress)
$token = $login.data.accessToken
$profiles = Call 'Get' '/medication-profiles' $token
$profileId = @($profiles.data)[0].id

# random offset so repeated runs never collide with an earlier plan
$start = (Get-Date).AddDays(90 + (Get-Random -Maximum 300)).ToString('yyyy-MM-dd')
$createBody = @{ profileId = $profileId; medicineId = 'med-demo-2'; dosageText = 'schedule probe'; times = @('08:00', '20:00'); startDate = $start; durationDays = 5; intervalDays = 1 } | ConvertTo-Json -Compress
$create = Call 'Post' '/reminders/otc' $token $createBody
$planId = $create.data.planId
Say 'POST /reminders/otc' "HTTP $($create.status) doses=$(@($create.data.tasks).Count) start=$start"

# 1. shorten to 2 days: doses beyond day 2 must be cancelled
$c1 = Call 'Put' "/reminders/plans/$planId/cycle" $token (@{ durationDays = 2 } | ConvertTo-Json -Compress)
Say 'PUT cycle durationDays=2' "HTTP $($c1.status) added=$($c1.data.added) restored=$($c1.data.restored) cancelled=$($c1.data.cancelled)"
Say '  keptFacts' ($c1.data.keptFacts -join ' ; ')
Say '  reminders now' (CountOf $token $profileId)

# 2. extend back to 5: the cancelled rows must be REVIVED, not re-inserted
$c2 = Call 'Put' "/reminders/plans/$planId/cycle" $token (@{ durationDays = 5 } | ConvertTo-Json -Compress)
Say 'PUT cycle durationDays=5' "HTTP $($c2.status) added=$($c2.data.added) restored=$($c2.data.restored) cancelled=$($c2.data.cancelled)"
Say '  reminders now' (CountOf $token $profileId)

# 3. change the plan times
$p1 = Call 'Put' "/reminders/plans/$planId" $token (@{ times = @('09:00', '21:00') } | ConvertTo-Json -Compress)
Say 'PUT plans/{id} times=09/21' "HTTP $($p1.status) added=$($p1.data.added) restored=$($p1.data.restored) cancelled=$($p1.data.cancelled)"
Say '  changes' ($p1.data.changes -join ' ; ')
Say '  reminders now' (CountOf $token $profileId)

# 4. change a single task's time, then collide on purpose
$list = Call 'Get' "/reminders?profileId=$profileId" $token
$task = @($list.data) | Where-Object { $_.status -eq 'PENDING' } | Select-Object -First 1
$u1 = Call 'Put' "/reminders/$($task.id)" $token (@{ time = '07:00' } | ConvertTo-Json -Compress)
Say 'PUT /reminders/{id} time=07:00' "HTTP $($u1.status) changed=$($u1.data.changed) at=$($u1.data.task.scheduledAt)"
Say '  changes' ($u1.data.changes -join ' ; ')
$u2 = Call 'Put' "/reminders/$($task.id)" $token (@{ time = '21:00' } | ConvertTo-Json -Compress)
Say 'PUT /reminders/{id} collide' "HTTP $($u2.status) code=$($u2.data.code)"
Say '  message' $u2.data.message

# 5. interval change
$c3 = Call 'Put' "/reminders/plans/$planId/cycle" $token (@{ durationDays = 5; intervalDays = 2 } | ConvertTo-Json -Compress)
Say 'PUT cycle intervalDays=2' "HTTP $($c3.status) added=$($c3.data.added) restored=$($c3.data.restored) cancelled=$($c3.data.cancelled)"
Say '  reminders now' (CountOf $token $profileId)
$c4 = Call 'Put' "/reminders/plans/$planId/cycle" $token (@{ durationDays = 0 } | ConvertTo-Json -Compress)
Say 'PUT cycle durationDays=0' "HTTP $($c4.status) code=$($c4.data.code)"
