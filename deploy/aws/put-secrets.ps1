# Writes the settings of the AWS deployment into SSM Parameter Store, under /careplan/prod. Run it on your computer.
# Passwords are generated here and never printed; Terraform never sees them. An existing parameter is kept.
#
#   powershell -ExecutionPolicy Bypass -File deploy\aws\put-secrets.ps1
#   powershell -ExecutionPolicy Bypass -File deploy\aws\put-secrets.ps1 -Replace PROD_METRICS_PASSWORD
#
# -Replace only changes the stored value. A password that a database or Keycloak already holds must be changed there
# too: see "Rotating a secret" in guides/DEPLOYMENT.md.
param(
    [string]$AwsProfile = 'careplan',
    [string]$Region = 'eu-north-1',
    [string]$Replace = ''
)
$ErrorActionPreference = 'Stop'
$path = '/careplan/prod'
$common = @('--profile', $AwsProfile, '--region', $Region)

# No look-alike characters, and nothing that Compose or the realm import would interpret.
$alphabet = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789'
$random = [System.Security.Cryptography.RandomNumberGenerator]::Create()
function New-Password {
    $bytes = New-Object byte[] 24
    $random.GetBytes($bytes)
    -join ($bytes | ForEach-Object { $alphabet[$_ % $alphabet.Length] })
}

function Read-Hidden([string]$prompt) {
    $secure = Read-Host $prompt -AsSecureString
    (New-Object System.Net.NetworkCredential('', $secure)).Password
}

function Read-Matching([string]$prompt, [string]$pattern) {
    $value = (Read-Host $prompt).Trim()
    if ($value -notmatch $pattern) { throw "That does not look right (expected to match $pattern)." }
    $value
}

# name, type, and how to get a value
$settings = @(
    @{ Name = 'PROD_DOMAIN'; Type = 'String'; Value = { Read-Matching 'Public host name, e.g. my-careplan.duckdns.org' '^[a-z0-9]([a-z0-9.-]*[a-z0-9])?\.[a-z]{2,}$' } }
    @{ Name = 'PROD_TLS'; Type = 'SecureString'; Value = { Read-Matching "E-mail address for Let's Encrypt" '^[^@\s]+@[^@\s]+\.[^@\s]+$' } }
    @{ Name = 'DUCKDNS_TOKEN'; Type = 'SecureString'; Value = { Read-Hidden 'DuckDNS token (hidden; paste it and press Enter)' } }
    @{ Name = 'PROD_KEYCLOAK_ADMIN_USER'; Type = 'String'; Value = { 'kcadmin' } }
    @{ Name = 'PROD_METRICS_USER'; Type = 'String'; Value = { 'monitor' } }
    @{ Name = 'PROD_DB_PASSWORD'; Type = 'SecureString'; Value = { New-Password } }
    @{ Name = 'PROD_KEYCLOAK_DB_PASSWORD'; Type = 'SecureString'; Value = { New-Password } }
    @{ Name = 'PROD_KEYCLOAK_ADMIN_PASSWORD'; Type = 'SecureString'; Value = { New-Password } }
    @{ Name = 'PROD_ASSISTANT_PASSWORD'; Type = 'SecureString'; Value = { New-Password } }
    @{ Name = 'PROD_PHARMACIST_PASSWORD'; Type = 'SecureString'; Value = { New-Password } }
    @{ Name = 'PROD_METRICS_PASSWORD'; Type = 'SecureString'; Value = { New-Password } }
)

if ($Replace -and ($Replace -notin ($settings | ForEach-Object { $_.Name }))) { throw "Unknown setting: $Replace" }

# Names only: nothing is decrypted here.
$names = aws ssm get-parameters-by-path --path $path --query 'Parameters[].Name' --output text @common
if ($LASTEXITCODE -ne 0) { throw 'Cannot list the parameters. Signed in? aws login --profile careplan' }
$existing = @(([string]$names) -split '\s+' | Where-Object { $_ } | ForEach-Object { $_.Substring($path.Length + 1) })

foreach ($setting in $settings) {
    $name = $setting.Name
    $present = $name -in $existing
    if ($Replace -and $name -ne $Replace) { continue }
    if ($present -and -not $Replace) {
        Write-Host "kept     $name"
        continue
    }
    $value = & $setting.Value
    if (-not $value) { throw "No value for $name." }
    $arguments = @('ssm', 'put-parameter', '--name', "$path/$name", '--type', $setting.Type, '--value', $value)
    if ($present) { $arguments += '--overwrite' }
    aws @arguments @common | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "Could not store $name." }
    Write-Host "stored   $name"
}
