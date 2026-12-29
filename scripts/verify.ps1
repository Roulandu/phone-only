# phone-only 统一验证入口
# 本地 hooks、CI 任务、人工验收必须复用本入口，不得各自维护一套规则。
#
# 用法：
#   pwsh scripts/verify.ps1 <命令> [-RepoRoot <路径>] [参数]
#
# 命令：
#   all          docs + records + manifest + workflow + commit-msg + build + egress
#   docs         编号文档树、链接、导航、编码、占位词            （GATE-DOC-001）
#   records      变更与验证记录编号、结构、引用有效性            （GATE-REC-001）
#   manifest     模块清单一致性与源码归属                        （GATE-MOD-001）
#   workflow     CI 工作流结构与触发约束（浅层，完整由 actionlint）（GATE-GATE-001）
#   commit-msg   中文提交规范；-File/-Revision/-Range 可选        （GATE-CMT-001）
#   precheck     按暂存差异计算适用门禁与所需证据                （提交前）
#   selftest     门禁自身判别力的正反用例                        （GATE-GATE-001）
#
# 退出码：0 通过 / 1 规则违规 / 2 环境或用法错误

[CmdletBinding()]
param(
    [Parameter(Position = 0)][string]$Command = 'all',
    [string]$RepoRoot,
    [string]$File,
    [string]$Revision,
    [string]$Range
)

$ErrorActionPreference = 'Stop'

if ($PSVersionTable.PSVersion.Major -lt 7) {
    Write-Host "需要 PowerShell 7 或更高版本，当前 $($PSVersionTable.PSVersion)。请使用 pwsh 调用。" -ForegroundColor Red
    exit 2
}

if ([string]::IsNullOrWhiteSpace($RepoRoot)) {
    $RepoRoot = Split-Path -Parent $PSScriptRoot
}
$RepoRoot = (Resolve-Path -LiteralPath $RepoRoot).Path

$common = Join-Path $PSScriptRoot 'common.ps1'
if (-not (Test-Path -LiteralPath $common)) {
    Write-Host "缺少公共库 $common" -ForegroundColor Red
    exit 2
}
. $common

$checksDir = Join-Path $PSScriptRoot 'checks'
$valid = @('all', 'docs', 'records', 'manifest', 'workflow', 'commit-msg', 'precheck', 'selftest', 'help')

if ($Command -eq 'help' -or $Command -notin $valid) {
    if ($Command -notin $valid) {
        Write-Host "未知命令「$Command」。可用命令：$($valid -join ', ')" -ForegroundColor Red
        exit 2
    }
    Get-Content -LiteralPath (Join-Path $PSScriptRoot 'verify.ps1') -TotalCount 22 | Write-Host
    exit 0
}

function Invoke-CheckScript {
    param([string]$Name, [hashtable]$Parameters = @{}, [switch]$LetScriptPrint)
    $path = Join-Path $checksDir "$Name.ps1"
    if (-not (Test-Path -LiteralPath $path)) {
        throw "缺少检查脚本 $path"
    }
    $args2 = @{ RepoRoot = $RepoRoot } + $Parameters
    if (-not $LetScriptPrint) { $args2.Quiet = $true }
    $res = & $path @args2
    if ($null -eq $res) { throw "$Name 未返回结果对象" }
    return $res
}

$centralPrint = ($Command -ne 'precheck')

$startedAt = Get-Date
$results = [System.Collections.Generic.List[object]]::new()
$executed = [System.Collections.Generic.List[string]]::new()
[void]$executed.Add("pwsh scripts/verify.ps1 $Command")

try {
    switch ($Command) {
        'docs' { $results.Add((Invoke-CheckScript 'check-docs')) }
        'records' { $results.Add((Invoke-CheckScript 'check-records')) }
        'manifest' { $results.Add((Invoke-CheckScript 'check-manifest')) }
        'workflow' { $results.Add((Invoke-CheckScript 'check-workflow')) }
        'commit-msg' {
            $p = @{}
            if ($File) { $p.File = $File }
            if ($Revision) { $p.Revision = $Revision }
            if ($Range) { $p.Range = $Range }
            $results.Add((Invoke-CheckScript 'check-commit-msg' $p))
        }
        'all' {
            $results.Add((Invoke-CheckScript 'check-docs'))
            $results.Add((Invoke-CheckScript 'check-records'))
            $results.Add((Invoke-CheckScript 'check-manifest'))
            $results.Add((Invoke-CheckScript 'check-workflow'))
            $results.Add((Invoke-CheckScript 'check-commit-msg'))
            foreach ($check in (Invoke-CheckScript 'check-android')) { $results.Add($check) }
            [void]$executed.Add('gradlew test :app:assembleDebug :app:runtimeInventory')
            [void]$executed.Add('python -B scripts/checks/egress.py')
        }
        'precheck' { $results.Add((Invoke-CheckScript 'check-precheck')) }
        'selftest' { $results.Add((Invoke-CheckScript 'check-selftest')) }
    }
}
catch {
    Write-Host "执行失败：$($_.Exception.Message)" -ForegroundColor Red
    Write-Host $_.ScriptStackTrace -ForegroundColor DarkGray
    exit 2
}

if ($centralPrint) {
    foreach ($r in $results) {
        if ($r.Checked -eq 0 -and $r.Skipped -gt 0 -and $r.Findings.Count -eq 0) {
            Write-Host ("  [跳过] {0}：无适用输入（首个提交后才生效）" -f $r.Name) -ForegroundColor DarkYellow
            continue
        }
        Write-FindingLines $r $RepoRoot
    }
}

$violations = 0
foreach ($r in $results) { $violations += $r.Findings.Count }

Write-Section "结果汇总（$Command）"
foreach ($r in $results) {
    if ($r.Findings.Count -eq 0 -and $r.Checked -eq 0 -and $r.Skipped -gt 0) {
        Write-Host ("  [跳过] {0}：{1}" -f $r.Name, '无适用输入') -ForegroundColor DarkYellow
    }
}
$reportPath = Write-VerificationReport -RepoRoot $RepoRoot -Command $Command -Results $results -ExitCode $(if ($violations -gt 0) { 1 } else { 0 }) -ExecutedCommands $executed
Write-Host "  报告：$(Get-RepoRelativePath $RepoRoot $reportPath)"

if ($violations -gt 0) {
    Write-Host ''
    Write-Host "验证未通过：$violations 项违规。" -ForegroundColor Red
    exit 1
}
Write-Host ''
Write-Host "验证通过。" -ForegroundColor Green
exit 0
