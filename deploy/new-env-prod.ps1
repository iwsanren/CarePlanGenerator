# Creates .env.prod (ignored by git) from .env.prod.example, with a random value for every empty password.
# Prints no value and never overwrites an existing file. Open .env.prod yourself to read the demo account passwords.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$target = Join-Path $root '.env.prod'
if (Test-Path $target) {
    Write-Host '.env.prod already exists; nothing changed.'
    return
}

# No look-alike characters (I, l, O, 0, 1), and nothing that Compose or the realm import would interpret.
$alphabet = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789'
$random = [System.Security.Cryptography.RandomNumberGenerator]::Create()
function New-Secret {
    $bytes = New-Object byte[] 24
    $random.GetBytes($bytes)
    -join ($bytes | ForEach-Object { $alphabet[$_ % $alphabet.Length] })
}

$lines = Get-Content (Join-Path $root '.env.prod.example') | ForEach-Object {
    if ($_ -match '^PROD_[A-Z_]*PASSWORD=$') { $_ + (New-Secret) } else { $_ }
}
[System.IO.File]::WriteAllLines($target, [string[]]$lines)
Write-Host "Created $target"
