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
function Say($label, $value) { "{0,-36} {1}" -f $label, $value }

$login = Call 'Post' '/auth/login' $null (@{ username = 'iso1012144045'; password = 'Isolation#2026' } | ConvertTo-Json -Compress)
$token = $login.data.accessToken
$profiles = Call 'Get' '/medication-profiles' $token
$profileId = @($profiles.data)[0].id

# fresh plan 60 days out, 3 doses a day for 2 days = 6 doses
$start = (Get-Date).AddDays(60).ToString('yyyy-MM-dd')
$month = (Get-Date).AddDays(60).ToString('yyyy-MM')
$createBody = @{ profileId = $profileId; medicineId = 'med-demo-3'; dosageText = 'calendar probe'; times = @('08:00', '12:00', '20:00'); startDate = $start; durationDays = 2; intervalDays = 1 } | ConvertTo-Json -Compress
$create = Call 'Post' '/reminders/otc' $token $createBody
Say 'POST /reminders/otc' "HTTP $($create.status) doses=$(@($create.data.tasks).Count) start=$start"
$doses = @($create.data.tasks)

$cal = Call 'Get' "/reminders/calendar?profileId=$profileId&month=$month" $token
Say 'GET /reminders/calendar' "HTTP $($cal.status) month=$($cal.data.month)"
Say '  summary' "expected=$($cal.data.summary.expected) taken=$($cal.data.summary.taken) missed=$($cal.data.summary.missed) skipped=$($cal.data.summary.skipped) pending=$($cal.data.summary.pending) activeDays=$($cal.data.summary.activeDays) rate=$($cal.data.summary.rate)"
Say '  range' "$($cal.data.range.firstMonth) .. $($cal.data.range.lastMonth)"
Say '  plans.count' (@($cal.data.plans).Count)
foreach ($p in @($cal.data.plans)) { "    plan=$($p.planId) color=$($p.color) times=$($p.times -join ',') pendingCount=$($p.pendingCount) deleted=$($p.deleted) canEdit=$($p.canEdit)" }
Say '  days.count' (@($cal.data.days).Count)
foreach ($d in @($cal.data.days)) { "    $($d.date) exp=$($d.expected) taken=$($d.taken) pending=$($d.pending) status=$($d.status) marks=$(@($d.planMarks).Count) items=$(@($d.items).Count)" }

# the key assertion: postponing one dose must NOT increase expected
$postpone = Call 'Post' "/reminders/$($doses[0].id)/actions" $token (@{ action = 'POSTPONED'; postponeMinutes = 30; missedMinutes = 1440 } | ConvertTo-Json -Compress)
Say 'POST actions POSTPONED' "HTTP $($postpone.status) carrier=$($postpone.data.newTask.status)"
$cal2 = Call 'Get' "/reminders/calendar?profileId=$profileId&month=$month" $token
Say 'calendar after postpone' "expected=$($cal2.data.summary.expected) pending=$($cal2.data.summary.pending) days=$(@($cal2.data.days).Count)"
Say '  items on first day' (@($cal2.data.days)[0].items).Count
foreach ($i in @((@($cal2.data.days)[0].items))) { "    $($i.scheduledAt) | $($i.status) | $($i.medicineName)" }

$bad = Call 'Get' "/reminders/calendar?profileId=$profileId&month=2026-13" $token
Say 'invalid month' "HTTP $($bad.status) days=$(@($bad.data.days).Count) plans=$(@($bad.data.plans).Count)"
$cross = Call 'Get' "/reminders/calendar?profileId=p-demo-self&month=$month" $token
Say 'other profile' "HTTP $($cross.status) code=$($cross.data.code)"
