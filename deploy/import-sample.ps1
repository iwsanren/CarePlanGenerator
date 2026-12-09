# Uploads a bulk-import file to the local production stack and waits for the result (the import has no page yet).
# It asks you to copy the token AFTER it has started, so that copying the command cannot overwrite it. The token is
# read from the clipboard, never shown, not part of the shell history, and the clipboard is cleared right away.
param(
    [string]$File = (Join-Path $env:TEMP 'careplan-import-0-50.csv'),
    [string]$Domain = 'careplan.localhost'
)
$ErrorActionPreference = 'Stop'
if (-not (Test-Path $File)) { throw "$File not found. Run deploy\new-import-csv.ps1 first." }

Read-Host 'Signed in as pharmacist, copy the Authorization header of any /api/v1/ request, then press Enter' | Out-Null
$token = ([string](Get-Clipboard -Raw)).Trim() -replace '^(authorization:\s*)?Bearer\s+', ''
Set-Clipboard -Value ' '
if ($token -notmatch '^[\w-]+\.[\w-]+\.[\w-]+$') { throw 'The clipboard does not hold an access token.' }

# -k: the local certificate is self-signed. --resolve: the name need not be known to Windows.
$common = @('-sS', '-k', '--resolve', "${Domain}:443:127.0.0.1", '-H', "Authorization: Bearer $token")
$base = "https://$Domain/api/v1/order-imports"

$answer = [string](curl.exe @common -F "file=@$File" $base)
if ($answer -notmatch '"importId"\s*:\s*(\d+)') {
    throw "Upload refused (a token lives five minutes; the role must be pharmacist): $answer"
}
$id = $Matches[1]
Write-Host "Accepted as import $id, waiting..."

for ($attempt = 0; $attempt -lt 60; $attempt++) {
    Start-Sleep -Seconds 2
    $result = [string](curl.exe @common "$base/$id") | ConvertFrom-Json
    if ($result.status -notin 'QUEUED', 'RUNNING') { break }
}
Write-Host "status=$($result.status) rows=$($result.totalRows) created=$($result.createdCount) failed=$($result.failedCount)"
