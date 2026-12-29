# Build and inspect the exact same candidate in the CLI, local hooks and CI.
param([Parameter(Mandatory)][string]$RepoRoot, [switch]$Quiet)
. (Join-Path $PSScriptRoot '../common.ps1')
$build = New-VerificationResult 'build'
$net = New-VerificationResult 'egress'
$reports = Join-Path $RepoRoot 'reports'
[void][IO.Directory]::CreateDirectory($reports)
Push-Location $RepoRoot
try {
    $wrapper = if ($IsWindows) { '.\gradlew.bat' } else { './gradlew' }
    $log = Join-Path $reports 'android-build.log'
    $build.Checked++
    & $wrapper --console=plain test :app:assembleDebug :app:runtimeInventory *> $log
    if ($LASTEXITCODE -ne 0) {
        Get-Content $log -Tail 30 | ForEach-Object { Write-Host $_ }
        Add-Finding $build 'BLD-001' 'reports/android-build.log' 'Gradle failed'
        Add-Finding $net 'NET-000' 'app' 'Build failed, refusing stale scan'
        return $build,$net
    }
    $tests = & (Join-Path $PSScriptRoot 'check-junit.ps1') -RepoRoot $RepoRoot -Quiet
    $build.Checked += $tests.Checked
    foreach ($f in $tests.Findings) { Add-Finding $build $f.Rule $f.Path $f.Message }
    foreach ($file in Get-ChildItem core/src,engine-api/src -Recurse -Filter '*.kt') {
        if (Select-String -LiteralPath $file.FullName -Pattern '^\s*import\s+android\.' -Quiet) {
            Add-Finding $build 'BLD-004' $file.Name 'Platform dependency in JVM module'
        }
    }
    $raw = & python -B scripts/checks/egress.py
    if ($LASTEXITCODE -ne 0) { throw 'Artifact scanner failed. Check SDK, inventory, APK and Python.' }
    $scan = $raw | ConvertFrom-Json
    $net.Checked = [int]$scan.checked
    if (!$net.Checked) { throw 'No artifacts inspected' }
    foreach ($item in $scan.errors) { Add-Finding $net 'NET-001' 'reports/egress.json' $item }
    return $build,$net
}
finally { Pop-Location }
