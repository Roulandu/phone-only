# 提交前证据预检：按暂存差异计算命中的门禁与所需证据，供 .githooks 与人工复用。
# 与 CI 复用同一批检查实现，只是选择范围不同；缺少提交前必备证据时退出码 1。
param(
    [Parameter(Mandatory = $true)][string]$RepoRoot,
    [switch]$Quiet
)

. (Join-Path $PSScriptRoot '../common.ps1')

$result = New-VerificationResult 'precheck'

if (-not (Test-GitAvailable $RepoRoot)) {
    Add-Finding $result 'PRE-000' $RepoRoot '当前目录不是 Git 仓库，无法取得暂存差异'
    if (-not $Quiet) { Write-FindingLines $result $RepoRoot }
    return $result
}

$staged = Invoke-GitText -RepoRoot $RepoRoot -Arguments @('-c','core.quotepath=false','diff', '--cached', '--name-only')
if ($null -eq $staged) {
    Add-Finding $result 'PRE-000' $RepoRoot 'git diff --cached 执行失败'
    if (-not $Quiet) { Write-FindingLines $result $RepoRoot }
    return $result
}

$paths = @($staged -split "`n" | Where-Object { $_ })
$result.Checked = $paths.Count

if ($paths.Count -eq 0) {
    if (-not $Quiet) { Write-Host '  [跳过] 暂存区为空，无需预检' -ForegroundColor DarkYellow }
    $result.Skipped = 1
    return $result
}

# 命中规则：按路径前缀决定需要跑哪些检查
$needDocs = [bool]($paths | Where-Object { $_ -like '00-项目文档/*' })
$needRecords = [bool]($paths | Where-Object { $_ -like '00-项目文档/08-变更与治理/01-变更记录/*' -or $_ -like '00-项目文档/08-变更与治理/02-验证记录/*' })
$needManifest = [bool]($paths | Where-Object { $_ -eq 'modules.json' -or $_ -like 'scripts/*' -or $_ -like 'app/*' -or $_ -like 'core/*' -or $_ -like 'engine-*/*' -or $_ -like 'agent-gui/*' -or $_ -like 'memory/*' -or $_ -like 'egress-guard/*' })
$needWorkflow = [bool]($paths | Where-Object { $_ -like '.github/*' })

$applied = [System.Collections.Generic.List[string]]::new()
$pending = [System.Collections.Generic.List[string]]::new()

foreach ($p in $paths) {
    if ($p -match '^CHG-\d{8}-\d{3}') { $applied.Add('GATE-REC-001') }
    if ($p -like 'reports/*') {
        Add-Finding $result 'PRE-001' $p '验证报告目录不应入库，证据走 CI artifact'
    }
    if ($script:ModelExts -contains [System.IO.Path]::GetExtension($p).ToLowerInvariant()) {
        Add-Finding $result 'PRE-002' $p '模型权重资产禁止入库'
    }
}

if ($needDocs) { $applied.Add('GATE-DOC-001'); $pending.Add('pwsh scripts/verify.ps1 docs') }
if ($needRecords) { $applied.Add('GATE-REC-001'); $pending.Add('pwsh scripts/verify.ps1 records') }
if ($needManifest) { $applied.Add('GATE-MOD-001'); $pending.Add('pwsh scripts/verify.ps1 manifest') }
if ($needWorkflow) { $applied.Add('GATE-GATE-001'); $pending.Add('pwsh scripts/verify.ps1 workflow') }
$applied.Add('GATE-CMT-001')
$applied.Add('GATE-BLD-001')
$applied.Add('GATE-NET-001')
$applied.Add('GATE-GATE-001')
$pending.Add('pwsh scripts/verify.ps1 all')
$pending.Add('pwsh scripts/verify.ps1 selftest')

# 提交信息无法在暂存阶段核验，改为核验变更记录是否已存在
$chgRef = $null
foreach ($p in $paths) {
    if ($p -like '00-项目文档/08-变更与治理/01-变更记录/*') { $chgRef = $p }
}
if (-not $chgRef) {
    # 纯排版类低风险改动允许无新变更记录，但必须命中既有编号；此处仅提示级别由 hooks 决定
    if (-not $Quiet) { Write-Host '  [提示] 本次暂存未包含变更记录文件，交付候选提交必须引用已存在的 CHG 编号' -ForegroundColor DarkYellow }
}

if (-not $Quiet) {
    Write-Host "  暂存文件 $($paths.Count) 个"
    Write-Host "  命中门禁：$(($applied | Select-Object -Unique) -join '、')"
    foreach ($cmd in $pending) { Write-Host "  待跑：$cmd" }
}

foreach ($check in @('check-android','check-selftest')) {
    foreach ($sub in (& (Join-Path $PSScriptRoot "$check.ps1") -RepoRoot $RepoRoot -Quiet)) {
        $result.Checked += $sub.Checked
        foreach ($f in $sub.Findings) { Add-Finding $result "PRE-$($f.Rule)" $f.Path $f.Message }
    }
}

# 实际执行命中的检查，把结果并入本对象（复用同一实现，不另写规则）
foreach ($pair in @(@($needDocs, 'check-docs'), @($needRecords, 'check-records'), @($needManifest, 'check-manifest'), @($needWorkflow, 'check-workflow'))) {
    if (-not $pair[0]) { continue }
    $sub = & (Join-Path $PSScriptRoot "$($pair[1]).ps1") -RepoRoot $RepoRoot -Quiet
    foreach ($f in $sub.Findings) {
        Add-Finding $result "PRE-$($f.Rule)" $f.Path "预检命中来自 $($pair[1]) 的违规：$($f.Message)"
    }
}

if (-not $Quiet) { Write-FindingLines $result $RepoRoot }
return $result
