# GATE-REC-001：变更记录与验证记录的编号、结构与引用有效性检查。
param(
    [Parameter(Mandatory = $true)][string]$RepoRoot,
    [switch]$Quiet
)

. (Join-Path $PSScriptRoot '../common.ps1')

$script:ChangeHeadings = @($script:ChangeHeadings)
$script:VerificationMarkers = @($script:VerificationMarkers)

$result = New-VerificationResult 'records'
$govRoot = Join-Path $RepoRoot (Join-Path '00-项目文档' '08-变更与治理')
$chgDir = Join-Path $govRoot '01-变更记录'
$valDir = Join-Path $govRoot '02-验证记录'

function Get-ChangeIdFromName {
    param([string]$Name)
    $m = [regex]::Match($Name, '^(\d{4})-(\d{2})-(\d{2})-(\d{3})-.+\.md$')
    if (-not $m.Success) { return $null }
    return "CHG-$($m.Groups[1].Value)$($m.Groups[2].Value)$($m.Groups[3].Value)-$($m.Groups[4].Value)"
}

$chgIds = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)
$chgSeen = @{}
$valIds = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)

foreach ($pair in @(@{ Dir = $chgDir; Kind = 'change' }, @{ Dir = $valDir; Kind = 'verify' })) {
    if (-not [System.IO.Directory]::Exists($pair.Dir)) {
        Add-Finding $result 'REC-000' (Get-RepoRelativePath $RepoRoot $pair.Dir) "目录不存在"
        continue
    }
    foreach ($file in [System.IO.Directory]::EnumerateFiles($pair.Dir, '*.md')) {
        $name = [System.IO.Path]::GetFileName($file)
        $rel = Get-RepoRelativePath $RepoRoot $file
        $result.Checked++
        $id = Get-ChangeIdFromName $name
        if (-not $id) {
            Add-Finding $result 'REC-001' $rel "文件名不符合 日期-唯一序号-中文标题.md（例 2026-12-28-001-项目立项与工程规范初始化.md）"
            continue
        }
        if ($pair.Kind -eq 'change') {
            if ($chgSeen.ContainsKey($id)) {
                Add-Finding $result 'REC-002' $rel "变更编号 $id 与 $($chgSeen[$id]) 重复"
            }
            else { $chgSeen[$id] = $rel }
            [void]$chgIds.Add($id)
        }
        else { [void]$valIds.Add($id) }
    }
}

# ---------- REC-003 验证记录必须有对应变更记录 ----------
foreach ($id in $valIds) {
    if (-not $chgIds.Contains($id)) {
        Add-Finding $result 'REC-003' "00-项目文档/08-变更与治理/02-验证记录" "验证记录引用的 $id 缺少同名变更记录"
    }
}

# ---------- REC-004 / REC-005 结构 ----------
function Get-HeadingSections {
    param([string]$Text)
    # 返回「标题 → 正文」映射。子标题（含 ###）的内容同时计入其所有上级标题，
    # 否则「## 3 X」下只写「### 3.1 Y」会被误判为空节。
    $lines = $Text -split "`n"
    $sections = @{}
    $stack = [System.Collections.Generic.List[object]]::new()
    foreach ($line in $lines) {
        $m = [regex]::Match($line.TrimEnd(), '^(#{1,6})\s+(.*)$')
        if ($m.Success) {
            $level = $m.Groups[1].Value.Length
            $key = $m.Groups[2].Value.Trim()
            while ($stack.Count -gt 0 -and $stack[$stack.Count - 1].Level -ge $level) { $stack.RemoveAt($stack.Count - 1) }
            if (-not $sections.ContainsKey($key)) { $sections[$key] = [System.Text.StringBuilder]::new() }
            $stack.Add([pscustomobject]@{ Level = $level; Key = $key })
            continue
        }
        if ($stack.Count -eq 0) { continue }
        foreach ($open in $stack) { [void]$sections[$open.Key].Append($line) }
    }
    return $sections
}

if ([System.IO.Directory]::Exists($chgDir)) {
    foreach ($file in [System.IO.Directory]::EnumerateFiles($chgDir, '*.md')) {
        $rel = Get-RepoRelativePath $RepoRoot $file
        if (-not (Get-ChangeIdFromName ([System.IO.Path]::GetFileName($file)))) { continue }
        $sections = Get-HeadingSections (Read-RepoText $file)
        for ($i = 0; $i -lt $script:ChangeHeadings.Count; $i++) {
            $n = $i + 1
            $expected = "$n $($script:ChangeHeadings[$i])"
            $found = $null
            foreach ($key in $sections.Keys) {
                if ($key -match ("^" + $n + "\s*" + [regex]::Escape($script:ChangeHeadings[$i]))) { $found = $key; break }
            }
            if (-not $found) {
                Add-Finding $result 'REC-004' $rel "缺少第 $n 节标题「$expected」"
                continue
            }
            $body = $sections[$found].ToString()
            if ([string]::IsNullOrWhiteSpace($body)) {
                Add-Finding $result 'REC-004' $rel "第 $n 节「$($script:ChangeHeadings[$i])」正文为空"
            }
        }
    }
}

if ([System.IO.Directory]::Exists($valDir)) {
    foreach ($file in [System.IO.Directory]::EnumerateFiles($valDir, '*.md')) {
        $rel = Get-RepoRelativePath $RepoRoot $file
        if (-not (Get-ChangeIdFromName ([System.IO.Path]::GetFileName($file)))) { continue }
        $text = Read-RepoText $file
        foreach ($marker in $script:VerificationMarkers) {
            if (-not $text.Contains($marker)) {
                Add-Finding $result 'REC-005' $rel "验证记录缺少必填字段「$marker」"
            }
        }
    }
}

# ---------- REC-006 全仓库 CHG 引用有效性 ----------
$mdFiles = Get-RepoFile -RepoRoot $RepoRoot -Filter '*.md'
foreach ($file in $mdFiles) {
    $rel = Get-RepoRelativePath $RepoRoot $file
    $text = Remove-CodeFences (Read-RepoText $file)
    foreach ($m in [regex]::Matches($text, 'CHG-(\d{8})-(\d{3})')) {
        $id = $m.Value
        if (-not $chgIds.Contains($id)) {
            Add-Finding $result 'REC-006' $rel "引用的 $id 在 01-变更记录 中不存在对应文件"
        }
    }
    $result.Checked++
}

if (-not $Quiet) { Write-FindingLines $result $RepoRoot }
return $result
