# GATE-GATE-001（CI 配置部分）：工作流结构与无 PR 触发约束的浅层检查。
# 说明：本检查只做结构与规则约束，完整 YAML 语法与 action 语义由 CI 内的 actionlint 承担；
# 两者都属于门禁自身的验收范围，缺一即视为 CI 未生效。
param(
    [Parameter(Mandatory = $true)][string]$RepoRoot,
    [switch]$Quiet
)

. (Join-Path $PSScriptRoot '../common.ps1')

$result = New-VerificationResult 'workflow'
$wfDir = Join-Path (Join-Path $RepoRoot '.github') 'workflows'

if (-not [System.IO.Directory]::Exists($wfDir)) {
    Add-Finding $result 'WF-000' '.github/workflows' 'CI 工作流目录不存在'
    if (-not $Quiet) { Write-FindingLines $result $RepoRoot }
    return $result
}

$workflowFiles = @(Get-ChildItem -LiteralPath $wfDir -File -Include '*.yml', '*.yaml' -Recurse | ForEach-Object FullName)
if ($workflowFiles.Count -eq 0) {
    Add-Finding $result 'WF-000' '.github/workflows' '未找到任何工作流文件'
    if (-not $Quiet) { Write-FindingLines $result $RepoRoot }
    return $result
}

$validSubcommands = @('all', 'docs', 'records', 'manifest', 'workflow', 'commit-msg', 'precheck', 'selftest')

foreach ($file in $workflowFiles) {
    $rel = Get-RepoRelativePath $RepoRoot $file
    $text = Read-RepoText $file
    $lines = $text -split "`n"
    $result.Checked++

    # WF-001 结构键存在
    foreach ($key in @('name', 'on', 'jobs')) {
        if ($text -notmatch "(?m)^$key\s*:") {
            Add-Finding $result 'WF-001' $rel "缺少顶层键「$key」"
        }
    }

    # WF-002 不得依赖 PR 事件（本项目全部流程按无 PR 配置）
    if ($text -match 'pull_request') {
        Add-Finding $result 'WF-002' $rel '出现 pull_request（含注释），本仓库禁止以任何 PR 事件作为触发或验收入口'
    }

    # WF-003 最小权限
    if ($text -notmatch '(?m)^permissions\s*:') {
        Add-Finding $result 'WF-003' $rel '未声明 permissions，CI 使用默认宽权限不符合最小权限要求'
    }
    elseif ($text -match 'contents\s*:\s*write') {
        Add-Finding $result 'WF-003' $rel 'contents: write 会让 CI 可回写仓库内容，本轮无该需求'
    }

    # WF-004 标签页缩进（YAML 禁止）
    if ($text -match "`t") {
        Add-Finding $result 'WF-004' $rel '包含制表符缩进，YAML 必须使用空格'
    }

    # WF-005 引用的验证入口必须真实存在且子命令合法
    $refs = [regex]::Matches($text, 'verify\.ps1\s+([a-z-]+)')
    if ($refs.Count -eq 0 -and $rel -like '*ci.yml') {
        Add-Finding $result 'WF-005' $rel '主工作流未调用统一验证入口，门禁未在 CI 生效'
    }
    foreach ($m in $refs) {
        $sub = $m.Groups[1].Value
        if ($validSubcommands -notcontains $sub) {
            Add-Finding $result 'WF-005' $rel "调用了不存在的子命令「$sub」，可用：$($validSubcommands -join ', ')"
        }
    }
    if ($refs.Count -gt 0) {
        $entry = Join-Path $RepoRoot 'scripts/verify.ps1'
        if (-not (Test-Path -LiteralPath $entry)) {
            Add-Finding $result 'WF-005' $rel '工作流引用 scripts/verify.ps1，但该文件不存在'
        }
    }

    # WF-006 证据归档必须设置保留期
    if ($text -match 'actions/upload-artifact') {
        $block = ($lines | Where-Object { $_ -match 'retention-days' })
        if (@($block).Count -eq 0) {
            Add-Finding $result 'WF-006' $rel '使用 upload-artifact 但未设置 retention-days，证据保留策略缺失'
        }
    }

    # WF-007 不得打印密钥
    if ($text -match '(?i)(echo|Write-Host)[^\n]*\$\{\{\s*secrets\.') {
        Add-Finding $result 'WF-007' $rel '疑似把密钥输出到日志'
    }

    # WF-008 必须显式声明触发方式，且至少含 push 或手动/定时之一
    if ($text -notmatch '(?m)^\s{2}(push|workflow_dispatch|schedule)\s*:') {
        Add-Finding $result 'WF-008' $rel '未声明任何可用触发方式（push / workflow_dispatch / schedule）'
    }

    # WF-009 job 键名必须是 Actions 允许的标识符：中文只能用于 name 显示名，不能用作 job id
    $jobIds = [System.Collections.Generic.List[string]]::new()
    $inJobs = $false
    foreach ($line in $lines) {
        if ($line -match '^jobs\s*:') { $inJobs = $true; continue }
        if ($inJobs -and $line -match '^[^\s#]') { $inJobs = $false; continue }
        if (-not $inJobs) { continue }
        $m = [regex]::Match($line, '^  ([^:\s]+)\s*:\s*$')
        if ($m.Success) { $jobIds.Add($m.Groups[1].Value) }
    }
    if ($jobIds.Count -eq 0) {
        Add-Finding $result 'WF-009' $rel 'jobs 下未发现任何任务定义'
    }
    foreach ($id in $jobIds) {
        if ($id -notmatch '^[A-Za-z_][A-Za-z0-9_-]*$') {
            Add-Finding $result 'WF-009' $rel "job 键名「$id」不是合法标识符；job id 只能用字母、数字、下划线与连字符，中文请写在 name 字段"
        }
    }

    # WF-011 重跑旧任务时，上游成功任务可能来自不同轮次。
    if ($jobIds -contains 'delivery-summary') {
        $sources = @{'norm-gates'='规范门禁'; 'gate-selftest'='门禁自检'; 'commit-msg-gate'='提交信息'}
        foreach ($id in $sources.Keys) {
            $prefix = 'name: 报告-' + $sources[$id] + '-'
            $upload = $prefix + '${{ github.run_attempt }}'
            $download = $prefix + '${{ needs.' + $id + '.outputs.attempt }}'
            if (-not $text.Contains($upload) -or -not $text.Contains($download)) {
                Add-Finding $result 'WF-011' $rel "报告必须按任务轮次上传和下载：$id"
            }
        }
    }

    # WF-010 needs 引用的 job id 必须存在
    foreach ($m in [regex]::Matches($text, '(?m)^\s*needs:\s*(?:\[([^\]]*)\]|([A-Za-z_][A-Za-z0-9_-]*))')) {
        $list = @()
        if ($m.Groups[1].Success) { $list = @($m.Groups[1].Value -split ',' | ForEach-Object { $_.Trim().Trim('"', "'") }) }
        else { $list = @($m.Groups[2].Value) }
        foreach ($n in $list) {
            if ($n -and $jobIds -notcontains $n) {
                Add-Finding $result 'WF-010' $rel "needs 引用了不存在的 job「$n」"
            }
        }
    }
}

if (-not $Quiet) { Write-FindingLines $result $RepoRoot }
return $result
