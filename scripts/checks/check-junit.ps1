param([Parameter(Mandatory)][string]$RepoRoot,[switch]$Quiet)
. (Join-Path $PSScriptRoot '../common.ps1')
$build = New-VerificationResult 'junit'
foreach ($module in 'core','engine-api','egress-guard','agent-gui','memory') {
    $variant = if ($module -in 'agent-gui','memory') { 'testDebugUnitTest' } else { 'test' }
    $files = @(Get-ChildItem "$RepoRoot/$module/build/test-results/$variant" -ErrorAction SilentlyContinue -Filter 'TEST-*.xml' -File)
    $count = 0
    foreach ($file in $files) {
        $suite = ([xml](Get-Content -LiteralPath $file.FullName -Raw)).testsuite
        $count += [int]$suite.tests - [int]$suite.skipped
        if ([int]$suite.failures + [int]$suite.errors + [int]$suite.skipped -gt 0) {
            Add-Finding $build 'BLD-002' $module 'Test failure, error or skipped case'
        }
    }
    if ($count -lt 1) { Add-Finding $build 'BLD-003' $module 'No JVM tests executed' }
    $build.Checked += $count
}
return $build
