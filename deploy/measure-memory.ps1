# Samples the memory of the production stack's containers for -Seconds and prints the maximum seen per container.
# Read-only: it runs "docker stats", "docker inspect" and reads one file in each container.
#   SampledMaxMiB  highest "docker stats" value in this window (without reclaimable file cache)
#   TotalPeakMiB   kernel's peak since the container started, including file cache (blank if not available)
param(
    [ValidateRange(5, 1800)][int]$Seconds = 60,
    [string]$Label = 'sample',
    [string]$Project = 'careplan-prod'
)

function ConvertTo-MiB([string]$text) {
    if ($text -notmatch '^\s*([0-9.]+)\s*(B|KiB|MiB|GiB)') { return 0 }
    $number = [double]::Parse($Matches[1], [System.Globalization.CultureInfo]::InvariantCulture)
    switch ($Matches[2]) {
        'GiB' { $number * 1024 }
        'MiB' { $number }
        'KiB' { $number / 1024 }
        'B' { $number / 1048576 }
    }
}

$maximum = @{}
$totalMaximum = 0
$samples = 0
$end = (Get-Date).AddSeconds($Seconds)
Write-Host "[$Label] sampling for $Seconds seconds..."
while ((Get-Date) -lt $end) {
    $ids = @(docker ps -q --filter "label=com.docker.compose.project=$Project")
    if ($ids.Count -eq 0) { Start-Sleep -Seconds 1; continue }
    $total = 0
    foreach ($row in (docker stats --no-stream --format '{{.Name}}|{{.MemUsage}}' $ids)) {
        $name, $usage = $row -split '\|', 2
        $mib = ConvertTo-MiB $usage
        $total += $mib
        if ($mib -gt $maximum[$name]) { $maximum[$name] = $mib }
    }
    if ($total -gt $totalMaximum) { $totalMaximum = $total }
    $samples++
}

$report = foreach ($name in ($maximum.Keys | Sort-Object)) {
    $peak = docker exec $name cat /sys/fs/cgroup/memory.peak 2>$null
    $state = docker inspect --format '{{.RestartCount}}|{{.State.OOMKilled}}' $name
    $restarts, $killed = $state -split '\|'
    [pscustomobject]@{
        Container     = $name
        SampledMaxMiB = [math]::Round($maximum[$name])
        TotalPeakMiB  = if ($peak) { [math]::Round([double]$peak / 1MB) } else { '' }
        Restarts      = $restarts
        OOMKilled     = $killed
    }
}
$report | Format-Table -AutoSize
Write-Host ("[{0}] highest total of one sample: {1:N0} MiB ({2} samples)" -f $Label, $totalMaximum, $samples)
