param([int]$Port = 8081)
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$ErrorActionPreference = 'Continue'
$base = "http://localhost:$Port/api/v1"

function Call($method, $path, $token, $bodyJson) {
  $headers = @{}
  if ($token) { $headers['Authorization'] = "Bearer $token" }
  $p = @{ Uri = "$base$path"; Method = $method; Headers = $headers; TimeoutSec = 15; UseBasicParsing = $true }
  if ($bodyJson) {
    # send raw UTF-8 bytes: PowerShell 5.1 otherwise encodes the body as Latin-1
    # and Chinese text arrives mangled (which is a test-harness bug, not a server one)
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
function Say($label, $value) { "{0,-34} {1}" -f $label, $value }

$demo = (Call 'Post' '/auth/login' $null (@{ username = 'demo'; password = 'demo1234' } | ConvertTo-Json -Compress)).data.accessToken
$iso = (Call 'Post' '/auth/login' $null (@{ username = 'iso1012144045'; password = 'Isolation#2026' } | ConvertTo-Json -Compress)).data.accessToken

$r0 = Call 'Get' '/family/relations' $demo
Say 'GET /family/relations' "HTTP $($r0.status) count=$(@($r0.data).Count)"

# invite by a free-text name: the invitee may not have an account yet
$inv = Call 'Post' '/family/invitations' $demo (@{ profileId = 'p-demo-self'; inviteeName = 'NonExistPerson'; proposedRelation = 'CAREGIVER' } | ConvertTo-Json -Compress)
Say 'POST /family/invitations' "HTTP $($inv.status) code=$($inv.data.invitationCode)"
$invId = $inv.data.id
Say '  inviteeName / expiresAt' "$($inv.data.inviteeName) / $($inv.data.expiresAt)"

# wrong person must not be able to accept it
$wrong = Call 'Post' "/family/invitations/$invId/accept" $iso '{}'
Say 'accept by wrong person' "HTTP $($wrong.status) code=$($wrong.data.code)"

# invite the disposable account by the display name it actually has, then accept it for real.
# read it back from /me instead of hard-coding: the literal would depend on the script's own encoding
$isoName = (Call 'Get' '/me' $iso).data.displayName
$inv2 = Call 'Post' '/family/invitations' $demo (@{ profileId = 'p-demo-self'; inviteeName = $isoName } | ConvertTo-Json -Compress)
$ok = Call 'Post' "/family/invitations/$($inv2.data.id)/accept" $iso '{}'
Say 'accept by right person' "HTTP $($ok.status) status=$($ok.data.status) acceptedAt=$($ok.data.acceptedAt)"

$r1 = Call 'Get' '/family/relations' $demo
$rel = @($r1.data)[0]
Say 'GET /family/relations after' "HTTP $($r1.status) count=$(@($r1.data).Count)"
Say '  relation' "$($rel.relationType) / $($rel.status) / relatedUserName=$($rel.relatedUserName) / auth=$($rel.authorizations -join ',')"

$bad = Call 'Put' "/family/relations/$($rel.id)/authorizations" $demo (@{ authorizations = @('VIEW_PROFILE', 'EDIT_PROFILE_INFO') } | ConvertTo-Json -Compress)
Say 'PUT authorizations (invalid code)' "HTTP $($bad.status) code=$($bad.data.code)"
Say '  message' $bad.data.message

$good = Call 'Put' "/family/relations/$($rel.id)/authorizations" $demo (@{ authorizations = @('VIEW_PROFILE', 'VIEW_REMINDERS', 'ADD_OTC_REMINDER') } | ConvertTo-Json -Compress)
Say 'PUT authorizations (valid)' "HTTP $($good.status) auth=$($good.data.authorizations -join ',')"

$cross = Call 'Get' '/family/relations?profileId=p-demo-elder' $demo
Say 'GET relations other profile' "HTTP $($cross.status) code=$($cross.data.code)"

$rev = Call 'Delete' "/family/relations/$($rel.id)" $demo $null
Say 'DELETE relation' "HTTP $($rev.status) status=$($rev.data.status) auth=$(@($rev.data.authorizations).Count)"
$after = Call 'Get' '/family/relations' $demo
Say 'relations after revoke' "count=$(@($after.data).Count) status=$(@($after.data)[0].status) auth=$(@(@($after.data)[0].authorizations).Count)"
