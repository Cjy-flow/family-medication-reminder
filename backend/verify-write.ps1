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
function Say($label, $value) { "{0,-38} {1}" -f $label, $value }

# start 30 days ahead: never overlaps a previous run, so the script is repeatable
$start = (Get-Date).AddDays(30).ToString('yyyy-MM-dd')

$login = Call 'Post' '/auth/login' $null (@{ username = 'iso1012144045'; password = 'Isolation#2026' } | ConvertTo-Json -Compress)
$token = $login.data.accessToken
Say 'login' "HTTP $($login.status)"

$profiles = Call 'Get' '/medication-profiles' $token
$profileId = @($profiles.data)[0].id
Say 'profile id' $profileId

$createBody = @{ profileId = $profileId; medicineId = 'med-demo-1'; dosageText = 'one tablet after meal'; times = @('08:00', '20:00'); startDate = $start; durationDays = 3; intervalDays = 1 } | ConvertTo-Json -Compress
$create = Call 'Post' '/reminders/otc' $token $createBody
Say 'POST /reminders/otc' "HTTP $($create.status) planId=$($create.data.planId)"
$planId = $create.data.planId
$tasks = @($create.data.tasks)
Say '  tasks' "$($tasks.Count) start=$start"

# 1. startDate 是 30 天后，TAKEN 必然落在 2 小时确认窗口之外 → 409 CONFIRM_OUT_OF_WINDOW。
#    成功路径由 verify-e2e.ps1（本日 now+30min）覆盖。
$first = $tasks[0]
$taken = Call 'Post' "/reminders/$($first.id)/actions" $token (@{ action = 'TAKEN' } | ConvertTo-Json -Compress)
Say 'actions TAKEN (30 days ahead)' "HTTP $($taken.status) code=$($taken.data.code)"
Say '  message' $taken.data.message
$repeat = Call 'Post' "/reminders/$($first.id)/actions" $token (@{ action = 'TAKEN' } | ConvertTo-Json -Compress)
Say 'actions TAKEN again (out of window)' "HTTP $($repeat.status) code=$($repeat.data.code)"

# 2. postpone twice (second one acts on the new carrier), third must hit the limit
$target = $tasks[1]
$p1 = Call 'Post' "/reminders/$($target.id)/actions" $token (@{ action = 'POSTPONED'; postponeMinutes = 30; missedMinutes = 1440 } | ConvertTo-Json -Compress)
Say 'actions POSTPONED #1' "HTTP $($p1.status) origin=$($p1.data.task.status) carrier=$($p1.data.newTask.status)"
$carrierId = $p1.data.newTask.id
$p2 = Call 'Post' "/reminders/$carrierId/actions" $token (@{ action = 'POSTPONED'; postponeMinutes = 30; missedMinutes = 1440 } | ConvertTo-Json -Compress)
Say 'actions POSTPONED #2' "HTTP $($p2.status) carrier=$($p2.data.newTask.status)"
Say '  message' $p2.data.message
$p3 = Call 'Post' "/reminders/$($p2.data.newTask.id)/actions" $token (@{ action = 'POSTPONED'; postponeMinutes = 30; missedMinutes = 1440 } | ConvertTo-Json -Compress)
Say 'actions POSTPONED #3 over limit' "HTTP $($p3.status) code=$($p3.data.code)"
Say '  message' $p3.data.message

# 3. cancel postpone: the dose goes back to its original time
$cancel = Call 'Post' "/reminders/$($target.id)/postpone/cancel" $token (@{ missedMinutes = 1440 } | ConvertTo-Json -Compress)
Say 'postpone/cancel' "HTTP $($cancel.status) root=$($cancel.data.task.status) cancelled=$($cancel.data.cancelledTasks -join ',')"
Say '  revertedTo' $cancel.data.revertedTo

# 4. swap medicine: plan changes, historical record snapshots must not
$swap = Call 'Put' "/reminders/plans/$planId/medicine" $token (@{ medicineId = 'med-demo-2' } | ConvertTo-Json -Compress)
Say 'PUT plans/{id}/medicine' "HTTP $($swap.status) changed=$($swap.data.changed)"
Say '  from -> to' "$($swap.data.previousName) -> $($swap.data.medicineName)"
$records = Call 'Get' "/medication-records?profileId=$profileId" $token
$recordList = @($records.data)
Say 'GET /medication-records' "HTTP $($records.status) count=$($recordList.Count)"
foreach ($r in $recordList) { "    - $($r.actualAt) | $($r.action) | $($r.medicineName) | $($r.actorName)/$($r.actorRole)" }

# 5. delete plan: pending doses cancelled, processed ones kept
$removed = Call 'Delete' "/reminders/plans/$planId" $token $null
Say 'DELETE plans/{id}' "HTTP $($removed.status) cancelled=$($removed.data.cancelled)"
Say '  keptFacts' ($removed.data.keptFacts -join ' ; ')
$after = Call 'Get' "/reminders?profileId=$profileId" $token
$afterList = @($after.data)
Say 'GET /reminders after delete' "HTTP $($after.status) count=$($afterList.Count)"
foreach ($t in $afterList) { "    - $($t.scheduledAt) | $($t.status) | planDeletedAt=$($t.planDeletedAt)" }
$editDeleted = Call 'Put' "/reminders/plans/$planId/medicine" $token (@{ medicineId = 'med-demo-3' } | ConvertTo-Json -Compress)
Say 'PUT on a deleted plan' "HTTP $($editDeleted.status) code=$($editDeleted.data.code)"
