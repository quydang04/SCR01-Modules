param(
    [Parameter(Position = 0)]
    [string]$ZipPath
)

$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot
$DistDir = Join-Path $RepoRoot "dist"

if ($ZipPath) {
    $Zips = @(Get-Item $ZipPath)
} else {
    $Zips = @(Get-ChildItem -Path $DistDir -Filter "*.zip" | Sort-Object Name)
}

if ($Zips.Count -eq 0) {
    Write-Error "No module .zip files found. Run 'python tools/pack.py' first."
}

foreach ($z in $Zips) {
    $remote = "/data/local/tmp/$($z.Name)"
    Write-Host "Installing $($z.Name)..." -ForegroundColor Cyan
    adb push $z.FullName $remote | Out-Host
    adb shell "su -c '/data/adb/ksud module install $remote && rm -f $remote'" | Out-Host
    if ($LASTEXITCODE -ne 0) {
        throw "Failed to install $($z.Name)"
    }
}

Write-Host "Done! Reboot the SCR01 to activate newly installed modules." -ForegroundColor Green
