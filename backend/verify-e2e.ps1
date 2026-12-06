param([int]$Port = 8080)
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
function Say($label, $value) { "{0,-40} {1}" -f $label, $value }

Write-Output '===== A. auth and current profile (demo) ====='
$login = Call 'Post' '/auth/login' $null (@{ username = 'demo'; password = 'demo1234' } | ConvertTo-Json -Compress)
$demo = $login.data.accessToken
Say 'POST /auth/login' "HTTP $($login.status)"
Say '  response.username' $login.data.username
Say '  response.currentProfileId' $login.data.currentProfileId

$me = Call 'Get' '/me' $demo
Say 'GET  /me' "HTTP $($me.status) currentProfileId=$($me.data.currentProfileId)"

$own = Call 'Post' '/me/current-profile' $demo (@{ profileId = 'p-demo-self' } | ConvertTo-Json -Compress)
Say 'POST /me/current-profile (own)' "HTTP $($own.status)"
$cross = Call 'Post' '/me/current-profile' $demo (@{ profileId = 'p-demo-elder' } | ConvertTo-Json -Compress)
Say 'POST /me/current-profile (other)' "HTTP $($cross.status) code=$($cross.data.code)"

$list = Call 'Get' '/reminders?profileId=p-demo-self' $demo
$count = @($list.data).Count
Say 'GET  /reminders (demo seed)' "HTTP $($list.status) count=$count"
if ($count -ge 1) {
  $t = $list.data[0]
  Say '  first: name/status/time' "$($t.medicineName) / $($t.status) / $($t.scheduledAt)"
  Say '  derived: postponed/left/cancelable' "$($t.postponeCount) / $($t.postponeRemaining) / $($t.cancelPostponeAllowed)"
  Say '  sourceLabel' $t.sourceLabel
}
$badProfile = Call 'Put' '/medication-profiles/p-demo-elder' $demo '{}'
Say 'PUT  medication-profiles (other)' "HTTP $($badProfile.status) code=$($badProfile.data.code)"

Write-Output ''
Write-Output '===== B. full write flow (disposable account) ====='
$iso = Call 'Post' '/auth/login' $null (@{ username = 'iso1012144045'; password = 'Isolation#2026' } | ConvertTo-Json -Compress)
Say 'POST /auth/login (disposable)' "HTTP $($iso.status)"
$token = $iso.data.accessToken

$profileBody = @{ displayName = 'E2E Test Profile'; profileType = 'SELF'; birthDate = '1990-05-20'; creationReason = 'automated end-to-end verification' } | ConvertTo-Json -Compress
$profile = Call 'Post' '/medication-profiles' $token $profileBody
Say 'POST /medication-profiles' "HTTP $($profile.status)"
$profileId = $profile.data.id
Say '  profile id' $profileId

$meds = Call 'Get' '/medicines' $token
$medList = @($meds.data)
Say 'GET  /medicines' "HTTP $($meds.status) count=$($medList.Count)"
foreach ($m in $medList) { "    - $($m.id) | $($m.displayName) | special=$($m.isSpecial) | $($m.status)" }
$medicine = $medList | Where-Object { -not $_.isSpecial } | Select-Object -First 1
if (-not $medicine) { Write-Output 'no normal medicine available, skip write checks'; exit 0 }
Say '  picked medicine' "$($medicine.id) $($medicine.displayName)"

$now = Get-Date
$today = $now.ToString('yyyy-MM-dd')
# TAKEN 有 2 小时窗口：只收本日且 scheduledAt <= now+120min 的剂次。
# 创建 OTC 计划时已过时间点会直接落 SKIPPED，不能用过去时间造数，
# 所以窗口内用「本日 now+30min」，窗口外用「本日 now+3h」。
$times = @($now.AddMinutes(30).ToString('HH:mm'))
$hasOutOfWindowSlot = ($now.AddHours(3).Date -eq $now.Date)
if ($hasOutOfWindowSlot) { $times += $now.AddHours(3).ToString('HH:mm') }
$createBody = @{ profileId = $profileId; medicineId = $medicine.id; dosageText = 'one tablet after meal'; times = $times; startDate = $today; durationDays = 3; intervalDays = 1 } | ConvertTo-Json -Compress
$create = Call 'Post' '/reminders/otc' $token $createBody
Say 'POST /reminders/otc' "HTTP $($create.status) planId=$($create.data.planId) times=$($times -join ',')"
$created = @($create.data.tasks)
Say '  created tasks' $created.Count
foreach ($t in $created) { "    - $($t.scheduledAt) | $($t.status) | $($t.frequencyText)" }

$again = Call 'Post' '/reminders/otc' $token $createBody
Say 'POST /reminders/otc (duplicate)' "HTTP $($again.status) code=$($again.data.code)"
Say '  message' $again.data.message

$mine = Call 'Get' "/reminders?profileId=$profileId" $token
$mineList = @($mine.data)
Say 'GET  /reminders (mine)' "HTTP $($mine.status) count=$($mineList.Count)"

$checkAt = Get-Date
$inWindow = @($mineList | Where-Object {
  $_.status -eq 'PENDING' -and
  [datetime]::Parse($_.scheduledAt) -ge $checkAt -and
  [datetime]::Parse($_.scheduledAt) -le $checkAt.AddMinutes(120)
})
$take = $inWindow | Select-Object -First 1
if ($take) {
  $action = Call 'Post' "/reminders/$($take.id)/actions" $token (@{ action = 'TAKEN' } | ConvertTo-Json -Compress)
  Say 'POST actions TAKEN (in window)' "HTTP $($action.status) task=$($action.data.task.status)"
  Say '  record action / medicine snapshot' "$($action.data.record.action) / $($action.data.record.medicineName)"
  $repeat = Call 'Post' "/reminders/$($take.id)/actions" $token (@{ action = 'TAKEN' } | ConvertTo-Json -Compress)
  Say 'POST actions TAKEN again (ALREADY_RECORDED)' "HTTP $($repeat.status) code=$($repeat.data.code)"
} else {
  Say 'POST actions TAKEN (in window)' 'SKIP no PENDING dose within now..now+2h'
}

# 窗口外（本日 now+3h）：TAKEN 必须被 409 / CONFIRM_OUT_OF_WINDOW 拒绝
if ($hasOutOfWindowSlot) {
  $checkOutAt = Get-Date
  $outWindow = @($mineList | Where-Object {
    $_.status -eq 'PENDING' -and
    [datetime]::Parse($_.scheduledAt).Date -eq $checkOutAt.Date -and
    [datetime]::Parse($_.scheduledAt) -gt $checkOutAt.AddMinutes(120)
  })
  $out = $outWindow | Select-Object -First 1
  if ($out) {
    $rejected = Call 'Post' "/reminders/$($out.id)/actions" $token (@{ action = 'TAKEN' } | ConvertTo-Json -Compress)
    Say 'POST actions TAKEN (out of window)' "HTTP $($rejected.status) code=$($rejected.data.code)"
    Say '  message' $rejected.data.message
  } else {
    Say 'POST actions TAKEN (out of window)' 'SKIP no out-of-window PENDING dose today'
  }
} else {
  Say 'POST actions TAKEN (out of window)' 'SKIP less than 3h left today'
}

$future = $mineList | Where-Object { $_.status -eq 'PENDING' } | Select-Object -First 1
if ($future) {
  $postpone = Call 'Post' "/reminders/$($future.id)/actions" $token (@{ action = 'POSTPONED'; postponeMinutes = 30; missedMinutes = 600 } | ConvertTo-Json -Compress)
  Say 'POST actions POSTPONED' "HTTP $($postpone.status) origin=$($postpone.data.task.status) carrier=$($postpone.data.newTask.status)"
  Say '  origin postponedUntil' $postpone.data.task.postponedUntil
  if ($postpone.data.newTask) {
    $cancel = Call 'Post' "/reminders/$($future.id)/postpone/cancel" $token (@{ missedMinutes = 600 } | ConvertTo-Json -Compress)
    Say 'POST postpone/cancel' "HTTP $($cancel.status) root=$($cancel.data.task.status) cancelled=$($cancel.data.cancelledTasks -join ',')"
  }
}

$overdue = $mineList | Where-Object { $_.status -eq 'SKIPPED' } | Select-Object -First 1
if ($overdue) {
  $reject = Call 'Post' "/reminders/$($overdue.id)/actions" $token (@{ action = 'POSTPONED'; postponeMinutes = 30; missedMinutes = 60 } | ConvertTo-Json -Compress)
  Say 'POST actions (out of window)' "HTTP $($reject.status) code=$($reject.data.code)"
  Say '  message' $reject.data.message
}
