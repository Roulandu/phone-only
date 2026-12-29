# GATE-GATE-001：门禁自身判别力的正反用例。
# 目的：证明每条规则「合法情况能通过、典型违规能失败」，防止检查器被改松或空转。
# 全部夹具建在系统临时目录，运行结束即清理，不触碰真实仓库内容。
param(
    [Parameter(Mandatory = $true)][string]$RepoRoot,
    [switch]$Quiet
)

. (Join-Path $PSScriptRoot '../common.ps1')

$result = New-VerificationResult 'selftest'
$fxRoot = Join-Path ([System.IO.Path]::GetTempPath()) ('phone-only-selftest-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
$script:PositiveCases = 0
$script:NegativeCases = 0

function Set-FxText {
    param([string]$Root, [string]$Rel, [string]$Content)
    $target = Join-Path $Root ($Rel -replace '/', [System.IO.Path]::DirectorySeparatorChar)
    $dir = Split-Path -Parent $target
    if (-not [System.IO.Directory]::Exists($dir)) { [void][System.IO.Directory]::CreateDirectory($dir) }
    $normalized = $Content.Replace("`r`n", "`n")
    if (-not $normalized.EndsWith("`n")) { $normalized += "`n" }
    [System.IO.File]::WriteAllText($target, $normalized, (New-Object System.Text.UTF8Encoding($false)))
    return $target
}

function Get-FxText {
    param([string]$Root, [string]$Rel)
    return [System.IO.File]::ReadAllText((Join-Path $Root ($Rel -replace '/', [System.IO.Path]::DirectorySeparatorChar)), [System.Text.Encoding]::UTF8)
}

function New-BaseFixture {
    param([string]$Root)

    Set-FxText $Root '00-项目文档/00-文档导航.md' @'
# 文档导航

- [示例文档](01-示例/01-示例文档.md)
'@ | Out-Null

    Set-FxText $Root '00-项目文档/01-示例/01-示例文档.md' @'
# 示例文档

这是一份合规的夹具文档，用于验证门禁在合法情况下应当通过。
参见 [导航](../00-文档导航.md)。
'@ | Out-Null

    $chg = [System.Text.StringBuilder]::new()
    [void]$chg.AppendLine('# 示例变更记录')
    [void]$chg.AppendLine('')
    [void]$chg.AppendLine('- 变更编号：CHG-20261228-001')
    [void]$chg.AppendLine('')
    for ($i = 0; $i -lt $script:ChangeHeadings.Count; $i++) {
        [void]$chg.AppendLine("## $($i + 1) $($script:ChangeHeadings[$i])")
        [void]$chg.AppendLine('')
        [void]$chg.AppendLine('夹具内容，说明该节的填写方式。')
        [void]$chg.AppendLine('')
    }
    Set-FxText $Root '00-项目文档/08-变更与治理/01-变更记录/2026-12-28-001-示例变更.md' $chg.ToString() | Out-Null

    $val = [System.Collections.Generic.List[string]]::new()
    $val.Add('# 验证记录示例')
    $val.Add('')
    foreach ($marker in $script:VerificationMarkers) { $val.Add("- ${marker}：待执行") }
    Set-FxText $Root '00-项目文档/08-变更与治理/02-验证记录/2026-12-28-001-示例变更.md' ($val -join "`n") | Out-Null

    $manifest = @'
{
  "schemaVersion": 1,
  "project": "fixture",
  "modules": [
    {
      "id": "MOD-001",
      "name": "tooling",
      "status": "active",
      "milestone": "M0",
      "responsibility": "夹具中的验证脚本",
      "paths": ["scripts/"],
      "publicEntry": ["scripts/verify.ps1"],
      "allowedDependencies": [],
      "forbidden": ["依赖业务模块"],
      "requiredTests": [],
      "selfTest": "pwsh scripts/verify.ps1 selftest",
      "docs": ["00-项目文档/01-示例/01-示例文档.md"],
      "owner": "Roulandu",
      "changeRefs": ["CHG-20261228-001"]
    },
    {
      "id": "MOD-002",
      "name": "repo-governance",
      "status": "active",
      "milestone": "M0",
      "responsibility": "CI 配置",
      "paths": [".github/", "modules.json"],
      "publicEntry": [".github/workflows/ci.yml"],
      "allowedDependencies": [],
      "forbidden": ["依赖业务模块"],
      "requiredTests": [],
      "selfTest": "pwsh scripts/verify.ps1 selftest",
      "docs": ["00-项目文档/01-示例/01-示例文档.md"],
      "owner": "Roulandu",
      "changeRefs": ["CHG-20261228-001"]
    }
  ]
}
'@
    Set-FxText $Root 'modules.json' $manifest | Out-Null
    Set-FxText $Root 'scripts/verify.ps1' "# 夹具入口`nWrite-Host 'fixture'`n" | Out-Null

    Set-FxText $Root '.github/workflows/ci.yml' @'
name: 持续集成
on:
  push:
    branches:
      - '**'
  workflow_dispatch:
permissions:
  contents: read
jobs:
  verify:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - run: pwsh scripts/verify.ps1 all
      - uses: actions/upload-artifact@v4
        with:
          name: 验证报告
          path: reports
          retention-days: 90
'@ | Out-Null

    Set-FxText $Root 'README.md' "# 夹具仓库`n`n见 [导航](00-项目文档/00-文档导航.md)。`n" | Out-Null

    # 合规提交信息夹具
    Set-FxText $Root 'msg-good.txt' @'
新增(示例)：建立合规提交夹具

原因：
- 验证提交信息检查在合法情况下应当通过

修改范围：
- 夹具文档

主要修改：
- 新增示例文件

验证：
- pwsh scripts/verify.ps1 commit-msg，CI 待执行

防回归：
- 必须保持文档树编号稳定，验证入口为 pwsh scripts/verify.ps1 selftest

变更记录：CHG-20261228-001
'@ | Out-Null

    return $Root
}

function Copy-Fixture {
    param([string]$From, [string]$Name)
    $dest = Join-Path $fxRoot "case-$Name"
    [void][System.IO.Directory]::CreateDirectory($dest)
    foreach ($item in [System.IO.Directory]::EnumerateFileSystemEntries($From)) {
        $leaf = [System.IO.Path]::GetFileName($item)
        if ($leaf -eq '.git') { continue }
        Copy-Item -LiteralPath $item -Destination (Join-Path $dest $leaf) -Recurse -Force
    }
    return $dest
}

function Invoke-FixtureCheck {
    param([string]$Check, [string]$Path, [hashtable]$Extra = @{})
    $scriptPath = Join-Path $PSScriptRoot "check-$Check.ps1"
    $bound = @{ RepoRoot = $Path; Quiet = $true }
    foreach ($k in $Extra.Keys) { $bound[$k] = $Extra[$k] }
    return (& $scriptPath @bound)
}

function Assert-Rule {
    param(
        [string]$Name,
        [object]$CheckResult,
        [string]$ExpectedRule = '',
        [switch]$ExpectPass
    )
    if ($ExpectPass) {
        $script:PositiveCases++
        if ($CheckResult.Findings.Count -ne 0) {
            $first = $CheckResult.Findings[0]
            Add-Finding $result 'SELF-PASS' $Name "期望通过但报出 $($CheckResult.Findings.Count) 项，首条：$($first.Rule) $($first.Message)"
        }
        return
    }
    $script:NegativeCases++
    if ([string]::IsNullOrWhiteSpace($ExpectedRule)) { return }
    $hit = @($CheckResult.Findings | Where-Object { $_.Rule -eq $ExpectedRule })
    if ($hit.Count -eq 0) {
        $got = if ($CheckResult.Findings.Count -eq 0) { '（无违规）' } else { ($CheckResult.Findings | ForEach-Object { $_.Rule } | Select-Object -Unique) -join ',' }
        Add-Finding $result 'SELF-NEG' $Name "期望命中 $ExpectedRule，实际命中：$got"
    }
}

try {
    $base = New-BaseFixture (Join-Path $fxRoot 'base')

    # ---------- 正向：合规夹具必须全部通过 ----------
    $test = & python -B (Join-Path $PSScriptRoot 'test_egress.py') 2>&1
    if ($LASTEXITCODE -ne 0 -or ($test -join ' ') -notmatch 'Ran ([1-9][0-9]*) tests') {
        Add-Finding $result 'SELF-NET' 'scripts/checks/test_egress.py' ($test -join ' ')
    } else {
        $script:PositiveCases += [int]$Matches[1]
    }
    $junit = Join-Path $fxRoot 'junit'
    Assert-Rule 'build/无报告' (Invoke-FixtureCheck 'junit' $junit) 'BLD-003'
    foreach ($module in 'core','engine-api','egress-guard') {
        Set-FxText $junit "$module/build/test-results/test/TEST-sample.xml" '<testsuite tests="1" failures="0" skipped="0" errors="0"/>' | Out-Null
    }
    foreach ($module in 'agent-gui','memory') {
        Set-FxText $junit "$module/build/test-results/testDebugUnitTest/TEST-sample.xml" '<testsuite tests="1" failures="0" skipped="0" errors="0"/>' | Out-Null
    }
    Set-FxText $junit 'agent-gui/build/test-results/testDebugUnitTest/TEST-android.xml' '<testsuite tests="1" failures="1" skipped="0" errors="0"/>' | Out-Null
    Assert-Rule 'build/Android 变体失败' (Invoke-FixtureCheck 'junit' $junit) 'BLD-002'
    Set-FxText $junit 'agent-gui/build/test-results/testDebugUnitTest/TEST-android.xml' '<testsuite tests="1" failures="0" skipped="0" errors="0"/>' | Out-Null
    Assert-Rule 'build/报告正常' (Invoke-FixtureCheck 'junit' $junit) -ExpectPass
    Set-FxText $junit 'core/build/test-results/test/TEST-sample.xml' '<testsuite tests="1" failures="0" skipped="1" errors="0"/>' | Out-Null
    Assert-Rule 'build/全部跳过' (Invoke-FixtureCheck 'junit' $junit) 'BLD-002'

    Assert-Rule 'base/docs' (Invoke-FixtureCheck 'docs' $base) -ExpectPass
    Assert-Rule 'base/records' (Invoke-FixtureCheck 'records' $base) -ExpectPass
    Assert-Rule 'base/manifest' (Invoke-FixtureCheck 'manifest' $base) -ExpectPass
    Assert-Rule 'base/workflow' (Invoke-FixtureCheck 'workflow' $base) -ExpectPass
    Assert-Rule 'base/commit-msg' (Invoke-FixtureCheck 'commit-msg' $base @{ File = (Join-Path $base 'msg-good.txt') }) -ExpectPass

    # ---------- 负向：典型违规必须被拦下 ----------
    $c = Copy-Fixture $base 'bad-name'
    Set-FxText $c '00-项目文档/01-示例/readme.md' "# 违规命名`n" | Out-Null
    Assert-Rule 'docs/命名违规' (Invoke-FixtureCheck 'docs' $c) 'DOC-001'

    $c = Copy-Fixture $base 'dup-num'
    Set-FxText $c '00-项目文档/01-示例/01-重复编号.md' "# 重复编号`n" | Out-Null
    Assert-Rule 'docs/同层编号重复' (Invoke-FixtureCheck 'docs' $c) 'DOC-002'

    $c = Copy-Fixture $base 'broken-link'
    Set-FxText $c '00-项目文档/01-示例/01-示例文档.md' ((Get-FxText $base '00-项目文档/01-示例/01-示例文档.md') + "`n参见 [断链](../不存在的目录/不存在.md)。`n") | Out-Null
    Assert-Rule 'docs/断链' (Invoke-FixtureCheck 'docs' $c) 'DOC-003'

    $c = Copy-Fixture $base 'nav-miss'
    Set-FxText $c '00-项目文档/01-示例/09-未被导航收录.md' "# 未收录`n" | Out-Null
    Assert-Rule 'docs/导航缺收录' (Invoke-FixtureCheck 'docs' $c) 'DOC-004'

    $c = Copy-Fixture $base 'crlf'
    $crlfFile = Set-FxText $c '00-项目文档/01-示例/02-换行违规.md' "# 换行违规`n"
    [System.IO.File]::WriteAllText($crlfFile, (Get-FxText $c '00-项目文档/01-示例/02-换行违规.md').Replace("`n", "`r`n"))
    Assert-Rule 'docs/CRLF' (Invoke-FixtureCheck 'docs' $c) 'DOC-005'

    $c = Copy-Fixture $base 'bom'
    $bomFile = Set-FxText $c '00-项目文档/01-示例/03-带BOM.md' "# 带 BOM`n"
    [System.IO.File]::WriteAllBytes($bomFile, (@([byte[]](0xEF, 0xBB, 0xBF)) + [System.Text.Encoding]::UTF8.GetBytes((Get-FxText $c '00-项目文档/01-示例/03-带BOM.md'))))
    Assert-Rule 'docs/BOM' (Invoke-FixtureCheck 'docs' $c) 'DOC-005'

    $c = Copy-Fixture $base 'placeholder'
    Set-FxText $c '00-项目文档/01-示例/01-示例文档.md' ((Get-FxText $base '00-项目文档/01-示例/01-示例文档.md') + "`nTODO 之后再写`n") | Out-Null
    Assert-Rule 'docs/占位词' (Invoke-FixtureCheck 'docs' $c) 'DOC-006'

    $c = Copy-Fixture $base 'rec-missing-section'
    $broken = (Get-FxText $base '00-项目文档/08-变更与治理/01-变更记录/2026-12-28-001-示例变更.md') -replace '(?m)^## 6 [^\r\n]*\r?\n', ''
    Set-FxText $c '00-项目文档/08-变更与治理/01-变更记录/2026-12-28-001-示例变更.md' $broken | Out-Null
    Assert-Rule 'records/缺少必填节' (Invoke-FixtureCheck 'records' $c) 'REC-004'

    $c = Copy-Fixture $base 'rec-dup-id'
    Set-FxText $c '00-项目文档/08-变更与治理/01-变更记录/2026-12-28-001-重复编号变更.md' (Get-FxText $base '00-项目文档/08-变更与治理/01-变更记录/2026-12-28-001-示例变更.md') | Out-Null
    Assert-Rule 'records/变更编号重复' (Invoke-FixtureCheck 'records' $c) 'REC-002'

    $c = Copy-Fixture $base 'rec-dangling'
    Set-FxText $c '00-项目文档/01-示例/01-示例文档.md' ((Get-FxText $base '00-项目文档/01-示例/01-示例文档.md') + "`n关联变更 CHG-19991231-999 不存在。`n") | Out-Null
    Assert-Rule 'records/悬空变更引用' (Invoke-FixtureCheck 'records' $c) 'REC-006'

    $c = Copy-Fixture $base 'rec-orphan-verify'
    $orphan = [System.Collections.Generic.List[string]]::new()
    $orphan.Add('# 孤立验证记录')
    $orphan.Add('')
    foreach ($marker in $script:VerificationMarkers) { $orphan.Add("- ${marker}：待执行") }
    Set-FxText $c '00-项目文档/08-变更与治理/02-验证记录/2026-01-01-007-没有对应变更.md' ($orphan -join "`n") | Out-Null
    Assert-Rule 'records/验证记录缺对应变更' (Invoke-FixtureCheck 'records' $c) 'REC-003'

    $c = Copy-Fixture $base 'man-planned-exists'
    $planned = (Get-FxText $base 'modules.json') -replace '"name": "tooling",(\s*)"status": "active"', ('"name": "tooling",$1"status": "planned"')
    Set-FxText $c 'modules.json' $planned | Out-Null
    Assert-Rule 'manifest/planned 模块已落盘' (Invoke-FixtureCheck 'manifest' $c) 'MOD-003'

    $c = Copy-Fixture $base 'man-unowned'
    Set-FxText $c 'tools/游离脚本.ps1' "# 未归属模块的源码`n" | Out-Null
    Assert-Rule 'manifest/源码未归属' (Invoke-FixtureCheck 'manifest' $c) 'MOD-008'

    $c = Copy-Fixture $base 'man-missing-doc'
    Set-FxText $c 'modules.json' ((Get-FxText $base 'modules.json') -replace '01-示例/01-示例文档\.md', '00-项目文档/09-不存在的文档.md') | Out-Null
    Assert-Rule 'manifest/关联文档缺失' (Invoke-FixtureCheck 'manifest' $c) 'MOD-004'

    $c = Copy-Fixture $base 'man-model-asset'
    Set-FxText $c 'weights/dummy.gguf' 'not-a-real-weight' | Out-Null
    Assert-Rule 'manifest/模型资产入库' (Invoke-FixtureCheck 'manifest' $c) 'MOD-008'

    $c = Copy-Fixture $base 'cmt-type'
    Set-FxText $c 'msg-bad.txt' ((Get-FxText $base 'msg-good.txt') -replace '^新增\(示例\)：', 'feat(example): ') | Out-Null
    Assert-Rule 'commit-msg/类型非法' (Invoke-FixtureCheck 'commit-msg' $c @{ File = (Join-Path $c 'msg-bad.txt') }) 'CMT-001'

    $c = Copy-Fixture $base 'cmt-body'
    $noBody = (Get-FxText $base 'msg-good.txt') -replace '(?ms)^防回归：.*?\r?\n\r?\n(?=变更记录：)', ''
    Set-FxText $c 'msg-bad.txt' $noBody | Out-Null
    Assert-Rule 'commit-msg/缺正文段落' (Invoke-FixtureCheck 'commit-msg' $c @{ File = (Join-Path $c 'msg-bad.txt') }) 'CMT-003'

    $c = Copy-Fixture $base 'cmt-chg'
    Set-FxText $c 'msg-bad.txt' ((Get-FxText $base 'msg-good.txt') -replace 'CHG-20261228-001', 'CHG-19990101-002') | Out-Null
    Assert-Rule 'commit-msg/悬空变更编号' (Invoke-FixtureCheck 'commit-msg' $c @{ File = (Join-Path $c 'msg-bad.txt') }) 'CMT-004'

    $c = Copy-Fixture $base 'wf-pr'
    Set-FxText $c '.github/workflows/ci.yml' ((Get-FxText $base '.github/workflows/ci.yml').Replace('  workflow_dispatch:', "  pull_request:`n  workflow_dispatch:")) | Out-Null
    Assert-Rule 'workflow/出现 PR 触发' (Invoke-FixtureCheck 'workflow' $c) 'WF-002'

    $c = Copy-Fixture $base 'wf-retention'
    Set-FxText $c '.github/workflows/ci.yml' ((Get-FxText $base '.github/workflows/ci.yml') -replace '(?m)^\s*retention-days: [^\r\n]*\r?\n', '') | Out-Null
    Assert-Rule 'workflow/缺少证据保留期' (Invoke-FixtureCheck 'workflow' $c) 'WF-006'

    # job 键名非法：中文 job id 会让整条工作流解析失败且不产生任何任务，是最危险的一类错误
    $c = Copy-Fixture $base 'wf-jobid'
    Set-FxText $c '.github/workflows/ci.yml' ((Get-FxText $base '.github/workflows/ci.yml').Replace('  verify:', '  规范门禁:')) | Out-Null
    Assert-Rule 'workflow/job 键名非法' (Invoke-FixtureCheck 'workflow' $c) 'WF-009'

    $c = Copy-Fixture $base 'wf-evidence'
    $ciPath = '.github/workflows/ci.yml'
    $ci = Get-FxText $RepoRoot $ciPath
    Set-FxText $c $ciPath $ci | Out-Null
    Assert-Rule 'workflow/按上游任务轮次取证' (Invoke-FixtureCheck 'workflow' $c) -ExpectPass
    Set-FxText $c $ciPath ($ci.Replace('needs.norm-gates.outputs.attempt','github.run_attempt')) | Out-Null
    Assert-Rule 'workflow/不可用汇总轮次代替上游轮次' (Invoke-FixtureCheck 'workflow' $c) 'WF-011'
    Set-FxText $c $ciPath ($ci.Replace('报告-门禁自检-${{ github.run_attempt }}','报告-门禁自检')) | Out-Null
    Assert-Rule 'workflow/重跑不得复用同名归档' (Invoke-FixtureCheck 'workflow' $c) 'WF-011'

    # needs 引用不存在的 job
    $c = Copy-Fixture $base 'wf-needs'
    $extra = "`n  summary:`n    needs: [missing-job]`n    runs-on: ubuntu-latest`n    steps:`n      - run: echo ok`n"
    Set-FxText $c '.github/workflows/ci.yml' ((Get-FxText $base '.github/workflows/ci.yml') + $extra) | Out-Null
    Assert-Rule 'workflow/needs 引用不存在' (Invoke-FixtureCheck 'workflow' $c) 'WF-010'
}
catch {
    Add-Finding $result 'SELF-ENV' $fxRoot "夹具执行异常：$($_.Exception.Message)"
}
finally {
    if ([System.IO.Directory]::Exists($fxRoot)) {
        Remove-Item -LiteralPath $fxRoot -Recurse -Force -ErrorAction SilentlyContinue
    }
}

$result.Checked = $script:PositiveCases + $script:NegativeCases
if (-not $Quiet) {
    Write-FindingLines $result $RepoRoot
    Write-Host "  正向用例 $script:PositiveCases 个，负向用例 $script:NegativeCases 个"
}
return $result
