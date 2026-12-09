# Writes a bulk-import file of synthetic orders (Hospital D columns) to the temp folder, for testing the import.
# Every row is its own made-up patient, so no row asks for confirmation. Use another -Start to make a second file:
# importing the same rows twice on one day is refused as a duplicate.
param(
    [ValidateRange(1, 50)][int]$Rows = 50,
    [ValidateRange(0, 600)][int]$Start = 0
)
$ErrorActionPreference = 'Stop'

$header = 'source_system,request_id,created_at,pt_id,pt_given,pt_family,pt_dob_yyyymmdd,doc_npi,doc_full_name,drug_label,dx_primary,dx_extra,med_hist_blob,clinical_note_blob,allergies'
$lines = @($header)
for ($i = $Start; $i -lt $Start + $Rows; $i++) {
    $letters = [string][char](65 + [int][math]::Floor($i / 26)) + [char](97 + ($i % 26))
    $mrn = 900001 + $i
    $born = ([datetime]'1960-01-01').AddDays($i * 37).ToString('yyyyMMdd')
    $lines += "SYNTHETIC,REQ-$mrn,2026-01-15T10:00:00Z,$mrn,Synthetic,Import$letters,$born,5550000001,Dr. Demo Import,IVIG,G70.00,I10,Example medication 10mg daily,Synthetic note,"
}

$path = Join-Path $env:TEMP "careplan-import-$Start-$Rows.csv"
[System.IO.File]::WriteAllLines($path, [string[]]$lines)
Write-Host "Wrote $Rows synthetic rows to $path"
